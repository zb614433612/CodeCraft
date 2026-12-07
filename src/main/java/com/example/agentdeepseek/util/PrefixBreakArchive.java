package com.example.agentdeepseek.util;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardOpenOption;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

/**
 * 前缀断裂档案 —— 当前缀出现「改写型断裂」时，把上一轮与本轮的<b>完整上下文</b>落盘，供事后复盘。
 *
 * <h3>与 {@link ContextFingerprint} 的分工</h3>
 * <ul>
 *   <li>{@link ContextFingerprint}：<b>判定</b>——第几条开始不一致、角色与长度怎么变；</li>
 *   <li>本类：<b>留存</b>——保存最近一次请求的完整消息，断裂时与本轮一起写文件。</li>
 * </ul>
 *
 * <h3>内存策略（产品约定）</h3>
 * 同一会话只保留最近一次请求的完整上下文；最多同时保留 {@value #MAX_SESSIONS} 个会话，
 * 超出按「最久未写入」淘汰；单份超限时不缓存正文（该会话下一轮只做指纹比对）。
 *
 * <h3>落盘策略</h3>
 * <ul>
 *   <li>只在「改写型断裂」时落盘；压缩 / 裁剪属于合法缩减，由调用方识别后<b>不落盘</b>；</li>
 *   <li>目录：{@code <LOG_PATH>/prefix-breaks}，保留最近 {@value #KEEP_FILES} 个文件；</li>
 *   <li>单条消息正文超过 {@value #MAX_FIELD_CHARS} 字符、或单文件超过 {@value #MAX_FILE_CHARS} 字符时截断，
 *       并在文件内显式标注，避免「看起来是全量、其实是残缺」。</li>
 * </ul>
 *
 * <p>开关：{@code -Dllm.prefix-break.enabled=false} 完全关闭（默认开启）；
 * 目录：{@code <LOG_PATH>/prefix-breaks}（LOG_PATH 默认 {@code ./logs}，桌面端为 {@code runtime/logs}）。</p>
 */
@Slf4j
@Component
public class PrefixBreakArchive {

    /** 开关：-Dllm.prefix-break.enabled=false 完全关闭 */
    private static final boolean ENABLED =
            !"false".equalsIgnoreCase(System.getProperty("llm.prefix-break.enabled", "true"));

    /** 最多同时保留完整上下文的会话数（产品约定：5 个，超出淘汰最久未写入的会话） */
    private static final int MAX_SESSIONS = 5;

    /** 单份快照的字符上限：超过则本轮不缓存完整内容（只保留指纹比对能力） */
    private static final int MAX_SNAPSHOT_CHARS = 4_000_000;

    /** 单条消息单个字段的输出上限 */
    private static final int MAX_FIELD_CHARS = 200_000;

    /** 单个档案文件的总字符上限 */
    private static final int MAX_FILE_CHARS = 8_000_000;

    /** 保留的档案文件数（产品约定：最多 10 份，超出删最老的） */
    private static final int KEEP_FILES = 10;

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final DateTimeFormatter NAME_TS = DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss");
    private static final DateTimeFormatter READ_TS = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");

    /** conversationId → 最近一次请求的完整上下文快照；按写入顺序淘汰，最多保留 {@value #MAX_SESSIONS} 个会话。 */
    private final Map<Long, Snapshot> snapshots = Collections.synchronizedMap(
            new LinkedHashMap<>(16, 0.75f, false) {
                @Override
                protected boolean removeEldestEntry(Map.Entry<Long, Snapshot> eldest) {
                    return size() > MAX_SESSIONS;
                }
            });

    /** 一次请求的完整上下文快照；json 为 null 表示超限或序列化失败，本轮不可落盘。 */
    public record Snapshot(int messageCount, String json, long capturedAt, String summarySignature) {

        /** 是否保存了可用于落盘的完整内容 */
        public boolean hasContent() {
            return json != null && !json.isEmpty();
        }
    }

    /**
     * 一次断裂的判定结果（由 {@link ContextFingerprint} 产出）：指纹下标、两侧原始下标、
     * 角色/长度变化、两侧消息条数、断裂前一致条数。
     */
    public record BreakInfo(
            int fpIndex,
            int rawIndexPrev,
            int rawIndexCur,
            String roleBefore,
            String roleAfter,
            int lenBefore,
            int lenAfter,
            int countBefore,
            int countAfter,
            int consistentCount) {
    }

