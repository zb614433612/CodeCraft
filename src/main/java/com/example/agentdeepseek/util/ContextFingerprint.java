package com.example.agentdeepseek.util;

import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 上下文前缀指纹监控（保护 Prompt 缓存命中率）
 * <p>
 * <b>为什么需要它</b>：DeepSeek 的上下文缓存按「前缀单元完全匹配」命中——只要前缀里有一个字节变化，
 * 从该点之后全部失效并按「未命中输入」计价（deepseek-v4-pro 约为命中单价的 120 倍）。
 * 一个 200K 历史在会话中途被改写，单次损失就接近 0.6 元。
 * </p>
 * <p><b>它做什么</b>（三档观测，全部只读）：
 * ① system 段指纹（开头连续 system 拼一起；末尾语言指令/知识库摘要属尾部动态内容，不计入）；
 * ② 工具定义指纹（顺序参与计算）；
 * ③ 逐消息前缀指纹（role + content + tool_call_id + tool_calls + reasoning_content 压成轻量指纹，
 *    下次逐条比对并点名第一条不一致的 index / role / 长度差——专治「system 没变、历史被重建改写」）。</p>
 * <p><b>怎么读日志</b>：{@code [前缀追踪] ... 前缀一致}=正常增长；{@code [缓存告警] 消息前缀断裂 index=N}
 * =第 N 条起断（通常「内存态 vs DB 重建」口径不一致）；{@code [缓存告警] 系统提示词前缀变更}=头部真的变了。</p>
 *
 * <p><b>本来就该变化的东西</b>：时间戳/UUID/会话ID/实时状态/每轮统计、工具集增删。
 * 压缩属合法变更，已识别并跳过判定。</p>
 */
@Slf4j
@Component
public class ContextFingerprint {

    /** 最多追踪的会话数（超限时整体清理，避免长时间运行内存膨胀） */
    private static final int MAX_TRACKED_CONVERSATIONS = 800;

    /** 单会话最多追踪的消息条数（超长会话只比对前 N 条，控制每轮哈希开销） */
    private static final int MAX_TRACKED_MESSAGES = 4000;

    /** 字段分隔符：\u0001 不会出现在正常文本里，避免拼接歧义 */
    private static final char FIELD_SEP = '\u0001';

    /** 压缩摘要的固定前缀标记（必须与 CompactionService.HISTORY_SUMMARY_PREFIX 保持同步） */
    private static final String SUMMARY_MARK = "【历史对话摘要";

    /** 摘要签名取样长度：只取开头一段，足以判定「是不是同一份摘要」 */
    private static final int SUMMARY_SIGNATURE_CHARS = 200;

    /** 断裂档案：保存上一轮完整上下文，断裂时落盘（观测设施，失败不影响主链路） */
    private final PrefixBreakArchive archive;

    public ContextFingerprint(PrefixBreakArchive archive) {
        this.archive = archive;
    }

    /** system 段之间的分隔符 */
    private static final char SECTION_SEP = '\u0002';

    /** conversationId → 上一次的 system 段指纹 */
    private final Map<Long, String> lastSystemFingerprints = new ConcurrentHashMap<>();

    /** conversationId → 上一次的 tools 段指纹 */
    private final Map<Long, String> lastToolsFingerprints = new ConcurrentHashMap<>();

    /**
     * conversationId → 本次工具集变化是否由系统主动重算引起（工具循环中途刷新）。
     *
     * <p>工具集中途变化必然打断工具段缓存前缀（这是功能本身的代价，不可避免），
     * 在日志里报「缓存告警 + 请排查热改配置」只会变成干扰信号。
     * 登记后只记一条 info 说明「合法变更」，不会消掉真正的意外告警。</p>
     */
    private final Map<Long, String> pendingToolsChanges = new ConcurrentHashMap<>();

    /** conversationId → 上一次请求的逐条消息指纹（用于定位断裂点） */
    private final Map<Long, List<MessageFp>> lastMessageFingerprints = new ConcurrentHashMap<>();

    /** conversationId → 上一次请求的逐条「原始下标」（与指纹列表一一对应，跳过动态块后的位置映射） */
    private final Map<Long, List<Integer>> lastRawIndexes = new ConcurrentHashMap<>();

    /** 单条消息的轻量指纹：role + 长度 + 内容 hash（每条几十字节，长会话也不撑堆） */
    private record MessageFp(String role, int length, int hash) {
    }

