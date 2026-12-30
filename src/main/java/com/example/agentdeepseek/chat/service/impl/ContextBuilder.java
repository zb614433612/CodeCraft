package com.example.agentdeepseek.chat.service.impl;

import com.example.agentdeepseek.conversation.service.ConversationService;
import com.example.agentdeepseek.asset.service.FileAssetService;
import com.example.agentdeepseek.conversation.model.entity.Conversation;
import com.example.agentdeepseek.conversation.model.entity.ConversationMessage;
import com.example.agentdeepseek.asset.model.entity.FileReference;
import com.example.agentdeepseek.conversation.model.entity.MessageRole;
import com.example.agentdeepseek.chat.service.LatestReminderService;
import com.example.agentdeepseek.asset.support.FileVisionService;
import com.example.agentdeepseek.llm.support.LLMClient;
import com.example.agentdeepseek.llm.support.LLMClientManager;
import com.example.agentdeepseek.llm.support.ToolCallSequenceSanitizer;
import com.example.agentdeepseek.util.OutboundMessageNormalizer;
import com.example.agentdeepseek.util.ReasoningPassback;
import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.time.LocalDateTime;
import java.util.*;

/**
 * 上下文构建器
 * <p>
 * 从 DeepSeekServiceImpl 拆分出来，负责：
 * - 从数据库构建历史消息列表
 * - SSE 流式响应的解析与清洗
 * - 语言指令注入
 * - 技能工具名格式化
 * </p>
 */
@Slf4j
@Component
public class ContextBuilder {

    private static final int SESSION_NAME_TRUNCATE_LENGTH = 6;

    /**
     * 工具结果「展示包装」的固定头部（与 {@code ToolLoopManager#formatToolResult} 严格一致）。
     *
     * <p><b>为什么需要它（跨轮前缀缓存修复）</b>：工具结果在落库前会被
     * {@code formatToolResult} 包装成「虚线框 + 工具名」的展示文本，并存进
     * {@code reasoning} 列（TOOL 消息的 {@code content} 恒为 null）；而<b>当轮发给模型的
     * 是未经包装的原始 content</b>（{@code ToolExecutor#buildToolMessages}）。重建历史时若
     * 直接取 reasoning，同一条 TOOL 消息就会在「内存态（原始）」与「重建态（包装）」之间
     * 来回翻转 —— 从该条起后面所有内容前缀全部失效，跨轮第一枪整段重新 prefill。</p>
     *
     * <p><b>实测证据</b>（2026-11-24，安装版 v3.3.8，conversation 550）：跨轮首枪
     * 585017 字符的请求，逐消息指纹报 {@code index=190 role: tool → tool 长度 210 → 336}，
     * 差值 {@code 126} 正是
     * {@code "\n\n" + 48*"-" + "工具调用:" + 48*"-" + "\n" + "> **file_explorer**\n" + "\n\n"}
     * 的长度（113 + 工具名长度）。剥离包装后恢复原始 content，前缀即可跨轮稳定。</p>
     */
    private static final String TOOL_RESULT_WRAPPER_PREFIX =
            "\n\n" + "-".repeat(48) + "工具调用:" + "-".repeat(48) + "\n";

    /** 会话域门面（批次 12b：原来直连会话域数据访问层，现收口为门面调用） */
    private final ConversationService conversationService;
    private final CompactionService compactionService;
    /** 桌面截图消息重建：按消息查文件引用，再补回与内存一致的 file 块（经 asset 门面） */
    private final FileAssetService fileAssetService;
    private final FileVisionService fileVisionService;
    /** 当前 Provider 能力解析：latest_reminder 只对 DeepSeek 适配器生成 */
    private final LLMClientManager llmClientManager;
    /** latest_reminder 历史值校验：旧版本（裁剪 JRE）落库的非法 language 会让 DeepSeek 直接 400 */
    private final LatestReminderService latestReminderService;
    private final ObjectMapper objectMapper = new ObjectMapper();

    public ContextBuilder(ConversationService conversationService,
                          CompactionService compactionService,
                          FileAssetService fileAssetService,
                          FileVisionService fileVisionService,
                          LLMClientManager llmClientManager,
                          LatestReminderService latestReminderService) {
        this.conversationService = conversationService;
        this.compactionService = compactionService;
        this.fileAssetService = fileAssetService;
        this.fileVisionService = fileVisionService;
        this.llmClientManager = llmClientManager;
        this.latestReminderService = latestReminderService;
    }

    // ==================== Agent 类型解析 ====================

    /**
     * 根据提示词文件名映射会话类型
     */
    public String resolveAgentType(String promptFileName) {
        if (promptFileName == null) return "ai_assistant";
        return switch (promptFileName) {
            case "code_agent_prompt.txt" -> "code_assistant";
            default -> "code_assistant";
        };
    }

