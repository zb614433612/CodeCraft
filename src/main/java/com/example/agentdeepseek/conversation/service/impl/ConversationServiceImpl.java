package com.example.agentdeepseek.conversation.service.impl;

import com.example.agentdeepseek.conversation.mapper.CompactionMapper;
import com.example.agentdeepseek.conversation.mapper.ConversationMapper;
import com.example.agentdeepseek.conversation.mapper.ConversationMessageMapper;
import com.example.agentdeepseek.cost.service.TokenUsageService;
import com.example.agentdeepseek.agent.service.AgentInvokeService;
import com.example.agentdeepseek.agent.service.SubAgentQueryService;
import com.example.agentdeepseek.conversation.model.entity.CompactionRecord;
import com.example.agentdeepseek.conversation.model.entity.Conversation;
import com.example.agentdeepseek.conversation.model.entity.ConversationMessage;
import com.example.agentdeepseek.cost.model.entity.LlmTokenUsage;
import com.example.agentdeepseek.conversation.model.entity.MessageRole;
import com.example.agentdeepseek.conversation.model.vo.ConversationMessagePageVO;
import com.example.agentdeepseek.conversation.model.vo.TurnPromptVO;
import com.example.agentdeepseek.conversation.service.ConversationService;
import com.example.agentdeepseek.conversation.service.ToolResultRawService;
import com.example.agentdeepseek.asset.service.FileAssetService;
import com.example.agentdeepseek.util.HistorySummaryFormat;
import com.example.agentdeepseek.util.OutboundMessageNormalizer;
import com.example.agentdeepseek.util.TokenEstimator;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.annotation.Lazy;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.util.ArrayList;
import java.util.Collections;
import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.LinkedList;
import java.util.List;
import java.util.Map;
import java.util.Queue;
import java.util.LinkedHashSet;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 会话服务实现
 */
@Slf4j
@Service
public class ConversationServiceImpl implements ConversationService {

    private final ConversationMapper conversationMapper;

    private final ConversationMessageMapper conversationMessageMapper;

    /** 子Agent 日志级联清理（2026-12-08：改走 subagent 域服务，不再直连 Mapper） */
    private final SubAgentQueryService subAgentQueryService;

    /** 委托记录级联清理（2026-12-08：agent_invoke_log 同样随轮次删除） */
    private final AgentInvokeService agentInvokeService;

    /** M2：文件资产服务（删除会话后"引用归零"级联清理 + 引用关系读写，经 asset 门面） */
    private final FileAssetService fileAssetService;

    /** 成本可观测：会话删除时级联清理该会话的用量记录（走 cost 域门面，不再直连 Mapper） */
    private final TokenUsageService tokenUsageService;

    /** 上下文压缩记录（供分页接口回传「上下文重建起点」，前端上下文口径需要它） */
    private final CompactionMapper compactionMapper;

    /** 工具结果原文存档（统一截断配套：会话删除时级联清理原文） */
    private final ToolResultRawService toolResultRawService;

    /** 展示端上下文重建：DB 里的 tool_calls JSON 需要还原成树，才能与请求侧同口径估算 */
    private final ObjectMapper objectMapper = new ObjectMapper();

    /**
     * 工具结果「展示包装」固定头（与 chat 域 ToolLoopManager#formatToolResult 严格一致）。
     *
     * <p>DB 里 TOOL 消息的 reasoning 列存的是带虚线框的展示文本，而真正发给模型的是未包装的原始
     * content。展示端要与请求侧同口径算 raw，就必须先剥回原文——否则每条工具结果多算约 30 token。</p>
     */
    private static final String TOOL_RESULT_WRAPPER_PREFIX =
            "\n\n" + "-".repeat(48) + "工具调用:" + "-".repeat(48) + "\n";

    /** 页面引用协议（与 render_page 工具返回的 `![标题](cc-page:编号)` 对齐，删轮次清理用） */
    private static final Pattern PAGE_REF_PATTERN = Pattern.compile("cc-page:(\\d+)");

    /** 页面引用的文本标记（SQL LIKE 过滤用，与 PAGE_REF_PATTERN 同源） */
    private static final String PAGE_REF_MARKER = "cc-page:";

    /** 中断截断消息的类型（展示用，不参与上下文重建；请求侧与展示侧都必须跳过） */
    private static final String TYPE_INTERRUPTED_PARTIAL = "interrupted_partial";