    /**
     * 原子地替换基线：返回<b>上一轮</b>的快照，同时把本轮消息留作下一轮的基线。
     *
     * <p>必须一步完成「读旧 + 写新」：分两步调用会在并发请求下拿到错误的基线，
     * 表现为「明明没改却报断裂」。</p>
     *
     * @param conversationId   会话 ID（null 时不做任何事）
     * @param messages         本轮即将发送的完整消息列表
     * @param summarySignature 本轮压缩摘要签名（无摘要时为 null）
     * @return 上一轮快照；首次请求或已关闭时返回 null
     */
    public Snapshot swap(Long conversationId, List<Map<String, Object>> messages, String summarySignature) {
        if (!ENABLED || conversationId == null || messages == null || messages.isEmpty()) {
            return null;
        }
        Snapshot fresh = buildSnapshot(messages, summarySignature);
        return snapshots.put(conversationId, fresh);
    }

    /**
     * 清掉某会话的快照。
     * <p>压缩 / 裁剪后调用：此时消息条数与内容都会变，拿压缩前的基线与压缩后比对必然误报，
     * 应当丢弃基线、让下一轮重新建立。</p>
     */
    public void clear(Long conversationId) {
        if (conversationId == null) {
            return;
        }
        snapshots.remove(conversationId);
    }

    /**
     * 把「上一轮 + 本轮」的完整上下文写入断裂档案文件。
     *
     * <p>本方法绝不抛异常：观测设施不允许影响主链路，失败只记录 WARN。</p>
     *
     * @param conversationId 会话 ID
     * @param turnPart       轮次标识（为空时用 no-turn）
     * @param iteration      工具循环迭代号
     * @param info           断裂判定结果
     * @param prev           上一轮快照（可能为 null 或没有完整内容）
     * @param current        本轮完整消息列表
     */
    public void archive(Long conversationId, String turnPart, int iteration,
                        BreakInfo info, Snapshot prev, List<Map<String, Object>> current) {
        if (!ENABLED || conversationId == null || current == null) {
            return;
        }
        try {
            Path dir = archiveDir();
            Files.createDirectories(dir);

            String name = "break-" + LocalDateTime.now().format(NAME_TS)
                    + "-c" + safe(String.valueOf(conversationId))
                    + "-" + safe(turnPart)
                    + "-i" + iteration + ".txt";
            Path file = dir.resolve(name);

            StringBuilder sb = new StringBuilder(1 << 16);
            appendHead(sb, conversationId, turnPart, iteration, info, prev, current);
            appendPreviousContext(sb, prev);
            appendCurrentContext(sb, current);

            Files.writeString(file, sb.toString(), StandardCharsets.UTF_8,
                    StandardOpenOption.CREATE, StandardOpenOption.TRUNCATE_EXISTING);
            cleanupOldFiles(dir, file);

            log.warn("[前缀断裂] 已落盘完整上下文对照: {}（首个断裂：指纹下标={} 原始下标 {}→{}）",
                    file.getFileName(), info.fpIndex(), info.rawIndexPrev(), info.rawIndexCur());
        } catch (Exception e) {
            // 观测能力绝不能影响主流程
            log.warn("[前缀断裂] 落盘失败（不影响主链路）: {}", e.getMessage());
        }
    }

    // ==================== 内部实现 ====================

    /** 快照目录：<LOG_PATH>/prefix-breaks（LOG_PATH 默认 ./logs） */
    private Path archiveDir() {
        String logPath = System.getProperty("LOG_PATH", "./logs");
        return Paths.get(logPath).toAbsolutePath().normalize().resolve("prefix-breaks");
    }

    /** 序列化本轮消息作为下一轮基线；超限或失败时只记条数，不缓存正文 */
    private Snapshot buildSnapshot(List<Map<String, Object>> messages, String summarySignature) {
        long now = System.currentTimeMillis();
        try {
            String json = MAPPER.writeValueAsString(messages);
            if (json.length() > MAX_SNAPSHOT_CHARS) {
                log.debug("[前缀档案] 快照超限（{} 字符 > {}），本轮不缓存完整内容",
                        json.length(), MAX_SNAPSHOT_CHARS);
                return new Snapshot(messages.size(), null, now, summarySignature);
            }
            return new Snapshot(messages.size(), json, now, summarySignature);
        } catch (Exception e) {
            log.debug("[前缀档案] 快照序列化失败（不影响主链路）: {}", e.getMessage());
            return new Snapshot(messages.size(), null, now, summarySignature);
        }
    }