    // ==================== 会话管理 ====================

    /**
     * 获取或创建会话
     * @param sessionId 可选会话ID，如果为null则创建新会话
     * @param userMessage 用户消息，用于生成会话名称
     * @param userId 用户ID，可以为null
     * @param agentType 会话类型
     * @param agentConfigId Agent配置ID
     * @param workDir 工作目录
     * @return 会话对象
     */
    public Conversation getOrCreateConversation(Long sessionId, String userMessage, Long userId,
                                                 String agentType, Long agentConfigId, String workDir) {
        if (sessionId != null) {
            Conversation conversation = conversationService.getById(sessionId);
            if (conversation != null) {
                conversation.setUpdatedAt(LocalDateTime.now());
                conversationService.updateConversation(conversation);
                return conversation;
            }
            log.warn("指定的会话ID {} 不存在，将创建新会话", sessionId);
        }
        // 创建新会话
        String sessionName = userMessage.length() > SESSION_NAME_TRUNCATE_LENGTH
                ? userMessage.substring(0, SESSION_NAME_TRUNCATE_LENGTH)
                : userMessage;
        Conversation conversation = new Conversation(sessionName, userId, agentType, agentConfigId);
        if (workDir != null) {
            conversation.setWorkDir(workDir);
        }
        conversationService.createConversation(conversation);
        log.debug("创建新会话: ID={}, Name={}, UserId={}, AgentType={}, AgentConfigId={}, WorkDir={}",
                conversation.getId(), conversation.getName(), userId, agentType, agentConfigId, workDir);
        return conversation;
    }

    // ==================== 历史消息构建 ====================

    /**
     * 判断会话是否已有真实系统提示词（注入块不算）。
     *
     * <p>阶段 C 起，弯路预警/技能目录/执行模式/目录知识库也以 SYSTEM 角色落库，
     * 因此不能用「是否存在任意 SYSTEM 消息」判断首次会话，否则真实系统提示词永远不会保存。</p>
     */
    public boolean hasRealSystemMessage(Long conversationId) {
        if (conversationId == null) {
            return false;
        }
        return conversationService.countRealSystemMessages(conversationId) > 0;
    }

    /**
     * 根据会话ID构建历史消息列表，用于API请求
     * 将数据库中的消息格式转换为DeepSeek API所需的消息格式
     * 应用已有压缩记录后重建消息；<b>压缩决策不在这里做</b>（2026-11-23 起改由
     * {@code DeepSeekServiceImpl#enforceContextGuard} 在全部注入完成、tools 构建后统一判断，
     * 避免用「不含注入与 tools」的口径做压缩决策）
     * @param conversationId 会话ID
     * @return 消息列表，每个元素包含role、content和可选的tool_calls
     */
    public List<Map<String, Object>> buildMessagesFromHistory(Long conversationId) {
        return buildMessagesFromHistory(conversationId, (String) null);
    }