    /**
     * 检查并记录前缀指纹（system 段 + tools 段）
     *
     * @param systemPrompt 头部 system 段拼接文本（见 {@code extractSystemPromptForFingerprint}）
     * @param toolsJson    工具定义 JSON（顺序参与计算）
     */
    public void check(Long conversationId, int iteration, String systemPrompt, String toolsJson) {
        if (conversationId == null) {
            return;
        }
        try {
            /*
              一次性消费「已知合法变更」标记（2026-12-17 修）：
              旧实现只在「本次确实检测到 tools 段变化」时才 remove —— 若登记后紧接着的这次
              比对里 tools 段并无变化（同一轮又刷回原清单、或本次 check 因异常跳过），标记会残留，
              被下一次**真正的**意外变更（如配置被热改）误认成合法、只记 info 不告警。
              现在每次 check 都取走它（本轮用不掉就作废），保证「一次登记只解释一次变更」。
             */
            String pendingToolsReason = pendingToolsChanges.remove(conversationId);

            String systemFp = sha256(systemPrompt);
            String toolsFp = sha256(toolsJson);

            String prevSystem = lastSystemFingerprints.put(conversationId, systemFp);
            String prevTools = lastToolsFingerprints.put(conversationId, toolsFp);

            if (prevSystem != null && !prevSystem.equals(systemFp)) {
                log.warn("[缓存告警] 系统提示词前缀变更 —— 会话={} 轮次={} {} → {}。"
                                + "从变更点起缓存将全部未命中（未命中单价约为命中的 120 倍）。"
                                + "请排查是否有时间戳/随机值/实时状态被注入 system prompt，或技能目录/项目地图等动态内容位置不对。",
                        conversationId, iteration, shortHash(prevSystem), shortHash(systemFp));
            }
            if (prevTools != null && !prevTools.equals(toolsFp)) {
                if (pendingToolsReason != null) {
                    log.info("[前缀追踪] 会话={} 轮次={} 工具集合法变更（{}）—— {} → {}。"
                                    + "已按「旧工具顺序保留 + 新工具追加末尾」刷新，前缀只有尾部未命中",
                            conversationId, iteration, pendingToolsReason, shortHash(prevTools), shortHash(toolsFp));
                } else {
                    log.warn("[缓存告警] 工具定义前缀变更 —— 会话={} 轮次={} {} → {}。"
                                    + "常见原因：工具集增删（Agent 配置被热改）或工具定义顺序被重新排序。"
                                    + "建议配置变更走「新会话生效」，不要在会话中途热改。",
                            conversationId, iteration, shortHash(prevTools), shortHash(toolsFp));
                }
            }

            if (lastSystemFingerprints.size() > MAX_TRACKED_CONVERSATIONS) {
                lastSystemFingerprints.clear();
                lastToolsFingerprints.clear();
                lastMessageFingerprints.clear();
                lastRawIndexes.clear();
                pendingToolsChanges.clear();
                log.debug("前缀指纹追踪表已清理（超过 {} 个会话）", MAX_TRACKED_CONVERSATIONS);
            }
        } catch (Exception e) {
            // 观测能力绝不能影响主流程
            log.trace("前缀指纹计算失败（忽略）: {}", e.getMessage());
        }
    }

    /** 动态运行时注入块的标记（与 {@code DeepSeekServiceImpl.DYNAMIC_BLOCK_MARK} 保持一致） */
    private static final String DYNAMIC_BLOCK_MARK = "[动态运行时注入]";

    /**
     * 是否为「动态运行时注入」块（历史遗留兼容，不是现行设计：v3.4.1 时期每轮重排到末尾、不落库）。
     * <p>老会话库里仍存着这类消息，判定必须保留——它们位置每轮后移、内容也可能变，
     * 计入比对会每轮必报「断裂」，噪音把真正的断裂点淹没。</p>
     */
    private boolean isDynamicRuntimeBlock(Map<String, Object> msg) {
        if (msg == null || !"system".equals(String.valueOf(msg.get("role")))) {
            return false;
        }
        Object content = msg.get("content");
        return content instanceof String s && s.contains(DYNAMIC_BLOCK_MARK);
    }