    /** 写档案头部：定位信息优先，方便打开文件第一眼就知道问题在哪 */
    private void appendHead(StringBuilder sb, Long conversationId, String turnPart, int iteration,
                            BreakInfo info, Snapshot prev, List<Map<String, Object>> current) {
        sb.append("================================================================================\n");
        sb.append("【前缀断裂档案】改写型断裂 —— 从首个不一致处起，缓存全部未命中\n");
        sb.append("================================================================================\n");
        sb.append("会话=").append(conversationId)
                .append("  轮次=").append(safe(turnPart))
                .append("  迭代=").append(iteration)
                .append("  时间=").append(LocalDateTime.now().format(READ_TS))
                .append('\n');
        sb.append("首个断裂：指纹下标=").append(info.fpIndex())
                .append("  原始下标（上一轮）=").append(info.rawIndexPrev())
                .append("  原始下标（本轮）=").append(info.rawIndexCur())
                .append('\n');
        sb.append("角色变化：").append(info.roleBefore()).append(" → ").append(info.roleAfter())
                .append("  正文长度：").append(info.lenBefore()).append(" → ").append(info.lenAfter())
                .append("（差 ").append(info.lenAfter() - info.lenBefore()).append("）\n");
        sb.append("消息数：").append(info.countBefore()).append(" → ").append(info.countAfter())
                .append("  断裂前一致条数：").append(info.consistentCount()).append('\n');
        sb.append("上一轮快照：").append(prev == null ? "无（首次请求或已被清理）"
                        : (prev.hasContent()
                        ? "已留存，" + prev.messageCount() + " 条，采集于 "
                        + LocalDateTime.ofInstant(Instant.ofEpochMilli(prev.capturedAt()),
                        ZoneId.systemDefault()).format(READ_TS)
                        : "无完整内容（原快照超限或序列化失败）"))
                .append('\n');
        sb.append("本轮消息数：").append(current.size()).append('\n');
        sb.append("--------------------------------------------------------------------------------\n");
    }

    /** 写「上一轮完整上下文」：从快照 JSON 反序列化后按人类可读格式输出 */
    private void appendPreviousContext(StringBuilder sb, Snapshot prev) {
        sb.append('\n');
        sb.append("================================================================================\n");
        sb.append("【上一轮完整上下文】\n");
        sb.append("================================================================================\n");
        if (prev == null || !prev.hasContent()) {
            sb.append("（无可用的上一轮完整上下文：")
                    .append(prev == null ? "首次请求或基线已被清理/淘汰" : "原快照超限或序列化失败")
                    .append("，本轮只能与本文件下方的「本轮完整上下文」对照日志使用）\n");
            return;
        }
        List<Map<String, Object>> list;
        try {
            list = MAPPER.readValue(prev.json(), new TypeReference<List<Map<String, Object>>>() {
            });
        } catch (Exception e) {
            sb.append("（上一轮快照反序列化失败：").append(e.getMessage()).append("）\n");
            return;
        }
        int budget = MAX_FILE_CHARS - sb.length();
        for (int i = 0; i < list.size(); i++) {
            if (budget <= 0) {
                sb.append("...（已达单文件上限 ").append(MAX_FILE_CHARS)
                        .append(" 字符，剩余 ").append(list.size() - i).append(" 条未输出）...\n");
                return;
            }
            int before = sb.length();
            appendMessage(sb, i, list.get(i));
            budget -= (sb.length() - before);
        }
    }

    /** 写「本轮完整上下文」：直接渲染内存中的消息列表 */
    private void appendCurrentContext(StringBuilder sb, List<Map<String, Object>> current) {
        sb.append('\n');
        sb.append("================================================================================\n");
        sb.append("【本轮完整上下文】\n");
        sb.append("================================================================================\n");
        int budget = MAX_FILE_CHARS - sb.length();
        for (int i = 0; i < current.size(); i++) {
            if (budget <= 0) {
                sb.append("...（已达单文件上限 ").append(MAX_FILE_CHARS)
                        .append(" 字符，剩余 ").append(current.size() - i).append(" 条未输出）...\n");
                return;
            }
            int before = sb.length();
            appendMessage(sb, i, current.get(i));
            budget -= (sb.length() - before);
        }
    }