    /**
     * 构建历史消息（支持 Provider 级上下文上限）。
     *
     * <p>上下文注入固定为全量模式：历史 reasoning 回传真实值、历史工具结果原样保留。</p>
     *
     * <p><b>为什么传 providerCode</b>：不同平台对历史消息的渲染有差异（如 latest_reminder、
     * 图像块格式），同一份历史在不同 Provider 下必须保持与当轮内存态一致才能保住前缀缓存。</p>
     *
     * @param providerCode Provider 编码；{@code null} 时回退全局上限
     */
    public List<Map<String, Object>> buildMessagesFromHistory(Long conversationId, String providerCode) {
        // latest_reminder 虽是普通消息字段入库，但只有 DeepSeek 适配器能消费；
        // 历史构建阶段就必须按当前 Provider 能力决定是否合成，不能等发送前再补救。
        boolean includeLatestReminder = supportsLatestReminder(providerCode);

        // 桌面截图注入消息落库只存纯文本；重建时需按 file_reference 补回 file 块，
        // 否则内存态（text+file）与重建态（纯文本）不一致，跨轮前缀会从该条起断裂。
        Long conversationUserId = null;
        if (conversationId != null && conversationService != null) {
            try {
                Conversation conv = conversationService.getById(conversationId);
                conversationUserId = conv == null ? null : conv.getUserId();
            } catch (Exception e) {
                log.warn("查询会话用户ID失败（桌面截图消息将回退纯文本）: conversationId={}, err={}",
                        conversationId, e.getMessage());
            }
        }

        /*
          ★ 2026-11-23 增量重建：只读「SYSTEM + 水位线之后」的消息

          旧实现每次请求都全量加载整个会话（实测长会话 31426 条 / 4412 万字符），
          再在内存里用 applyCompactionRecords 丢掉已被摘要覆盖的部分 —— 压缩只减小了
          发给模型的内容，并没有减少 DB 读取量，长会话每个请求都白读几十 MB。

          现在：先读压缩快照（一条 select），有水位线就按 id 增量查询（索引命中
          idx_conversation_id + 主键），再把摘要插回原位置；没有压缩记录才走全量查询。
          两条路径产出的消息序列完全一致：system + 摘要 + 水位线之后的对话。
         */
        // 1. 压缩快照（水位线 + 累进摘要）
        CompactionService.CompactState compactionState = compactionService.loadSnapshot(conversationId);

        // 2. 加载消息：有水位线走增量查询，否则全量（首次会话 / 从未压缩过）
        List<ConversationMessage> dbMessages;
        if (compactionState.watermark() > 0) {
            dbMessages = conversationService.getMessagesForContext(conversationId, compactionState.watermark());
            // 2.1 摘要插回「第一条非 SYSTEM 消息之前」（system 归位后会变成 system + 摘要 + 后续对话）
            compactionService.insertSummaryBefore(conversationId, dbMessages,
                    compactionState.summary(), compactionState.watermark());
        } else {
            dbMessages = conversationService.getMessagesByConversationId(conversationId);
        }

        // 2.2 一次性加载「消息 → 资产引用」，供 user 消息重建多模态块（避免逐条查询）
        //     普通上传图片消息落库只存文本 + file_reference 引用，发送时在内存里拼成
        //     「text + image/file」数组；重建时不补回块，内存态与重建态长度不同（实测差 88），
        //     跨轮首枪会从该条起整段按未命中重新 prefill。
        Map<Long, List<Long>> messageAssetIds = loadMessageAssetIds(conversationId, conversationUserId);

        // 3. 将消息转换为 API 格式
        List<Map<String, Object>> result = new ArrayList<>();
        // 仅用于按顺序给 role=tool 消息分配 tool_call_id（配对合法性最终由末尾的净化器统一保证）
        Queue<String> pendingToolCallIdQueue = new LinkedList<>();

        for (ConversationMessage msg : dbMessages) {
            /*
              中断残留消息不进上下文（2026-12-08 修复「余额不足中断 → 上下文越积越乱」）。

              归属判据是「模型有没有收到过这条」（2026-12-30 补写），不是「给人看还是给模型看」：
              这类残片是流被掐断后客户端合成的，模型从未收到，所以内存与重建<u>两侧都不加</u>——
              两侧一致才谈得上前缀稳定。反过来，凡是发给过模型的消息一律必须落库且与内存同源，
              不允许「只落库不进内存」或「只进内存不落库」这两种中间态（后者会让下一轮重建时
              该条消失、其后整体前移一位；前者会让重建多出该条、其后整体后移一位）。

              这类消息是「已生成的部分 + ⚠️ 中断提示」，没有 tool_calls；
              若参与重建，每次中断都会给下一轮多加一段——余额不足 / 超窗口导致的
              连续中断会自我放大（实测一次会话堆 12+ 条，上下文被顶到 560K，远超模型窗口），
              形成「越断越多、越多越断」的死循环。
             */
            if (MessagePersister.TYPE_INTERRUPTED_PARTIAL.equals(msg.getMessageType())) {
                continue;
            }

            Map<String, Object> messageMap = new HashMap<>();
            MessageRole role = msg.getRole();

            if (role == MessageRole.USER || role == MessageRole.SYSTEM) {
                /*
                 * DeepSeek latest_reminder：落库只存在 user 消息的 latest_reminder 字段里，
                 * 重建时在它所属的 user 消息之前合成一条独立 role 消息。
                 * 这样 DB 行序不受影响，历史每轮的 reminder 也保持稳定（利于前缀缓存）。
                 * 非 DeepSeek Provider 会在适配器出口统一过滤。
                 */
                if (role == MessageRole.USER && includeLatestReminder) {
                    /*
                     * 历史落库值可能是旧版本产出的非法内容（v3.6.1 安装包裁剪 JRE 缺 locale 数据，
                     * language 落成英文名 Chinese，DeepSeek 直接 400 unknown language）。
                     * 官方允许省略历史 reminder（仅降低上下文缓存命中率），因此非法值一律丢弃。
                     */
                    String reminder = latestReminderService == null
                            ? null
                            : latestReminderService.sanitizeForSend(msg.getLatestReminder());
                    if (reminder != null) {
                        Map<String, Object> reminderMessage = new HashMap<>();
                        reminderMessage.put("role", LLMClient.LATEST_REMINDER_ROLE);
                        reminderMessage.put("content", reminder);
                        result.add(reminderMessage);
                    }
                }
                messageMap.put("role", role.getValue());
                Object content = role == MessageRole.USER
                        ? buildHistoryUserContent(msg, conversationUserId, providerCode, messageAssetIds)
                        : (msg.getContent() != null ? msg.getContent() : "");
                messageMap.put("content", content);
                if (msg.getMessageType() != null) {
                    messageMap.put("_messageType", msg.getMessageType());
                }
                result.add(messageMap);
            } else if (role == MessageRole.ASSISTANT) {
                if (!pendingToolCallIdQueue.isEmpty()) {
                    log.warn("发现未消耗的tool call IDs，可能数据不一致: {}", pendingToolCallIdQueue);
                    pendingToolCallIdQueue.clear();
                }

                JsonNode toolCallsNode = null;
                if (msg.getToolCalls() != null && !msg.getToolCalls().isEmpty()) {
                    try {
                        toolCallsNode = objectMapper.readTree(msg.getToolCalls());
                        if (toolCallsNode != null && toolCallsNode.isArray()) {
                            for (JsonNode toolCall : toolCallsNode) {
                                JsonNode idNode = toolCall.path("id");
                                if (!idNode.isMissingNode() && !idNode.isNull()) {
                                    String id = idNode.asText();
                                    if (id != null && !id.isEmpty() && !"null".equals(id)) {
                                        pendingToolCallIdQueue.add(id);
                                    }
                                }
                            }
                        }
                    } catch (Exception e) {
                        log.warn("解析tool_calls JSON失败: {}", e.getMessage());
                    }
                }

                /*
                 * ★ 与「当轮工具循环」共用同一构造入口（OutboundMessageNormalizer，2026-12-01）：
                 *   字段顺序（role → content? → tool_calls → reasoning_content）、字段存在性、
                 *   tool_calls 的 JSON 规范化、reasoning_content 的取值规则在两条链路上完全一致。
                 *   历史实现两条链各自拼装，任何一个细节不同（如 reasoning 取值、tool_calls 格式）
                 *   都会让跨轮首枪从差异点起整段重新 prefill（实测 miss 13~16 万 token）。
                 */
                result.add(OutboundMessageNormalizer.assistantWithToolCalls(
                        msg.getContent(), msg.getReasoning(), toolCallsNode));
            } else if (role == MessageRole.TOOL) {
                if (!pendingToolCallIdQueue.isEmpty()) {
                    String toolCallId = pendingToolCallIdQueue.poll();
                    String content = msg.getReasoning() != null ? msg.getReasoning() :
                            (msg.getContent() != null ? msg.getContent() : "");
                    // ★ 前缀缓存关键：还原「当轮发给模型的原始 content」。
                    //   reasoning 列存的是 formatToolResult 包装后的展示文本（content 列恒为 null），
                    //   当轮发给模型的却是未包装的原始内容。不剥离 → 同一条 TOOL 消息两种形态，
                    //   跨轮前缀从第一条 TOOL 起全部失效（实测 index=190 / 长度差 126 即此因）。
                    //   ★ 2026-12-01：剥离后统一走 OutboundMessageNormalizer.toolResult ——
                    //   字段顺序（role→tool_call_id→content）与当轮内存态完全一致，且不带 tool_name。
                    result.add(OutboundMessageNormalizer.toolResult(
                            toolCallId, stripToolResultWrapper(content)));
                } else {
                    log.warn("TOOL消息没有对应的tool call ID，跳过该消息: {}", msg.getId());
                }
            }
        }

        // ===== 工具调用序列净化（关键兜底，取代历史上"只删 assistant.tool_calls"的局部修复）=====
        // 旧实现只移除「缺少 TOOL 消息的 assistant.tool_calls」，但已经落库的 tool 消息会因此变成
        // "无前置 tool_calls 的孤立 tool 消息"，接口依旧 400 —— 这正是上下文孤立问题反复出现的原因。
        // 现统一交给 ToolCallSequenceSanitizer：孤立 tool 消息直接丢弃、无结果的 tool_call 逐个剔除、
        // 空 assistant 消息整条丢弃，保证序列一定合法（宁可丢信息，也绝不让会话卡死）。
        ToolCallSequenceSanitizer.sanitize(result);

        // 此方法仅负责历史重建；上下文大小判定 / 压缩由 DeepSeekServiceImpl#enforceContextGuard
        // （请求前守卫）与 handleToolCallIteration（工具循环守卫）负责——纯压缩模型，无滑动窗口裁剪。

        // 压缩都可能切断 assistant(tool_calls) 与 tool 消息的配对关系，返回前再净化一次（幂等）
        ToolCallSequenceSanitizer.sanitize(result);

        // ===== 5. reasoning_content 兜底补齐（400 不复发的最后一道防线）=====
        // DeepSeek thinking + tools 场景下，任何一条 assistant 缺少 reasoning_content 都会 400。
        // 压缩会改写消息列表，
        // 未来新增路径也可能忘记写该字段。缺字段必炸、补空串无害，因此统一扫一遍兜底。
        int padded = 0;
        for (Map<String, Object> message : result) {
            if (ReasoningPassback.needsPadding(message)) {
                ReasoningPassback.putHistory(message, null);
                padded++;
            }
        }
        if (padded > 0) {
            log.debug("reasoning_content 兜底补齐 {} 条 assistant 消息（空串占位）", padded);
        }

        // ★ 6. system 消息归位（2026-11-17 修复「跨轮前缀结构不一致」）
        //   首次会话的落库顺序是「先存 user 消息、再存 system 消息」——
        //   因为 prepareConversationContext 是先 buildMessagesFromHistory（此时 user 已在库），
        //   再发现 hasSystemMessage=false 才补存 system。于是 DB 中 system 的 id 比首条 user 更大，
        //   按 id 升序重建时 system 落到第 2 位；而首轮内存里用的是 add(0) 把 system 放在第 1 位。
        //   两种结构开头就不同 → 跨轮前缀缓存无法命中。
        //   这里统一把全部 system 提到最前（保持相对顺序），使重建结果与首轮内存结构完全一致。
        // 2026-12-01：新会话已保证真实 system 先于注入块/用户消息落库，此处 hoist 对其为 no-op；
        // 仅用于兼容 2026-12-01 之前「首次会话先存 user、后补 system」的旧数据（system id > 首条 user）。
        // inject_* 注入块不参与重排，始终保留 DB 原位，模型看到的顺序与 DB 一致。
        hoistSystemMessages(result);

        return result;
    }