    /**
     * 构造器注入（AGENTS.md 硬边界）。
     *
     * <p><b>{@code @Lazy} 必须写在构造器参数上</b>，且下面三个都要：
     * 批次 8b 把会话查询门面开放给周边模块后，AgentInvokeServiceImpl、
     * SubAgentQueryServiceImpl、TokenUsageServiceImpl 都反过来依赖本服务，
     * 而本服务也需要它们做级联清理 —— 双向依赖。
     * 用字段注入（旧写法）时 Spring 会先建 bean 再填字段，能容忍一部分环；
     * 改成构造器注入后所有依赖必须在构造时解析，环会立刻暴露成启动失败。</p>
     */
    public ConversationServiceImpl(ConversationMapper conversationMapper,
                                   ConversationMessageMapper conversationMessageMapper,
                                   @Lazy SubAgentQueryService subAgentQueryService,
                                   @Lazy AgentInvokeService agentInvokeService,
                                   FileAssetService fileAssetService,
                                   @Lazy TokenUsageService tokenUsageService,
                                   CompactionMapper compactionMapper,
                                   ToolResultRawService toolResultRawService) {
        this.conversationMapper = conversationMapper;
        this.toolResultRawService = toolResultRawService;
        this.conversationMessageMapper = conversationMessageMapper;
        this.subAgentQueryService = subAgentQueryService;
        this.agentInvokeService = agentInvokeService;
        this.fileAssetService = fileAssetService;
        this.tokenUsageService = tokenUsageService;
        this.compactionMapper = compactionMapper;
    }

    /**
     * 按 ID 取会话并校验归属（控制器不再直连数据访问层）。
     *
     * <p>归属校验放在服务层：控制器只需要知道「能拿到用于后续操作的会话实例」或「拿不到」，
     * 不该自己拼 userId 比对——同一段校验以前在 6 个接口里各写一遍，口径漂移过一次。</p>
     */
    @Override
    public Conversation getOwnedConversation(Long conversationId, Long userId) {
        Conversation conversation = conversationMapper.selectById(conversationId).orElse(null);
        if (conversation == null) {
            return null;
        }
        if (conversation.getUserId() == null || !conversation.getUserId().equals(userId)) {
            return null;
        }
        return conversation;
    }

    @Override
    public boolean renameConversation(Long conversationId, String name) {
        Conversation conversation = conversationMapper.selectById(conversationId).orElse(null);
        if (conversation == null) {
            log.warn("重命名会话失败，会话不存在: conversationId={}", conversationId);
            return false;
        }
        conversation.setName(name);
        conversation.setUpdatedAt(LocalDateTime.now());
        conversationMapper.update(conversation);
        return true;
    }

    @Override
    public Map<String, String> getUserPromptMapByTurnIds(Long conversationId, List<String> turnIds) {
        if (turnIds == null || turnIds.isEmpty()) {
            return Map.of();
        }
        List<TurnPromptVO> rows =
                conversationMessageMapper.selectUserPromptsByTurnIds(conversationId, new ArrayList<>(turnIds));
        Map<String, String> promptByTurn = new LinkedHashMap<>();
        for (TurnPromptVO row : rows) {
            if (row.getTurnId() != null && row.getContent() != null) {
                promptByTurn.putIfAbsent(row.getTurnId(), row.getContent());
            }
        }
        return promptByTurn;
    }

    @Override
    public Conversation getById(Long conversationId) {
        if (conversationId == null) {
            return null;
        }
        return conversationMapper.selectById(conversationId).orElse(null);
    }

    @Override
    public Long createConversation(Conversation conversation) {
        conversationMapper.insert(conversation);
        return conversation.getId();
    }

    @Override
    public ConversationMessage getMessageById(Long messageId) {
        if (messageId == null) {
            return null;
        }
        return conversationMessageMapper.selectById(messageId);
    }

    @Override
    public List<Conversation> getConversationsByUserId(Long userId, String agentType) {
        if (agentType != null && !agentType.trim().isEmpty()) {
            return conversationMapper.selectByUserIdAndAgentType(userId, agentType);
        }
        return conversationMapper.selectByUserId(userId);
    }

    @Override
    public List<Conversation> getConversationsByAgentConfigId(Long userId, Long agentConfigId) {
        return conversationMapper.selectByUserIdAndAgentConfigId(userId, agentConfigId);
    }

    @Override
    public List<ConversationMessage> getMessagesByConversationId(Long conversationId) {
        return conversationMessageMapper.selectByConversationId(conversationId);
    }

    /** 分页默认轮数（一轮 = 一次用户提问 + 其后全部回复） */
    private static final int DEFAULT_PAGE_ROUNDS = 5;
    /** 分页轮数上限，防止前端传入异常值导致一次拉取过多 */
    private static final int MAX_PAGE_ROUNDS = 50;
    /**
     * 单页消息条数兜底上限（2026-12-06 新增）。
     *
     * <p>只在「用户轮数不足一页」时生效（见 getMessagesPage）：长工具循环的会话可能只有
     * 1 条提问、却有上千条工具消息，此时「按轮取」退化为「取全部」，一次读进几十 MB。
     * 2000 条足够覆盖正常的几轮对话，同时把极端会话的内存占用封顶。</p>
     */
    private static final int MAX_PAGE_MESSAGES = 2000;