    /**
     * 检查并记录「逐消息前缀指纹」，定位第一条被改写的消息。
     *
     * <p>判定语义：以上一次请求为基准逐条比对，全部一致=正常增长，某条不一致=断裂点；
     * 压缩/裁剪属合法变更，清基线并跳过判定。按「上一次请求」比对是因为
     * 工具循环相邻迭代天然是「前缀+追加」，跨轮重建时第一个撞上的就是被改写那条，
     * 不需要额外维护「轮次边界」；动态注入块不参与比对（见 {@link #isDynamicRuntimeBlock}）。</p>
     *
     * @param turnPart    轮次标识（用于档案文件名，可为 null）
     * @param messagesObj 本次即将发送的完整消息列表；类型不符或为空时直接跳过
     */
    public void checkMessages(Long conversationId, String turnPart, int iteration, Object messagesObj) {
        if (conversationId == null || !(messagesObj instanceof List<?> list) || list.isEmpty()) {
            return;
        }
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> messages = (List<Map<String, Object>>) list;
        try {
            int size = Math.min(messages.size(), MAX_TRACKED_MESSAGES);
            List<MessageFp> current = new ArrayList<>(size);
            List<Integer> rawIndexes = new ArrayList<>(size);
            String summarySignature = null;
            for (int i = 0; i < size; i++) {
                Map<String, Object> msg = messages.get(i);
                // 摘要签名用于识别「压缩」：压缩后消息形态不可比，必须跳过判定
                String signature = summarySignatureOf(msg);
                if (signature != null) {
                    summarySignature = signature;
                }
                // 末尾的「动态运行时注入」块（执行模式 / 知识库摘要）不参与比对：
                // 它按设计每轮位置都变（永远最后一条）、内容也可能变，计入会让监控每轮必报，
                // 噪音会把真正的断裂点淹没。跳过不影响其余消息的相对顺序判定。
                if (isDynamicRuntimeBlock(msg)) {
                    continue;
                }
                String role = msg == null ? "?" : String.valueOf(msg.get("role"));
                String text = flatten(msg);
                current.add(new MessageFp(role, text.length(), text.hashCode()));
                rawIndexes.add(i);
            }

            List<MessageFp> prev = lastMessageFingerprints.put(conversationId, current);
            List<Integer> prevRaw = lastRawIndexes.put(conversationId, rawIndexes);
            // 原子换基线：返回上一轮完整上下文快照，同时把本轮留作下一轮基线
            PrefixBreakArchive.Snapshot prevSnapshot =
                    archive.swap(conversationId, messages, summarySignature);
            if (prev == null || prev.isEmpty()) {
                // 新会话首轮没有基线，不检测
                return;
            }

            if (isCompactionOrTrim(conversationId, prev, current, prevSnapshot, summarySignature)) {
                return;
            }

            int common = Math.min(prev.size(), current.size());
            int firstDiff = -1;
            for (int i = 0; i < common; i++) {
                if (!prev.get(i).equals(current.get(i))) {
                    firstDiff = i;
                    break;
                }
            }

            if (firstDiff < 0) {
                if (current.size() < prev.size()) {
                    log.debug("[前缀追踪] 会话={} 轮次={} 消息数 {} → {}（压缩/裁剪），前 {} 条前缀一致",
                            conversationId, iteration, prev.size(), current.size(), common);
                }
                return;
            }

            MessageFp before = prev.get(firstDiff);
            MessageFp now = current.get(firstDiff);
            int rawPrev = rawIndex(prevRaw, firstDiff);
            int rawCur = rawIndex(rawIndexes, firstDiff);
            log.warn("[缓存告警] 消息前缀断裂 —— 会话={} 轮次={} 首条不一致 index={}（从 0 计）"
                            + "role: {} → {}，长度: {} → {}（差 {}），hash: {} → {}。"
                            + "index 之前 {} 条一致；该 index 起本轮内容全部按未命中重新 prefill。"
                            + "排查方向：① 该条是 role=tool 时，核对「内存发出的 content」与「落库后重建的 content」是否同一份；"
                            + "② role=assistant 时，核对 reasoning_content 是否在同档模式下取值恒定；"
                            + "③ 其他情况核对是否有时间戳/统计数字被写进了消息正文。",
                    conversationId, iteration, firstDiff,
                    before.role(), now.role(),
                    before.length(), now.length(), now.length() - before.length(),
                    Integer.toHexString(before.hash()), Integer.toHexString(now.hash()),
                    firstDiff);

            // 落盘「上一轮 + 本轮」完整上下文，供事后复盘（上一轮不可用时只写本轮）
            archive.archive(conversationId, turnPart, iteration,
                    new PrefixBreakArchive.BreakInfo(firstDiff, rawPrev, rawCur,
                            before.role(), now.role(),
                            before.length(), now.length(),
                            prev.size(), current.size(), firstDiff),
                    prevSnapshot, messages);
        } catch (Exception e) {
            // 观测能力绝不能影响主流程
            log.trace("消息前缀指纹计算失败（忽略）: {}", e.getMessage());
        }
    }

    /**
     * 识别「合法缩减」：压缩（摘要签名变化或首次出现）与裁剪（消息条数减少）。
     * 命中后清掉该会话全部基线；下一轮重新建立，既不丢观测也不制造假告警。
     *
     * @return true 表示已按压缩/裁剪处理，调用方应跳过本轮断裂判定
     */
    private boolean isCompactionOrTrim(Long conversationId, List<MessageFp> prev, List<MessageFp> current,
                                       PrefixBreakArchive.Snapshot prevSnapshot, String summarySignature) {
        // 只有拿到上一轮快照才能判断摘要是否变化；拿不到时退化为「仅按条数缩减」识别
        boolean summaryChanged = prevSnapshot != null
                && !Objects.equals(prevSnapshot.summarySignature(), summarySignature);
        boolean shrunk = current.size() < prev.size();
        if (!summaryChanged && !shrunk) {
            return false;
        }
        clearBaselines(conversationId);
        log.info("[前缀追踪] 会话={} 识别为压缩/裁剪（消息 {} → {}，摘要{}）—— 基线已清理，本轮不做断裂判定",
                conversationId, prev.size(), current.size(), summaryChanged ? "变化" : "未变");
        return true;
    }