    /**
     * 把全部 system 消息提到列表最前面（保持它们彼此的相对顺序，其余消息相对顺序不变）。
     *
     * <p><b>为什么需要</b>：DB 中 system 的插入位置不可靠 —— 首次会话先把用户消息落库，
     * 之后才补存 system，导致 {@code id(system) > id(第一条 user)}。按 id 升序重建时
     * system 会落到第二位，与「首轮内存 add(0)」的结构不一致，前缀缓存跨轮必然失效。</p>
     *
     * <p><b>为什么是确定性操作</b>：同样的消息集合永远得到同样的排列，
     * 因此不会引入「每轮结构漂移」（这正是前缀缓存最怕的）。</p>
     *
     * @param messages 消息列表（原地修改）
     */
    private void hoistSystemMessages(List<Map<String, Object>> messages) {
        if (messages == null || messages.size() < 2) {
            return;
        }
        // 只把「真实系统提示词」提到最前：message_type 为空或 base_system，
        // 且内容不含旧的 [动态运行时注入] 标记。
        // 弯路预警/技能目录/执行模式/目录知识库等注入块保留在原有位置，
        // 由数据库 id 顺序决定，固定在本轮用户消息之前。
        int realSystemIndex = -1;
        for (int i = 0; i < messages.size(); i++) {
            Map<String, Object> msg = messages.get(i);
            if (!"system".equals(msg.get("role"))) {
                continue;
            }
            Object type = msg.get("_messageType");
            Object content = msg.get("content");
            boolean legacyDynamicBlock = content instanceof String s && s.contains("[动态运行时注入]");
            boolean realSystem = !legacyDynamicBlock
                    && (type == null || "base_system".equals(type));
            if (realSystem) {
                realSystemIndex = i;
                break;
            }
        }
        if (realSystemIndex <= 0) {
            return;
        }
        Map<String, Object> realSystem = messages.remove(realSystemIndex);
        messages.add(0, realSystem);
    }