    @Override
    public ConversationMessagePageVO getMessagesPage(Long conversationId, Long beforeId, int rounds) {
        int safeRounds = rounds <= 0 ? DEFAULT_PAGE_ROUNDS : Math.min(rounds, MAX_PAGE_ROUNDS);

        // 1) 找本页起点：从尾部往前数第 safeRounds 个「正常用户消息」。
        //    startId=null 表示用户消息不足 safeRounds 轮（已到最早），退化为查 beforeId 之前的全部消息。
        Long startId = conversationMessageMapper.selectNthUserMessageIdFromTail(
                conversationId, beforeId, safeRounds - 1);

        // 2) 取该起点到游标之间的消息（含 assistant/tool，保证一轮完整）
        List<ConversationMessage> messages;
        if (startId != null) {
            messages = conversationMessageMapper.selectRange(conversationId, startId, beforeId);
        } else {
            /*
              起点为 null：本页之前不足 safeRounds 个用户消息。

              <p>此时不能「查 beforeId 之前的全部」：长工具循环的会话可能只有 1 条提问、
              却有上千条工具消息（实测单会话曾达 3 万条 / 4400 万字符），一次全读会卡住甚至 OOM。
              改为从尾部倒序取最近 MAX_PAGE_MESSAGES 条，再反转回升序 —— 用户看到的仍是
              「最新的一屏」，往回翻页由 nextBeforeId 游标接力。</p>
             */
            List<ConversationMessage> latest = conversationMessageMapper.selectLatest(
                    conversationId, beforeId, MAX_PAGE_MESSAGES);
            messages = latest == null ? new ArrayList<>() : new ArrayList<>(latest);
            Collections.reverse(messages);
        }
        if (messages == null) {
            messages = Collections.emptyList();
        }

        // 3) 是否还有更早的消息（决定前端是否还能继续上滑加载）
        Long earliestId = messages.isEmpty() ? null : messages.get(0).getId();
        boolean hasMore;
        if (startId != null) {
            hasMore = conversationMessageMapper.countBefore(conversationId, startId) > 0;
        } else {
            // 走了尾部兜底：以本页最早一条为基准判断还有没有更早的
            hasMore = earliestId != null && conversationMessageMapper.countBefore(conversationId, earliestId) > 0;
        }

        // 4) 下一页游标 = 本页最早一条消息 id；空页返回 null，避免前端无意义地重复请求
        Long nextBeforeId = messages.isEmpty() ? null : messages.get(0).getId();

        log.debug("分页查询会话消息: conversationId={}, beforeId={}, rounds={}, startId={}, 返回={}, hasMore={}",
                conversationId, beforeId, safeRounds, startId, messages.size(), hasMore);

        ConversationMessagePageVO page = new ConversationMessagePageVO(messages, hasMore, nextBeforeId, safeRounds);
        fillCompactionBoundary(page, conversationId);
        /*
          上下文大小（2026-11-25）：上下文固定全量注入（历史 reasoning 与工具结果均原样保留）。

          ⚠️ 只在「首页」（beforeId == null）计算：向上翻页只影响「显示多少条历史」，
          不改变「会发给模型的上下文总量」，但 computeContextTokens 需要全量读取该会话消息
          （实测长会话 1635 条 / 2.8MB 文本），每翻一页都算一次纯属浪费，会让滚动加载明显变慢。
          前端翻页时沿用上一次拿到的数字即可（时间变化会由首页加载或 /context-stats 覆盖）。
        */
        if (beforeId == null) {
            fillContextTokens(page, conversationId);
        }
        return page;
    }

    /**
     * 回填「上下文压缩边界」（2026-11-17 新增）。
     *
     * <p><b>为什么需要回传</b>：压缩后后端重建上下文只使用
     * 「system + 压缩摘要 + 摘要之后的消息」，被压缩的历史不再计入上下文
     * （但原文仍完整保留在 conversation_message 表中，用户翻页照样能查到历史聊天记录）。
     * 前端另有一套「输入区下方『上下文 xx』」的字符估算，若仍把被压缩历史算进去，
     * 显示值会与后端真实上下文相差数倍，属于误导性数据。</p>
     *
     * <p><b>口径</b>：{@code compactedUpToMessageId} 取所有<b>未被取代</b>压缩记录的
     * 最大 {@code end_message_id}；{@code compactedSummaryTokens} 为这些摘要的估算 token 累加，
     * 用来替代「被折叠掉的那段历史」在上下文中的占比。</p>
     *
     * <p>查询失败不影响分页（降级为「未压缩」语义，前端行为回到改动前）。</p>
     */
    private void fillCompactionBoundary(ConversationMessagePageVO page, Long conversationId) {
        try {
            List<CompactionRecord> records = compactionMapper.selectActiveByConversationId(conversationId);
            if (records == null || records.isEmpty()) {
                return;
            }
            Long maxEndId = null;
            int summaryTokens = 0;
            for (CompactionRecord record : records) {
                if (record.getEndMessageId() != null
                        && (maxEndId == null || record.getEndMessageId() > maxEndId)) {
                    maxEndId = record.getEndMessageId();
                }
                String summary = record.getSummary();
                if (summary != null && !summary.isEmpty()) {
                    // 摘要 token 用未校准口径即可：它只与前端同一套字符估算做比较，不参与后端阈值判断
                    summaryTokens += TokenEstimator.estimate(summary);
                }
            }
            if (maxEndId != null && maxEndId > 0) {
                page.setCompactedUpToMessageId(maxEndId);
                page.setCompactedSummaryTokens(summaryTokens);
            }
        } catch (Exception e) {
            log.warn("回填压缩边界失败（不影响分页）: conversationId={}, err={}", conversationId, e.getMessage());
        }
    }