    /** 输出单条消息：角色 / 正文长度 / 正文 / 工具调用 / 工具结果 id / 推理内容 */
    private void appendMessage(StringBuilder sb, int index, Map<String, Object> msg) {
        if (msg == null) {
            sb.append('[').append(index).append("] <null 消息>\n");
            return;
        }
        String role = String.valueOf(msg.get("role"));
        String content = renderContent(msg.get("content"));
        sb.append('[').append(index).append("] role=").append(role)
                .append("  content_len=").append(content.length()).append('\n');
        if (!content.isEmpty()) {
            sb.append("    content:\n").append(indent(clip(content))).append('\n');
        }
        Object toolCalls = msg.get("tool_calls");
        if (toolCalls != null) {
            sb.append("    tool_calls: ").append(clip(renderContent(toolCalls))).append('\n');
        }
        Object toolCallId = msg.get("tool_call_id");
        if (toolCallId != null) {
            sb.append("    tool_call_id: ").append(toolCallId).append('\n');
        }
        Object reasoning = msg.get("reasoning_content");
        if (reasoning != null) {
            String text = String.valueOf(reasoning);
            sb.append("    reasoning_content（").append(text.length()).append(" 字符）:\n")
                    .append(indent(clip(text))).append('\n');
        }
    }

    /** content 可能是纯文本，也可能是多模态块列表；列表统一按 JSON 输出 */
    private String renderContent(Object content) {
        if (content == null) {
            return "";
        }
        if (content instanceof String text) {
            return text;
        }
        try {
            return MAPPER.writerWithDefaultPrettyPrinter().writeValueAsString(content);
        } catch (Exception e) {
            log.debug("[前缀档案] 内容渲染失败，退化为字符串: {}", e.getMessage());
            return String.valueOf(content);
        }
    }

    /** 超长字段截断并标注，避免「看起来是全量、其实是残缺」 */
    private String clip(String text) {
        if (text == null) {
            return "";
        }
        if (text.length() <= MAX_FIELD_CHARS) {
            return text;
        }
        return text.substring(0, MAX_FIELD_CHARS)
                + "\n...（本字段已截断：原长 " + text.length() + " 字符，仅保留前 "
                + MAX_FIELD_CHARS + " 字符）...";
    }

    /** 每行加缩进，保持可读 */
    private String indent(String text) {
        if (text == null || text.isEmpty()) {
            return "    ";
        }
        return "    " + text.replace("\n", "\n    ");
    }

    /** 只保留最近 {@value #KEEP_FILES} 个档案文件（当前写入的必须保留） */
    private void cleanupOldFiles(Path dir, Path current) {
        try (Stream<Path> stream = Files.list(dir)) {
            // 按文件修改时间排序：同一秒内可能产生多个档案，单靠文件名里的时间戳分辨不出先后
            List<Path> files = stream
                    .filter(Files::isRegularFile)
                    .filter(p -> {
                        String n = p.getFileName().toString();
                        return n.startsWith("break-") && n.endsWith(".txt");
                    })
                    .sorted(Comparator.comparingLong((Path p) -> p.toFile().lastModified())
                            .thenComparing(p -> p.getFileName().toString()))
                    .toList();
            // 从最老的开始删，直到不超过上限；当前正在写入的文件永不删除
            int excess = files.size() - KEEP_FILES;
            for (Path old : files) {
                if (excess <= 0) {
                    return;
                }
                if (old.equals(current)) {
                    continue;
                }
                Files.deleteIfExists(old);
                excess--;
                log.info("[前缀档案] 已删除旧档案: {}", old.getFileName());
            }
        } catch (Exception e) {
            log.debug("[前缀档案] 清理旧档案失败: {}", e.getMessage());
        }
    }

    /** 文件名安全字符过滤：轮次标识可能含非法字符 */
    private String safe(String text) {
        if (text == null || text.isBlank()) {
            return "no-turn";
        }
        return text.replaceAll("[^A-Za-z0-9._-]", "_");
    }
}