    /**
     * 剥离工具结果的「展示包装」，还原当轮真正发给模型的原始 content。
     *
     * <p><b>包装的由来</b>：{@code ToolLoopManager#formatToolResult} 为了前端展示，在工具结果
     * 前后加了虚线框、「工具调用:」标题与「&gt; **工具名**」行，并把这整段存进 TOOL 消息的
     * {@code reasoning} 列；而 {@code ToolExecutor#buildToolMessages} 发给模型的
     * {@code content} 是<b>未包装</b>的原始内容。两者字节不同 —— 跨轮重建时若直接下发
     * reasoning，同一条消息就会出现两种形态，前缀从该条起全部失效。</p>
     *
     * <p><b>可逆性</b>：包装是「固定头 + 原始内容 + 固定两个换行」的纯拼接，因此按同样规则
     * 剥回去可以逐字节还原（空结果场景剥完为 {@code ""}）。不以包装头开头的消息
     * （旧数据 / 非本路径写入）原样返回，绝不误伤。</p>
     *
     * @param raw TOOL 消息 reasoning 列的内容
     * @return 当轮发给模型的原始工具结果
     */
    private String stripToolResultWrapper(String raw) {
        if (raw == null || raw.isEmpty()) {
            return raw == null ? "" : raw;
        }
        if (!raw.startsWith(TOOL_RESULT_WRAPPER_PREFIX)) {
            return raw;
        }
        int offset = TOOL_RESULT_WRAPPER_PREFIX.length();
        // 紧随固定头的是 "> **工具名**\n" 一整行，跳过它
        if (raw.startsWith("> **", offset)) {
            int lineEnd = raw.indexOf('\n', offset);
            if (lineEnd > 0) {
                offset = lineEnd + 1;
            }
        }
        String body = raw.substring(offset);
        // formatToolResult 无条件在末尾追加两个换行，这里等量剥回，保证与原始 content 逐字节一致
        if (body.endsWith("\n\n")) {
            body = body.substring(0, body.length() - 2);
        } else if (body.endsWith("\n")) {
            body = body.substring(0, body.length() - 1);
        }
        return body;
    }