    /**
     * 回填「当前上下文大小」（2026-12-16 口径统一：真实值优先）。
     *
     * <p><b>为什么不再一律现算</b>：旧实现总是用「字符×0.425 + 6 万固定地板」现算（source=mode），
     * 与真实请求差 30% 以上——同一会话真实 prompt_tokens=308,405，界面却显示 412.5K，
     * 于是用户看到三个数（上轮 250K、消息用量 310K、本轮后 412.5K）彼此对不上。
     * 而 0.425 只对中文密集内容成立，英文/代码为主时真实系数约 0.237。</p>
     *
     * <p><b>现在的口径</b>：
     * <ul>
     *   <li>最近一次请求之后没发生过压缩 → 直接显示它的 {@code usage.prompt_tokens}
     *       （{@code source=real}）——它就是「当前上下文」的权威值；</li>
     *   <li>压缩刚完成（尚无新请求）→ 用估算（{@code source=estimate}，前端加 ~），
     *       估算走与守卫同一个公式（{@link #computeContextTokens}：raw × 校准比率）。</li>
     * </ul></p>
     */
    private void fillContextTokens(ConversationMessagePageVO page, Long conversationId) {
        try {
            // 最近一次真实请求的 prompt_tokens（含 tools）——「当前上下文」的权威值
            LlmTokenUsage latestUsage = tokenUsageService.latestUsage(conversationId);
            int lastPrompt = latestUsage != null ? latestUsage.getPromptTokens() : 0;
            if (lastPrompt > 0) {
                page.setLastPromptTokens(lastPrompt);
            }
            String provider = latestUsage != null ? latestUsage.getProvider() : null;

            LocalDateTime lastCompactionAt = lastCompactionTime(conversationId);
            boolean compactedAfterLastRequest = lastCompactionAt != null
                    && latestUsage != null
                    && latestUsage.getCreatedAt() != null
                    && !latestUsage.getCreatedAt().isAfter(lastCompactionAt);

            if (lastPrompt > 0 && !compactedAfterLastRequest) {
                page.setContextTokens(lastPrompt);
                page.setContextTokensSource("real");
                return;
            }

            int tokens = computeContextTokens(conversationId, provider);
            if (tokens > 0) {
                page.setContextTokens(tokens);
                page.setContextTokensSource("estimate");
            }
        } catch (Exception e) {
            log.warn("回填上下文 token 失败（不影响分页）: conversationId={}, err={}", conversationId, e.getMessage());
        }
    }

    /** 最近一次压缩的时间（未取代记录里最新的 createdAt）；无压缩记录返回 null */
    private LocalDateTime lastCompactionTime(Long conversationId) {
        try {
            List<CompactionRecord> records = compactionMapper.selectActiveByConversationId(conversationId);
            if (records == null) {
                return null;
            }
            LocalDateTime latest = null;
            for (CompactionRecord r : records) {
                if (r.getCreatedAt() != null && (latest == null || r.getCreatedAt().isAfter(latest))) {
                    latest = r.getCreatedAt();
                }
            }
            return latest;
        } catch (Exception e) {
            return null;
        }
    }

    /**
     * 只算上下文统计（不返回消息）——聊天页刷新「上下文 xx」的轻量入口。
     *
     * <p>复用 {@link #fillContextTokens}，直接返回一个 {@code messages=null} 的分页 VO，
     * 前端只读 {@code contextTokens / lastPromptTokens} 两个字段。
     * 这样刷新不必重新拉一遍消息列表（长会话翻页状态不会被重置）。</p>
     */
    @Override
    public ConversationMessagePageVO getContextStats(Long conversationId) {
        ConversationMessagePageVO vo = new ConversationMessagePageVO();
        fillContextTokens(vo, conversationId);
        return vo;
    }