    /** 清掉该会话的全部指纹基线（压缩 / 模式切换后重建） */
    private void clearBaselines(Long conversationId) {
        lastSystemFingerprints.remove(conversationId);
        lastToolsFingerprints.remove(conversationId);
        lastMessageFingerprints.remove(conversationId);
        lastRawIndexes.remove(conversationId);
        archive.clear(conversationId);
    }

    /** 取指定位置的原始下标；越界时退化为指纹下标，保证档案仍可定位 */
    private int rawIndex(List<Integer> rawIndexes, int fpIndex) {
        return rawIndexes != null && fpIndex >= 0 && fpIndex < rawIndexes.size()
                ? rawIndexes.get(fpIndex) : fpIndex;
    }

    /**
     * 判断是否「压缩摘要消息」并返回签名（正文开头一段，用于跨轮比对是否换了摘要）。
     * 形态由 {@code CompactionService} 决定，{@link #SUMMARY_MARK} 必须与其同步。
     *
     * @return 非摘要消息返回 null
     */
    private String summarySignatureOf(Map<String, Object> msg) {
        if (msg == null || !"user".equals(msg.get("role"))) {
            return null;
        }
        Object content = msg.get("content");
        if (!(content instanceof String text) || !text.startsWith(SUMMARY_MARK)) {
            return null;
        }
        return text.substring(0, Math.min(text.length(), SUMMARY_SIGNATURE_CHARS));
    }

    /** 摊平成参与指纹的文本：content / tool_call_id / tool_calls / reasoning_content，少一个都会漏报 */
    private String flatten(Map<String, Object> msg) {
        if (msg == null) {
            return "";
        }
        StringBuilder sb = new StringBuilder(64);
        sb.append(msg.get("role")).append(FIELD_SEP);
        sb.append(msg.get("content")).append(FIELD_SEP);
        sb.append(msg.get("tool_call_id")).append(FIELD_SEP);
        sb.append(msg.get("tool_calls")).append(FIELD_SEP);
        sb.append(msg.get("reasoning_content"));
        return sb.toString();
    }

    /**
     * 登记「本会话下一次 tools 段变化属已知合法变更」，避免误报缓存告警。
     *
     * @param reason 给日志看的理由（如「模型用 agent_config_manager 改了工具清单」）
     */
    public void markToolsChangeExpected(Long conversationId, String reason) {
        if (conversationId != null) {
            pendingToolsChanges.put(conversationId, reason == null ? "工具集重算" : reason);
        }
    }

    /**
     * 会话结束时清理该会话的追踪记录
     */
    public void forget(Long conversationId) {
        if (conversationId == null) {
            return;
        }
        lastSystemFingerprints.remove(conversationId);
        lastToolsFingerprints.remove(conversationId);
        lastMessageFingerprints.remove(conversationId);
        lastRawIndexes.remove(conversationId);
        pendingToolsChanges.remove(conversationId);
    }

    /**
     * 拼接「开头连续的所有 system 消息」作为 system 段指纹输入（遇第一条非 system 即停：
     * 末尾的语言指令 / 知识库摘要属尾部动态内容，纳入只会每轮告警一次）。
     */
    public static String joinLeadingSystemMessages(List<Map<String, Object>> messages) {
        if (messages == null || messages.isEmpty()) {
            return "";
        }
        StringBuilder sb = new StringBuilder(256);
        int count = 0;
        for (Map<String, Object> msg : messages) {
            if (msg == null || !"system".equals(msg.get("role"))) {
                break;
            }
            if (count > 0) {
                sb.append(SECTION_SEP);
            }
            Object content = msg.get("content");
            if (content instanceof String text) {
                sb.append(text);
            } else if (content != null) {
                sb.append(content);
            }
            count++;
        }
        return sb.toString();
    }

    private String sha256(String text) {
        if (text == null) {
            text = "";
        }
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] bytes = digest.digest(text.getBytes(StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder(bytes.length * 2);
            for (byte b : bytes) {
                sb.append(String.format("%02x", b));
            }
            return sb.toString();
        } catch (Exception e) {
            // 极端兜底：退化为长度 + hashCode
            return text.length() + "-" + Integer.toHexString(text.hashCode());
        }
    }

    private String shortHash(String hash) {
        return hash != null && hash.length() > 8 ? hash.substring(0, 8) : hash;
    }
}