    /**
     * 当前 Provider 是否为支持 latest_reminder 的适配器（目前只有 DeepSeekClient）。
     * 解析失败按不支持处理——宁可少一条元信息，也不能让其他 Provider 收到非法 role。
     */
    private boolean supportsLatestReminder(String providerCode) {
        if (llmClientManager == null) {
            return false;
        }
        try {
            LLMClient client = llmClientManager.resolveClientByCode(providerCode);
            return client != null && client.supportsLatestReminder();
        } catch (Exception e) {
            log.warn("解析 Provider latest_reminder 能力失败，按不支持处理: providerCode={}, err={}",
                    providerCode, e.getMessage());
            return false;
        }
    }

    /**
     * 重建 user 消息 content。
     *
     * <p>两类 user 消息落库时只保存纯文本，内存发送时却是「text + file/image」多模态数组：</p>
     * <ul>
     *   <li>桌面截图注入消息（{@code TYPE_DESKTOP_INJECT}）；</li>
     *   <li><b>普通用户消息携带上传图片</b>（{@code ChatRequest.fileAssetIds}，落库只在
     *       {@code file_reference} 记录引用）。</li>
     * </ul>
     * <p>不补回块会让同一消息在内存态与重建态之间长度不同，跨轮前缀从该条起断裂
     * （实测 index=6，405→317，差 -88，导致整轮 320K 上下文只有 29K 命中、轮级命中率 94.6%）。
     * 这里按 {@code file_reference} 一次性预加载的映射重新构建同样的块。</p>
     */
    private Object buildHistoryUserContent(ConversationMessage msg, Long userId, String providerCode,
                                           Map<Long, List<Long>> messageAssetIds) {
        String text = msg.getContent() != null ? msg.getContent() : "";
        if (text.isEmpty() || msg.getId() == null || userId == null
                || messageAssetIds == null || fileVisionService == null) {
            return text;
        }
        List<Long> assetIds = messageAssetIds.get(msg.getId());
        if (assetIds == null || assetIds.isEmpty()) {
            return text;
        }
        try {
            // buildFileBlocks 内部只接受受支持的图片 MIME，文档类资产会被过滤（与发送侧一致）
            FileVisionService.FileBlocksResult blocksResult =
                    fileVisionService.buildFileBlocks(assetIds, userId, providerCode);
            if (blocksResult == null || blocksResult.blocks().isEmpty()) {
                return text;
            }
            List<Object> parts = new ArrayList<>(1 + blocksResult.blocks().size());
            // 必须用 LinkedHashMap：发送侧（injectBlocksIntoTurnUserMessage 与桌面截图注入
            // appendInjectedUserMessages）同样是 LinkedHashMap（type → text），
            // 保持 JSON 序列化字节一致，否则会破坏前缀缓存（2026-12-17：桌面截图注入曾用 HashMap）。
            Map<String, Object> textBlock = new LinkedHashMap<>();
            textBlock.put("type", "text");
            textBlock.put("text", text);
            parts.add(textBlock);
            parts.addAll(blocksResult.blocks());
            return parts;
        } catch (Exception e) {
            log.warn("重建用户多模态消息失败（回退纯文本）: messageId={}, err={}",
                    msg.getId(), e.getMessage());
            return text;
        }
    }