    /**
     * 计算「当前会发给模型的上下文 token 数」（上下文固定全量注入）。
     *
     * <p><b>口径与真实重建严格对齐</b>（见 {@code ContextBuilder#buildMessagesFromHistory} +
     * {@code ReasoningPassback}）：</p>
     * <ul>
     *   <li>范围：压缩摘要 + 水位线之后的全部消息（含 SYSTEM）—— 与真实重建同源，被折叠的历史不计入；</li>
     *   <li>assistant 的 {@code reasoning_content} 回传真实思考链 → 计入；工具结果原文计入。</li>
     * </ul>
     *
     * <p><b>口径（2026-12-16 与守卫统一）</b>：先算 CL100K raw（与 {@code TokenEstimator#estimateMessagesRaw}
     * 同源），再乘该 provider 的校准比率（{@link TokenEstimator#applyRatio}）—— 与请求前守卫、
     * 工具循环守卫、异步预压缩完全同一个公式！tools 用上次真实请求记下的 raw（未知按 0）。</p>
     *
     * @param conversationId 会话 ID
     * @return 估算 token；无消息返回 0（表示不显示）
     */
    @Override
    public int computeContextTokens(Long conversationId) {
        return computeContextTokens(conversationId, null);
    }

    /**
     * 同上，但显式指定 Provider（决定校准比率，通常取最近一次 usage 行的 provider）。
     */
    private int computeContextTokens(Long conversationId, String providerCode) {
        if (conversationId == null) {
            return 0;
        }
        try {
            // 1) 压缩水位线 + 累进摘要（与真实重建同源：只算「摘要 + 水位线之后」）
            long watermark = 0L;
            String summary = null;
            List<CompactionRecord> records = compactionMapper.selectActiveByConversationId(conversationId);
            if (records != null) {
                for (CompactionRecord record : records) {
                    if (record.getEndMessageId() == null || record.getEndMessageId() <= 0) {
                        continue;
                    }
                    if (record.getEndMessageId() > watermark) {
                        watermark = record.getEndMessageId();
                        summary = record.getSummary();
                    }
                }
            }

            List<ConversationMessage> messages = watermark > 0
                    ? conversationMessageMapper.selectForContext(conversationId, watermark)
                    : conversationMessageMapper.selectByConversationId(conversationId);
            if (messages == null || messages.isEmpty()) {
                return 0;
            }

            // 2) 按「与请求侧重建同口径」构造 API 形态消息，再统一走 estimateMessagesRaw：
            //    2026-12-17 对齐 deepseek-harness：surface 必须两端同一个函数，否则差值会带上系统性偏差
            //    （旧实现手写累加：给工具结果多算展示包装、漏算 tool_call_id 结构与摘要包装、
            //     还把中断截断消息算了进去）。
            //    注：请求侧的孤立消息净化器在 llm 域，会话域不跨域引用；孤立消息属脏数据，
            //    正常会话几乎不会出现，误差可忽略。
            List<Map<String, Object>> apiMessages = new ArrayList<>();
            Queue<String> pendingToolCallIds = new LinkedList<>();
            if (summary != null && !summary.isBlank()) {
                // 摘要固定为 user 角色的历史背景消息（包装格式与 CompactionService 落库一致）
                Map<String, Object> summaryMessage = new LinkedHashMap<>();
                summaryMessage.put("role", MessageRole.USER.getValue());
                summaryMessage.put("content", HistorySummaryFormat.wrap(summary));
                apiMessages.add(summaryMessage);
            }
            for (ConversationMessage msg : messages) {
                if (TYPE_INTERRUPTED_PARTIAL.equals(msg.getMessageType())) {
                    continue;
                }
                MessageRole role = msg.getRole();
                if (role == null) {
                    continue;
                }
                if (role == MessageRole.USER || role == MessageRole.SYSTEM) {
                    Map<String, Object> messageMap = new LinkedHashMap<>();
                    messageMap.put("role", role.getValue());
                    messageMap.put("content", msg.getContent() != null ? msg.getContent() : "");
                    apiMessages.add(messageMap);
                } else if (role == MessageRole.ASSISTANT) {
                    JsonNode toolCallsNode = null;
                    if (msg.getToolCalls() != null && !msg.getToolCalls().isEmpty()) {
                        try {
                            toolCallsNode = objectMapper.readTree(msg.getToolCalls());
                            if (toolCallsNode != null && toolCallsNode.isArray()) {
                                for (JsonNode tc : toolCallsNode) {
                                    JsonNode idNode = tc.path("id");
                                    if (!idNode.isMissingNode() && !idNode.isNull()) {
                                        String id = idNode.asText();
                                        if (id != null && !id.isEmpty() && !"null".equals(id)) {
                                            pendingToolCallIds.add(id);
                                        }
                                    }
                                }
                            }
                        } catch (Exception e) {
                            toolCallsNode = null;
                        }
                    }
                    apiMessages.add(OutboundMessageNormalizer.assistantWithToolCalls(
                            msg.getContent(), msg.getReasoning(), toolCallsNode));
                } else if (role == MessageRole.TOOL) {
                    if (!pendingToolCallIds.isEmpty()) {
                        String toolCallId = pendingToolCallIds.poll();
                        String content = msg.getReasoning() != null ? msg.getReasoning()
                                : (msg.getContent() != null ? msg.getContent() : "");
                        apiMessages.add(OutboundMessageNormalizer.toolResult(
                                toolCallId, stripToolResultWrapper(content)));
                    }
                }
            }
            long rawTokens = TokenEstimator.estimateMessagesRaw(apiMessages);

            if (rawTokens <= 0) {
                return 0;
            }
            // 3) tools 定义：用上一次真实请求记下的 raw token（未知时按 0，下一请求后自动补齐）
            long toolsRaw = TokenEstimator.toolsRawOf(conversationId);
            // 4) 展示口径（2026-12-17）：锥点 + 同口径的有符号 raw 增量。
            //    注意这里用 measureDisplayContextTokens：它的基准是锥点里成对落库的
            //    「可持久化表面」raw（prompt_base_raw），与 DB 重建出来的这部分同口径；
            //    latest_reminder / 图片块等瞬态内容两边都不算，不会报错把差值算丢。
            //    压缩后 raw 变小 → 增量变负 → 显示立即回落。
            long totalRaw = Math.min(Integer.MAX_VALUE, rawTokens + toolsRaw);
            return TokenEstimator.measureDisplayContextTokens(conversationId, (int) totalRaw, providerCode);
        } catch (Exception e) {
            log.warn("计算上下文 token 失败（降级为 0）: conversationId={}, err={}",
                    conversationId, e.getMessage());
            return 0;
        }
    }