    /**
     * 一次性加载会话内「消息 ID → 资产 ID 列表」映射。
     *
     * <p>重建历史时不能逐条消息查 {@code file_reference}（长会话几千条消息 = 几千次查询），
     * 这里用会话维度的一次查询替代。加载失败时返回空映射，历史图片回退纯文本，
     * 不影响主流程（最多损失一次前缀命中）。</p>
     */
    private Map<Long, List<Long>> loadMessageAssetIds(Long conversationId, Long userId) {
        if (conversationId == null || userId == null || fileAssetService == null) {
            return Collections.emptyMap();
        }
        try {
            List<FileReference> references = fileAssetService.referencesByConversation(conversationId);
            if (references == null || references.isEmpty()) {
                return Collections.emptyMap();
            }
            Map<Long, List<Long>> result = new HashMap<>();
            for (FileReference reference : references) {
                if (reference.getMessageId() == null || reference.getFileAssetId() == null) {
                    continue;
                }
                result.computeIfAbsent(reference.getMessageId(), key -> new ArrayList<>())
                        .add(reference.getFileAssetId());
            }
            return result;
        } catch (Exception e) {
            log.warn("加载会话文件引用失败（历史图片将回退纯文本）: conversationId={}, err={}",
                    conversationId, e.getMessage());
            return Collections.emptyMap();
        }
    }

// ==================== SSE 流解析 ====================

    /**
     * 从delta节点中提取content和reasoning_content字段
     * @param deltaNode JSON delta节点
     * @return 包含content和reasoning的Map
     */
    public Map<String, String> extractFromDeltaNode(JsonNode deltaNode) {
        Map<String, String> result = new HashMap<>();
        result.put("content", "");
        result.put("reasoning", "");

        if (deltaNode.isMissingNode()) {
            return result;
        }

        JsonNode contentNode = deltaNode.path("content");
        if (!contentNode.isMissingNode() && !contentNode.isNull()) {
            String contentValue = contentNode.asText("");
            if (!contentValue.isEmpty()) {
                result.put("content", contentValue);
            }
        }

        JsonNode reasoningNode = deltaNode.path("reasoning_content");
        if (!reasoningNode.isMissingNode() && !reasoningNode.isNull()) {
            String reasoningValue = reasoningNode.asText("");
            if (!reasoningValue.isEmpty()) {
                result.put("reasoning", reasoningValue);
            }
        }

        return result;
    }

    /**
     * 从流式响应中提取content和reasoning_content内容
     * @param streamResponse 流式响应字符串（SSE格式）
     * @return 包含content和reasoning的Map，如果解析失败则返回空Map
     */
    public Map<String, String> extractContentAndReasoningFromStreamResponse(String streamResponse) {
        Map<String, String> result = new HashMap<>();
        StringBuilder contentBuilder = new StringBuilder();
        StringBuilder reasoningBuilder = new StringBuilder();

        try {
            // 清理SSE前缀：按行分割，去除 "data: " 前缀和 "[DONE]" 标记，拼接为纯JSON对象序列
            //
            // ★ 2026-12-05 修复「用户中途取消后已生成正文丢失」（D1）：
            //   上游 bodyToFlux 是按行解码 SSE 的，多帧若首尾相接（`data: {...}data: {...}`）
            //   会粘在同一行，下面的逐行清理只能去掉开头那一个 "data: "，余下的内容对
            //   JSON 解析器来说是非法的 → 整体解析失败 → content 落成空串 →
            //   最终被 decidePersistContent 判为「取消且无内容」而不落库。
            //   这里先按 "data: " 重新断行，同时兼容「已粘连的历史数据」与「正常跨行」两种形态。
            StringBuilder cleanedInput = new StringBuilder();
            for (String line : streamResponse.replace("data: ", "\ndata: ").split("\n")) {
                String trimmed = line.trim();
                if (trimmed.isEmpty() || trimmed.equals("[DONE]")) {
                    continue;
                }
                if (trimmed.startsWith("data: ")) {
                    trimmed = trimmed.substring(6).trim();
                }
                if (trimmed.equals("[DONE]") || trimmed.isEmpty()) {
                    continue;
                }
                cleanedInput.append(trimmed);
            }

            String cleanJson = cleanedInput.toString();
            if (cleanJson.isEmpty()) {
                result.put("content", "");
                result.put("reasoning", "");
                return result;
            }

            JsonParser parser = objectMapper.getFactory().createParser(cleanJson);

            while (true) {
                try {
                    if (parser.nextToken() == null) {
                        break;
                    }
                    JsonNode root = objectMapper.readTree(parser);
                    JsonNode choices = root.path("choices");
                    if (choices.isArray() && choices.size() > 0) {
                        JsonNode delta = choices.get(0).path("delta");
                        Map<String, String> extracted = extractFromDeltaNode(delta);
                        String content = extracted.get("content");
                        String reasoning = extracted.get("reasoning");

                        if (!content.isEmpty()) {
                            contentBuilder.append(content);
                        }
                        if (!reasoning.isEmpty()) {
                            reasoningBuilder.append(reasoning);
                        }
                    }
                } catch (Exception e) {
                    log.debug("解析JSON对象失败，继续下一个对象: {}", e.getMessage());
                    try {
                        parser.skipChildren();
                    } catch (Exception skipEx) {
                        // 忽略
                    }
                }
            }

            parser.close();
            result.put("content", contentBuilder.toString());
            result.put("reasoning", reasoningBuilder.toString());

        } catch (Exception e) {
            log.error("解析流式响应失败", e);
            result.put("content", "");
            result.put("reasoning", "");
        }

        return result;
    }

    /**
     * 清洗SSE协议框架垃圾（data: 前缀、[DONE]标记等），提取纯文本内容
     * 当正常解析content失败时作为最后的回退使用
     */
    public String cleanSseContent(String raw) {
        if (raw == null || raw.isEmpty()) return "";
        String cleaned = raw.replaceAll("^data:\\s*", "")
                .replaceAll("\\n\\ndata:\\s*\\[DONE\\]\\s*", "")
                .replaceAll("\\[DONE\\]", "")
                .trim();
        if (cleaned.startsWith("{")) {
            try {
                JsonNode json = objectMapper.readTree(cleaned);
                JsonNode choices = json.path("choices");
                if (choices.isArray() && choices.size() > 0) {
                    JsonNode delta = choices.get(0).path("delta");
                    String deltaContent = delta.path("content").asText("");
                    if (!deltaContent.isEmpty()) return deltaContent;
                }
            } catch (Exception ignored) {
                // ignored
            }
        }
        /*
          ★ 2026-11-18 修复「输出过程中秒断，末尾蹦出一坨 JSON」。

          因果链（实测 conversationId=257 消息 25926，62,192 字符）：
            模型空回合（finish_reason=stop、delta.content 全空、只有 reasoning）
            → 流里全是 delta.content="" 的多帧 JSON，readTree 对「多帧拼接」必然失败
            → 旧实现直接 `return cleaned`，把整段原始 JSON 当正文返回
            → 用户在前端看到 `{"choices":[...` —— 主观感受就是「输出到一半突然断了」
            → 更糟的是：工具循环的空回合检测以「content 非空」为前提，于是被完全绕过，
               `_finishReason=empty` 的续写通道永远走不到，
              这条 6 万字符脏消息还会被后续每轮重新加载，污染前缀缓存与上下文。

          因此：清洗后仍以 `{` / `[` 开头 → 判定为「无可提取正文」，返回空串。
          调用方据此走空回合处理：工具循环追加续写；无工具路径用提示文案替代。
        */
        if (cleaned.startsWith("{") || cleaned.startsWith("[")) {
            return "";
        }
        return cleaned;
    }

    // ==================== 语言指令 ====================

    // 语言强制指令已于 2026-11-26 取消：模型成熟后会按用户语言习惯回复，不再注入。

    /*
      ⚠️ 2026-11-25 彻底移除：injectLanguageIntoUserMessages / injectLanguageIntoLastUserMessage

      这两个方法都往 **user 消息内容** 里拼一段 72 字符的语言强制指令，而 user 消息只改内存、
      不落库 —— 前缀缓存要求「本次请求必须是上次请求的真前缀」，任何内存态与重建态的差异
      都会让该位置之后的内容全部作废：

        ① injectLanguageIntoLastUserMessage（只注入最后一条 user）：
           上一轮发出的那条已被改写，下一轮它退化为中间历史 user、形态回退成 DB 原文 → 断裂；
        ② injectLanguageIntoUserMessages（改成全部 user 注入）仍不彻底：
           工具循环中**动态新增**的 user 消息（中途补充需求 supplement_inject / 桌面注入）
           错过了注入时机（该注入只在请求准备阶段跑一次），下一轮从 DB 重建时被补注入，
           于是同一 index 的长度凭空多出 72 字符。

      实测证据（会话 353，v3.4.8）：ContextFingerprint 报
        `首条不一致 index=59 role: user → user，长度 119 → 191（差 72）`
      其后约 1.4 万 token 全部按未命中重新 prefill，跨轮首枪命中率仅 83.9%。

      结论：语言强制改由「唯一一条 system 指令」承担（见
      DeepSeekServiceImpl#prepareConversationContext 与 handleStreamingPhase 的 buildLanguageInstruction），
      user 消息一律保持 DB 原文，不在内存里做任何改写。
    */

    // ==================== 工具名称格式化 ====================

    /**
     * 格式化技能工具名为可读字符串
     */
    public String formatSkillToolNames(String toolNamesJson) {
        if (toolNamesJson == null || toolNamesJson.trim().isEmpty()) {
            return "";
        }
        try {
            @SuppressWarnings("unchecked")
            List<String> tools = objectMapper.readValue(toolNamesJson, List.class);
            return String.join(", ", tools);
        } catch (Exception e) {
            log.warn("解析技能工具名失败: {}", toolNamesJson, e);
            return toolNamesJson;
        }
    }
}