    /**
     * 剥离工具结果的「展示包装」，还原当轮真正发给模型的原始 content（与 chat 域 ContextBuilder 同规则）。
     */
    private String stripToolResultWrapper(String raw) {
        if (raw == null || raw.isEmpty()) {
            return raw == null ? "" : raw;
        }
        if (!raw.startsWith(TOOL_RESULT_WRAPPER_PREFIX)) {
            return raw;
        }
        int offset = TOOL_RESULT_WRAPPER_PREFIX.length();
        if (raw.startsWith("> **", offset)) {
            int lineEnd = raw.indexOf('\n', offset);
            if (lineEnd > 0) {
                offset = lineEnd + 1;
            }
        }
        String body = raw.substring(offset);
        if (body.endsWith("\n\n")) {
            body = body.substring(0, body.length() - 2);
        } else if (body.endsWith("\n")) {
            body = body.substring(0, body.length() - 1);
        }
        return body;
    }

    @Override
    @Transactional
    public boolean deleteConversation(Long conversationId) {
        // M2：先收集该会话引用的文件资产（引用归零判定用；收集失败不阻塞会话删除）
        List<Long> referencedAssetIds = collectReferencedAssetIds(conversationId);

        // 先删除子Agent执行记录（虽数据库有外键级联，但显式删除保持逻辑清晰）
        subAgentQueryService.deleteByConversationId(conversationId);
        /*
          委托记录同样按会话级联清理（2026-12-08 审查补漏）。
          此前只清理了 sub_agent_log：agent_invoke_log 里 caller_conversation_id 指向已删会话的
          记录会永久残留——按会话查不到、表却一直膨胀，将来做全局搜索还会冒出「打不开的委托」。
          与子Agent日志同一套口径，失败不影响会话删除。
         */
        try {
            int removedInvokes = agentInvokeService.deleteByCallerConversationId(conversationId);
            if (removedInvokes > 0) {
                log.info("会话删除联动清理委托记录: conversationId={}, 删除={}条", conversationId, removedInvokes);
            }
        } catch (Exception e) {
            log.warn("会话委托记录清理失败（不影响会话删除）: conversationId={}, err={}", conversationId, e.getMessage());
        }
        // 再删除关联消息
        conversationMessageMapper.deleteByConversationId(conversationId);
        /* 工具结果原文存档随会话清理（统一截断的配套表；失败不影响会话删除） */
        try {
            toolResultRawService.deleteByConversationId(conversationId);
        } catch (Exception e) {
            log.warn("会话工具结果原文清理失败（不影响会话删除）: conversationId={}, err={}", conversationId, e.getMessage());
        }
        // 最后删除会话
        int affectedRows = conversationMapper.delete(conversationId);
        // M2：删除该会话的全部文件引用
        fileAssetService.clearReferences(conversationId);
        /*
          成本记录级联清理（用户要求：删会话即删它的成本记录）。
          独立 try/catch：llm_token_usage 是观测旁路表，任何异常都不该让「删会话」这个主操作失败
          （例如老库缺表 / 缺列时）。失败只留 warn，用户可以到成本看板手工确认残留。
        */
        try {
            int removedUsage = tokenUsageService.deleteByConversationId(conversationId);
            if (removedUsage > 0) {
                log.info("会话删除联动清理成本记录: conversationId={}, 删除={}条", conversationId, removedUsage);
            }
        } catch (Exception e) {
            log.warn("会话成本记录清理失败（不影响会话删除）: conversationId={}, err={}", conversationId, e.getMessage());
        }

        // M2：注册事务提交后回调——"引用归零"的文件做远端+本地级联清理
        // （远端 IO 不进事务，F3 决策 4；事务回滚时 afterCommit 不触发，天然安全）
        if (!referencedAssetIds.isEmpty()) {
            scheduleAssetCleanup(referencedAssetIds);
        }
        return affectedRows > 0;
    }

    @Override
    @Transactional
    public int deleteMessagesFromTurn(Long conversationId, String turnId) {
        if (conversationId == null || turnId == null || turnId.isEmpty()) {
            return 0;
        }
        // 起点 = 该轮 user 提问的消息 id；找不到说明这轮还没落库（或已被删），无事可做
        Long fromId = conversationMessageMapper.selectFirstIdByTurnId(conversationId, turnId);
        if (fromId == null) {
            log.info("从轮次删除消息：未找到 turnId 对应消息，conversationId={}, turnId={}", conversationId, turnId);
            return 0;
        }
        // 页面资产：本轮（fromId 及之后）消息里出现的页面编号先收集（删轮次后按引用归零级联清理）
        List<Long> pageAssetIds = collectTurnPageAssetIds(conversationId, fromId);
        int deleted = conversationMessageMapper.deleteFromId(conversationId, fromId);
        /*
          压缩水位线与子Agent日志的级联处理（2026-12-07 补）。

          <p><b>水位线</b>：ContextBuilder 重建上下文时只取 {@code id > watermark}。
          重生成某一轮会把该轮及之后的消全删掉，若水位线落在被删区间内，
          它会大于剩余消息的最大 id → 模型只能拿到系统提示，整段历史消失（用户侧「AI 忘了一切」）。
          水位线 >= 删除起点时把该会话的压缩记录整条清掉，回到「未压缩」状态重建。</p>

          <p><b>子Agent日志</b>：删掉的那轮对应的子Agent执行记录不清理，
          会在子Agent面板留下永远打不开的幽灵条目。</p>
         */
        try {
            CompactionRecord latest = compactionMapper.selectLatestActive(conversationId);
            if (latest != null && latest.getEndMessageId() != null && latest.getEndMessageId() >= fromId) {
                compactionMapper.deleteByConversationId(conversationId);
                log.info("删除轮次后压缩水位线失效，已清理压缩记录：conversationId={}, turnId={}, watermark={}, fromId={}",
                        conversationId, turnId, latest.getEndMessageId(), fromId);
            }
        } catch (Exception e) {
            log.warn("清理失效压缩记录失败（不影响消息删除）: conversationId={}, err={}", conversationId, e.getMessage());
        }
        try {
            subAgentQueryService.deleteByParentTurnId(turnId);
        } catch (Exception e) {
            log.warn("清理轮次子Agent日志失败（不影响消息删除）: conversationId={}, turnId={}, err={}",
                    conversationId, turnId, e.getMessage());
        }
        try {
            // 委托记录同样按轮次级联清理（否则重新生成后历史入口还挂着旧委托）
            agentInvokeService.deleteByCallerTurnId(turnId);
        } catch (Exception e) {
            log.warn("清理轮次委托记录失败（不影响消息删除）: conversationId={}, turnId={}, err={}",
                    conversationId, turnId, e.getMessage());
        }
        // 页面资产清理：清掉本会话对这些页面的引用（其它会话仍引用则保留）；引用归零的在事务提交后级联删除
        if (!pageAssetIds.isEmpty()) {
            for (Long assetId : pageAssetIds) {
                try {
                    fileAssetService.clearAssetReference(assetId, conversationId);
                } catch (Exception e) {
                    log.warn("清理轮次页面引用失败: conversationId={}, assetId={}, err={}",
                            conversationId, assetId, e.getMessage());
                }
            }
            scheduleAssetCleanup(pageAssetIds);
        }
        log.info("从轮次删除消息完成：conversationId={}, turnId={}, fromId={}, 删除={}条",
                conversationId, turnId, fromId, deleted);
        return deleted;
    }

    /**
     * 收集某轮（fromId 及之后）消息里出现的页面编号（正文与工具调用数据里都可能带）。
     *
     * <p>失败返回空列表：不阻塞消息删除主链路。</p>
     */
    private List<Long> collectTurnPageAssetIds(Long conversationId, Long fromId) {
        try {
            // 窄查询：SQL 侧先 LIKE 过滤，只返回命中的文本（不用 selectRange 拉整轮长文本）
            List<String> texts = conversationMessageMapper.selectTextsContainingFromId(
                    conversationId, fromId, PAGE_REF_MARKER);
            if (texts == null || texts.isEmpty()) {
                return Collections.emptyList();
            }
            Set<Long> ids = new LinkedHashSet<>();
            for (String text : texts) {
                collectPageRefs(text, ids);
            }
            return new ArrayList<>(ids);
        } catch (Exception e) {
            log.warn("收集轮次页面引用失败（跳过页面清理）: conversationId={}, fromId={}, err={}",
                    conversationId, fromId, e.getMessage());
            return Collections.emptyList();
        }
    }

    /** 从一段文本里抽出所有 cc-page:编号 */
    private static void collectPageRefs(String text, Set<Long> out) {
        if (text == null || text.isEmpty()) {
            return;
        }
        Matcher matcher = PAGE_REF_PATTERN.matcher(text);
        while (matcher.find()) {
            try {
                out.add(Long.parseLong(matcher.group(1)));
            } catch (NumberFormatException ignore) {
                // 非法编号忽略（不影响其它匹配）
            }
        }
    }

    /**
     * 收集会话引用的文件资产ID（失败返回空列表：不阻塞会话删除主链路）
     */
    private List<Long> collectReferencedAssetIds(Long conversationId) {        try {
            List<Long> ids = fileAssetService.referencedAssetIds(conversationId);
            return ids == null ? Collections.emptyList() : ids;
        } catch (Exception e) {
            log.warn("收集会话文件引用失败（跳过级联清理）: conversationId={} - {}", conversationId, e.getMessage());
            return Collections.emptyList();
        }
    }

    /**
     * 事务提交后执行文件级联清理（best-effort：单文件失败不影响其他文件）
     */
    private void scheduleAssetCleanup(List<Long> assetIds) {
        Runnable cleanupTask = () -> {
            for (Long assetId : assetIds) {
                try {
                    fileAssetService.cleanupIfUnreferenced(assetId);
                } catch (Exception e) {
                    log.warn("文件级联清理失败: assetId={} - {}", assetId, e.getMessage());
                }
            }
        };
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    cleanupTask.run();
                }
            });
        } else {
            // 兜底（方法带 @Transactional，理论上不会走到）：同步执行保证清理不丢
            cleanupTask.run();
        }
    }

    // ==================== 对话引擎门面（批次 12b 新增） ====================
    // 每个方法都是对底层 Mapper 的直接转发，语义/参数/返回值与原调用完全一致，
    // 目的只是把 chat 域的跨域直连数据访问层收进会话域门面。

    @Override
    public void ensureTables() {
        conversationMapper.createTable();
        conversationMessageMapper.createTable();
        compactionMapper.createTable();
    }

    @Override
    public void insertMessage(ConversationMessage message) {
        conversationMessageMapper.insert(message);
    }

    @Override
    public void updateUserContent(Long messageId, String content) {
        conversationMessageMapper.updateUserContent(messageId, content);
    }

    @Override
    public boolean existsByTurnIdAndMessageType(Long conversationId, String turnId, String messageType) {
        return conversationMessageMapper.countByTurnIdAndMessageType(conversationId, turnId, messageType) > 0;
    }

    @Override
    public List<ConversationMessage> getMessagesForContext(Long conversationId, long afterId) {
        return conversationMessageMapper.selectForContext(conversationId, afterId);
    }

    @Override
    public long sumTextLengthAfterId(Long conversationId, Long afterId) {
        return conversationMessageMapper.sumTextLengthAfterId(conversationId, afterId);
    }

    @Override
    public Long getNthUserMessageIdFromTail(Long conversationId, Long beforeId, int offset) {
        return conversationMessageMapper.selectNthUserMessageIdFromTail(conversationId, beforeId, offset);
    }

    @Override
    public List<ConversationMessage> getMessageRange(Long conversationId, Long startId, Long beforeId) {
        return conversationMessageMapper.selectRange(conversationId, startId, beforeId);
    }

    @Override
    public long countRealSystemMessages(Long conversationId) {
        return conversationMessageMapper.countRealSystemMessages(conversationId);
    }

    @Override
    public ConversationMessage getLatestMessageByType(Long conversationId, String messageType) {
        return conversationMessageMapper.selectLatestByMessageType(conversationId, messageType);
    }

    @Override
    public void updateConversation(Conversation conversation) {
        conversationMapper.update(conversation);
    }

    @Override
    public void insertCompaction(CompactionRecord record) {
        compactionMapper.insert(record);
    }

    @Override
    public void markCompactionSupersededExcept(Long conversationId, Long keepId) {
        compactionMapper.markSupersededExcept(conversationId, keepId);
    }

    @Override
    public List<CompactionRecord> getActiveCompactions(Long conversationId) {
        return compactionMapper.selectActiveByConversationId(conversationId);
    }
}