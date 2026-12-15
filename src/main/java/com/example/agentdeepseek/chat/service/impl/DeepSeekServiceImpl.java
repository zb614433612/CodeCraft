package com.example.agentdeepseek.chat.service.impl;

import com.example.agentdeepseek.chat.service.ToolLoopManager;
import com.example.agentdeepseek.chat.service.AgentEventBus;
import com.example.agentdeepseek.chat.support.CharacterPromptUtil;
import com.example.agentdeepseek.chat.support.TaskEventEnvelope;
import com.example.agentdeepseek.common.enums.ContextMode;
import com.example.agentdeepseek.config.DeepSeekConfig;
import com.example.agentdeepseek.conversation.mapper.ConversationMapper;
import com.example.agentdeepseek.llm.support.LLMClientManager;
import com.example.agentdeepseek.llm.support.LLMClient;
import com.example.agentdeepseek.llm.support.ToolCallSequenceSanitizer;
import com.example.agentdeepseek.llm.support.LLMErrorFormatter;
import com.example.agentdeepseek.llm.support.TokenUsageParser;
import com.example.agentdeepseek.llm.profile.ProviderProfile;
import com.example.agentdeepseek.llm.profile.ProviderRegistry;
import com.example.agentdeepseek.cost.service.TokenUsageService;
import com.example.agentdeepseek.cost.model.entity.LlmTokenUsage;
import com.example.agentdeepseek.util.ContextFingerprint;
import com.example.agentdeepseek.conversation.mapper.ConversationMessageMapper;
import com.example.agentdeepseek.agent.mapper.AgentConfigMapper;
import com.example.agentdeepseek.model.dto.ChatRequest;

import com.example.agentdeepseek.model.entity.AgentTask;
import com.example.agentdeepseek.agent.model.entity.AgentConfig;
import com.example.agentdeepseek.conversation.model.entity.Conversation;
import com.example.agentdeepseek.conversation.model.entity.ConversationMessage;
import com.example.agentdeepseek.asset.model.entity.FileAsset;
import com.example.agentdeepseek.conversation.model.entity.MessageRole;
import com.example.agentdeepseek.llm.model.entity.ProviderConfig;
import com.example.agentdeepseek.knowledge.model.entity.Skill;

import com.example.agentdeepseek.agent.service.AgentInvokeService;
import com.example.agentdeepseek.agent.service.subagent.AgentForkManager;
import com.example.agentdeepseek.chat.service.DeepSeekService;
import com.example.agentdeepseek.chat.service.PendingQuestionStore;
import com.example.agentdeepseek.chat.service.SupplementStore;
import com.example.agentdeepseek.knowledge.support.SkillCatalogBuilder;
import com.example.agentdeepseek.knowledge.service.skill.SkillService;
import com.example.agentdeepseek.workspace.service.SnapshotService;
import com.example.agentdeepseek.ops.service.ConfigService;
import com.example.agentdeepseek.chat.service.LatestReminderService;
import com.example.agentdeepseek.chat.service.AttachmentStore;
import com.example.agentdeepseek.asset.service.FileAssetService;
import com.example.agentdeepseek.asset.support.FileVisionService;
import com.example.agentdeepseek.knowledge.model.entity.Lesson;
import com.example.agentdeepseek.knowledge.service.lesson.FailureNormalizer;
import com.example.agentdeepseek.knowledge.service.lesson.LessonSearchService;
import com.example.agentdeepseek.knowledge.service.lesson.LessonRecordService;
import com.example.agentdeepseek.knowledge.service.lesson.LessonReviewService;
import com.example.agentdeepseek.knowledge.service.lesson.LessonDetourService;
import com.example.agentdeepseek.service.support.DetourHintCacheStore;
import com.example.agentdeepseek.knowledge.service.lesson.DetourBlockParser;
import com.example.agentdeepseek.projectcontext.ProjectContextProvider;
import com.example.agentdeepseek.util.TokenEstimator;
import com.example.agentdeepseek.tool.ExecutionTokenManager;
import com.example.agentdeepseek.tool.PermissionContext;
import com.example.agentdeepseek.tool.ToolException;
import com.example.agentdeepseek.tool.ToolExecutor;
import com.example.agentdeepseek.tool.impl.DeepSeekAnalyzer;
import com.example.agentdeepseek.tool.desktop.CaptureContext;
import com.example.agentdeepseek.tool.desktop.CaptureContextRegistry;
import com.example.agentdeepseek.util.ProjectRootContext;
import com.example.agentdeepseek.tool.permission.PathSecurityChecker;
import com.example.agentdeepseek.tool.permission.ToolPermissionRegistry;
import com.example.agentdeepseek.util.LlmContextDumper;
import com.example.agentdeepseek.util.OperationDetailGenerator;
import com.example.agentdeepseek.util.OutboundMessageNormalizer;
import com.example.agentdeepseek.util.PromptUtil;
import com.example.agentdeepseek.util.ReasoningPassback;
import com.example.agentdeepseek.util.TaskContext;
import com.example.agentdeepseek.util.TaskContextRegistry;
import com.example.agentdeepseek.util.ToolContext;
import com.example.agentdeepseek.model.SubAgentResult;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.InitializingBean;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Lazy;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.web.reactive.function.client.WebClient;
import org.springframework.web.reactive.function.client.WebClientResponseException;
import reactor.core.Disposable;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.core.publisher.Sinks;
import reactor.core.scheduler.Schedulers;

import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * DeepSeek API服务实现类
 * 处理与DeepSeek API的通信
 */
@Slf4j
@Service
public class DeepSeekServiceImpl implements DeepSeekService, InitializingBean {

    private WebClient webClient;
    private final DeepSeekConfig deepSeekConfig;
    private final ConversationMapper conversationMapper;
    private final ConversationMessageMapper conversationMessageMapper;
    private final JdbcTemplate jdbcTemplate;
    private final ObjectMapper objectMapper = new ObjectMapper();
    private final ToolExecutor toolExecutor;
    private final PendingQuestionStore pendingQuestionStore;
    private final ExecutionTokenManager executionTokenManager;
    private final SkillService skillService;
    private final SkillCatalogBuilder skillCatalogBuilder;
    private final DeepSeekAnalyzer deepSeekAnalyzer;

    private final SnapshotService snapshotService;
    private final OperationDetailGenerator detailGenerator;
    private final ToolPermissionRegistry permissionRegistry;
    private final PathSecurityChecker pathSecurityChecker;
    private final CompactionService compactionService;
    private final AgentEventBus agentEventBus;
    private final SupplementStore supplementStore;
    private final AttachmentStore attachmentStore;
    private final LLMClientManager llmClientManager;
    private final LessonRecordService lessonRecordService;
    private final LessonSearchService lessonSearchService;
    private final FailureNormalizer failureNormalizer;
    /** DeepSeek latest_reminder 用户元信息（日期/位置/平台/语言） */
    private final LatestReminderService latestReminderService;

    /**
     * 连续「空回复」最大重试次数（2026-11-17 修复「任务静默中断」）。
     *
     * <p>模型在超长上下文下偶发把输出额度全花在 reasoning 的回合：实测
     * {@code completion_tokens=1850} 而 {@code reasoning_tokens=1817}，
     * {@code delta.content} 一个字符都没有、也没有 tool_calls。
     * 旧实现把这种回合当成「任务说完」直接收尾 —— 前端计时器停止、输入框恢复，
     * 用户看到的是「任务执行中断」，而日志里 finish_reason 还是漂亮的 {@code stop}，
     * 完全查不出问题（本会话连续三次「继续未完成任务」被中断即此因）。
     * 现改为追加续写请求重试；超过本阈值才真正放弃，避免死循环。</p>
     */
    /**
     * 空回复最多重试次数（2026-11-17 二次调整：3 → 1）。
     *
     * <p><b>为什么必须从 3 降到 1</b>：空回复的成因是模型在超长上下文下「思考完直接 stop」
     * （实测 {@code completion_tokens=1850} 中 {@code reasoning_tokens=1817}、{@code delta.content} 全空、
     * {@code finish_reason="stop"}），不是 max_tokens 截断，重试并不保证能产出正文。</p>
     *
     * <p>而每次重试都要追加一条续写 user 消息 → 前缀改变 → 必然全量 miss。
     * 实测上下文 33 万 token 时单次 miss 的 prefill 是 41 秒，重试 3 次等于把
     * 「一次空回复」放大成「两分钟无响应」，用户侧看到的就是「结果都出来了但会话不结束」，
     * 只能手动停止 —— 这比空回复本身更糟。</p>
     *
     * <p>因此只保留 1 次重试机会（偶尔能成功），仍为空则立即收尾并给出明确提示，
     * 绝不继续追加请求。</p>
     */
    private static final int MAX_EMPTY_ROUNDS = 1;

    /** Phase 19 智能体互调（@Lazy 打破循环：AgentInvokeServiceImpl → DeepSeekService → 本类 → AgentInvokeService） */
    private final AgentInvokeService agentInvokeService;

    /** 踩坑经验注入去重表：key=conversationId:lessonId:type, value=注入时间戳（毫秒） */
    private final java.util.concurrent.ConcurrentHashMap<String, Long> lessonHintInjected =
            new java.util.concurrent.ConcurrentHashMap<>();
    /** 去重表容量上限，超过时清理过期条目（防内存膨胀） */
    private static final int LESSON_HINT_DEDUP_MAX = 2000;
    /** 去重条目有效期（1 小时，超时后可再次注入） */
    private static final long LESSON_HINT_DEDUP_TTL_MS = 60 * 60 * 1000L;

    // ===== F3 被动反馈：注入追踪表 =====
    // 记录「注入过解法经验」的会话与经验，工具循环结束时自动验证（baseline 对比防双重计数）

    /** 追踪条目：经验 ID + 错误签名 + 注入时计数基线 */
    private static class LessonTrackEntry {
        final Long lessonId;
        final String errorSignature;
        final int baselineSuccess;
        final int baselineFail;
        final long injectTime;

        LessonTrackEntry(Long lessonId, String errorSignature, int baselineSuccess, int baselineFail) {
            this.lessonId = lessonId;
            this.errorSignature = errorSignature;
            this.baselineSuccess = baselineSuccess;
            this.baselineFail = baselineFail;
            this.injectTime = System.currentTimeMillis();
        }
    }

    /** 追踪表：conversationId → (lessonId → 条目) */
    private final java.util.concurrent.ConcurrentHashMap<Long, java.util.concurrent.ConcurrentHashMap<Long, LessonTrackEntry>>
            lessonTrackTable = new java.util.concurrent.ConcurrentHashMap<>();
    /** 追踪条目 TTL（30 分钟未清算强制清理，防内存膨胀；只用于后台定时清理，清算路径不受限） */
    private static final long LESSON_TRACK_TTL_MS = 30 * 60 * 1000L;
    /** 追踪表容量上限：总条目超过时按注入时间清最旧一半（P1-2 防内存膨胀） */
    private static final int LESSON_TRACK_MAX_ENTRIES = 2000;

    @Autowired
    private AgentForkManager agentForkManager;

    @Autowired
    private ConfigService configService;

    @Autowired
    private AgentConfigMapper agentConfigMapper;

    // 📝 Phase 18：任务上下文注册表（取消时精确置位 cancelFlag）
    @Autowired
    private TaskContextRegistry taskContextRegistry;

    // 📝 成长体系 C2：对话级复盘（工具循环结束后异步提炼踩坑经验，友好提示不抛异常也能捕获）
    @Autowired
    private LessonReviewService lessonReviewService;

    // 📝 成长体系 C3：弯路通道（信号扫描 + LLM 判定提炼 + 【方案取舍】块解析入库）
    @Autowired
    private LessonDetourService lessonDetourService;

    @Autowired
    private DetourBlockParser detourBlockParser;

    /**
     * 项目上下文注入：读项目说明书（AGENTS.md / CLAUDE.md）与任务台账摘要，作为本轮系统消息。
     * 只读不写——文件不存在时本组件不做任何事。
     */
    @Autowired
    private ProjectContextProvider projectContextProvider;

    // 常量定义
    private static final String DATA_PREFIX = "data: ";
    private static final String TEMPERATURE_FIELD = "temperature";
    private static final int MAX_TOOL_CALL_ITERATIONS = 50;

    /**
     * 迭代预算硬上限。
     *
     * <p>agent_invoke 续跑时调用方 A 可通过 {@code max_iterations} 指定 B 的预算，
     * 但不能超过此值 —— 防止 A 误传超大值把 B 变成 token 黑洞。</p>
     */
    private static final int MAX_ITERATIONS_UPPER_BOUND = 200;

    /**
     * 上下文整理（压缩）期间的心跳间隔：每 15 秒推一条轻量事件。
     *
     * <p><b>为什么需要（2026-11-23）</b>：分批压缩可能耗时几十秒，期间只在开始时发过
     * 一条「正在整理」事件。若前面有反向代理/网关配置了 60 秒读超时，会把这段「无数据」
     * 判定为空闲连接并断开 SSE，用户侧表现为「整理完却收不到回复」。
     * 用 {@code Flux.interval} 周期发一条 reasoning 事件，既保活又让用户看到进度。</p>
     */
    private static final Duration GUARD_HEARTBEAT_INTERVAL = Duration.ofSeconds(15);
    private static final double DEFAULT_TEMPERATURE = 0.3;
    private static final int SESSION_NAME_TRUNCATE_LENGTH = 6;
    private static final int MAX_JUDGE_GRANTED_ITERATIONS = 100; // 评委最多累计允许增加的迭代次数
    /** P4：授权等待超时分钟数（超时后跳过该受限操作并向前端发送提示事件，任务继续执行） */
    private static final int AUTH_WAIT_TIMEOUT_MINUTES = 5;
    /**
     * 2026-09-21 双写修复（P0-2 准入控制）：新任务启动前「旧任务退出等待」上限（毫秒）。
     * 等待已取消的旧任务真正退出（从注册表注销）后再启动新任务，消除旧任务残余迭代与新任务
     * 并行读写同一批文件的窗口；超时则放行并告警（旧任务已被置取消标志，将在下个检查点退出）。
     */
    private static final long PREVIOUS_TASK_EXIT_WAIT_MS = 2000;

    /**
     * 事件重放缓冲上限：SSE 断线重连时最多能重放的历史事件数。
     * 权衡说明：
     * - replay 缓冲满时 tryEmitNext 返回非 OK 并静默丢弃最旧事件，不会抛异常或阻塞；
     * - 100000 条事件（含工具调用结果 JSON，单条约 0.1KB~几十 KB）可占用数百 MB 内存，
     *   多会话并发任务时内存压力极大（任务运行期间一直占用，任务结束才随 unregister 释放）；
     * - 10000 条约覆盖 3~5 轮工具循环的事件量（单轮流式输出约几百条 chunk 事件），
     *   页面刷新重连一般只丢最早的过程事件，最终结果由数据库历史消息兜底，不受影响。
     */
    private static final int MAX_EVENT_REPLAY_BUFFER = 10000;

    // ===== 后台任务相关 =====
    /*
      后台任务不在独立线程池里跑（2026-12-06）。

      这里原本有个 2~10 个线程、拒绝策略为 CallerRunsPolicy 的 taskExecutor，但全类
      从未向它提交过任务（后台任务是 executeSemiStreamingToolCycle(...).subscribe()，
      由工具循环在订阅时自己切到弹性线程池，见 doHandleToolCallIteration）。
      留着它有两个坏处：① 让人误以为后台任务跑在这 2~10 个线程上，排查线程问题时看错地方；
      ② 它的 CallerRunsPolicy 与 AgentForkManager 里「池满时绝不征用提交者线程」的
      结论正好相反，容易被后来者当成先例照抄。故直接删除，后台任务的线程模型保持不变。
     */
    // 活跃任务的 Sinks 事件总线（conversationId → Sink），委托给 AgentEventBus 管理
    // 活跃任务的 Flux 订阅引用（conversationId → Disposable，用于取消）
    private final Map<Long, Disposable> taskSubscriptions = new ConcurrentHashMap<>();
    // 评委已批准的额外迭代次数（conversationId → totalGranted）
    private final Map<Long, Integer> judgeGrantedIterations = new ConcurrentHashMap<>();

    /**
     * 容器关闭时收敛在途订阅与内存计数器（2026-11-16 补，2026-12-06 调整）。
     *
     * <p>旧订阅会继续往已废弃的 Sink 里推事件，Spring 上下文重建（热部署、多次
     * {@code @SpringBootTest} 刷新）时会累积泄漏；所以关闭时先取消订阅、再清计数器。</p>
     *
     * <p>原先这里还要关一个后台任务线程池；该池经确认从未被使用，已于 2026-12-06 删除。</p>
     */
    @jakarta.annotation.PreDestroy
    public void shutdown() {
        // 先取消在途任务订阅：停止事件推送，避免关池后线程仍在往 Sink 写
        for (Map.Entry<Long, Disposable> entry : taskSubscriptions.entrySet()) {
            try {
                entry.getValue().dispose();
            } catch (Exception e) {
                log.warn("关闭时释放任务订阅失败: conversationId={}, err={}", entry.getKey(), e.getMessage());
            }
        }
        taskSubscriptions.clear();
        judgeGrantedIterations.clear();
    }


    public DeepSeekServiceImpl(WebClient deepSeekWebClient,
                               DeepSeekConfig deepSeekConfig,
                               ConversationMapper conversationMapper,
                               ConversationMessageMapper conversationMessageMapper,
                               JdbcTemplate jdbcTemplate,
                               ToolExecutor toolExecutor,
                               PendingQuestionStore pendingQuestionStore,
                               ExecutionTokenManager executionTokenManager,
                               SkillService skillService,
                               SkillCatalogBuilder skillCatalogBuilder,
                               DeepSeekAnalyzer deepSeekAnalyzer,
                               SnapshotService snapshotService,
                               OperationDetailGenerator detailGenerator,
                               ToolPermissionRegistry permissionRegistry,
                               PathSecurityChecker pathSecurityChecker,
                                 CompactionService compactionService,
                                 AgentEventBus agentEventBus,
                                 MessagePersister messagePersister,
                                 ContextBuilder contextBuilder,
                                  ToolLoopManager toolLoopManager,
                                   SupplementStore supplementStore,
                                   AttachmentStore attachmentStore,
                                   LLMClientManager llmClientManager,
                                    LessonRecordService lessonRecordService,
                                LessonSearchService lessonSearchService,
                                    FailureNormalizer failureNormalizer,
                                     FileAssetService fileAssetService,
                                     FileVisionService fileVisionService,
                                     CaptureContextRegistry captureContextRegistry,
                                     @Lazy AgentInvokeService agentInvokeService,
                                     TokenUsageParser tokenUsageParser,
                                     TokenUsageService tokenUsageService,
                                     ContextFingerprint contextFingerprint,
                                     LatestReminderService latestReminderService) {
        this.webClient = deepSeekWebClient;
        this.deepSeekConfig = deepSeekConfig;
        this.conversationMapper = conversationMapper;
        this.conversationMessageMapper = conversationMessageMapper;
        this.jdbcTemplate = jdbcTemplate;
        this.toolExecutor = toolExecutor;
        this.pendingQuestionStore = pendingQuestionStore;
        this.executionTokenManager = executionTokenManager;
        this.skillService = skillService;
        this.skillCatalogBuilder = skillCatalogBuilder;
        this.deepSeekAnalyzer = deepSeekAnalyzer;
        this.snapshotService = snapshotService;
        this.detailGenerator = detailGenerator;
        this.permissionRegistry = permissionRegistry;
        this.pathSecurityChecker = pathSecurityChecker;
        this.compactionService = compactionService;
        this.agentEventBus = agentEventBus;
        this.messagePersister = messagePersister;
        this.contextBuilder = contextBuilder;
        this.toolLoopManager = toolLoopManager;
        this.supplementStore = supplementStore;
        this.attachmentStore = attachmentStore;
        this.llmClientManager = llmClientManager;
        this.lessonRecordService = lessonRecordService;
        this.lessonSearchService = lessonSearchService;
        this.failureNormalizer = failureNormalizer;
        this.fileAssetService = fileAssetService;
        this.fileVisionService = fileVisionService;
        this.captureContextRegistry = captureContextRegistry;
        this.agentInvokeService = agentInvokeService;
        this.tokenUsageParser = tokenUsageParser;
        this.tokenUsageService = tokenUsageService;
        this.contextFingerprint = contextFingerprint;
        this.latestReminderService = latestReminderService;
    }

    // ===== 拆分出的组件 =====
    private final MessagePersister messagePersister;
    private final ContextBuilder contextBuilder;
    private final ToolLoopManager toolLoopManager;

    /** M2：文件资产服务（发送消息时建立 file_reference 引用） */
    private final FileAssetService fileAssetService;

    /** M3：图像理解服务（file 内容块构建与注入） */
    private final FileVisionService fileVisionService;

    /** M5：桌面截图坐标上下文注册表（注入文案补充归一化坐标协议与图片尺寸说明） */
    private final CaptureContextRegistry captureContextRegistry;

    /** 成本可观测：Provider usage 解析与计费估算 */
    private final TokenUsageParser tokenUsageParser;

    /** 成本可观测：用量明细经 cost 域门面落库（不再直连 Mapper） */
    private final TokenUsageService tokenUsageService;

    /** 缓存保护：系统提示词 / 工具定义的前缀指纹监控 */
    private final ContextFingerprint contextFingerprint;

    @Override
    public void afterPropertiesSet() {
        try {
            // 创建表（如果不存在）
            conversationMapper.createTable();
            conversationMessageMapper.createTable();

            // 修改现有表的列类型为LONGTEXT（如果还是TEXT类型）
            try {
                jdbcTemplate.execute("ALTER TABLE conversation_message MODIFY COLUMN content LONGTEXT");
                log.debug("修改conversation_message.content列为LONGTEXT成功");
            } catch (Exception e) {
                log.debug("修改conversation_message.content列失败，可能已经是LONGTEXT: {}", e.getMessage());
            }
            try {
                jdbcTemplate.execute("ALTER TABLE conversation_message MODIFY COLUMN reasoning LONGTEXT");
                log.debug("修改conversation_message.reasoning列为LONGTEXT成功");
            } catch (Exception e) {
                log.debug("修改conversation_message.reasoning列失败，可能已经是LONGTEXT: {}", e.getMessage());
            }

            // 添加tool_calls列到conversation_message表（如果不存在）
            try {
                jdbcTemplate.execute("ALTER TABLE conversation_message ADD COLUMN tool_calls LONGTEXT COMMENT '工具调用数据块（JSON格式）' AFTER reasoning");
                log.debug("添加conversation_message.tool_calls列成功");
            } catch (Exception e) {
                log.debug("添加conversation_message.tool_calls列失败，可能已经存在: {}", e.getMessage());
            }

            // 添加turn_id列到conversation_message表（用于匹配回滚快照）
            try {
                jdbcTemplate.execute("ALTER TABLE conversation_message ADD COLUMN turn_id VARCHAR(50) COMMENT '前端生成的turnId，用于匹配回滚快照' AFTER tool_calls");
                log.debug("添加conversation_message.turn_id列成功");
            } catch (Exception e) {
                log.debug("添加conversation_message.turn_id列失败，可能已经存在: {}", e.getMessage());
            }

            // 添加message_type列到conversation_message表（桌面截图注入消息标记；前端历史渲染跳过该气泡，不打断 AI 消息聚合）
            try {
                jdbcTemplate.execute("ALTER TABLE conversation_message ADD COLUMN message_type VARCHAR(32) DEFAULT NULL COMMENT '消息类型：NULL=普通消息，desktop_inject=桌面截图自动注入' AFTER turn_id");
                log.debug("添加conversation_message.message_type列成功");
            } catch (Exception e) {
                log.debug("添加conversation_message.message_type列失败，可能已经存在: {}", e.getMessage());
            }

            // 添加 latest_reminder 列（DeepSeek 用户元信息；每轮用户消息一条）
            try {
                jdbcTemplate.execute("ALTER TABLE conversation_message ADD COLUMN IF NOT EXISTS latest_reminder LONGTEXT COMMENT 'DeepSeek latest_reminder 内容（每轮用户消息一条）'");
                log.debug("添加conversation_message.latest_reminder列成功");
            } catch (Exception e) {
                log.debug("添加conversation_message.latest_reminder列失败，可能已经存在: {}", e.getMessage());
            }

            // 工具结果结构化状态列（2026-12-08 审查补）：schema.sql 的 ALTER 依赖执行器的 continue-on-error，
            // 一旦被吞掉，工具消息 INSERT 会引用不存在的列 → 落库异常 → assistant.tool_calls 与 tool 消息配对缺口
            try {
                jdbcTemplate.execute("ALTER TABLE conversation_message ADD COLUMN IF NOT EXISTS tool_status VARCHAR(16) DEFAULT NULL COMMENT '工具结果状态：success/error/cancelled；NULL=历史数据'");
                log.debug("添加conversation_message.tool_status列成功");
            } catch (Exception e) {
                log.debug("添加conversation_message.tool_status列失败，可能已经存在: {}", e.getMessage());
            }
            try {
                jdbcTemplate.execute("ALTER TABLE conversation_message ADD COLUMN IF NOT EXISTS tool_error_code VARCHAR(64) DEFAULT NULL COMMENT '工具结果错误码；NULL=非失败或历史数据'");
                log.debug("添加conversation_message.tool_error_code列成功");
            } catch (Exception e) {
                log.debug("添加conversation_message.tool_error_code列失败，可能已经存在: {}", e.getMessage());
            }

            /*
              中断残留消息标记迁移（2026-12-08）：历史版本的中断残片没有 message_type，
              会被重建上下文时当成普通历史反复带入——余额不足/超窗口导致的连续中断
              会自我放大（实测一次会话堆 12+ 条，上下文被顶到 560K，远超模型窗口）。
              这里按固定提示文案一次性补标；幂等：只改 message_type 为空的行。
             */
            try {
                int marked = jdbcTemplate.update(
                        "UPDATE conversation_message SET message_type = ? "
                                + "WHERE message_type IS NULL AND LOWER(role) = 'assistant' "
                                + "AND content LIKE ?",
                        MessagePersister.TYPE_INTERRUPTED_PARTIAL,
                        "%⚠️ [回答被中断，以上为已生成的部分]%");
                if (marked > 0) {
                    log.info("中断残留消息标记迁移完成: {} 条（不再参与上下文重建）", marked);
                }
            } catch (Exception e) {
                log.warn("中断残留消息标记迁移失败（不影响启动）: {}", e.getMessage());
            }

            // 回填存量注入消息：历史版本未打标记的桌面截图注入消息补 desktop_inject（幂等，只回填 message_type 为空的行）
            // 判据：role=user（LOWER 兼容——库中枚举经 EnumTypeHandler 存 name() 大写 'USER'）+ turn_id 为空（普通用户消息均有 turnId）+ 固定通知文案前缀
            try {
                int backfilled = jdbcTemplate.update(
                        "UPDATE conversation_message SET message_type = 'desktop_inject' " +
                        "WHERE message_type IS NULL AND LOWER(role) = 'user' AND turn_id IS NULL " +
                        "AND content LIKE '[系统] 桌面截图已由工具自动注入（screen_capture）%'");
                if (backfilled > 0) {
                    log.info("已回填 {} 条桌面截图注入消息标记（desktop_inject）", backfilled);
                }
            } catch (Exception e) {
                log.debug("回填桌面截图注入消息标记失败: {}", e.getMessage());
            }

            // 添加user_id列到conversation表（如果不存在）
            try {
                jdbcTemplate.execute("ALTER TABLE conversation ADD COLUMN user_id BIGINT COMMENT '用户ID，关联sys_user.id'");
                log.debug("添加conversation.user_id列成功");
            } catch (Exception e) {
                log.debug("添加conversation.user_id列失败，可能已经存在: {}", e.getMessage());
            }

            /*
              成本可观测：llm_token_usage 增加 turn_id（老库迁移兜底）。
              schema.sql 里已有同样意图的语句，但那里依赖 continue-on-error 的方言容忍；
              这里再显式尝试一次并留日志 —— 只有它成功，聊天页才能按「一轮对话」聚合成本。
              失败不阻塞启动：insert 侧还有「不带 turn_id」的降级路径（见 persistTokenUsageSafely）。
            */
            try {
                jdbcTemplate.execute("ALTER TABLE llm_token_usage ADD COLUMN IF NOT EXISTS turn_id VARCHAR(64)");
                log.debug("llm_token_usage.turn_id 列就绪");
            } catch (Exception e) {
                log.debug("添加llm_token_usage.turn_id列失败（可能已存在）: {}", e.getMessage());
            }
            /*
              峰谷计价快照三列（2026-11-18）：schema.sql 里已有同样语句，这里再显式尝试一次。
              为什么必须双保险：insert 语句现在包含这三列，一旦列缺失，两条 insert（带/不带 turn_id）
              都会整条失败 → 用量完全不落库 → 成本看板静默清零。这比「缺少时段信息」严重得多。
             */
            try {
                jdbcTemplate.execute("ALTER TABLE llm_token_usage ADD COLUMN IF NOT EXISTS pricing_period VARCHAR(10)");
                jdbcTemplate.execute("ALTER TABLE llm_token_usage ADD COLUMN IF NOT EXISTS pricing_version VARCHAR(32)");
                jdbcTemplate.execute("ALTER TABLE llm_token_usage ADD COLUMN IF NOT EXISTS unit_price_snapshot VARCHAR(200)");
                log.debug("llm_token_usage 峰谷计价快照列就绪（pricing_period / pricing_version / unit_price_snapshot）");
            } catch (Exception e) {
                log.debug("添加 llm_token_usage 峰谷计价列失败（可能已存在）: {}", e.getMessage());
            }

            // 添加user_id索引（如果不存在）
            try {
                jdbcTemplate.execute("ALTER TABLE conversation ADD INDEX idx_user_id (user_id)");
                log.debug("添加conversation.idx_user_id索引成功");
            } catch (Exception e) {
                log.debug("添加conversation.idx_user_id索引失败，可能已经存在: {}", e.getMessage());
            }

            // 添加agent_type列到conversation表（如果不存在）
            try {
                jdbcTemplate.execute("ALTER TABLE conversation ADD COLUMN agent_type VARCHAR(50) DEFAULT 'ai_assistant' COMMENT '会话类型：ai_assistant/chat_assistant/code_assistant' AFTER user_id");
                log.debug("添加conversation.agent_type列成功");
            } catch (Exception e) {
                log.debug("添加conversation.agent_type列失败，可能已经存在: {}", e.getMessage());
            }

            // 迁移旧数据：将agent_type为NULL的记录设为'ai_assistant'
            try {
                int updated = jdbcTemplate.update("UPDATE conversation SET agent_type = 'ai_assistant' WHERE agent_type IS NULL");
                if (updated > 0) {
                    log.info("迁移历史会话数据，共 {} 条记录更新 agent_type = 'ai_assistant'", updated);
                }
            } catch (Exception e) {
                log.debug("迁移历史会话数据失败: {}", e.getMessage());
            }

            // 创建后台任务表（如果不存在）
            try {
                jdbcTemplate.execute("CREATE TABLE IF NOT EXISTS agent_task (" +
                        "id BIGINT AUTO_INCREMENT PRIMARY KEY, " +
                        "conversation_id BIGINT NOT NULL, " +
                        "status VARCHAR(20) NOT NULL DEFAULT 'running', " +
                        "iteration INT DEFAULT 0, " +
                        "max_iterations INT DEFAULT 50, " +
                        "error_message TEXT, " +
                        "event_count INT DEFAULT 0, " +
                        "created_at DATETIME NOT NULL, " +
                        "updated_at DATETIME NOT NULL" +
                        ")");
                log.debug("创建agent_task表成功");
            } catch (Exception e) {
                log.debug("创建agent_task表失败，可能已经存在: {}", e.getMessage());
            }
            // 添加pending_question列到agent_task表（用于页面刷新后重连展示审批对话框）
            try {
                jdbcTemplate.execute("ALTER TABLE agent_task ADD COLUMN IF NOT EXISTS pending_question_uuid VARCHAR(36)");
                log.debug("添加agent_task.pending_question_uuid列成功");
            } catch (Exception e) {
                log.debug("添加agent_task.pending_question_uuid列失败，可能已经存在: {}", e.getMessage());
            }
            try {
                jdbcTemplate.execute("ALTER TABLE agent_task ADD COLUMN IF NOT EXISTS pending_question_text TEXT");
                log.debug("添加agent_task.pending_question_text列成功");
            } catch (Exception e) {
                log.debug("添加agent_task.pending_question_text列失败，可能已经存在: {}", e.getMessage());
            }
            // ===== Phase 18：多 Agent 并行任务——agent_task 扩展列（任务实体化） =====
            // conversation_id 改为可空：调度器派发的独立任务可以没有关联会话（执行时自动创建）
            try {
                jdbcTemplate.execute("ALTER TABLE agent_task MODIFY conversation_id BIGINT NULL");
                log.debug("修改agent_task.conversation_id为可空成功");
            } catch (Exception e) {
                log.debug("修改agent_task.conversation_id为可空失败，可能已可空: {}", e.getMessage());
            }
            try {
                jdbcTemplate.execute("ALTER TABLE agent_task ADD COLUMN IF NOT EXISTS agent_config_id BIGINT");
                log.debug("添加agent_task.agent_config_id列成功");
            } catch (Exception e) {
                log.debug("添加agent_task.agent_config_id列失败，可能已经存在: {}", e.getMessage());
            }
            try {
                jdbcTemplate.execute("ALTER TABLE agent_task ADD COLUMN IF NOT EXISTS task_no VARCHAR(32)");
                log.debug("添加agent_task.task_no列成功");
            } catch (Exception e) {
                log.debug("添加agent_task.task_no列失败，可能已经存在: {}", e.getMessage());
            }
            try {
                jdbcTemplate.execute("ALTER TABLE agent_task ADD COLUMN IF NOT EXISTS input TEXT");
                log.debug("添加agent_task.input列成功");
            } catch (Exception e) {
                log.debug("添加agent_task.input列失败，可能已经存在: {}", e.getMessage());
            }
            try {
                jdbcTemplate.execute("ALTER TABLE agent_task ADD COLUMN IF NOT EXISTS result TEXT");
                log.debug("添加agent_task.result列成功");
            } catch (Exception e) {
                log.debug("添加agent_task.result列失败，可能已经存在: {}", e.getMessage());
            }
            try {
                jdbcTemplate.execute("ALTER TABLE agent_task ADD COLUMN IF NOT EXISTS progress INT DEFAULT 0");
                log.debug("添加agent_task.progress列成功");
            } catch (Exception e) {
                log.debug("添加agent_task.progress列失败，可能已经存在: {}", e.getMessage());
            }
            try {
                jdbcTemplate.execute("ALTER TABLE agent_task ADD COLUMN IF NOT EXISTS work_dir VARCHAR(500)");
                log.debug("添加agent_task.work_dir列成功");
            } catch (Exception e) {
                log.debug("添加agent_task.work_dir列失败，可能已经存在: {}", e.getMessage());
            }
            try {
                jdbcTemplate.execute("ALTER TABLE agent_task ADD COLUMN IF NOT EXISTS priority INT DEFAULT 5");
                log.debug("添加agent_task.priority列成功");
            } catch (Exception e) {
                log.debug("添加agent_task.priority列失败，可能已经存在: {}", e.getMessage());
            }
            try {
                jdbcTemplate.execute("ALTER TABLE agent_task ADD COLUMN IF NOT EXISTS retry_count INT DEFAULT 0");
                log.debug("添加agent_task.retry_count列成功");
            } catch (Exception e) {
                log.debug("添加agent_task.retry_count列失败，可能已经存在: {}", e.getMessage());
            }
            try {
                jdbcTemplate.execute("ALTER TABLE agent_task ADD COLUMN IF NOT EXISTS max_retry INT DEFAULT 2");
                log.debug("添加agent_task.max_retry列成功");
            } catch (Exception e) {
                log.debug("添加agent_task.max_retry列失败，可能已经存在: {}", e.getMessage());
            }
            try {
                jdbcTemplate.execute("ALTER TABLE agent_task ADD COLUMN IF NOT EXISTS started_at DATETIME");
                log.debug("添加agent_task.started_at列成功");
            } catch (Exception e) {
                log.debug("添加agent_task.started_at列失败，可能已经存在: {}", e.getMessage());
            }
            try {
                jdbcTemplate.execute("ALTER TABLE agent_task ADD COLUMN IF NOT EXISTS finished_at DATETIME");
                log.debug("添加agent_task.finished_at列成功");
            } catch (Exception e) {
                log.debug("添加agent_task.finished_at列失败，可能已经存在: {}", e.getMessage());
            }
            // 按智能体+状态查询索引（任务队列调度/列表查询）
            try {
                jdbcTemplate.execute("CREATE INDEX idx_agent_task_agent_status ON agent_task(agent_config_id, status)");
                log.debug("创建agent_task.agent_config_id+status索引成功");
            } catch (Exception e) {
                log.debug("创建agent_task.agent_config_id+status索引失败，可能已经存在: {}", e.getMessage());
            }

            // ===== Agent系统：兼容旧数据库，添加新列 =====
            try {
                jdbcTemplate.execute("ALTER TABLE conversation ADD COLUMN agent_config_id BIGINT AFTER agent_type");
                log.info("添加conversation.agent_config_id列成功");
            } catch (Exception e) {
                log.debug("添加conversation.agent_config_id列失败，可能已存在: {}", e.getMessage());
            }
            try {
                jdbcTemplate.execute("ALTER TABLE conversation ADD COLUMN work_dir VARCHAR(500) AFTER agent_config_id");
                log.info("添加conversation.work_dir列成功");
            } catch (Exception e) {
                log.debug("添加conversation.work_dir列失败，可能已存在: {}", e.getMessage());
            }
            try {
                jdbcTemplate.execute("ALTER TABLE skill ADD COLUMN agent_config_id BIGINT AFTER agent_type");
                log.info("添加skill.agent_config_id列成功");
            } catch (Exception e) {
                log.debug("添加skill.agent_config_id列失败，可能已存在: {}", e.getMessage());
            }
            // 确保 agent_config 表存在
            try {
                jdbcTemplate.execute("CREATE TABLE IF NOT EXISTS agent_config (" +
                        "id BIGINT AUTO_INCREMENT PRIMARY KEY, " +
                        "name VARCHAR(100) NOT NULL, " +
                        "description VARCHAR(500), " +
                        "avatar VARCHAR(255) DEFAULT '🤖', " +
                        "system_prompt TEXT, " +
                        "tool_names TEXT, " +
                        "model_name VARCHAR(100) DEFAULT 'deepseek-v4-flash', " +
                        "thinking_mode VARCHAR(20) DEFAULT 'non-thinking', " +
                        "execution_mode VARCHAR(10) DEFAULT 'manual', " +
                        "work_dir VARCHAR(500), " +
                        "sort_order INT DEFAULT 0, " +
                        "enabled TINYINT DEFAULT 1, " +
                        "is_default TINYINT DEFAULT 0, " +
                        "is_builtin TINYINT DEFAULT 0, " +
                        "user_id BIGINT, " +
                        "created_at DATETIME NOT NULL, " +
                        "updated_at DATETIME NOT NULL, " +
                        "INDEX idx_user_id (user_id), " +
                        "INDEX idx_enabled (enabled), " +
                        "INDEX idx_sort (sort_order)" +
                        ")");
                log.info("创建agent_config表成功");
            } catch (Exception e) {
                log.debug("创建agent_config表失败，可能已存在: {}", e.getMessage());
            }
            // 初始化默认 Agent
            try {
                jdbcTemplate.update(
                        "INSERT IGNORE INTO agent_config (id, name, description, avatar, system_prompt, tool_names, model_name, thinking_mode, execution_mode, work_dir, sort_order, enabled, is_default, is_builtin, created_at, updated_at) " +
                        "VALUES (1, 'AI 助手', '默认的AI编程助手，拥有全部工具', '🤖', NULL, NULL, 'deepseek-v4-flash', 'non-thinking', 'manual', NULL, 1, 1, 1, 1, NOW(), NOW())");
                log.info("初始化默认Agent成功");
            } catch (Exception e) {
                log.debug("初始化默认Agent失败，可能已存在: {}", e.getMessage());
            }
            // 兼容旧数据：更新菜单名称和Agent名称
            try { jdbcTemplate.update("UPDATE sys_menu SET name = 'AI 助手' WHERE id = 4 AND name = '编码助手'"); } catch (Exception ignored) {}
            try { jdbcTemplate.update("UPDATE agent_config SET name = 'AI 助手' WHERE id = 1 AND is_builtin = 1 AND name = '编码助手'"); } catch (Exception ignored) {}

            log.debug("数据库表初始化完成");
        } catch (Exception e) {
            log.warn("数据库表初始化失败，但应用将继续启动。错误: {}", e.getMessage());
            log.debug("数据库初始化失败详情:", e);
        }
    }

    /**
     * 保存用户消息
     * @param conversationId 会话ID
     * @param content 消息内容
     * @param turnId 前端生成的 turnId（用于匹配回滚快照）
     */
    private void saveUserMessage(Long conversationId, String content, String turnId) {
        messagePersister.saveUserMessage(conversationId, content, turnId);
    }

    /**
     * 构建 latest_reminder，失败不影响用户消息保存（仅少一条元信息）。
     *
     * @param userTimeZone App 端 IANA 时区；为空回退系统时区
     * @param userLocale   App 端 locale；仅用于时区无法映射国家时兜底
     */
    private String buildLatestReminderSafely(String userTimeZone, String userLocale) {
        try {
            return latestReminderService.buildCurrent(userTimeZone, userLocale);
        } catch (Exception e) {
            log.warn("构建 latest_reminder 失败（不阻断用户消息保存）: {}", e.getMessage());
            return null;
        }
    }

    /**
     * 保存助手消息（包含思考过程和内容）
     * @param conversationId 会话ID
     * @param content 消息内容（将作为content字段存储）
     * @param reasoning 思考过程
     */
    private void saveAssistantMessage(Long conversationId, String content, String reasoning) {
        messagePersister.saveAssistantMessage(conversationId, content, reasoning);
    }

    /**
     * 保存工具调用消息
     * @param conversationId 会话ID
     * @param content 工具调用结果内容（将存储到reasoning字段）
     */
    private void saveToolMessage(Long conversationId, String content) {
        messagePersister.saveToolMessage(conversationId, content);
    }

    /**
     * 保存工具调用消息（带结构化状态）。
     *
     * <p>状态随消息落库，历史会话回放时前端优先读 {@code tool_status}，
     * 不再拿正文前缀猜成败。旧调用方走上面的两参重载，行为完全不变。</p>
     */
    private void saveToolMessage(Long conversationId, String content, String toolStatus, String toolErrorCode) {
        messagePersister.saveToolMessage(conversationId, content, toolStatus, toolErrorCode);
    }

    /**
     * 保存助手思考过程消息（只保存reasoning，content为null）
     * @param conversationId 会话ID
     * @param reasoning 思考过程
     * @param toolCalls 工具调用数据块（JSON格式），可选
     */
    private void saveAssistantReasoning(Long conversationId, String reasoning, String toolCalls) {
        messagePersister.saveAssistantReasoning(conversationId, reasoning, toolCalls);
    }


    /**
     * 保存会话消息到数据库
     *
     * @param conversationId 会话ID
     * @param role 消息角色
     * @param content 消息内容（存储到content字段），可以为null
     * @param reasoning 思考过程（存储到reasoning字段），可以为null
     * @param toolCalls 工具调用数据块（JSON格式，存储到tool_calls字段），可以为null
     */
    private void saveConversationMessage(Long conversationId, MessageRole role, String content, String reasoning, String toolCalls) {
        messagePersister.saveConversationMessage(conversationId, role, content, reasoning, toolCalls);
    }

    /**
     * 统一入口：把消息追加到内存列表，并<b>同步落库</b>（原子操作）。
     *
     * <p><b>为什么必须有这个入口</b>：DeepSeek 前缀缓存要求「本次请求是上次请求的真前缀」。
     * 只要有一条消息只进内存不落库，下一轮 {@code buildMessagesFromHistory} 从 DB 重建时
     * 该条就会消失，其后所有消息整体前移一位，从该位置起全部按未命中重新 prefill
     * （实测单次 miss 11.4 万 token，费用约为同轮正常请求的 29 倍）。</p>
     *
     * <p>把「add」与「persist」绑定为一次调用，从 API 层面杜绝「只 add 不落库」的中间态。
     * 确实不需要落库的场景（如 DB 重建拷贝、已由工具调用完成时落库的 assistant 副本）
     * 必须显式调用 {@link #appendExisting}，让每一处豁免都能在代码里被检索到。</p>
     *
     * @param messages      当前请求的消息列表
     * @param msg           待追加消息
     * @param persistAction 落库动作（<b>不可为 null</b>）
     */
    private void appendAndPersist(List<Map<String, Object>> messages,
                                  Map<String, Object> msg,
                                  Runnable persistAction) {
        if (msg == null) {
            return;
        }
        if (persistAction == null) {
            throw new IllegalArgumentException(
                    "appendAndPersist 必须提供落库动作；已在 DB 中的消息请改用 appendExisting");
        }
        try {
            persistAction.run();
        } catch (Exception e) {
            /*
             * 落库失败仍入内存：当轮请求必须可用（尤其 tool 结果缺失会直接导致 API 400），
             * 但跨轮必然断裂，因此按 ERROR 记录，便于第一时间发现并修复。
             */
            log.error("消息落库失败（当轮仍入内存，跨轮前缀可能断裂）: role={}, err={}",
                    msg.get("role"), e.getMessage());
        }
        messages.add(msg);
    }

    /**
     * 豁免入口：仅用于「该消息已经存在于 DB」的场景（历史重建拷贝、已落库的 assistant 内存副本）。
     *
     * <p>刻意不做成 {@code appendAndPersist} 的重载，而是单独命名：每一处豁免都能被
     * {@code appendExisting} 关键词检索出来，评审时逐条确认理由。</p>
     */
    private void appendExisting(List<Map<String, Object>> messages, Map<String, Object> msg) {
        if (msg != null) {
            messages.add(msg);
        }
    }

    /**
     * 把「最后一条 user 消息」的 content 同步回 DB（内存改写类操作的配套落库）。
     *
     * <p><b>为什么需要</b>：某些操作发生在用户消息<b>落库之后</b>却改写了它的内容——
     * 典型如 {@code FileVisionService#appendVisionWarnings} 把图片处理警告拼到 content 尾部。
     * 不回溯更新 DB，下一轮 {@code buildMessagesFromHistory} 重建出的 content 会短一段，
     * 前缀缓存从该条起整段失效。</p>
     *
     * <p>只处理 {@code String} 形态：一旦 content 已数组化（含图片块），纯文本回写会丢失块信息，
     * 因此直接跳过并告警。正常调用顺序（先 warning、后注入块）不会走到该分支。</p>
     *
     * @param messageId 被改写消息的 DB 主键；{@code null} 时跳过
     * @param messages  当前消息列表
     */
    private void syncLastUserContentToDb(Long messageId, List<Map<String, Object>> messages) {
        if (messageId == null || messages == null || messages.isEmpty()) {
            return;
        }
        for (int i = messages.size() - 1; i >= 0; i--) {
            Map<String, Object> msg = messages.get(i);
            if (!"user".equals(msg.get("role"))) {
                continue;
            }
            Object content = msg.get("content");
            if (!(content instanceof String text)) {
                log.warn("同步 user content 跳过：content 已数组化（含图片块），messageId={}", messageId);
                return;
            }
            try {
                messagePersister.updateUserMessageContent(messageId, text);
            } catch (Exception e) {
                log.error("user content 同步落库失败，将导致跨轮前缀断裂: messageId={}, err={}",
                        messageId, e.getMessage());
            }
            return;
        }
    }

    /**
     * 会话上下文，包含会话ID和API请求
     */
    private record ConversationContext(Long conversationId, Map<String, Object> apiRequest, List<String> toolNames, Long storageConversationId, String agentType, Long userId) {}

    /**
     * 准备会话上下文和API请求
     * @param request 聊天请求
     * @param stream 是否为流式请求
     * @return 会话上下文
     */
    private ConversationContext prepareConversationContext(ChatRequest request, boolean stream) {
        // 记录调用前的项目根目录，方法结束时（含异常路径）恢复原值，
        // 避免请求线程（Tomcat 线程池复用）上残留 ThreadLocal 值导致后续请求读到错误的 workDir
        String prevProjectRoot = ProjectRootContext.get();
        boolean hadPrevProjectRoot = ProjectRootContext.isSet();
        try {
            String userMessage = request.getMessage();
        Long sessionId = request.getSessionId();
        Long userId = request.getUserId();

        // 检查是否有自定义 Agent 配置
        Long agentConfigId = request.getAgentConfigId();
        
        String promptContent;
        List<String> toolNames;
        String agentType;
        String modelName;
        String thinkingMode;
        String executionMode;
        String workDir;
        Double temperature = null;

        // ★ 角色性格配置：从 Agent 配置读取（每个 Agent 独立）
        String characterProfile = null;

        if (agentConfigId != null) {
            // ===== 使用自定义 Agent 配置 =====
            AgentConfig agentConfig = agentConfigMapper.selectById(agentConfigId).orElse(null);
            if (agentConfig == null) {
                log.warn("Agent 配置不存在: agentConfigId={}, 回退到默认配置", agentConfigId);
                promptContent = PromptUtil.getPrompt("code_agent_prompt.txt");
                toolNames = deepSeekConfig.getToolGroups()
                        .getOrDefault("code_agent_prompt.txt", Collections.emptyList());
                agentType = "code_assistant";
                modelName = deepSeekConfig.getDefaultModel();
                thinkingMode = deepSeekConfig.getThinkingMode();
                executionMode = request.getExecutionMode() != null ? request.getExecutionMode() : "auto";
                workDir = ProjectRootContext.get();
                agentConfigId = null;
            } else {
                // 1. 系统提示词
                if (agentConfig.getSystemPrompt() != null && !agentConfig.getSystemPrompt().trim().isEmpty()) {
                    promptContent = agentConfig.getSystemPrompt();
                } else {
                    promptContent = PromptUtil.getPrompt("code_agent_prompt.txt");
                }
                
                // 2. 工具列表
                if (agentConfig.getToolNames() != null && !agentConfig.getToolNames().trim().isEmpty()) {
                    try {
                        toolNames = objectMapper.readValue(agentConfig.getToolNames(), List.class);
                    } catch (Exception e) {
                        log.warn("解析 Agent 工具列表失败, 使用全部工具: {}", e.getMessage());
                        toolNames = deepSeekConfig.getToolGroups()
                                .getOrDefault("code_agent_prompt.txt", Collections.emptyList());
                    }
                } else {
                    toolNames = deepSeekConfig.getToolGroups()
                            .getOrDefault("code_agent_prompt.txt", Collections.emptyList());
                }
                
                // 3. Agent 类型
                agentType = "agent_" + agentConfig.getId();
                
                // 4. 模型配置
                modelName = agentConfig.getModelName() != null ? agentConfig.getModelName() : deepSeekConfig.getDefaultModel();
                thinkingMode = agentConfig.getThinkingMode() != null ? agentConfig.getThinkingMode() : deepSeekConfig.getThinkingMode();
                
                // 5. 执行模式
                executionMode = agentConfig.getExecutionMode() != null ? agentConfig.getExecutionMode() : "auto";
                
                // 6. 采样温度
                Double agentTemperature = agentConfig.getTemperature();
                temperature = agentTemperature != null ? agentTemperature : DEFAULT_TEMPERATURE;
                
                // 7. 工作目录
                workDir = agentConfig.getWorkDir();
                if (workDir != null && !workDir.trim().isEmpty()) {
                    ProjectRootContext.set(workDir);
                } else {
                    workDir = ProjectRootContext.get();
                }
                // 8. 角色性格配置
                characterProfile = agentConfig.getCharacterProfile();
            }
        } else {
            // ===== 默认 Agent =====
            String promptFileName = request.getPromptFileName();
            if (promptFileName == null || promptFileName.trim().isEmpty()) {
                promptFileName = "code_agent_prompt.txt";
            }
            promptContent = PromptUtil.getPrompt(promptFileName);
            toolNames = deepSeekConfig.getToolGroups()
                    .getOrDefault(promptFileName, Collections.emptyList());
            agentType = contextBuilder.resolveAgentType(promptFileName);
            modelName = deepSeekConfig.getDefaultModel();
            thinkingMode = deepSeekConfig.getThinkingMode();
            executionMode = "auto";
            workDir = ProjectRootContext.get();
            temperature = DEFAULT_TEMPERATURE;
        }

        // ===== 运行时配置（前端传入）优先于 Agent 配置 =====
        if (request.getModel() != null && !request.getModel().isEmpty()) {
            modelName = request.getModel();
        }
        if (request.getThinkingMode() != null && !request.getThinkingMode().isEmpty()) {
            thinkingMode = request.getThinkingMode();
        }
        if (request.getExecutionMode() != null && !request.getExecutionMode().isEmpty()) {
            executionMode = request.getExecutionMode();
        }
        if (request.getTemperature() != null) {
            // 前端传入的 temperature 覆盖 Agent 配置
            temperature = request.getTemperature();
        }
        if (request.getProjectRoot() != null && !request.getProjectRoot().isEmpty()) {
            workDir = request.getProjectRoot();
            ProjectRootContext.set(workDir);
        }
        request.setModel(modelName);
        request.setThinkingMode(thinkingMode);
        request.setExecutionMode(executionMode);
        request.setTemperature(temperature);
        ToolContext.setTemperature(temperature);

        Long conversationId;
        Long storageConversationId;
        Conversation conversation = contextBuilder.getOrCreateConversation(sessionId, userMessage, userId, agentType, agentConfigId, workDir);
        conversationId = conversation.getId();
        storageConversationId = conversationId;

        // ===== 阶段 C：本轮注入内容先构建并落库（在用户消息之前） =====
        // 顺序：弯路预警 → 技能目录 → 执行模式 → 目录知识库 → 用户消息（附件提示 + 原文 + 图片引用占位）。
        // 注入块带 message_type 与 turn_id，重连/重试按「轮次 + 类型」幂等。
        String turnIdForInjections = request.getTurnId();

        // 1) 执行模式文本
        String execModeInjection = null;
        if (executionMode != null && !executionMode.isEmpty()) {
            execModeInjection = "manual".equals(executionMode)
                    ? "当前模式：手动。写入文件、修改文件、执行命令等受限操作会自动向用户请求授权。当需求模糊或需要用户决策时，调用 ask_clarification 工具询问用户。"
                    : "当前模式：自动。直接执行所有任务，无需征求用户同意。行为约束中要求「询问用户」的条款在当前模式下均不适用。";
        }

        // 2) 技能目录文本（构建提前；工具合并逻辑与原逻辑一致）
        String skillCatalogForTurn = null;
        List<String> filteredToolNamesForTurn = new ArrayList<>(normalizeToolNames(toolNames));
        if (userId != null) {
            try {
                List<Skill> activeSkillsForTurn = agentConfigId != null
                        ? skillService.listActiveByAgentConfigId(agentConfigId)
                        : skillService.listActiveSkills(userId, agentType);
                if (!activeSkillsForTurn.isEmpty()) {
                    for (Skill skill : activeSkillsForTurn) {
                        try {
                            List<String> skillTools = objectMapper.readValue(skill.getToolNames(), List.class);
                            for (String toolName : skillTools) {
                                if (toolNames.contains(toolName) && !filteredToolNamesForTurn.contains(toolName)) {
                                    filteredToolNamesForTurn.add(toolName);
                                }
                            }
                        } catch (Exception e) {
                            log.warn("解析技能 {} 的工具列表失败", skill.getId(), e);
                        }
                    }
                    skillCatalogForTurn = skillCatalogBuilder.buildCatalogSection(activeSkillsForTurn);
                }
            } catch (Exception e) {
                log.warn("提前构建技能目录失败（已跳过）: {}", e.getMessage());
            }
        }

        // 3) 附件提示文本 + 图片资产 ID
        List<Long> imageAssetIdsForTurn = new ArrayList<>();
        String attachSectionForTurn = buildAttachmentSectionForTurn(request, userId, imageAssetIdsForTurn);

        // 4) 项目说明书（AGENTS.md / CLAUDE.md）：人写的通用约定，排在自动维护的索引之前。
        //    判断依据是「这个会话的数据库里，上一份注入还在不在、内容变没变」：
        //      · 还在且一字不差  → 本轮不注入（也不落库，保持发送与 DB 严格同步）
        //      · 已被压缩覆盖 / 内容变了 / 从没注入过 → 注入全文并落库
        //    「注入」与「落库」必须严格同步：只注入不落库，下一轮从 DB 重建出的序列会与
        //    上一轮实际发送的序列分叉，前缀缓存从该点起全部失效（每轮都会新增一个分叉点）。
        String agentsSectionForTurn = projectContextProvider.buildAgentsSectionForTurn(
                ProjectRootContext.get(), latestVisibleAgentsContent(conversationId));

        // 5) 任务台账摘要：每轮现算，不做会话级快照。
        //    旧代码这里是「知识库快照」，目的是让拼接在 system 头部的代码地图在同一会话内
        //    逐字节恒定。改成按轮落库之后快照已无必要，对任务台账更是有害——
        //    它记的是进度，冻结成第一次的内容等于「模型永远停在开工那一刻」。
        String taskSectionForTurn = projectContextProvider.buildTaskLedgerSection(ProjectRootContext.get());

        // 6) 弯路预警（会话级缓存）
        String detourHintForTurn = buildDetourHintForTurn(conversationId, userMessage, ProjectRootContext.get());

        // 7) 按固定顺序落库：弯路预警 → 技能目录 → 执行模式 → 项目说明书 → 任务台账
        //    顺序决定这些段落落在历史里的相对位置；位置一乱，提示词缓存的稳定前缀就被打断，
        //    后续所有工具结果都要重新计费（本项目实测过一次，代价约 14 万字符）。非必要勿调整。
        // ★ 2026-12-01：真实 system 提示词必须先于注入块和用户消息落库。
        // 这样重建时按 DB id 顺序天然得到 system → inject_* → user，无需再重排；
        // 注入块保持独立消息与原位，模型看到的顺序与 DB 完全一致。
        if (!contextBuilder.hasRealSystemMessage(conversationId)) {
            String systemPromptToPersist = promptContent;
            if (characterProfile != null && !characterProfile.isEmpty() && !"{}".equals(characterProfile.trim())) {
                String charSection = CharacterPromptUtil.buildCharacterSection(characterProfile);
                if (charSection != null) {
                    systemPromptToPersist = systemPromptToPersist == null
                            ? charSection : systemPromptToPersist + charSection;
                }
            }
            if (systemPromptToPersist != null && !systemPromptToPersist.trim().isEmpty()) {
                messagePersister.saveConversationMessage(storageConversationId, MessageRole.SYSTEM,
                        systemPromptToPersist, null, null);
                log.debug("首次会话：真实系统提示词已先于注入块落库，长度={}", systemPromptToPersist.length());
            }
        }
        persistTurnInjection(conversationId, MessagePersister.TYPE_INJECT_DETOUR, detourHintForTurn, turnIdForInjections);
        persistTurnInjection(conversationId, MessagePersister.TYPE_INJECT_SKILL_CATALOG, skillCatalogForTurn, turnIdForInjections);
        persistTurnInjection(conversationId, MessagePersister.TYPE_INJECT_EXEC_MODE, execModeInjection, turnIdForInjections);
        persistTurnInjection(conversationId, MessagePersister.TYPE_INJECT_AGENTS, agentsSectionForTurn, turnIdForInjections);
        persistTurnInjection(conversationId, MessagePersister.TYPE_INJECT_TASK, taskSectionForTurn, turnIdForInjections);

        // 8) 图片引用占位（不保存图片二进制）
        String imageRefMark = buildImageRefMark(imageAssetIdsForTurn);

        // 9) 保存用户消息（附件提示开头 + 原文 + 图片引用占位）
        String userContentToSave = (attachSectionForTurn == null ? "" : attachSectionForTurn)
                + userMessage
                + (imageRefMark == null ? "" : imageRefMark);
        String latestReminder = buildLatestReminderSafely(
                request.getUserTimeZone(), request.getUserLocale());
        Long userMessageId = messagePersister.saveUserMessage(storageConversationId, userContentToSave,
                turnIdForInjections, latestReminder);

        // 9) 建立文件引用（当轮新上传 + 历史引用两类；校验 active 与归属，失败不影响发送主链路）
        if (userMessageId != null && request.getFileAssetIds() != null && !request.getFileAssetIds().isEmpty()) {
            try {
                fileAssetService.linkToMessage(request.getFileAssetIds(), userId, storageConversationId, userMessageId);
            } catch (Exception e) {
                log.warn("建立文件引用失败（不影响发送）: {}", e.getMessage());
            }
        }

        // 确定上下文模式：请求参数 > sys_config(context_mode) > 全局配置 > 默认（balanced）
        // 统一收敛到 ContextMode 枚举，避免各处字符串比较导致三档语义漂移
        ContextMode contextMode = ContextMode.tryParse(request.getContextMode());
        if (contextMode == null) {
            contextMode = ContextMode.tryParse(configService.getValue("context_mode"));
        }
        if (contextMode == null) {
            contextMode = deepSeekConfig.resolveContextMode();
        }

        /*
          ★ 2026-11-17（问题 1 / 2 同源修复）：构建历史消息必须带上本次真实 Provider。

          双参重载就是 buildMessagesFromHistory(id, mode, null)，providerCode=null 会导致：
            ① 上下文上限回退到全局 300000（而不是 huoshan 的覆盖值）→ 用户体感「300K 就压缩」；
            ② 压缩时 providerCode 为空 → 旧实现回退默认 Provider
               → Provider 列表里 deepseek 的 sortOrder 与 huoshan 相同且 id 更小，
                 摘要请求极可能发往 api.deepseek.com（扣的是官网余额，实测 1 元多 → 0.21 元）。

          这里与下方「LLM 选型」（request 显式指定 → Agent 绑定 providerCode → providerId）保持同一套
          优先级，只取 providerCode 本身、不额外创建 client。
          两者都拿不到时保持 null —— 此时 CompactionService 会直接跳过压缩，
          宁可不压，也绝不猜一个账户去花钱。
        */
        String entryProviderCode = request.getProviderCode();
        if (entryProviderCode == null || entryProviderCode.isEmpty()) {
            if (agentConfigId != null) {
                AgentConfig agentCfgForHistory = agentConfigMapper.selectById(agentConfigId).orElse(null);
                if (agentCfgForHistory != null) {
                    /*
                     * 与下方「LLM 选型」保持同一优先级：
                     * providerCode（且仍在启用列表中）优先；否则按 providerId 反查真实 Provider。
                     *
                     * 旧实现只读 providerCode，agent 仅配 providerId 时 entryProviderCode 为 null，
                     * 历史构建会回退到第一个 Provider —— 与真正发送用的 Provider 可能不是同一个。
                     * 这会让 latest_reminder 能力判断偏掉，也影响 Provider 级上下文上限/压缩选型。
                     */
                    String agentProviderCode = agentCfgForHistory.getProviderCode();
                    if (agentProviderCode != null && !agentProviderCode.isEmpty()
                            && llmClientManager.getProviderConfig(agentProviderCode) != null) {
                        entryProviderCode = agentProviderCode;
                    } else if (agentCfgForHistory.getProviderId() != null) {
                        LLMClient providerIdClient = llmClientManager
                                .resolveClientByProviderId(agentCfgForHistory.getProviderId());
                        if (providerIdClient != null) {
                            entryProviderCode = providerIdClient.getProviderCode();
                        }
                    }
                }
            }
        }

        // 构建历史消息（包括本次用户消息），按上下文模式决定 reasoning 剔除 / 工具结果摘要
        List<Map<String, Object>> historyMessages = contextBuilder.buildMessagesFromHistory(
                conversationId, contextMode, entryProviderCode);

        // 检查是否为首次会话（只认真实系统提示词；注入块也是 SYSTEM，不能算）
        boolean hasSystemMessage = contextBuilder.hasRealSystemMessage(conversationId);

        // 如果是首次会话且没有SYSTEM消息，添加系统提示词
        if (!hasSystemMessage) {
            String systemPrompt = promptContent;

            // 在首次会话时注入角色性格配置（追加到系统提示词末尾）
            if (characterProfile != null && !characterProfile.isEmpty() && !"{}".equals(characterProfile.trim())) {
                String charSection = CharacterPromptUtil.buildCharacterSection(characterProfile);
                if (charSection != null) {
                    if (systemPrompt == null) {
                        systemPrompt = charSection;
                    } else {
                        systemPrompt += charSection;
                    }
                    log.info("已注入角色性格配置");
                }
            }

            if (systemPrompt != null && !systemPrompt.trim().isEmpty()) {
                // 保存SYSTEM消息到数据库
                        messagePersister.saveConversationMessage(storageConversationId, MessageRole.SYSTEM, systemPrompt, null, null);

                // 将SYSTEM消息添加到历史消息列表的开头
                Map<String, Object> systemMessage = new HashMap<>();
                systemMessage.put("role", "system");
                systemMessage.put("content", systemPrompt);
                // 豁免：真实系统提示词已在上一行落库；这里是首轮内存列表的头部插入，
                // 用 add(0) 而非 appendAndPersist（它必须出现在最前，不走末尾追加语义）
                historyMessages.add(0, systemMessage);
                log.debug("已添加系统提示词到会话，内容长度: {}", systemPrompt.length());
            } else {
                log.warn("系统提示词为空或读取失败，跳过添加");
            }
        }

        /*
          ⚠️ 注意（2026-11-24）：本方法（handleChat 构建阶段）产出的 historyMessages
          <b>不会直接发给 LLM</b> —— 它只用于 token 估算；真正发请求的是
          executeSemiStreamingToolCycle，那边会从 DB 重新构建 messages 并自行注入。
          因此下面「执行模式 / compact / 技能目录 / 项目知识库 / 语言指令」这几段注入
          属于<b>估算口径的模拟</b>，不是实际发送内容（此前误以为它们已发送，
          导致模型长期收不到模式说明与知识库索引）。

          实际注入以 executeSemiStreamingToolCycle 内的「静态提示块」段为准：
            执行模式 → compact → 技能目录 → 知识库（全部拼第一条 system，顺序固定）
            语言指令 system add(0) 到头部；语言指令注入全部 user；附件提示到最后一条 user。
          两处若不一致，只会让 token 估算略有偏差，不影响最终发送。
         */
        // 执行模式已随本轮注入块落库，重建时直接从数据库读取，不再重复拼接。

        // 注入 compact 模式指令到系统提示词
        if (contextMode.shouldCompactToolResults()) {
            String compactInstruction = contextBuilder.buildCompactModeInstruction(conversationId);
            for (Map<String, Object> msg : historyMessages) {
                if ("system".equals(msg.get("role"))) {
                    String existing = (String) msg.get("content");
                    msg.put("content", existing + compactInstruction);
                    break;
                }
            }
        }

        // 技能目录已随本轮注入块落库，重建时直接从数据库读取，不再重复构建。
        // filteredToolNames 复用阶段 C 已合并技能工具后的结果。
        List<String> filteredToolNames = filteredToolNamesForTurn;

        // 附件提示已随用户消息落库，重建时直接从数据库读取，不再重复构建。
        // imageAssetIds 复用阶段 C 已收集的图片资产 ID，供后续图片块构建使用。
        List<Long> imageAssetIds = imageAssetIdsForTurn;

        // 目录知识库已随本轮注入块落库，重建时直接从数据库读取，不再重复拼接。

        // 语言强制指令已取消（模型成熟后会按用户语言习惯回复），不再注入。

        // ===== 解析 LLM Provider + Client =====
        // 优先级：前端动态 providerCode > Agent 配置 providerId > 第一个可用 Provider
        LLMClient llmClient = null;
        String requestProviderCode = request.getProviderCode();
        if (requestProviderCode != null && !requestProviderCode.isEmpty()) {
            llmClient = llmClientManager.resolveClientByCode(requestProviderCode);
        }
        if (llmClient == null && agentConfigId != null) {
            // Agent 绑定解析：providerCode（语义源，UI 每次切换都会写）优先于 providerId ——
            // 历史数据可能存在「code 已更新、id 残留旧值」的错位（v3 切 Provider 无效的根因），
            // code 命中失败再回退 providerId，最后兜底第一个可用 Provider
            AgentConfig agentCfg = agentConfigMapper.selectById(agentConfigId).orElse(null);
            if (agentCfg != null) {
                String agentProviderCode = agentCfg.getProviderCode();
                // getProviderConfig 只含已启用的 Provider：停用/已删除的 code 不命中，回退 providerId
                if (agentProviderCode != null && !agentProviderCode.isEmpty()
                        && llmClientManager.getProviderConfig(agentProviderCode) != null) {
                    llmClient = llmClientManager.resolveClientByCode(agentProviderCode);
                }
                if (llmClient == null) {
                    llmClient = llmClientManager.resolveClientByProviderId(agentCfg.getProviderId());
                }
            }
        }
        if (llmClient == null) {
            llmClient = llmClientManager.getFirstClient();
        }
        if (llmClient == null) {
            log.error("没有可用的 LLM Provider，请检查 LLM 管理页面配置");
            throw new RuntimeException("没有可用的 LLM Provider，请先在 LLM管理 页面配置一个 Provider");
        }
        log.debug("使用 LLM Provider: [{}], providerCode={}, agentConfigId={}",
                llmClient.getProviderCode(), requestProviderCode, agentConfigId);

        // 双保险：ContextBuilder 已按 Provider 能力决定是否合成 latest_reminder；
        // 这里再按适配器能力清洗一次，防止任何路径把不支持的角色带进请求体。
        historyMessages = llmClient.prepareMessages(historyMessages);

        // ===== 解析最终模型/温度/思考模式（Agent配置 → 前端运行时覆盖 → Provider默认值）=====
        String effectiveModel = request.getModel();
        if (effectiveModel == null || effectiveModel.isEmpty()) {
            effectiveModel = llmClientManager.getDefaultModel(llmClient.getProviderCode());
        }
        Double effectiveTemperature = request.getTemperature();
        if (effectiveTemperature == null) {
            effectiveTemperature = temperature;  // 由上方 Agent 配置或默认值决定
        }
        String effectiveThinkingMode = request.getThinkingMode();
        if (effectiveThinkingMode == null || effectiveThinkingMode.isEmpty()) {
            effectiveThinkingMode = thinkingMode;  // 由上方 Agent 配置或默认值决定
        }

        // ===== M3：图像理解注入（file 内容块）=====
        // 顺序铁律：必须在所有字符串注入（技能/附件提示/语言指令）之后、buildRequestBody 之前执行——
        // 上述注入均以 (String) msg.get("content") 强转拼接，数组化后再调用会 ClassCastException。
        // 模型防线：带图但模型不支持 vision → 明确报错（指引切换模型；M4 前端拦截的兜底）。
        // M7：仅对"图片类"资产构建（imageAssetIds 已在上方按 mime 分流；纯文档不触发 vision 检查）
        List<Map<String, Object>> visionBlocks = List.of();
        if (!imageAssetIds.isEmpty()) {
            String visionProviderCode = llmClient.getProviderCode();
            /*
              ⚠️ T12 修复的真实 BUG：判定键必须用「模板」而不是「编码」。

              视觉规则是按平台名注册的（deepseek / volcengine,ark,doubao / qwen,dashscope,tongyi …），
              但用户可以自起 code —— 典型例子：火山方舟配成 code=huoshan、template=volcengine。

              旧实现传 providerCode 作判定键：
                findVisionRule("huoshan") → 精确不中、前缀也不中（没有别名以 huoshan 开头）
                → 返回 null → 落到 defaultAllowVision=true → 判定「支持」→ 放行
              结果：deepseek-v4-pro / v4-flash（纯文本）下用户发图，后端不拦截，
              图片被静默丢弃 —— 正是最难排查的那类失败。

              因此改为「模板优先、编码兜底、双键取严」：
                ① 取该 Provider 的 requestTemplate（平台真相源）作主判定键；
                ② 拿不到模板时才用 code；
                ③ 两个键都判一次，任一判为不支持即拦截（宁可多拦一次并提示换模型，
                   也不要让图片被无声丢弃）。
             */
            String visionTemplate = resolveVisionTemplateKey(visionProviderCode);
            boolean supportedByTemplate = FileVisionService.supportsVisionModel(visionTemplate, effectiveModel);
            boolean supportedByCode = visionProviderCode == null || visionProviderCode.isBlank()
                    || FileVisionService.supportsVisionModel(visionProviderCode, effectiveModel);
            if (!supportedByTemplate || !supportedByCode) {
                throw new IllegalStateException("当前模型（" + effectiveModel
                        + "）不支持图像理解，请切换至支持视觉的模型（如 deepseek-flash）后再发送图片");
            }
            try {
                FileVisionService.FileBlocksResult visionResult =
                        fileVisionService.buildFileBlocks(imageAssetIds, userId, visionProviderCode);
                if (!visionResult.warnings().isEmpty()) {
                    FileVisionService.appendVisionWarnings(historyMessages, visionResult.warnings());
                    /*
                     * ★ 必须同步落库（2026-12-01）：appendVisionWarnings 是「改写已落库的 user 消息」——
                     *   把警告文本拼到最后一条 user 的 content 尾部。只改内存不更新 DB，
                     *   下一轮 buildMessagesFromHistory 重建出的 content 会短一段，
                     *   前缀缓存从该条起整段失效。
                     */
                    syncLastUserContentToDb(userMessageId, historyMessages);
                }
                if (!visionResult.blocks().isEmpty()) {
                    FileVisionService.injectBlocksIntoLastUserMessage(historyMessages, visionResult.blocks());
                    visionBlocks = visionResult.blocks();
                }
            } catch (Exception e) {
                log.warn("图像块构建失败（不影响发送）: {}", e.getMessage());
            }
        }

        // ===== 构建工具列表（提前构建，供 buildRequestBody 使用）=====
        JsonNode toolDefinitions = toolExecutor.buildToolDefinitions(filteredToolNames);
        List<Map<String, Object>> toolsList = null;
        if (toolDefinitions != null && toolDefinitions.size() > 0) {
            toolsList = objectMapper.convertValue(
                toolDefinitions,
                objectMapper.getTypeFactory().constructCollectionType(List.class, Map.class)
            );
        }

        // ===== 统一上下文守卫：这里只「判断」，真正的压缩推迟到 Flux 首事件之后（2026-11-23）=====
        //
        //  为什么不在 prepare 阶段直接压：压缩是同步阻塞（分批压缩可能几十秒），
        //  而 SSE 流此时还没建立 —— 用户点发送后只会看到长时间「连接中」，以为卡死。
        //  现在把「是否需要压缩」在这里算好（口径 = system + 最新摘要 + 水位线之后的对话 +
        //  全部注入 + tools，与真正发出的请求体同源），真正的压缩放到 doStreamChat 的
        //  Flux 首部：先推一条「正在整理上下文」事件，再做压缩，用户至少知道机器人在干活。
        //
        //  旧实现在 ContextBuilder 构建阶段判断压缩（注入尚未发生、也看不到 tools 定义），
        //  口径系统性偏低 6 万 token 以上，导致「压缩器认为没超、真正请求却超限」；
        //  一旦估算虚高，又会在压缩后仍判超限、反复压缩改前缀。
        // ★ 双口径取 max（2026-11-25 会话 612 事故修复）
        //   applyRatio 依赖在线校准比率，比率一旦失真会系统性低估：实测该会话发送前估算 115,847、
        //   真实 1,229,069（差 10.6 倍），守卫因此从头到尾都认为「才 11 万 token，远没到 85%」，
        //   压缩永不触发，上下文一路涨到 1,048,576 上限后返回 400。
        //   字符口径（messages+tools 字符数 × 0.425）不依赖比率，实测与真实 prompt_tokens 完全吻合，
        //   作为下界兜住这类失真 —— 宁可多压一次，也绝不能让请求撞窗口。
        String guardProviderCode = llmClient.getProviderCode();
        int preRequestEstimatedTokens = Math.max(
                TokenEstimator.applyRatio(
                        TokenEstimator.estimateTotalRaw(historyMessages, toolsList), guardProviderCode),
                TokenEstimator.estimateTotalByChars(historyMessages, toolsList));
        boolean contextGuardNeeded = isContextGuardNeeded(
                storageConversationId, preRequestEstimatedTokens, guardProviderCode);

        // ===== 使用 LLMClient 构建标准请求体（模型/消息/温度/思考/工具）=====
        Map<String, Object> apiRequest = new HashMap<>(llmClient.buildRequestBody(
                historyMessages,
                effectiveModel,
                effectiveTemperature,
                effectiveThinkingMode,
                stream,
                toolsList
        ));

        // 记录发送前的校准后估算值（与真正请求体同口径）：响应回来后用于在线校准。
        // 工具循环会按每轮迭代覆盖它，两者口径一致（都含 tools）。
        apiRequest.put("_estimatedPromptTokens", preRequestEstimatedTokens);
        // latest_reminder 的 App 端定位信息：工具循环里中途补充需求时复用（_ 前缀不会发给 API）
        apiRequest.put("_userTimeZone", request.getUserTimeZone());
        apiRequest.put("_userLocale", request.getUserLocale());
        // 是否需要「请求前上下文整理」：prepare 阶段只判断，真正压缩在 Flux 首部执行
        // （这样能先给前端推一条「正在整理上下文」事件，避免长时间无反馈）。
        apiRequest.put("_guardNeeded", contextGuardNeeded);
        // tools 的 raw 估算缓存：异步预压缩也要按「messages + tools」口径判断，
        // 存下来避免它再对十几万字符的工具 schema 重复分词。
        apiRequest.put("_toolsRawTokens", TokenEstimator.estimateToolsRaw(toolsList));

        // ===== 存储 LLMClient 引用（后续流式/阻塞调用时使用）=====
        apiRequest.put("_llmClient", llmClient);

        // 保存项目根目录到 API 请求中（不在发送给 API 的字段中，仅内部使用）
        String projectRoot = request.getProjectRoot();
        if (projectRoot != null && !projectRoot.isEmpty()) {
            apiRequest.put("_projectRoot", projectRoot);
        }

        // 保存执行模式到 API 请求中（内部使用，供工具执行时检查权限）
        if (executionMode != null && !executionMode.isEmpty()) {
            apiRequest.put("_executionMode", executionMode);
        }
        // 保存用户 ID 和助手类型到 API 请求中（内部使用，供技能工具获取上下文）
        if (userId != null) {
            apiRequest.put("_userId", userId);
        }
        if (agentType != null) {
            apiRequest.put("_agentType", agentType);
        }
        if (agentConfigId != null) {
            apiRequest.put("_agentConfigId", agentConfigId);
        }
        // 保存 turnId 到 API 请求中（内部使用，供快照创建时关联消息）
        String turnId = request.getTurnId();
        if (turnId != null && !turnId.isEmpty()) {
            apiRequest.put("_turnId", turnId);
        }
        // M3：保存图像块到 API 请求中（内部使用，供工具循环重建消息时复用；防重复 IO/编码）
        if (!visionBlocks.isEmpty()) {
            apiRequest.put("_imageBlocks", visionBlocks);
        }
        // 保存上下文模式到 API 请求中（内部使用，供工具循环复用）
        apiRequest.put("_contextMode", contextMode.getValue());

        // ★ 修复（P0 工具授权）：将「最终允许的工具集」存入隐藏字段，供工具执行前的授权白名单校验使用
        //   （修复后技能工具必须 ⊆ 授权列表，因此该集合等效于 Agent 授权列表 tool_names）
        apiRequest.put("_allowedToolNames", new ArrayList<>(filteredToolNames));

        log.debug("调用 LLM API{}接口，Provider=[{}], 会话ID: {}, 模型: {}, 消息长度: {}, 用户ID: {}",
                stream ? "流式" : "非流式", llmClient.getProviderCode(),
                conversationId, effectiveModel, userMessage.length(), userId);

            return new ConversationContext(conversationId, apiRequest, toolNames, storageConversationId, agentType, userId);
        } finally {
            // 恢复调用前的项目根目录（无论正常返回还是中间抛异常，都清理 ThreadLocal，避免线程池复用残留）
            if (hadPrevProjectRoot) {
                ProjectRootContext.set(prevProjectRoot);
            } else {
                ProjectRootContext.clear();
            }
        }
    }

    /**
     * 是否需要执行上下文整理（只做判断，不压缩）。
     *
     * <p>判断依据与 {@link #enforceContextGuard} 完全一致：估算值（含 tools）越过
     * {@code compaction.compact-threshold}，且不处于压缩冷却/熔断期。
     * 拿到 {@code true} 后，调用方可以先向用户推一条「正在整理上下文」事件，
     * 再在 Flux 首部执行真正的压缩。</p>
     *
     * @param conversationId  会话 ID
     * @param estimatedTokens 已按「messages + tools」口径校准的估算值
     * @param providerCode    Provider 编码（决定上下文上限）
     * @return true = 本次请求前需要压缩
     */
    private boolean isContextGuardNeeded(Long conversationId, int estimatedTokens, String providerCode) {
        if (!deepSeekConfig.getCompaction().isEnabled()) {
            return false;
        }
        int maxTokens = deepSeekConfig.resolveMaxContextTokens(providerCode);
        if (estimatedTokens <= maxTokens * deepSeekConfig.getCompaction().getCompactThreshold()) {
            return false;
        }
        // 冷却/熔断期内不会真正压缩，也就不必发「整理中」事件（避免误导用户）
        return !compactionService.isRecentlyCompacted(conversationId);
    }

    /**
     * 请求前统一上下文守卫（2026-11-23）。
     *
     * <p><b>为什么必须统一</b>：上下文压缩的长度判断必须按<b>真正要发送的请求体</b>统计，
     * 即 {@code system 提示词 + 最新压缩摘要 + 水位线之后的对话 + 技能/经验/附件/知识库注入 + tools 定义}。
     * 旧实现在 {@link ContextBuilder#buildMessagesFromHistory} 构建阶段判断：那时所有动态注入还没发生，
     * 也看不到 tools（本项目 20~31 个工具的 schema 恒占约 6 万 token）—— 口径系统性偏低，
     * 于是出现「压缩器认为没超、工具循环守卫却判定超限」的错位；估算一旦偏反方向，
     * 又会在压缩后仍判超限、反复压缩改前缀，用户感知就是「上下文被打乱、反复失忆」。</p>
     *
     * <p><b>为什么只压一次</b>：压缩必然改变前缀（一次全量未命中）。守卫只在越过阈值时压一次，
     * 压缩后按同一口径重估并打日志；若仍超限（保护带或注入本身过大）不再重复压缩，
     * 交由 {@link CompactionService} 的最小收益闸门与失败熔断兜底。</p>
     *
     * @param conversationId 会话 ID（存库标识）
     * @param messages       即将发送的消息列表（压缩成功会被原地改写为「摘要 + 其后消息」）
     * @param toolsList      即将发送的 tools 定义（作为「压不掉也删不得」的地板计入总量）
     * @param providerCode   Provider 编码（决定上下文上限与校准比率）
     * @return 与真实请求体同口径的校准后 token 估算
     */
    private int enforceContextGuard(Long conversationId,
                                    List<Map<String, Object>> messages,
                                    List<Map<String, Object>> toolsList,
                                    String providerCode) {
        int maxTokens = deepSeekConfig.resolveMaxContextTokens(providerCode);
        int rawTokens = TokenEstimator.estimateTotalRaw(messages, toolsList);
        // 双口径取 max（2026-11-25）：校准比率失真时（实测低估 10.6 倍）由字符口径兜底，
        // 否则守卫会把 122.9 万真实 token 看成 11.6 万，永远不触发压缩。
        int estimatedTokens = Math.max(
                TokenEstimator.applyRatio(rawTokens, providerCode),
                TokenEstimator.estimateTotalByChars(messages, toolsList));

        boolean enabled = deepSeekConfig.getCompaction().isEnabled();
        double compactThreshold = deepSeekConfig.getCompaction().getCompactThreshold();
        if (!enabled || estimatedTokens <= maxTokens * compactThreshold) {
            return estimatedTokens;
        }

        // 冷却/熔断期内跳过：压缩刚改过前缀，再压会把前缀反复推翻；连续失败时也不该反复白等超时。
        if (compactionService.isRecentlyCompacted(conversationId)) {
            log.debug("请求前守卫：上下文已超阈值但处于压缩冷却/熔断期，本轮跳过。估算 {} tokens, 上限 {}",
                    estimatedTokens, maxTokens);
            return estimatedTokens;
        }

        log.info("请求前守卫触发：估算 {} tokens（raw={}，含 tools 与全部注入）> 上限 {} × {}，执行压缩：conversationId={}",
                estimatedTokens, rawTokens, maxTokens, compactThreshold, conversationId);
        int afterCompact = compactionService.compact(conversationId, messages, providerCode);
        if (afterCompact > 0) {
            // compact 返回的是「不含 tools」的 messages 估算，这里按含 tools 口径重算，
            // 保证 _estimatedPromptTokens 与真正发送的请求体同源（否则校准会引入系统性偏差）。
            rawTokens = TokenEstimator.estimateTotalRaw(messages, toolsList);
            estimatedTokens = Math.max(
                    TokenEstimator.applyRatio(rawTokens, providerCode),
                    TokenEstimator.estimateTotalByChars(messages, toolsList));
            log.info("请求前守卫压缩完成：压缩服务返回 {} tokens（不含 tools），重估含 tools={} tokens（raw={}）",
                    afterCompact, estimatedTokens, rawTokens);
        } else {
            log.warn("请求前守卫：压缩未执行或失败（数据库零变更），按现有上下文继续请求。估算 {} tokens",
                    estimatedTokens);
        }
        if (estimatedTokens > maxTokens * compactThreshold) {
            log.warn("请求前守卫：压缩后仍超阈值（保护带或注入内容过大），不再重复压缩。估算 {} tokens, 上限 {}。"
                            + "若频繁出现：说明最近 {} 轮对话本身已接近模型窗口 —— 应更换上下文更大的模型/Provider，"
                            + "或减少单轮工具输出，而不是继续压缩（保护带是设计边界，不参与压缩）",
                    estimatedTokens, maxTokens, deepSeekConfig.getCompaction().getProtectRounds());
        }
        return estimatedTokens;
    }

    /**
     * 在 Flux 首部执行真正的上下文压缩（可阻塞，调用方必须放到 boundedElastic 线程）。
     *
     * <p><b>为什么单独拆出来（2026-11-23）</b>：压缩可能调用多次 LLM（分批），耗时几十秒。
     * 放在 SSE 首部且用 {@code subscribeOn(boundedElastic)} 执行，可以做到「先推一条
     * 整理中事件，再阻塞压缩」——既让用户看到反馈，又不占用 reactor 调度线程
     * （否则会拖慢同进程其他会话的 SSE 输出）。</p>
     *
     * <p>压缩成功后 {@code replaceInMemory} 会原地改写 {@code apiRequest.messages}
     * （与 {@code buildRequestBody} 传入的是同一个 List），因此无需重新构建请求体；
     * 但压缩可能切断 assistant(tool_calls) 与 tool 的配对，必须再净化一次。</p>
     *
     * @param context prepare 阶段返回的会话上下文
     */
    @SuppressWarnings("unchecked")
    private void applyDeferredContextGuard(ConversationContext context) {
        try {
            Map<String, Object> apiRequest = context.apiRequest();
            List<Map<String, Object>> messages = (List<Map<String, Object>>) apiRequest.get("messages");
            List<Map<String, Object>> toolsList = (List<Map<String, Object>>) apiRequest.get("tools");
            String providerCode = resolveProviderCode(apiRequest);

            int estimated = enforceContextGuard(
                    context.storageConversationId(), messages, toolsList, providerCode);
            apiRequest.put("_estimatedPromptTokens", estimated);
            apiRequest.put("_toolsRawTokens", TokenEstimator.estimateToolsRaw(toolsList));

            // 压缩会切断 assistant(tool_calls) 与 tool 消息的配对，发送前统一净化（幂等）
            ToolCallSequenceSanitizer.sanitize(messages);
        } catch (Exception e) {
            // 压缩是「优化」不是「必需」：失败就按原上下文继续，错误留给后续 API 校验暴露
            log.warn("上下文整理失败（已忽略，按原上下文继续请求）: {}", e.getMessage());
        }
    }

    /**
     * 带心跳的上下文整理流（2026-11-23）。
     *
     * <p>结构：{@code Flux.merge(压缩本体, 心跳)}。</p>
     * <ul>
     *   <li><b>压缩本体</b>：{@code Mono.fromRunnable} + {@code subscribeOn(boundedElastic)}，
     *       阻塞执行但不占用 reactor 线程；完成（含异常/取消）时通过 {@code Sinks.Empty} 发信号。</li>
     *   <li><b>心跳</b>：{@code Flux.interval(15s)} 每 15 秒推一条 reasoning 事件，
     *       {@code takeUntilOther(完成信号)} 保证压缩一结束就停止，不会泄漏定时器。</li>
     * </ul>
     *
     * <p>压缩通常在 15 秒内完成，此时心跳一条都不会发出（interval 首次触发在 15 秒），
     * 只有在真正长耗时的分批压缩时才会保活。</p>
     *
     * @param context 会话上下文（压缩会原地改写其中的 messages）
     * @return 只包含心跳事件的事件流（无心跳时为空流）
     */
    private Flux<String> buildGuardWorkWithHeartbeat(ConversationContext context) {
        // 压缩完成信号：正常/异常/取消都会触发，保证心跳一定能停
        Sinks.Empty<Void> finished = Sinks.empty();

        Long conversationId = context.conversationId();

        // 起始状态：用独立事件类型下发（前端「覆盖」显示），不再走 reasoning 累加通道
        Flux<String> start = Flux.just(createCompactionStatusEvent(
                conversationId, "running", 0, "正在整理历史上下文…"));

        // 压缩本体：阻塞操作放到 boundedElastic，避免占住 reactor 调度线程
        Flux<String> work = Mono.fromRunnable(() -> applyDeferredContextGuard(context))
                .subscribeOn(Schedulers.boundedElastic())
                .thenMany(Flux.<String>empty())
                .doFinally(signal -> finished.tryEmitEmpty());

        // 心跳：每 15 秒一条「最新状态」（elapsedSec 递增）；前端同类型事件覆盖上一条，绝不累加
        Flux<String> heartbeat = Flux.interval(GUARD_HEARTBEAT_INTERVAL)
                .map(seq -> {
                    // 带上「第 i/N 批」：用户能把「在动」与「卡死」区分开
                    CompactionService.CompactionRuntimeStatus rt = compactionService.getRuntimeStatus(conversationId);
                    return createCompactionStatusEvent(
                            conversationId, "running",
                            (int) ((seq + 1) * GUARD_HEARTBEAT_INTERVAL.toSeconds()),
                            "仍在整理历史上下文…",
                            rt.batch(), rt.totalBatches());
                })
                .takeUntilOther(finished.asMono());

        // 结束状态：无论成功/失败都发 done（applyDeferredContextGuard 内部已吞异常，按原上下文继续）
        Flux<String> done = finished.asMono().thenMany(Flux.just(
                createCompactionStatusEvent(conversationId, "done", 0, "上下文整理完成")));

        return Flux.concat(start, Flux.merge(work, heartbeat), done);
    }

    @Override
    /**
     * 流式聊天接口
     * @param request 聊天请求
     * @return 流式响应Flux
     */
    public Flux<String> streamChat(ChatRequest request) {
        return doStreamChat(request, null, null, null);
    }

    /**
     * 内部委托执行（Phase 19 智能体互调专用）：以指定 Agent 配置执行/续跑任务，
     * 信任链校验已由 AgentInvokeService 完成；信任上下文仅存于本次 JVM 调用链，
     * HTTP 入口不可达（Controller 只暴露 streamChat），外部无法伪造免授权调用。
     *
     * @param request            聊天请求（sessionId/agentConfigId 等与 streamChat 一致）
     * @param callerAgentConfigId 调用方智能体（A）配置 ID，非 null 即视为内部委托
     * @param callerConversationId 调用方（A）会话 ID（审计/溯源用，可空）
     * @param trustChain         信任链（途经 agentConfigId），供审计与环检测
     */
    @Override
    public Flux<String> streamChatInternal(ChatRequest request, Long callerAgentConfigId,
                                           Long callerConversationId, List<Long> trustChain) {
        return doStreamChat(request, callerAgentConfigId, callerConversationId, trustChain);
    }

    /**
     * 流式聊天核心实现
     */
    private Flux<String> doStreamChat(ChatRequest request, Long callerAgentConfigId,
                                      Long callerConversationId, List<Long> trustChain) {
        ConversationContext context = prepareConversationContext(request, true);
        Long conversationId = context.conversationId();
        Long storageConversationId = context.storageConversationId();
        Map<String, Object> apiRequest = context.apiRequest();

        // 本次任务的迭代预算（可选）：agent_invoke 续跑时由调用方 A 显式指定；为空沿用服务端默认
        if (request.getMaxIterations() != null && request.getMaxIterations() > 0) {
            apiRequest.put("_maxIterations", request.getMaxIterations());
        }
        // 无人值守标记与权限档位（2026-12-08，定时任务专用）：
        // _unattended → 轮次上限不弹确认框；_permissionLevel → 工具执行层按档位放行/拒绝
        if (Boolean.TRUE.equals(request.getUnattended())) {
            apiRequest.put("_unattended", Boolean.TRUE);
        }
        if (request.getPermissionLevel() != null && !request.getPermissionLevel().isBlank()) {
            apiRequest.put("_permissionLevel", request.getPermissionLevel());
        }

        // Phase 19：内部委托信任上下文（仅本私有方法经 streamChatInternal 注入，streamChat 恒为 null）
        if (callerAgentConfigId != null) {
            apiRequest.put("_internalTrust", Boolean.TRUE);
            apiRequest.put("_callerAgentConfigId", callerAgentConfigId);
            if (callerConversationId != null) {
                apiRequest.put("_callerConversationId", callerConversationId);
            }
            apiRequest.put("_trustChain", trustChain != null ? trustChain : List.of());
            log.info("内部委托执行（智能体互调）: callerAgentConfigId={}, callerConversationId={}, "
                            + "targetConversationId={}, trustChain={}",
                    callerAgentConfigId, callerConversationId, conversationId, trustChain);
        }

        // 检查是否有工具定义，使用提示词中指定的工具组
        JsonNode toolDefinitions = toolExecutor.buildToolDefinitions(context.toolNames());
        boolean hasTools = toolDefinitions != null && toolDefinitions.size() > 0;

        // send sessionId event so frontend gets the real conversation ID
        String sessionEventStr = "{\"sessionId\":" + conversationId + "}";
        Flux<String> sessionEvent = Flux.just(sessionEventStr);

        /*
          ===== 上下文整理前置流（2026-11-23）=====

          为什么压缩放在这里：prepare 阶段压缩时 SSE 还没建立，用户点发送后只能干等
          几十秒（分批压缩可能多次 LLM 往返），体感是「卡死」。现在改成：
            ① sessionId 事件先发（前端立刻拿到会话 ID）
            ② 若需要整理，先推「正在整理上下文…」事件（用户看到明确反馈）
            ③ 在 boundedElastic 线程执行真正的压缩（不占用 reactor 线程）
            ④ 再进入真正的请求流（压缩后的 messages 已原地生效）

          压缩是否发生由 prepare 阶段算好的 _guardNeeded 决定（口径含 tools 与全部注入）。
         */
        boolean guardNeeded = Boolean.TRUE.equals(apiRequest.get("_guardNeeded"));
        Flux<String> guardPrelude = guardNeeded
                // 压缩本体 + 起始/每 15 秒状态事件（长压缩时防止 SSE 被网关按空闲连接断开）
                ? buildGuardWorkWithHeartbeat(context)
                : Flux.<String>empty();

        if (hasTools) {
            // 取消同一会话中正在运行的后台任务（避免同一会话并发多个工具循环互相干扰）
            // ★ 取消与启动整体放进 defer：必须等「整理前置流」完成后再开始新任务，
            //   否则新任务会先在旧上下文上跑起来（压缩落库后它重建历史才会应用新水位线）。
            return Flux.concat(sessionEvent, guardPrelude, Flux.defer(() -> {
                cancelRunningTask(conversationId);
                return startBackgroundTask(conversationId, storageConversationId, apiRequest);
            }).subscribeOn(Schedulers.boundedElastic()));
        } else {
            // 没有工具定义，使用原有流式逻辑
            // 收集响应内容，用于保存助手消息
            StringBuilder responseBuilder = new StringBuilder();

            // ★ 提前提取 providerCode（lambda 闭包中可直接引用 final/effectively-final 变量）
            LLMClient ctxClient = (LLMClient) apiRequest.get("_llmClient");
            final String providerCode = ctxClient != null ? ctxClient.getProviderCode() : null;

            // 创建主Flux处理API响应（移除内部字段后发送）
            Map<String, Object> requestBody = new HashMap<>(apiRequest);
            requestBody.keySet().removeIf(k -> k.startsWith("_"));
            stripInternalMessageFields(requestBody);
            // ★ 请求出口统一净化：把「工具已下发但结果缺失」的历史脏序列修复为合法序列，
            //   避免一次中断导致该会话之后的所有请求都 400（详见 ToolCallSequenceSanitizer）
            ToolCallSequenceSanitizer.sanitizeRequestBody(requestBody);
            // ★ reasoning_content 兜底：assistant 消息缺该字段会被 DeepSeek 直接 400
            //   （即使请求关闭了思考，服务端仍按 thinking 模型协议校验）。
            //   净化只修序列、不补字段；主链路不走 AbstractLLMClient#buildRequestBody，故此处显式补齐。
            Map<String, Object> preparedBody = ctxClient != null
                    ? ctxClient.ensureReasoningContent(requestBody)
                    : requestBody;
            // 使用当前 Provider 的 WebClient（替换原来的 this.webClient）
            WebClient activeWebClient = ctxClient != null ? ctxClient.getWebClient() : webClient;
            // ===== 成本可观测：无工具路径同样采集 usage =====
            // 历史实现只给「工具循环」记账，纯聊天（未下发工具）完全不落库 —— 结果就是
            // 短对话在成本看板上是 0，用户以为免费。这里补齐同一套采集口径。
            java.util.concurrent.atomic.AtomicReference<TokenUsageParser.UsageSnapshot> chatUsageRef =
                    new java.util.concurrent.atomic.AtomicReference<>();
            /** 本轮是否发生过错误：onErrorResume 会把错误转成正常完成，doFinally 需要额外区分 */
            final AtomicBoolean chatErrorOccurred = new AtomicBoolean(false);
            final String chatUsageProtocol = ctxClient != null
                    ? ctxClient.getUsageProtocol() : TokenUsageParser.PROTOCOL_OPENAI;
            final String chatUsageModel = (String) apiRequest.get("model");
            // 峰谷计价：记录「请求发起时刻」（落库发生在 doFinally，可能已跨过 12:00/18:00 的峰谷边界，
            // 而 Provider 按发起时刻计费；跨边界时用落库时刻会算成另一档价）
            final java.time.ZonedDateTime chatRequestStartedAt = java.time.ZonedDateTime.now();
            WebClient.RequestBodySpec chatRequestSpec = activeWebClient.post()
                    .uri(ctxClient != null ? ctxClient.getChatEndpoint() : "/v1/chat/completions")
                    .contentType(MediaType.APPLICATION_JSON);
            // Provider 必需头（如 Anthropic 的 anthropic-version），直连发送不会自动带上
            if (ctxClient != null) {
                ctxClient.getRequestHeaders().forEach(chatRequestSpec::header);
            }
            // guardPrelude 先执行（含「整理中」事件 + 压缩），再订阅 WebClient 请求体流。
            // WebClient 链是懒的（订阅时才真正发请求），所以这里不需要额外 defer；
            // 压缩后 replaceInMemory 原地改写的正是 preparedBody.messages 引用的同一个 List。
            // ★ 纯聊天路径同样要监控前缀：必须等压缩完成后才取消息，否则读到的是压缩前的旧内容
            Flux<String> guardPreludeWithCheck = guardPrelude.doOnComplete(() ->
                    contextFingerprint.checkMessages(conversationId, (String) apiRequest.get("_turnId"), 0,
                            preparedBody.get("messages"), (String) apiRequest.get("_contextMode")));
            return Flux.concat(sessionEvent, guardPreludeWithCheck, chatRequestSpec
                    .bodyValue(preparedBody)
                    .accept(MediaType.TEXT_EVENT_STREAM) // 接受text/event-stream
                    .retrieve()
                    .bodyToFlux(String.class)
                    .doOnNext(chunk -> {
                        // 采集 usage（Anthropic 跨帧合并 / Ollama 收尾行 / OpenAI 单帧）
                        try {
                            TokenUsageParser.UsageSnapshot snap = tokenUsageParser
                                    .parseFrame(chatUsageRef.get(), chunk, chatUsageProtocol);
                            if (snap != null) {
                                chatUsageRef.set(snap);
                            }
                        } catch (Exception e) {
                            log.trace("usage 帧解析异常（忽略）: {}", e.getMessage());
                        }
                        // 收集响应块
                        // ★ 2026-12-05：必须补换行分隔。WebClient 对 SSE 是按行解码的，
                        //   直接首尾相接会把多帧粘成 `data: {...}data: {...}` 这种无法解析的字符串，
                        //   导致落库前的正文提取失败、用户取消后的内容被当成空回合丢弃（D1）。
                        responseBuilder.append(chunk).append('\n');
                    })
                    .filter(chunk -> {
                        // 过滤掉空行和[DONE]事件
                        String trimmed = chunk.trim();
                        return !trimmed.isEmpty();
                    })
                    .map(chunk -> {
                        // 直接返回原始JSON数据，去掉"data: "前缀
                        String data = chunk.trim();
                        if (data.startsWith("data: ")) {
                            data = data.substring(6).trim();
                        }
                        return data;
                    })
                    .doOnError(error -> {
                        chatErrorOccurred.set(true);
                        log.error("DeepSeek API流式调用失败", error);
                    })
                    .doOnCancel(() -> {
                        // 取消不再丢弃已生成内容：doFinally 会按 CANCEL 信号统一落库
                        log.debug("流式调用被取消，已生成 {} 字符", responseBuilder.length());
                    })
                    .doOnComplete(() -> {
                        /*
                          这里不再保存助手消息（2026-12-05 移入 doFinally 统一出口）。
                          原因：用户点「停止」时 doOnComplete 不会执行，此前已生成的正文被静默丢弃——
                          屏幕上有字、数据库里没有，刷新/切会话后回答消失。现在三种终止
                          （正常完成 / 取消 / 异常）都由 doFinally 分类处理。
                         */
                        // 异步预压缩：提前压缩最早的历史，降低下次请求延迟
                        // （带上 tools raw + 本次生效的 contextMode，保证估算与真实请求同口径）
                        compactionService.asyncPrecompress(conversationId, providerCode,
                                readToolsRawTokens(apiRequest),
                                ContextMode.from((String) apiRequest.get("_contextMode"), ContextMode.DEFAULT));
                    })
                    .onErrorResume(error -> {
                        chatErrorOccurred.set(true);
                        // ★ 用户友好错误反馈（无工具直连路径，与任务级 error 回调用同一转换器）：
                        //   把 DeepSeek HTTP 错误转换为 task_error SSE 事件 + [DONE] 正常收尾，
                        //   替代原先「错误信号直接断流」——否则前端只能看到网络层错误，
                        //   拿不到官方错误码对应的原因与解决建议（余额不足/认证失败等）。
                        log.error("DeepSeek API流式调用失败（已转换为前端友好错误事件）: {}", error.getMessage());
                        LLMErrorFormatter.FriendlyError friendlyError = LLMErrorFormatter.format(error);
                        return Flux.just(LLMErrorFormatter.toTaskErrorEventJson(friendlyError), "[DONE]");
                    })
                    .doFinally(signalType -> {
                        // 助手回复统一落库（正常完成 / 取消 / 异常），保证「看到的」与「存下的」一致
                        persistAssistantReplySafely(storageConversationId, responseBuilder,
                                signalType, chatErrorOccurred.get());
                        // 成本可观测：流终止（正常完成 / 取消 / 异常）统一落库，
                        // 与工具循环同一口径，保证「每次真实请求 = 一条用量记录」。
                        // iteration 传 0：本路径没有工具循环，只有一次请求。
                        persistTokenUsageSafely(
                                conversationId, (String) apiRequest.get("_turnId"), 0,
                                providerCode, chatUsageModel, chatUsageRef.get(),
                                readEstimatedPromptTokens(apiRequest), readRequestChars(apiRequest),
                                chatRequestStartedAt);
                    }));
        }
    }

    /**
     * 根据终止信号决定最终落库内容（纯逻辑，供自检程序覆盖）。
     *
     * @return 应保存的内容；null 表示不保存（取消/异常且无正文、或空回合但非正常完成）
     */
    static String decidePersistContent(String content, reactor.core.publisher.SignalType signalType, boolean hadError) {
        boolean cancelled = signalType == reactor.core.publisher.SignalType.CANCEL;
        boolean failed = hadError || signalType == reactor.core.publisher.SignalType.ON_ERROR;
        if (content == null || content.isBlank()) {
            // 空内容只有「正常完成且无错误」才用提示文案占位；取消/异常不保存空气泡
            return (signalType == reactor.core.publisher.SignalType.ON_COMPLETE && !failed)
                    ? EMPTY_ROUND_NOTICE : null;
        }
        if (cancelled) {
            return content + "\n\n（已中断）";
        }
        if (failed) {
            return content + "\n\n（生成中断）";
        }
        return content;
    }

    /**
     * 统一落库助手回复（正常完成 / 取消 / 异常三种终止都保存）。
     *
     * <p><b>为什么提出来</b>（2026-12-05）：原先只在 {@code doOnComplete} 保存，用户点「停止」时
     * 已生成的正文被静默丢弃——屏幕上有字、数据库里没有，刷新/切会话后回答消失。
     * 现在按终止信号分类处理，保证「用户看到的」与「落库的」一致：</p>
     * <ul>
     *   <li><b>正常完成</b>：内容为空 → 用 {@link #EMPTY_ROUND_NOTICE} 占位（避免空气泡）；</li>
     *   <li><b>用户取消</b>：有内容 → 保存并标注「（已中断）」；无内容 → 不保存（用户什么都没看到）；</li>
     *   <li><b>异常</b>：有内容 → 保存并标注「（生成中断）」；无内容 → 不保存（错误事件另行告知）。</li>
     * </ul>
     *
     * @param responseBuilder 已收到的原始 SSE 块（与 doOnNext 同订阅串行写入，取消后不再追加）
     * @param signalType      Reactor 终止信号
     * @param hadError        本轮是否发生过错误（onErrorResume 会把错误转成正常完成，需额外区分）
     */
    private void persistAssistantReplySafely(Long conversationId, StringBuilder responseBuilder,
                                             reactor.core.publisher.SignalType signalType, boolean hadError) {
        try {
            String fullResponse = responseBuilder.toString();
            boolean failed = hadError || signalType == reactor.core.publisher.SignalType.ON_ERROR;

            if (fullResponse.isEmpty()) {
                // 取消/异常且一个字都没收到：不保存空消息（用户什么都没看到，空气泡只会造成困惑）
                if (signalType == reactor.core.publisher.SignalType.ON_COMPLETE && !failed) {
                    messagePersister.saveAssistantMessage(conversationId, EMPTY_ROUND_NOTICE, null);
                }
                return;
            }

            Map<String, String> extracted = contextBuilder.extractContentAndReasoningFromStreamResponse(fullResponse);
            String content = extracted.get("content");
            String reasoning = extracted.get("reasoning");
            if (content == null || content.isEmpty()) {
                content = contextBuilder.cleanSseContent(fullResponse);
                if (content != null && !content.isBlank()) {
                    log.warn("未能从流式响应解析出content, 使用清洗后的 fullResponse（len={}）", content.length());
                }
            }

            if ((content == null || content.isBlank())
                    && signalType == reactor.core.publisher.SignalType.ON_COMPLETE && !failed) {
                // 空回合（无工具路径）：模型思考完直接 stop，正文全空。
                // 既不能把原始 SSE JSON 当正文（cleanSseContent 已改为「仍像协议帧则返回空串」），
                // 也不能保存空消息（前端只会显示一条空气泡，用户毫无线索）。
                log.warn("空回合（无工具路径）：模型未产出正文，reasoning 长度={}，已用提示文案替代",
                        reasoning != null ? reasoning.length() : 0);
            }

            String toSave = decidePersistContent(content, signalType, hadError);
            if (toSave == null) {
                return;
            }
            messagePersister.saveAssistantMessage(conversationId, toSave, reasoning);
            log.debug("助手回复落库（{}）：content 长度={}, reasoning 长度={}",
                    signalType, toSave.length(), reasoning != null ? reasoning.length() : 0);
        } catch (Exception e) {
            // 落库失败不能影响流终止与用量记录
            log.error("助手回复落库失败（{}）: {}", signalType, e.getMessage(), e);
        }
    }

    /**
     * 读取「发送前估算值」（由工具循环/主链路写入 {@code _estimatedPromptTokens}）。
     *
     * <p>缺失时返回 0，表示本次不做校准（例如没有埋点的旧路径）。</p>
     */
    private static int readEstimatedPromptTokens(Map<String, Object> apiRequest) {
        if (apiRequest == null) {
            return 0;
        }
        Object value = apiRequest.get("_estimatedPromptTokens");
        return value instanceof Number number ? number.intValue() : 0;
    }

    /**
     * 读取「tools 定义的 raw token 估算」（由 prepareConversationContext 写入 {@code _toolsRawTokens}）。
     *
     * <p>异步预压缩用它把统计口径补齐为「messages raw + tools raw」，与请求前守卫、
     * 工具循环守卫保持一致；缺失时返回 0（退化为仅 messages 口径）。</p>
     */
    private int readToolsRawTokens(Map<String, Object> apiRequest) {
        if (apiRequest == null) {
            return 0;
        }
        Object value = apiRequest.get("_toolsRawTokens");
        return value instanceof Number number ? number.intValue() : 0;
    }

    /**
     * 读取「本次请求体字符数」（由 {@code handleStreamingPhase} 写入 {@code _requestChars}）。
     *
     * <p>用于 usage 帧丢失时的兜底校准：{@link TokenEstimator#estimateFromRequestChars(int)}
     * 把它换算成真实 token 的经验值。缺失时返回 0，表示本条观测不可用。</p>
     */
    private static int readRequestChars(Map<String, Object> apiRequest) {
        if (apiRequest == null) {
            return 0;
        }
        Object value = apiRequest.get("_requestChars");
        return value instanceof Number number ? number.intValue() : 0;
    }

    // ===== 后台任务管理 =====

    private void cancelRunningTask(Long conversationId) {
        supplementStore.clear(conversationId);
        // 2026-09-21 修复（智能体互调误杀·任务级精确）：级联取消委托前先采集「本次动作实际取消的任务 id 集合」——
        // 仅取消这些任务委托出去的 B 任务（防孤儿）：① A 的普通新消息（上一回合已结束、无活跃任务）不再牵连任何委托；
        // ② A 的后续任务被打断时，不误杀其更早回合发起的独立后台委托（await=false / 超时后仍在跑的委托）
        Set<Long> cancelledTaskIds = new HashSet<>();
        for (TaskContext ctx : taskContextRegistry.getByConversationId(conversationId)) {
            if (ctx.getTaskId() != null) {
                cancelledTaskIds.add(ctx.getTaskId());
            }
        }
        // 2026-09-21 双写修复（P0-2）：取消仅置位 cancelFlag，不再「置位后立即注销上下文」——
        // 旧方案使被取消任务的 ctx 离开注册表：检查点读不到其取消标志（幽灵任务继续运行=双写），
        // 且后续任何取消动作都遍历不到它（用户找不到可停止的线程，只能重启应用终止）。
        // 注销时机后移至任务真正退出（complete/error 回调统一 unregister，且已前置到回调入口），
        // 注册表语义变为「ctx 存在 = 工具循环活跃」，供准入控制（等待旧任务退出）与兜底标记使用。
        taskContextRegistry.cancelByConversationId(conversationId);
        // Phase 18：级联取消该会话的所有子 Agent（防止幽灵运行挤占共享线程池）
        if (agentForkManager != null) {
            try {
                int cancelled = agentForkManager.cancelByConversation(conversationId);
                if (cancelled > 0) {
                    log.info("级联取消子Agent: conversationId={}, count={}", conversationId, cancelled);
                }
            } catch (Exception e) {
                log.warn("级联取消子Agent异常: conversationId={}, error={}", conversationId, e.getMessage());
            }
        }
        toolLoopManager.cancelRunningTask(conversationId, taskSubscriptions, judgeGrantedIterations);
        /*
          清理该会话残留的待确认问题（2026-12-07 补）。

          只把任务标记 cancelled 不够：等待授权的 future 仍在 PendingQuestionStore 里，
          用户之后点「批准」会把已取消的任务重新激活并执行受限工具；
          agent_task 的 pending 字段也会让页面刷新后再次弹出失效的确认框。
         */
        try {
            int cleared = pendingQuestionStore.removeByConversation(conversationId);
            if (cleared > 0) {
                log.info("取消任务时清理待确认问题: conversationId={}, count={}", conversationId, cleared);
            }
        } catch (Exception e) {
            log.warn("清理待确认问题失败: conversationId={}, err={}", conversationId, e.getMessage());
        }
        // Phase 19 智能体互调：级联取消该会话委托给其他智能体的任务（任务级精确：只取消本轮被取消任务发起的委托）
        if (agentInvokeService != null && !cancelledTaskIds.isEmpty()) {
            try {
                int cancelled = agentInvokeService.cancelByCallerConversation(conversationId, cancelledTaskIds);
                if (cancelled > 0) {
                    log.info("级联取消智能体互调委托任务: callerConversationId={}, count={}", conversationId, cancelled);
                }
            } catch (Exception e) {
                log.warn("级联取消智能体互调委托任务异常: conversationId={}, error={}", conversationId, e.getMessage());
            }
        }
    }

    /**
     * 注册任务上下文：供取消时精确置位 cancelFlag，任务结束注销
     *
     * @return 本次创建的 TaskContext（null=创建失败）；同时将「是否真正入注册表」写入
     *         apiRequest._ctxRegistered（M1 修复：取消检查点必须区分「已注册但被注销（=已取消）」
     *         与「从未注册成功（=继续执行）」，否则注册失败的任务会被检查点误判为已取消而终止）。
     *         使用 registerIfAbsent（putIfAbsent 语义）：同一 taskId 并发注册时，后注册者不会覆盖先注册者的 ctx。
     */
    private TaskContext registerTaskContext(Long taskId, Map<String, Object> apiRequest, Long conversationId) {
        try {
            Long agentConfigId = (Long) apiRequest.get("_agentConfigId");
            String workDir = (String) apiRequest.get("_projectRoot");
            TaskContext taskContext = new TaskContext(taskId, agentConfigId, conversationId, workDir);
            boolean registered = taskContextRegistry.registerIfAbsent(taskContext);
            apiRequest.put("_ctxRegistered", registered);
            // 2026-09-21 双写修复（P0-1）：任务自身持有 ctx 引用——取消检查点读「自己的 cancelFlag」判定终止
            // （unregister 不影响对象引用与标志）；（浅拷贝的）后续各轮 apiRequest 副本自动携带本引用。
            apiRequest.put("_taskContext", taskContext);
            return taskContext;
        } catch (Exception e) {
            log.warn("注册任务上下文失败: taskId={}, error={}", taskId, e.getMessage());
            apiRequest.put("_ctxRegistered", false);
            return null;
        }
    }

    /**
     * 等待「已取消的旧任务」真正退出（2026-09-21 双写修复 P0-2·准入控制）
     * <p>
     * 轮询注册表：直到会话内不存在「已置位取消标志」的上下文（= 旧任务已到达终态并在回调入口自行注销），
     * 或到达 {@link #PREVIOUS_TASK_EXIT_WAIT_MS} 上限。任务自我注销位于 complete/error 回调入口
     * （由取消检查点终止工具循环后触发），即「真正退出」的可靠信号。
     * 超时未退出时放行并告警：任务已被置取消标志，P0-1 修复保证其在下个迭代检查点终止；
     * 残余并行窗口从「无限持续（幽灵）」收敛为「至多一个迭代的收尾时间」。
     * </p>
     */
    private void waitForPreviousTaskExit(Long conversationId) {
        long deadline = System.currentTimeMillis() + PREVIOUS_TASK_EXIT_WAIT_MS;
        while (System.currentTimeMillis() < deadline) {
            boolean anyCancelled = taskContextRegistry.getByConversationId(conversationId).stream()
                    .anyMatch(TaskContext::isCancelled);
            if (!anyCancelled) {
                return;
            }
            try {
                Thread.sleep(50);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return;
            }
        }
        log.warn("上一任务退出等待超时（{}ms），可能存在短暂并行收尾窗口（任务已被取消，将在下个检查点退出）: conversationId={}",
                PREVIOUS_TASK_EXIT_WAIT_MS, conversationId);
    }

    /**
     * 在后台启动工具循环，事件通过 Sinks 转发
     * SSE 断开后工具循环继续执行，不销毁
     */
    private Flux<String> startBackgroundTask(Long conversationId, Long storageConversationId, Map<String, Object> apiRequest) {
        // 2026-09-21 双写修复（P0-2·准入控制）：本方法被调用前，doStreamChat 已对旧任务发起取消（置 cancelFlag）。
        // 此处先等待旧任务真正退出（注册表清空该任务的已取消上下文）再创建/启动新任务，
        // 消除「旧任务残余迭代 + 新任务」并行读写同一批文件的窗口（单智能体双写的直接成因）。
        waitForPreviousTaskExit(conversationId);
        // 从 apiRequest 提取当前会话的 providerCode（供子Agent/评委/压缩等辅助调用跟随）
        LLMClient ctxClient = (LLMClient) apiRequest.get("_llmClient");
        final String providerCode = ctxClient != null ? ctxClient.getProviderCode() : null;
        // 创建任务记录（聊天链路新建 running 记录；任务中心调度器已移除，无预建 PENDING 记录复用路径）
        AgentTask task = new AgentTask(conversationId, MAX_TOOL_CALL_ITERATIONS);
        try {
            jdbcTemplate.update("INSERT INTO agent_task (conversation_id, status, iteration, max_iterations, event_count, created_at, updated_at) VALUES (?, 'running', 0, ?, 0, NOW(), NOW())",
                    conversationId, MAX_TOOL_CALL_ITERATIONS);
            Long taskId = jdbcTemplate.queryForObject("SELECT LAST_INSERT_ID()", Long.class);
            if (taskId != null) task.setId(taskId);
        } catch (Exception e) {
            log.warn("创建任务记录失败: {}", e.getMessage());
        }
        // 注册任务上下文（供取消时精确置位 cancelFlag，任务结束注销）
        // M1 修复：记录是否注册成功（新建路径 INSERT 失败时 task.getId()==null 不会注册，
        // 此时 _ctxRegistered=false → 取消检查点不误判「已取消」）
        if (task.getId() != null) {
            registerTaskContext(task.getId(), apiRequest, conversationId);
            // 2026-09-21：任务 id 透传至工具执行上下文（agent_invoke 记录 callerTaskId，供任务级精确级联取消）
            apiRequest.put("_taskId", task.getId());
        } else {
            apiRequest.put("_ctxRegistered", false);
        }

        // 创建事件 Sink（replay 模式 + seq 信封；重连时按 cursor 跳过历史只推增量，历史内容由 DB 兜底）
        Sinks.Many<TaskEventEnvelope> sink = Sinks.unsafe().many().replay().limit(MAX_EVENT_REPLAY_BUFFER);
        agentEventBus.register(conversationId, sink);

        // 在后台线程订阅工具循环 Flux
        AtomicInteger eventCounter = new AtomicInteger(0);
        Disposable sub = executeSemiStreamingToolCycle(conversationId, storageConversationId, apiRequest)
                .subscribe(
                        event -> {
                            Sinks.EmitResult result = agentEventBus.emit(conversationId, event);
                            if (result != Sinks.EmitResult.OK) {
                                log.trace("事件发送结果: {} (SSE 断开时正常)", result);
                            }
                            // 每 50 个事件更新一次任务状态（准确计数而非概率采样）
                            int count = eventCounter.incrementAndGet();
                            if (task.getId() != null && count % 50 == 0) {
                                try {
                                    jdbcTemplate.update("UPDATE agent_task SET event_count = ?, updated_at = NOW() WHERE id = ?", count, task.getId());
                                } catch (Exception ignored) {}
                            }
                        },
                        error -> {
                            log.error("后台任务失败: {}", error.getMessage());
                            // ★ 用户友好错误反馈（DeepSeek 官方错误码表适配）：把底层异常（HTTP 4xx/5xx、
                            //   网络类）转换为「标题 + 原因 + 解决建议」的中文提示，通过 task_error SSE 事件
                            //   下发前端——前端展示错误详情并在输入区提供「一键继续」入口。
                            LLMErrorFormatter.FriendlyError friendlyError = LLMErrorFormatter.format(error);
                            // 2026-09-21 双写修复（P0-2 配套）：上下文注销前置到回调入口——
                            // 「ctx 存在 = 工具循环活跃」语义精确化（循环退出瞬间即注销，不含善后阶段），
                            // 使新任务准入等待（waitForPreviousTaskExit）可即时观测旧任务退出。
                            if (task.getId() != null) {
                                taskContextRegistry.unregister(task.getId());
                            }
                            // 任务状态转 failed（H4 补漏：仅 running 可转——取消竞态下循环抛异常
                            //（如取消检查点主动中断）不得覆盖已置位的 cancelled 状态）。
                            // error_message 存友好化后的完整提示（供页面刷新后「任务中断」恢复展示）。
                            int updatedRows = 0;
                            if (task.getId() != null) {
                                try {
                                    String friendlyMsg = friendlyError.message() != null ? friendlyError.message() : "未知错误";
                                    updatedRows = jdbcTemplate.update("UPDATE agent_task SET status = 'failed', error_message = ?, updated_at = NOW() WHERE id = ? AND status = 'running'",
                                            friendlyMsg.length() > 500 ? friendlyMsg.substring(0, 500) : friendlyMsg, task.getId());
                                } catch (Exception e) {
                                    // ★ 2026-12-05 修复 D2：这条 UPDATE 过去是 catch(ignored)，
                                    //   它失败会让下面「是否下发 task_error」的判断永远为 false，
                                    //   表现为「LLM 报 401，前端却是一片空白、连错误提示都没有」。
                                    //   至少留下可诊断的日志。
                                    log.warn("更新任务失败态时出错（仍会下发错误事件）: {}", e.getMessage());
                                }
                            }
                            /*
                             * ★ 2026-12-05 修复 D2「LLM 调用失败时前端完全静默」。
                             *
                             * 原条件 `task.getId() == null || updatedRows > 0` 把两种情况混为一谈：
                             *   ① 真正的取消竞态 —— 状态已被置为 cancelled，此时不该再报错误（正确）；
                             *   ② UPDATE 失败 / 状态字段不匹配 —— updatedRows 同样是 0，
                             *      却把「该告诉用户的失败原因」一起丢掉了。
                             *
                             * 用户看到的现象就是：发消息 → AI 气泡里只有头像和模型名 → 正文空白 →
                             * 状态栏回到「就绪」，完全不知道是 Key 无效还是网络断了。
                             *
                             * 现在只在「确认任务已是 cancelled」时才静默，其余一律下发。
                             */
                            boolean cancelledRace = false;
                            if (task.getId() != null && updatedRows == 0) {
                                try {
                                    String currentStatus = jdbcTemplate.queryForObject(
                                            "SELECT status FROM agent_task WHERE id = ?", String.class, task.getId());
                                    cancelledRace = "cancelled".equalsIgnoreCase(currentStatus);
                                } catch (Exception ignored) {
                                    // 查不到状态时不假设是取消：宁可多发一次错误提示，也不要静默
                                }
                            }
                            if (!cancelledRace) {
                                String errorEventJson = LLMErrorFormatter.toTaskErrorEventJson(friendlyError);
                                reactor.core.publisher.Sinks.EmitResult emitResult =
                                        agentEventBus.emitIfSame(conversationId, sink, errorEventJson);
                                if (emitResult != reactor.core.publisher.Sinks.EmitResult.OK) {
                                    /*
                                     * ★ 2026-12-05 修复 D2（静默失败）。
                                     *
                                     * emitIfSame 会校验「当前通道仍是本任务的 sink」，不匹配时
                                     * 静默返回 FAIL_ZERO_SUBSCRIBER。而前端在拿到 taskId 之后会
                                     * 再连一次 /task/{id}/stream 做续传，此时总线里的通道已经换成
                                     * 新的 sink —— 本任务的 sink 自然对不上，错误事件就这么被丢掉了。
                                     *
                                     * 表现为：LLM 报 401，前端 AI 气泡一片空白、状态栏回到「就绪」，
                                     * 用户完全不知道发生了什么。
                                     *
                                     * 这里降级为「发给当前通道」：错误信息宁可重复出现在新任务的流里，
                                     * 也不能让用户看不到失败原因（误报一条远好于静默失败）。
                                     */
                                    log.warn("task_error 未命中本任务通道（{}），降级发送到当前通道: conversationId={}",
                                            emitResult, conversationId);
                                    agentEventBus.emit(conversationId, errorEventJson);
                                }
                            }
                            // ★ 不再使用 sink.tryEmitError(error)：Reactor 错误信号会直接掐断 SSE 连接
                            //   （SseBatchUtil 在 error 时丢弃缓冲），前端只能看到「网络错误」而丢失真实原因。
                            //   改为发送 task_error 事件后正常 complete，让 SSE 优雅收尾、错误事件可靠送达。
                            sink.tryEmitComplete();
                            // 2026-09-21 双写修复：条件注销（仅当总线仍为本任务的 sink）——
                            // 旧任务清理迟到时（准入等待超时放行的残余窗口）不得误拆新任务的事件通道
                            agentEventBus.unregisterIfSame(conversationId, sink);
                            taskSubscriptions.remove(conversationId);
                        },
                        () -> {
                            log.info("后台任务完成: conversationId={}", conversationId);
                            // 2026-09-21 双写修复（P0-2 配套）：上下文注销前置到回调入口——
                            // 「ctx 存在 = 工具循环活跃」；后续「等待子Agent结果收集」属善后阶段（最长 5 分钟），
                            // 不应计入活跃期（否则新任务准入等待与取消检查会将其误判为仍在运行）。
                            if (task.getId() != null) {
                                taskContextRegistry.unregister(task.getId());
                            }

                            // 自动收集所有子Agent结果（在[DONE]之前发出，确保前端能收到）
                            try {
                                if (agentForkManager != null && agentForkManager.getPendingAgentCount(conversationId) > 0) {
                                    int pendingCount = agentForkManager.getPendingAgentCount(conversationId);
                                    log.info("主Agent任务完成，自动收集 {} 个子Agent结果", pendingCount);
                                    agentEventBus.emit(conversationId, "\n═══════════════════════════════════════\n");
                                    agentEventBus.emit(conversationId, "📋 主Agent已完成，正在等待 " + pendingCount + " 个子Agent结果...\n");
                                    List<SubAgentResult> subResults = agentForkManager.collectPendingAgents(conversationId, 300);
                                    int completedCount = 0;
                                    int timeoutCount = 0;
                                    for (SubAgentResult subResult : subResults) {
                                        agentEventBus.emit(conversationId, "\n─────────────────────────────────────\n");
                                        agentEventBus.emit(conversationId, subResult.toResultString());
                                        if ("TIMEOUT".equals(subResult.getStatus())) {
                                            timeoutCount++;
                                        } else {
                                            completedCount++;
                                        }
                                    }
                                    agentEventBus.emit(conversationId, "\n═══════════════════════════════════════\n");
                                    if (timeoutCount > 0) {
                                        agentEventBus.emit(conversationId, "⚠️ 注意: " + timeoutCount + " 个子Agent超时未完成，" + completedCount + " 个正常完成\n");
                                        log.warn("子Agent结果收集完成，共 {} 个（{} 个超时）", subResults.size(), timeoutCount);
                                    } else {
                                        log.info("子Agent结果收集完成，共 {} 个", subResults.size());
                                    }
                                }
                            } catch (Exception e) {
                                log.warn("自动收集子Agent结果异常: {}", e.getMessage());
                                agentEventBus.emit(conversationId, "\n⚠️ 自动收集子Agent结果异常: " + e.getMessage() + "\n");
                            }

                            // emit [DONE] so frontend gets complete event with sessionId
                            agentEventBus.emit(conversationId, "[DONE]");
                            sink.tryEmitComplete();
                            if (task.getId() != null) {
                                try {
                                    int finalCount = eventCounter.get();
                                    // H4 修复：仅 running 可转 completed——取消竞态下（循环检测到取消标志后
                                    // 按正常完成退出走此回调），不得覆盖已置位的 cancelled 状态
                                    jdbcTemplate.update("UPDATE agent_task SET event_count = ?, status = 'completed', updated_at = NOW() WHERE id = ? AND status = 'running'", finalCount, task.getId());
                                } catch (Exception ignored) {}
                            }
                            // 后台异步预压缩：提前压缩最早的历史，降低下次请求延迟
                            // （带上 tools raw + 本次生效的 contextMode，保证估算与真实请求同口径）
                            compactionService.asyncPrecompress(conversationId, providerCode,
                                    readToolsRawTokens(apiRequest),
                                    ContextMode.from((String) apiRequest.get("_contextMode"), ContextMode.DEFAULT));
                            // 2026-09-21 双写修复：条件注销（仅当总线仍为本任务的 sink），防迟到清理误拆新任务通道
                            agentEventBus.unregisterIfSame(conversationId, sink);
                            taskSubscriptions.remove(conversationId);
                        }
                );
        taskSubscriptions.put(conversationId, sub);

        // 返回 Sink 的 Flux（SSE 客户端订阅此 Flux；首次连接订阅全量，重连走 subscribeToTask 按 cursor 只推增量）
        return sink.asFlux()
                .map(TaskEventEnvelope::getPayload)
                .doOnCancel(() -> log.info("SSE 客户端断开，任务 {} 在后台继续执行", conversationId))
                .doOnError(e -> log.error("SSE 错误: {}", e.getMessage()));
    }

    /**
     * 获取会话的活跃任务状态
     */
    public AgentTask getActiveTask(Long conversationId) {
        try {
            List<Map<String, Object>> rows = jdbcTemplate.queryForList(
                    "SELECT * FROM agent_task WHERE conversation_id = ? AND status = 'running' ORDER BY id DESC LIMIT 1", conversationId);
            if (!rows.isEmpty()) {
                Map<String, Object> row = rows.get(0);
                AgentTask task = new AgentTask();
                task.setId(((Number) row.get("id")).longValue());
                task.setConversationId(((Number) row.get("conversation_id")).longValue());
                task.setStatus((String) row.get("status"));
                task.setIteration(row.get("iteration") != null ? ((Number) row.get("iteration")).intValue() : 0);
                task.setMaxIterations(row.get("max_iterations") != null ? ((Number) row.get("max_iterations")).intValue() : MAX_TOOL_CALL_ITERATIONS);
                task.setErrorMessage((String) row.get("error_message"));
                task.setEventCount(row.get("event_count") != null ? ((Number) row.get("event_count")).intValue() : 0);
                task.setPendingQuestionUuid((String) row.get("pending_question_uuid"));
                task.setPendingQuestionText((String) row.get("pending_question_text"));
                return task;
            }
        } catch (Exception e) {
            log.debug("查询任务状态失败: {}", e.getMessage());
        }
        return null;
    }

    /**
     * 查询会话「最近一次任务」的失败摘要（任务异常停止 → 前端展示错误 + 一键继续 的刷新恢复）
     * <p>
     * 返回非空需同时满足：
     * ① 最近一条任务（ORDER BY id DESC LIMIT 1）状态为 failed；
     * ② 该任务结束之后没有新的用户消息（有则说明用户已自行重发/继续，旧错误不再提示）。
     * 用户手动停止（cancelled）/正常完成（completed）返回 null——不提供「继续」入口。
     * </p>
     *
     * @return {id, status, errorMessage}；无匹配返回 null
     */
    public Map<String, Object> getLastTaskSummary(Long conversationId) {
        try {
            List<Map<String, Object>> rows = jdbcTemplate.queryForList(
                    "SELECT t.id, t.status, t.error_message, t.updated_at, "
                            + "(SELECT COUNT(*) FROM conversation_message m WHERE m.conversation_id = t.conversation_id "
                            + "AND m.role = 'USER' AND m.created_at > t.updated_at) AS new_user_msg_count "
                            + "FROM agent_task t WHERE t.conversation_id = ? ORDER BY t.id DESC LIMIT 1",
                    conversationId);
            if (rows.isEmpty()) {
                return null;
            }
            Map<String, Object> row = rows.get(0);
            String status = row.get("status") != null ? String.valueOf(row.get("status")) : null;
            if (!"failed".equals(status)) {
                return null;
            }
            Object newUserMsgCount = row.get("new_user_msg_count");
            if (newUserMsgCount instanceof Number n && n.longValue() > 0) {
                return null;
            }
            Map<String, Object> result = new HashMap<>();
            result.put("id", row.get("id"));
            result.put("status", status);
            result.put("errorMessage", row.get("error_message"));
            return result;
        } catch (Exception e) {
            log.warn("查询最近任务失败摘要失败: conversationId={}, err={}", conversationId, e.getMessage());
            return null;
        }
    }

    /**
     * 订阅活跃任务的事件流（用于重连，游标续传：跳过 seq <= cursor 的历史事件，只推增量）
     */
    public Flux<String> subscribeToTask(Long conversationId, long cursor) {
        Sinks.Many<TaskEventEnvelope> sink = agentEventBus.getSink(conversationId);
        if (sink != null) {
            /*
             * 订阅瞬间先补一条 task_status 首包。
             *
             * 原因：B 在长工具调用（如 mvn compile 几十秒）或等待 LLM 首字节期间不产生任何事件，
             * 而重连用 cursor=最新 seq 会跳过所有历史事件 —— 前端订阅后可能十几秒收不到一条数据，
             * 用户看到的就是「切过去没有流式输出，像会话已经结束了」。
             * 首包只用于让连接立即有响应/更新状态，前端对未知 event 类型会忽略，不影响渲染。
             */
            String head = "{\"event\":\"task_status\",\"status\":\"running\"}";
            // 游标续传：历史事件（seq <= cursor）一律跳过，只推增量事件；
            // 历史内容由前端 fetchMessages(force=true) 从数据库兜底，根治重放导致的重复弹窗/重复追加
            return Flux.concat(Flux.just(head), sink.asFlux()
                    .skipWhile(env -> env.getSeq() <= cursor)
                    .map(TaskEventEnvelope::getPayload)
                    .doOnCancel(() -> log.info("重连客户端断开: conversationId={}, cursor={}", conversationId, cursor)));
        }
        // 任务在运行但 Sink 已不存在（如服务重启），返回状态事件
        AgentTask task = getActiveTask(conversationId);
        if (task != null) {
            return Flux.just("{\"event\":\"task_status\",\"status\":\"running\",\"taskId\":" + task.getId() + "}");
        }
        return Flux.empty();
    }

    /**
     * 获取会话最新事件序号（重连游标：前端携带此值，后端跳过 seq &lt;= cursor 的历史事件）
     */
    public long getLatestEventSeq(Long conversationId) {
        return agentEventBus.getLatestSeq(conversationId);
    }

    /**
     * 清除会话的待审批问题记录（answer 接口授权成功后同步调用，
     * 防止 agent_task 表残留过期 uuid 导致重连时 checkActiveTask 重复弹窗）
     */
    public void clearPendingQuestion(Long conversationId) {
        if (conversationId != null) {
            updatePendingQuestion(conversationId, null, null);
        }
    }

    @Override
    public void cancelTask(Long conversationId) {
        cancelRunningTask(conversationId);
    }

    @Override
    public void processConversationAsync(Long conversationId, String message, String agentType, Long agentConfigId,
                                         String permissionLevel, Integer maxIterations) {
        ChatRequest request = new ChatRequest();
        request.setMessage(message);
        request.setSessionId(conversationId);
        request.setExecutionMode("auto");
        request.setAgentConfigId(agentConfigId);
        String promptFile = "code_agent_prompt.txt";
        request.setPromptFileName(promptFile);
        /*
          无人值守标记（2026-12-08）：定时任务执行时没有用户可以回答确认框。
          没有这个标记，轮次上限会走到「询问用户是否继续」并白等 5 分钟超时，
          任务实际已停摆。带上标记后改为：有进展自动续轮、无进展明确结束。
         */
        request.setUnattended(true);
        request.setPermissionLevel(
                permissionLevel != null && !permissionLevel.isBlank() ? permissionLevel : "workspace");
        if (maxIterations != null && maxIterations > 0) {
            request.setMaxIterations(maxIterations);
        }

        log.info("定时任务触发 AI 处理: conversationId={}, agentType={}", conversationId, agentType);
        // 订阅 streamChat，AI 回复会自动保存到数据库
        streamChat(request).subscribe(
            data -> {},
            error -> log.error("定时任务 AI 处理失败: conversationId={}", conversationId, error),
            () -> log.info("定时任务 AI 处理完成: conversationId={}", conversationId)
        );
    }

    /**
     * 持久化/清除待审批问题到任务记录（支持页面刷新后重连展示审批对话框）
     * @param conversationId 会话ID
     * @param uuid 待审批问题UUID，为null时清除
     * @param text 待审批问题文本，为null时清除
     */
    private void updatePendingQuestion(Long conversationId, String uuid, String text) {
        toolLoopManager.updatePendingQuestion(conversationId, uuid, text);
    }

    /** 按 uuid 精确清除待审批问题（避免误清同一会话里新任务刚写入的那条，2026-12-07 补） */
    private void clearPendingQuestionByUuid(Long conversationId, String uuid) {
        toolLoopManager.clearPendingQuestionByUuid(conversationId, uuid);
    }

    /**
     * 执行半流式工具调用循环
     * 实现"半流式"架构：
     * 第一阶段（可流式）：模型思考/输出普通文本
     * 第二阶段（非流式）：返回 tool_calls（一次性）
     * 第三阶段（可流式）：最终回答（可以流式）
     *
     * @param conversationId 会话ID
     * @param initialApiRequest 初始API请求
     * @return 流式响应Flux
     */
    private Flux<String> executeSemiStreamingToolCycle(Long conversationId, Long storageConversationId, Map<String, Object> initialApiRequest) {
        // ===== 清理旧的补充消息队列（新任务开始时清空） =====
        supplementStore.clear(conversationId);

        // 注：「全部同意」授权为会话级持续授权——用户点过一次后，在该会话内持续有效
        // （直到会话被删除或应用重启），不再随"新消息任务开始"重置。
        // 2026-09-16 修复：此前每条新消息都会清掉授权，导致用户被反复要求授权
        // （实测 5 小时被问 35 次）；用户误以为已授权而不响应时又会触发
        // "授权等待超时、跳过受限操作"，主观感受为"编译测试/会话无故中断"。

        // 构建初始消息列表
        List<Map<String, Object>> messages = new ArrayList<>();
        String contextMode = (String) initialApiRequest.getOrDefault("_contextMode", ContextMode.DEFAULT.getValue());
        /*
          ★ 2026-11-17（问题 1 / 2 同源修复）：必须显式传 providerCode。

          双参重载内部就是 buildMessagesFromHistory(id, mode, null)，providerCode=null 会引发两件事：
            ① 上下文上限回退到全局 300000（而不是 huoshan 的 provider 覆盖值）
               → 用户侧体感是「上下文才 300K 就被压缩了」；
            ② 压缩时 callCompactionLlm(..., null) 走旧的默认 Provider 兜底
               → Provider 列表里 deepseek 的 sortOrder 与 huoshan 相同且 id 更小，
                 极可能把摘要请求发到 api.deepseek.com，扣的是官网余额。
          这里能直接拿到 initialApiRequest，取其 _llmClient 的 providerCode 即可。
        */
        String loopProviderCodeForHistory = resolveProviderCode(initialApiRequest);
        // contextMode 此处是配置字符串（取自 _contextMode），需转成 ContextMode 才能走带 providerCode 的重载
        ContextMode loopContextMode = ContextMode.from(contextMode, deepSeekConfig.resolveContextMode());
        List<Map<String, Object>> historyMessages = contextBuilder.buildMessagesFromHistory(
                conversationId, loopContextMode, loopProviderCodeForHistory);
        // 双保险：工具循环同样按当前适配器能力清洗 latest_reminder
        LLMClient loopClientForHistory = (LLMClient) initialApiRequest.get("_llmClient");
        if (loopClientForHistory != null) {
            historyMessages = loopClientForHistory.prepareMessages(historyMessages);
        }
        for (Map<String, Object> msg : historyMessages) {
            Map<String, Object> mutableMsg = new HashMap<>(msg);
            // 豁免：来自 DB 重建（contextBuilder.buildMessagesFromHistory），本身已在库中
            appendExisting(messages, mutableMsg);
        }

        // 附件提示已随用户消息落库，重建时直接从数据库读取，不再重复拼接。

        // ===== 注入「静态提示块」到第一条 system（顺序固定：compact → 技能目录）=====
        //
        // ★ 2026-11-24 修复：这些提示此前只拼在 handleChat 主链路的 historyMessages 上，
        //   而真正发请求的是本方法从 DB 重建的 messages —— 导致「执行模式 / compact 说明 /
        //   项目知识库摘要」从未发送给 LLM。
        //
        // ★ 静态与动态分两类处理（前缀缓存铁律）：
        //   · 静态块（compact 说明、技能目录、弯路预警、语言指令）→ 拼第一条 system / add(0)，
        //     位置绝对固定，跨轮与轮内都稳定。
        //   · 动态块（执行模式、项目知识库摘要）→ 曾用「每次请求前重排到列表绝对末尾」的做法
        //     （placeDynamicBlocksAtTail），现已改为<b>按轮落库、以数据库 id 顺序固定位置</b>。
        //     好处是跨轮重建后位置天然稳定、不再依赖每轮重排；代价是历史里会按轮累积注入块，
        //     由压缩水位线统一覆盖（移除说明见本文件 DYNAMIC_BLOCK_MARK 旁的注释）。

        // ① compact 模式说明（文本含 conversationId，会话内恒定）
        if (loopContextMode.shouldCompactToolResults()) {
            appendToFirstSystem(messages,
                    contextBuilder.buildCompactModeInstruction(conversationId), "compact 模式指令");
        }

        // 技能目录、目录知识库已随本轮注入块落库，重建时直接从数据库读取，不再重复拼接。

        /*
          ★ 2026-11-17 / 2026-11-25 修复前缀缓存（第三处断裂源）：语言指令只保留「唯一一条 system 指令」。

          三处历史写法都在制造跨轮断裂：
            ① messages.add(langInstruction) —— 追加到**末尾**：上一轮它落在
               「历史之后、工具结果之前」，本轮重建后它落在「本轮新增内容之后」，位置每轮都不同；
            ② injectLanguageIntoLastUserMessage —— 只改内存、且只注入「最后一条 user」：
               上一轮实际发出的那条已被改写成「指令 + 原文」，下一轮它退化为中间的历史 user
               而不再被注入，形态回退成 DB 原文（实测 content_len=2）
               → 断裂点正好落在它之后，其后的 14 次工具结果（≈14 万字符）全部作废；
            ③ injectLanguageIntoUserMessages（2026-11-25 废弃）—— 改成「全部 user 注入」仍不彻底：
               工具循环中**动态新增**的 user 消息（中途补充需求 supplement_inject / 桌面注入）
               错过了注入时机（该注入只在请求准备阶段跑一次），下一轮从 DB 重建时被补注入，
               于是同一 index 的长度凭空多出 72 字符
               （实测会话 353：index=59，119→191，其后约 1.4 万 token 全部重算，
               跨轮首枪命中率仅 83.9%）。

          现在：只在**列表头部**插入一条 system 语言指令（位置恒定、内容为常量），
          user 消息一律保持 DB 原文 —— 内存态与重建态逐字一致，跨轮前缀不再断裂。

          注：下方 FileVisionService.injectBlocksIntoLastUserMessage 同样是「只注入最后一条」，
          但本会话无图片块（imageBlocks 为空时不触发），故本次不改，留作已知隐患。
        */
        // 语言强制指令已取消，不再注入。

        // 弯路预警已随本轮注入块落库，重建时直接从数据库读取，不再重复注入。

        // M3：图像块注入（工具循环从 DB 重建消息后需重新注入；幂等：content 已含图片块则跳过）
        List<Map<String, Object>> imageBlocks = extractImageBlocks(initialApiRequest);
        if (!imageBlocks.isEmpty()) {
            FileVisionService.injectBlocksIntoLastUserMessage(messages, imageBlocks);
        }

        // 初始化评委扩展计数器
        judgeGrantedIterations.put(conversationId, 0);

        // 防止内存泄漏：超过 1000 条时清理「已无活跃任务」的残留条目
        if (judgeGrantedIterations.size() > 1000) {
            int before = judgeGrantedIterations.size();
            /*
              不能整体 clear()（2026-12-06）：那会把其它正在跑的会话的评委扩容预算一起
              清零 —— 别的会话本来已经扩到 80 次，被这么一清又从 0 开始数，等于凭空
              多给了额度，而且完全静默、只表现为「评委怎么突然更好说话了」。

              只删两类之外的条目：taskSubscriptions 里没有的（说明该会话已无后台任务在跑）
              且不是当前会话。正常路径下工具循环收尾会主动 remove，剩下的都是异常残留。
              清理后若仍超限也无所谓 —— 1000 条的 Map 本身只有几十 KB。
             */
            judgeGrantedIterations.keySet().removeIf(
                    cid -> !cid.equals(conversationId) && !taskSubscriptions.containsKey(cid));
            log.warn("judgeGrantedIterations 超过 1000 条，已清理无活跃任务的条目：{} → {}",
                    before, judgeGrantedIterations.size());
        }

        // 使用递归函数处理工具调用循环
        // 工具循环结束后自动检查并收集待完成的子Agent结果，确保主Agent对子Agent负责到底
        int effectiveMaxIterations = resolveMaxIterations(initialApiRequest);
        return handleToolCallIteration(conversationId, storageConversationId, initialApiRequest, messages, 0, effectiveMaxIterations)
                .concatWith(Flux.defer(() -> {
                    // 工具循环正常结束，清除评委扩展计数器，避免影响下次对话
                    judgeGrantedIterations.remove(conversationId);
                    log.debug("工具循环结束，已清除评委扩展计数器: conversationId={}", conversationId);

                    // 工具循环结束后，检查是否有待收集的子Agent
                    if (agentForkManager != null && agentForkManager.getPendingAgentCount(conversationId) > 0) {
                        int pendingCount = agentForkManager.getPendingAgentCount(conversationId);
                        log.info("工具循环结束，检测到 {} 个待收集子Agent，自动等待收集后继续", pendingCount);

                        // 等待所有子Agent完成并收集结果（阻塞等待，最多300秒）
                        List<SubAgentResult> subResults;
                        try {
                            subResults = agentForkManager.collectPendingAgents(conversationId, 300);
                        } catch (Exception e) {
                            log.error("收集子Agent结果失败", e);
                            return Flux.just(createReasoningSSEEvent(
                                    "【系统错误】自动收集子Agent结果失败: " + e.getMessage()));
                        }

                        // 将子Agent结果摘要注入为用户消息，让AI综合汇总
                        String summaryInput = buildSubAgentSummaryInput(subResults);
                        Map<String, Object> summaryUserMsg = new HashMap<>();
                        summaryUserMsg.put("role", "user");
                        /*
                          标记为 inject_summary（2026-12-07 审查补）：
                          内存压缩定位「倒数第 N 条 user」时靠 _messageType 排除系统注入块
                          （与 DB 侧排除清单对齐）。这条是运行时拼的裸 Map，漏标记的话
                          压缩会把它当成真实用户提问多算一轮，与重建态再次错位。
                          出站前由 OutboundMessageNormalizer 统一剥除，不会发给模型。
                         */
                        summaryUserMsg.put("_messageType", MessagePersister.TYPE_INJECT_SUMMARY);
                        summaryUserMsg.put("content", "所有子Agent任务已执行完毕。请综合以下各子Agent的结果输出最终汇总报告：\n\n" + summaryInput
                                + "\n\n请输出最终汇总报告，包括：总体完成情况、各子任务结果、所有文件变更清单、编译验证结果、使用说明或注意事项。");
                        /*
                         * 统一入口：add + 落库原子完成。
                         * 子 Agent 汇总指令属于主对话上下文，只进内存会导致下一轮重建时该条消失，
                         * 其后消息整体前移一位、前缀全断。
                         *
                         * ⚠️ 必须用 saveInjectedUserInstruction（inject_summary），不能用 saveUserMessage：
                         *    这条内容是系统拼装的「所有子Agent任务已执行完毕…请输出最终汇总报告」，
                         *    不是用户真实发言。按普通 user 落库会被前端渲染成一条假用户气泡。
                         */
                        String summaryContent = (String) summaryUserMsg.get("content");
                        String summaryTurnId = (String) initialApiRequest.get("_turnId");
                        appendAndPersist(messages, summaryUserMsg,
                                () -> messagePersister.saveInjectedUserInstruction(
                                        storageConversationId, summaryContent, summaryTurnId));

                        // 限制最多3次额外迭代用于汇总
                        int summaryMaxIterations = Math.min(3, MAX_TOOL_CALL_ITERATIONS);

                        // 发送系统提示事件告知前端正在汇总
                        Flux<String> notifyEvent = Flux.just(createReasoningSSEEvent(
                                "所有子Agent任务已完成，正在生成最终汇总报告..."));

                        return notifyEvent.concatWith(handleToolCallIteration(
                                conversationId, storageConversationId, initialApiRequest,
                                messages, 0, summaryMaxIterations));
                    }

                    return Flux.empty();
                }));
    }

    /**
     * 解析本次任务的工具循环迭代上限。
     *
     * <p>默认 {@link #MAX_TOOL_CALL_ITERATIONS}；被委托方（agent_invoke 的 B）可由调用方 A
     * 通过 {@code max_iterations} 显式提高预算 —— A 判断「再给 N 次就能收尾」时，
     * 不必把任务拆了重派。上限由 {@link #MAX_ITERATIONS_UPPER_BOUND} 兜底。</p>
     */
    private int resolveMaxIterations(Map<String, Object> apiRequest) {
        Object raw = apiRequest != null ? apiRequest.get("_maxIterations") : null;
        if (raw instanceof Number n) {
            int value = n.intValue();
            if (value > 0) {
                return Math.min(value, MAX_ITERATIONS_UPPER_BOUND);
            }
        }
        return MAX_TOOL_CALL_ITERATIONS;
    }

    /**
     * 构建子Agent结果汇总输入文本
     */
    private String buildSubAgentSummaryInput(List<SubAgentResult> subResults) {
        return toolLoopManager.buildSubAgentSummaryInput(subResults);
    }

    /**
     * 递归处理工具调用迭代
     *
     * @param conversationId 会话ID
     * @param initialApiRequest 初始API请求
     * @param messages 当前消息列表
     * @param iteration 当前迭代次数
     * @param maxIterations 最大迭代次数
     * @return 流式响应Flux
     */
    private Flux<String> handleToolCallIteration(Long conversationId, Long storageConversationId,
                                                 Map<String, Object> initialApiRequest,
                                                 List<Map<String, Object>> messages,
                                                 int iteration, int maxIterations) {
        /*
          工具循环的统一入口：始终在弹性线程池上订阅（2026-12-06 统一）。

          <p><b>为什么必须在入口统一处理，而不是给几个重入点分别加</b>：工具循环内部含同步阻塞
          调用——循环守卫里的上下文压缩（同步 LLM 调用，超时 20~60 秒）、评委扩权判定、
          子 Agent 汇总等待（最长 300 秒）、DB 读写。而 Flux 的重入由 concatWith 在「上一段流
          完成」的那个线程上执行，通常正是 reactor 的 IO 线程：一旦在那里阻塞，该线程上承载的
          所有会话的 SSE 流一起停摆，用户看到的是「回复已结束，既不吐 token 也不调工具」。</p>

          <p>此前只给「截断续写」和「补充需求兜底」两处加了切换，其余十一处重入（首次进入、
          子 Agent 汇总、补充需求主路径、评委扩容 ×2、用户选择继续、流式阶段三处、恢复事件、
          拒绝后续跑）仍在原线程执行。漏掉的每一处都是一条独立的卡死路径，所以改为在入口统一：
          只要走这个方法，就一定在弹性线程池上，后续新增重入点也不会再漏。</p>

          <p>（原来那两处显式切换保留着，冗余但无害；不必再去补新的「第三处」，入口已经统一。）</p>

          <p><b>线程切换的安全性前提（改这块前必读）</b>：ProjectRootContext 是 ThreadLocal，
          当前依赖三条保证，缺一条就会让工具拿到错误的工作目录——
            ① 工具执行前会显式恢复项目根（本文件 handleStreamingPhase 里 currentProjectRoot 那段）；
            ② 上下文压缩与消息构建不读该 ThreadLocal（CompactionService / ContextBuilder 均不使用）；
            ③ 子 Agent 在自己的线程上自行 set/clear（AgentForkManager）。
          若将来把项目根改成主线程读取、或让压缩服务依赖 ThreadLocal，这里的切换必须先补上下文传递。</p>
         */
        return Flux.defer(() -> doHandleToolCallIteration(conversationId, storageConversationId,
                        initialApiRequest, messages, iteration, maxIterations))
                .subscribeOn(Schedulers.boundedElastic());
    }

    /**
     * 工具循环的实际实现。
     *
     * <p><b>不要直接调用本方法</b>——它会把同步阻塞逻辑跑在调用线程上。
     * 一律经 {@link #handleToolCallIteration} 进入，由它统一切到弹性线程池。</p>
     */
    private Flux<String> doHandleToolCallIteration(Long conversationId, Long storageConversationId, Map<String, Object> initialApiRequest,
                                                  List<Map<String, Object>> messages, int iteration, int maxIterations) {
        // ★ 关键：整个方法体包裹在 Flux.defer 中
        // 改为「Flux 被订阅时延迟执行」。原因：
        //   - 方法在 flatMap 内部被调用时，Flux 尚未被订阅（还在等待 toolCallEvents emit 完成）
        //   - 补充消息可能在 toolCallEvents emit 期间入队
        //   - 同步检查会在这个窗口之前执行 → 队列为空 → 补充消息丢失
        //   - 延迟到订阅时检查 → 补充消息有最大时间窗口入队
        return Flux.defer(() -> {
            log.info("[工具循环] 进入 iteration={}: conversationId={}, messages={}",
                    iteration, conversationId, messages.size());
            // ===== 取消检查点（多 Agent 并行任务）=====
            // 取消任务时置位 cancelFlag，这里每轮迭代检查，实现"主动停止"而非"等订阅结束"
            // ★ 2026-09-21 双写修复（P0-1）：判定改为「读任务自己的取消标志」——
            //   旧逻辑读「会话上下文集合」（isEmpty() || anyMatch(isCancelled)）存在致命缺陷：
            //   旧取消方案会注销本任务 ctx，本任务 ctx 离开集合后其取消标志不可达；
            //   用户随后重发（新任务 ctx 注册使集合非空且未取消）→ 本任务被误判「未取消」继续运行，
            //   形成幽灵任务并与新任务并行读写同一批文件（单智能体双写）。
            //   现读取任务自身持有的 ctx 引用（registerTaskContext 存入 _taskContext 并经各轮浅拷贝传递）：
            //   unregister 不影响对象引用与 cancelFlag，取消信号永不丢失。
            //   "等待旧任务退出再启动新任务"由 startBackgroundTask 准入控制（waitForPreviousTaskExit）负责。
            // ★ M1 语义保留：从未注册成功（ownCtx==null 且 _ctxRegistered=false）视为"不可取消"，继续执行。
            TaskContext ownCtx = (TaskContext) initialApiRequest.get("_taskContext");
            boolean cancelled;
            if (ownCtx != null) {
                cancelled = ownCtx.isCancelled();
            } else {
                // 兜底（正常路径不可达：注册成功/失败均会存入 _taskContext）：退回 M1 会话集合判定
                boolean ctxRegistered = Boolean.TRUE.equals(initialApiRequest.get("_ctxRegistered"));
                java.util.Set<TaskContext> sessionCtxs = ctxRegistered
                        ? taskContextRegistry.getByConversationId(conversationId)
                        : java.util.Set.of();
                cancelled = ctxRegistered && (sessionCtxs.isEmpty() || sessionCtxs.stream().anyMatch(TaskContext::isCancelled));
            }
            if (cancelled) {
                log.info("任务已取消，终止工具循环: conversationId={}", conversationId);
                return Flux.just(createReasoningSSEEvent("【任务已取消】"));
            }

            // ===== 检查补充需求队列（用户中途补充的需求） =====
            List<String> supplements = new ArrayList<>();
            String supplement;
            while ((supplement = supplementStore.poll(conversationId)) != null) {
                supplements.add(supplement);
            }
            if (!supplements.isEmpty()) {
                // 将补充消息作为 user 消息注入到消息列表
                for (String sup : supplements) {
                    Map<String, Object> supplementMsg = new HashMap<>();
                    supplementMsg.put("role", "user");
                    String supplementContent = "【用户中途补充需求】\n" + sup
                            + "\n\n请注意：以上是用户对当前任务的补充需求，请在现有进度的基础上增量调整，不要重新开始。";
                    supplementMsg.put("content", supplementContent);
                    /*
                      ★ 必须先落库、再注入内存（2026-11-24 修复「每轮第一枪缓存必断」）。

                      旧实现只 messages.add() 不落库，后果分两段：
                        · 本轮内：位置稳定、前缀连续，缓存正常命中（iteration≥1 命中 93~98.6%）；
                        · 下一轮：buildMessagesFromHistory 从 DB 重建时这条 user 消失，
                          其后所有消息整体前移一位 → 从该 index 起全部按未命中重新 prefill。

                      实测（会话 321，同一会话两次复现）：
                        index=11  role: user → assistant，TTFB 10321ms（cache_hit 74.3%）；
                        index=77  role: user → assistant，TTFB 10676ms；
                      而同轮内 iteration≥1 的 TTFB 仅 226~412ms —— 相差 25~47 倍。

                      落库后重建位置固定（id 递增，天然排在已落库历史之后），前缀连续。
                      注意：落库用 storageConversationId（DB 主键），turnId 用于关联回滚快照。
                     */
                    String supplementReminder = buildLatestReminderSafely(
                            (String) initialApiRequest.get("_userTimeZone"),
                            (String) initialApiRequest.get("_userLocale"));
                    // 仅 DeepSeek 适配器下发 latest_reminder；其他 Provider 连历史里都不应出现该 role。
                    LLMClient supplementClient = (LLMClient) initialApiRequest.get("_llmClient");
                    if (supplementReminder != null && supplementClient != null
                            && supplementClient.supportsLatestReminder()) {
                        Map<String, Object> reminderMsg = new HashMap<>();
                        reminderMsg.put("role", LLMClient.LATEST_REMINDER_ROLE);
                        reminderMsg.put("content", supplementReminder);
                        /*
                         * 豁免：latest_reminder 不是独立落库的消息——它随 supplement user 消息的
                         * latest_reminder 字段一并入库；重建时由 ContextBuilder 在该 user 之前合成，
                         * 位置与内容都能逐字节还原，因此无需单独持久化。
                         */
                        appendExisting(messages, reminderMsg);
                    }
                    /*
                     * 统一入口：add + 落库原子完成（落库用 storageConversationId，turnId 关联回滚快照）。
                     * 落库失败不阻断主链路（补充需求本轮仍要生效），appendAndPersist 内部会记 ERROR。
                     */
                    String supplementTurnId = (String) initialApiRequest.get("_turnId");
                    String supplementContentFinal = supplementContent;
                    String supplementReminderFinal = supplementReminder;
                    appendAndPersist(messages, supplementMsg,
                            () -> messagePersister.saveSupplementUserMessage(
                                    storageConversationId, supplementContentFinal, supplementTurnId, supplementReminderFinal));
                    log.info("补充需求已注入到ToolLoop并已落库: conversationId={}, supplement={}", conversationId,
                            sup.length() > 80 ? sup.substring(0, 80) + "..." : sup);
                }
                // 发送提示事件告知前端
                /*
                  ⚠️ iteration 必须 +1（2026-11-16 修复）。

                  本分支同样会重新进入 handleToolCallIteration 并**再发起一次 LLM 请求**，
                  此前却原样透传 iteration，导致这次请求不计入迭代预算。
                  后果：用户连续补充需求（或补充队列反复入队）时，iteration 永不增长，
                  `iteration >= maxIterations` 的终止判断永远不成立 ——
                  每一轮都追加一条 user 消息且循环不复位，上下文持续膨胀直到撑爆/卡死。
                  maxIterations 的意义是「最多允许发起多少次 LLM 请求」，这里显然算一次。
                 */
                return Flux.just(createReasoningSSEEvent("💡 收到用户补充需求（共 " + supplements.size() + " 条），正在调整执行..."))
                        .concatWith(handleToolCallIteration(conversationId, storageConversationId, initialApiRequest,
                                messages, iteration + 1, maxIterations));
            }

            if (iteration >= maxIterations) {
                /*
                  委托场景（agent_invoke 的 B）：到上限立即停止并交回 A。

                  不做评委扩容、不弹用户确认 —— 预算给多少应由 A 在委托时用 max_iterations 决定；
                  没给够就让 B 停下，由 A 选择「续跑追加预算」还是「拆解后重新委托」。
                  这才是「B 全程自动、A 做决策」的语义。用户直聊仍走原有评委 + 扩容 + 询问逻辑。
                 */
                if (Boolean.TRUE.equals(initialApiRequest.get("_internalTrust"))) {
                    log.info("委托任务达到迭代上限，直接停止并回报调用方（不做评委扩容）: conversationId={}, iteration={}/{}",
                            conversationId, iteration, maxIterations);
                    return endDelegatedByIterationLimit(conversationId,
                            "达到工具循环迭代上限", null, null, iteration, maxIterations);
                }
                int totalGranted = judgeGrantedIterations.getOrDefault(conversationId, 0);
                if (totalGranted >= MAX_JUDGE_GRANTED_ITERATIONS) {
                    // ★ 需求变更（2026-10-17）：累计扩容已达上限时不再强制终止，
                    //   改为询问用户「结束任务」或「继续执行并扩容 N 次」
                    log.warn("评委已累计增加 {} 次迭代，达到上限，转为询问用户是否继续", totalGranted);
                    return askUserForIterationDecision(conversationId, storageConversationId, initialApiRequest,
                            messages, iteration, maxIterations,
                            "累计扩容已达上限（" + MAX_JUDGE_GRANTED_ITERATIONS + " 次）", null, null);
                }
                log.warn("达到最大工具调用迭代次数 {}，调用评委评估", maxIterations);
                return evaluateWithJudge(conversationId, storageConversationId, initialApiRequest,
                        messages, iteration, maxIterations);
            }

            log.debug("半流式工具调用循环迭代 {}，消息数量: {}", iteration + 1, messages.size());

            // ★ 工具循环上下文预算守卫（2026-11-17 改造：只压缩，绝不裁剪）
            //
            //   阈值取「该 Provider 实际生效上限」的 85%，预留输出空间与估算偏差。
            //
            //   【为什么废除旧的 trimToolLoopToBudget】
            //   旧实现把历史 tool 消息 content 就地替换成「[CC-TRIM][工具…]」摘要，但只改内存：
            //   下一轮用户发言时 buildMessagesFromHistory 从 DB 重建，tool 消息又变回完整原文，
            //   与上一轮内存中的摘要形态不同 → 本次请求不再是上一次的真前缀
            //   → 从差异点起全部按未命中重新 prefill（125K 上下文 ≈ 30 秒）。
            //   实测：iteration=0 的 cache_hit_tokens 全部为 0，而 iteration≥1 始终 95%+。
            //
            //   现在改为「压缩并入库」：压缩区间写入 conversation_compaction，
            //   之后每次重建都得到「system + 摘要 + 其后消息」这一稳定前缀。
            final String loopProviderCode = resolveProviderCode(initialApiRequest);
            int toolLoopGuardLimit = (int) (deepSeekConfig.resolveMaxContextTokens(loopProviderCode) * 0.85);
            /*
              ★ 口径统一（2026-11-17 修复「校准比率顶到 2.0 上限 / 兜底样本被丢弃」）

              服务端的 usage.prompt_tokens <b>包含 tools 定义</b>，而 estimateMessages 只统计 messages。
              本项目约 20~31 个工具的 schema 恒占 ~14 万字符 ≈ 6 万真实 token（压不掉也删不得）。
              两者错位会引发两种失效：
                · 拿「不含 tools 的估算」追「含 tools 的真实」→ 比率被顶到 MAX_RATIO=2.0 仍不够；
                · 拿「含 tools 的字符数兜底观测」比「不含 tools 的估算」→ observed≈3.2，
                  超过 MAX_RATIO 被判异常直接丢弃（实测日志里一条校准都没有，正是这个原因）。
              因此守卫统一改用「messages raw + tools raw」的总量口径。
            */
            Object loopToolsDef = initialApiRequest.get("tools");
            int loopRawTokens = TokenEstimator.estimateTotalRaw(messages, loopToolsDef);
            // 双口径取 max（2026-11-25）：工具循环守卫同样不能只信校准比率 —— 比率失真时
            // 每次迭代都会判「没超」，压缩永不触发，而请求体其实早已顶到窗口上限。
            int loopEstimatedTokens = Math.max(
                    TokenEstimator.applyRatio(loopRawTokens, loopProviderCode),
                    TokenEstimator.estimateTotalByChars(messages, loopToolsDef));
            if (loopEstimatedTokens > toolLoopGuardLimit) {
                /*
                  ★ 防抖 + 线程保护（2026-11-17，Bug A/B 双修）。

                  守卫在**每一次工具迭代**都会执行，而 compact 内部是同步 blockingChat
                  （已从 60 秒收紧到 20 秒）。缺少防抖时，只要「压缩后仍超限」或「估算偏高」，
                  每次迭代都会白等一次 LLM 往返：
                    · 用户侧：任务长时间静默无输出，最终手动中断
                      （本会话连续三次「继续未完成任务」被中断即此因）；
                    · 若此时重入路径跑在 reactor 调度线程上，还会连带阻塞该线程上所有 SSE 流
                      → 前端表现为「回复已结束但既不吐 token 也不调工具」。
                   这里与 ContextBuilder 的同步压缩共用同一套冷却判断（isRecentlyCompacted），
                   保证两条路径不互相踩踏。
                 */
                if (compactionService.isRecentlyCompacted(storageConversationId)) {
                    log.debug("工具循环超限但处于压缩冷却期，本轮跳过压缩：估算 {} tokens, 守卫上限 {}",
                            loopEstimatedTokens, toolLoopGuardLimit);
                } else {
                    log.warn("工具循环上下文超限预警：估算 {} tokens（raw={}，tools 已计入）> 守卫上限 {}（provider={}），执行压缩（不裁剪）",
                            loopEstimatedTokens, loopRawTokens, toolLoopGuardLimit, loopProviderCode);
                    int afterLoopCompact = compactionService.compact(storageConversationId, messages, loopProviderCode);
                    if (afterLoopCompact > 0) {
                        /*
                          compact 返回的是「不含 tools 的 messages 估算」，不能直接当守卫值用。
                          压缩会原地把被覆盖的历史换成摘要（CompactionService#replaceInMemory），
                          这里按含 tools 的口径重算一遍，保证 _estimatedPromptTokens 与真正要发送的
                          请求体同源 —— 否则校准会引入系统性偏差。
                         */
                        loopRawTokens = TokenEstimator.estimateTotalRaw(messages, loopToolsDef);
                        loopEstimatedTokens = Math.max(
                                TokenEstimator.applyRatio(loopRawTokens, loopProviderCode),
                                TokenEstimator.estimateTotalByChars(messages, loopToolsDef));
                        log.info("工具循环内压缩完成：压缩服务返回 {} tokens（不含 tools），重估含 tools={} tokens（raw={}）",
                                afterLoopCompact, loopEstimatedTokens, loopRawTokens);
                    }
                    if (loopEstimatedTokens > toolLoopGuardLimit) {
                        log.warn("压缩后仍超限（保护带或本轮新增内容过大），不做裁剪、继续请求：估算 {} tokens, 上限 {}。"
                                        + "若频繁出现：说明最近 {} 轮对话本身已接近模型窗口 —— 应更换上下文更大的模型/Provider，"
                                        + "或减少单轮工具输出（保护带是设计边界，不参与压缩）",
                                loopEstimatedTokens, toolLoopGuardLimit,
                                deepSeekConfig.getCompaction().getProtectRounds());
                    }
                }
            }

            /*
              中断落库去重标志（2026-12-08 修正）：必须在创建副本**之前**放进去。

              工具循环是递归嵌套的，各层都从同一个 initialApiRequest 复制副本；
              标志只放在 initialApiRequest 上时，本层刚建的副本里拿不到它
              → 最外层那一层的 doFinally 读不到守卫、仍会各落一条，
              一次中断实际落 2 条（内层 1 条 + 外层 1 条）。
              放在副本创建之前，本层与所有递归层才共享同一个 AtomicBoolean。
             */
            initialApiRequest.putIfAbsent("_interruptPersistGuard",
                    new java.util.concurrent.atomic.AtomicBoolean(false));
            // 构建当前迭代的API请求
            Map<String, Object> apiRequest = new HashMap<>(initialApiRequest);
            apiRequest.put("messages", messages);
            // ★ 记录「发送前的校准后估算值」：响应回来后用它和真实 usage.prompt_tokens 比对，
            //   持续修正 TokenEstimator 的 provider 比率（_ 前缀字段不会被放进请求体发给 API）。
            apiRequest.put("_estimatedPromptTokens", loopEstimatedTokens);

            // 始终使用流式请求
            // ★ 在 Flux 完成后兜底检查补充队列：当 AI 以纯文本回复结束时（没有更多 tool_calls），
            // handleToolCallIteration 不会再被调用，需要在这里检查是否有在流式期间入队的补充消息。
        return handleStreamingPhase(conversationId, storageConversationId, apiRequest, messages, iteration, maxIterations)
                    .concatWith(Flux.defer(() -> {
                        /*
                          ★ 截断续写（2026-11-16 修复「火山跑十几轮就停」）

                          上一轮流结束时若 finish_reason=length，说明输出被 max_tokens 截断：
                          模型的话没说完，tool_calls 也没来得及吐出来。旧实现把它当成
                          「无工具调用 → 任务自然结束」，于是任务被判死，用户看到「输出『开始。』后秒断」。

                          这里追加一条 user 续写指令并**重新进入工具循环**，让模型接着把话说完
                          （包括把没收完的 tool_calls 补出来）。注意：不消耗额外的 iteration 上限之外
                          的任何计数，续写仍受 maxIterations 与既有守卫约束，不会无限循环。
                         */
                        String finishMarker = String.valueOf(apiRequest.get("_finishReason"));
                        /*
                           tool_args_incomplete（2026-12-08）：工具参数在流结束前没收完整。
                           与 length / empty 走同一条续写通道——追加「重新发起工具调用」指令后重入工具循环，
                           任务不再被判死（用户反馈「以前不会中断」）。
                         */
                        boolean invalidJsonCase = "tool_args_invalid_json".equals(finishMarker);
                        boolean toolArgsCase = "tool_args_incomplete".equals(finishMarker) || invalidJsonCase;
                        boolean needContinue = "length".equals(finishMarker) || "empty".equals(finishMarker)
                                || toolArgsCase;
                        if (needContinue) {
                            apiRequest.remove("_finishReason");
                            boolean emptyCase = "empty".equals(finishMarker);
                            /*
                              空回合计数跨轮回写（2026-12-07 修复）。

                              handleStreamingPhase 拿到的只是本轮副本，续写重入传的是
                              initialApiRequest —— 不回写的话下一轮读到的永远是空，
                              emptyRounds 恒为 1，MAX_EMPTY_ROUNDS 防死循环保护形同虚设。

                              反向也要处理：length 续写说明本轮有正文产出，连续空回合已中断，
                              计数必须清掉——否则同一会话里隔了几轮的第二次空回合
                              会接着上次的数字往上加，提前触顶。
                             */
                            if (emptyCase) {
                                Object emptyRoundsObj = apiRequest.get("_emptyRounds");
                                if (emptyRoundsObj instanceof Number n) {
                                    initialApiRequest.put("_emptyRounds", n.intValue());
                                }
                            } else {
                                initialApiRequest.remove("_emptyRounds");
                            }
                            Map<String, Object> continueMsg = new HashMap<>();
                            continueMsg.put("role", "user");
                            continueMsg.put("content", emptyCase
                                    ? "【系统自动续写】上一次回复为空（你只输出了思考过程，正文与工具调用都是空的）。"
                                    + "请现在**直接**输出面向用户的正文，或直接发起工具调用；"
                                    + "不要再复述思考过程，也不要重新开始任务。"
                                    : toolArgsCase
                                    ? (invalidJsonCase
                                    ? "【系统自动续写】上一次工具调用的参数不是合法 JSON"
                                    + (apiRequest.get("_toolArgsJsonError") == null ? "" : "（错误：" + apiRequest.get("_toolArgsJsonError") + "）")
                                    + "，本次未执行。请重新生成完整合法的 JSON 参数后再发起该工具调用"
                                    + "（字符串值必须加引号，例如 ranges 要写 \"240-360\"），不要重复已完成的步骤。"
                                    : "【系统自动续写】上一次工具调用的参数没有接收完整（流在参数生成过程中结束），本轮工具未执行。"
                                    + "请重新发起该工具调用：参数必须是完整合法的 JSON（字符串值必须加引号，例如 ranges 要写 \"240-360\"），"
                                    + "也不要把多个大参数挤在一次调用里。不要重复已完成的步骤。")
                                    : "【系统自动续写】上一次输出因长度上限被截断，请从中断处**继续**完成任务，"
                                    + "不要重复已输出的内容，也不要重新开始。"
                                    + "如果还需要调用工具，请直接发起工具调用。");
                            /*
                             * 统一入口：add + 落库原子完成。
                             * 只进内存不落库 → 下一轮 buildMessagesFromHistory 重建时该条消失，
                             * 其后所有消息整体前移一位，从该位置起全部按未命中重新 prefill。
                             * 打 supplement_inject 标记：后端重建照常按 role=user 还原，
                             * 前端历史渲染跳过该条（不把系统续写指令显示成用户发言）。
                             */
                            String continueContent = (String) continueMsg.get("content");
                            String continueTurnId = (String) apiRequest.get("_turnId");
                            appendAndPersist(messages, continueMsg,
                                    () -> messagePersister.saveSupplementUserMessage(
                                            storageConversationId, continueContent, continueTurnId));
                            log.warn("检测到 {}，追加续写请求并重新进入工具循环: " +
                                            "conversationId={}, iteration={}, provider={}",
                                    emptyCase ? "_finishReason=empty（空回复）"
                                            : invalidJsonCase ? "_finishReason=tool_args_invalid_json（工具参数非法 JSON）"
                                            : toolArgsCase ? "_finishReason=tool_args_incomplete（工具参数未收完整）"
                                            : "finish_reason=length（输出被截断）",
                                    conversationId, iteration, resolveProviderCode(apiRequest));
                            /*
                              ⚠️ iteration 必须 +1（2026-11-16 修复）。

                              续写同样是一次真实的 LLM 请求，必须计入 maxIterations 预算。
                              此前原样透传 iteration，与上方注释「续写仍受 maxIterations 约束，
                              不会无限循环」直接矛盾——实际上完全不受约束：
                              若模型的输出持续被 max_tokens 截断（长代码生成、超大文件写入时很常见），
                              每次都会走本分支追加一条续写 user 消息并递归，iteration 恒定不变，
                              `iteration >= maxIterations` 永不成立 → messages 无限膨胀
                              → 上下文撑爆、或递归深度失控。
                             */
                            /*
                              ★ 2026-11-17 关键修复：重入必须切到弹性线程池（Bug B 根因）。

                              本 lambda 由 Flux.defer 在 reactor 调度线程（reactor-http-nio-x）上执行，
                              而 handleToolCallIteration 内部含有**同步阻塞**调用：
                                · 工具循环守卫里的 compactionService.compact → blockingChat（超时 60 秒）
                                · 评委扩权判定 → 同步 LLM 调用
                                · 工具执行、DB 读写等
                              一旦在 reactor 线程上阻塞，该线程上承载的**所有 SSE 流**一起停摆。
                              前端表现：回复正文已结束、【方案取舍】块也已收到，
                              此后既不吐 token 也不发起工具调用，界面一直转圈，只能手动停止任务
                              （本会话多轮复现，且只在「有方案取舍块 / 有续写 / 有补充需求」的轮次高发）。
                            */
                            return Flux.just(createReasoningSSEEvent("✂️ 输出达到长度上限，正在自动续写..."))
                                    .concatWith(Flux.defer(() -> handleToolCallIteration(conversationId, storageConversationId,
                                                    initialApiRequest, messages, iteration + 1, maxIterations))
                                            .subscribeOn(Schedulers.boundedElastic()));
                        }

                        // 检查补充需求队列
                        List<String> deferredSupplements = new ArrayList<>();
                        String s;
                        while ((s = supplementStore.poll(conversationId)) != null) {
                            deferredSupplements.add(s);
                        }
                        if (!deferredSupplements.isEmpty()) {
                            for (String sup : deferredSupplements) {
                                Map<String, Object> supMsg = new HashMap<>();
                                supMsg.put("role", "user");
                                supMsg.put("content", "【用户中途补充需求】\n" + sup
                                        + "\n\n请注意：以上是用户对当前任务的补充需求，请在现有进度的基础上增量调整，不要重新开始。");
                                /*
                                 * 统一入口：add + 落库原子完成。
                                 * 同文件上方 supplement 主路径已落库，这里是 concatWith 兜底路径，
                                 * 此前漏了落库：只进内存 → 下一轮重建消失 → 其后消息整体前移一位。
                                 */
                                String supContent = (String) supMsg.get("content");
                                String supTurnId = (String) apiRequest.get("_turnId");
                                appendAndPersist(messages, supMsg,
                                        () -> messagePersister.saveSupplementUserMessage(
                                                storageConversationId, supContent, supTurnId));
                                log.info("补充需求已注入到ToolLoop(concatWith兜底): conversationId={}, supplement={}", conversationId,
                                        sup.length() > 80 ? sup.substring(0, 80) + "..." : sup);
                            }
                            // 发送提示事件并重新进入ToolLoop
                            // ⚠️ iteration 必须 +1（2026-11-16 修复）：本分支会再发起一次 LLM 请求，
                            //    此前原样透传会让补充需求循环完全绕过 maxIterations 限制。
                            // ★ 2026-11-17 同上：重入必须切到弹性线程池，避免阻塞 reactor 线程导致 SSE 停摆
                            return Flux.just(createReasoningSSEEvent("💡 收到用户补充需求（共 " + deferredSupplements.size() + " 条），正在调整执行..."))
                                    .concatWith(Flux.defer(() -> handleToolCallIteration(conversationId, storageConversationId,
                                                    initialApiRequest, messages, iteration + 1, maxIterations))
                                            .subscribeOn(Schedulers.boundedElastic()));
                        }
                        return Flux.empty();
                    }));
        });
    }

    // ===== 循环检测（防原地打转） =====

    /**
     * 检测最近连续的工具调用是否重复（相同工具+相同关键参数）
     */
    private boolean hasRepeatedCalls(List<Map<String, Object>> messages, int threshold) {
        return toolLoopManager.hasRepeatedCalls(messages, threshold);
    }

    /**
     * 构建工具调用的特征签名，用于比较是否重复
     */
    private String buildToolCallPattern(JsonNode toolCalls) {
        return toolLoopManager.buildToolCallPattern(toolCalls);
    }

    /**
     * 提取工具调用的关键参数标识，忽略不影响结果的参数差异
     */
    private String extractToolKey(String toolName, String argsJson) {
        return toolLoopManager.extractToolKey(toolName, argsJson);
    }

    // ===== 成长体系：失败经验被动注入 =====

    /**
     * 工具失败后自动检索经验库，注入相关提示（F1 双通道：解法提示 + 补全引导）。
     * 设计要点：
     * 1. 只在失败轮注入（有失败结果才触发），零常驻成本
     * 2. 一次最多注入「1 条解法 + 1 条补全引导」，避免上下文膨胀
     * 3. 会话级去重：key=conversationId:lessonId:type，同类型同经验只注入一次；
     *    解法被补全后再次失败可注入解法（type 不同不受引导去重影响）
     * 4. 注入「解法」成功后登记 F3 追踪表（循环结束时自动验证）
     * 5. 全程 try-catch 保护，检索失败绝不影响主流程
     *
     * @param messages          当前消息列表（注入到 system 之后、非 system 之前）
     * @param toolResults       本轮工具执行结果
     * @param completeToolCalls LLM 返回的 tool_calls 数组（用于提取 arguments）
     * @param projectRoot       项目根目录（ThreadLocal 已清空时显式传递）
     * @param conversationId    会话 ID（用于注入去重 + F3 追踪）
     */
    private void injectLessonHint(List<Map<String, Object>> messages,
                                  List<ToolExecutor.ToolCallResult> toolResults,
                                  JsonNode completeToolCalls,
                                  String projectRoot,
                                  Long conversationId,
                                  String turnId) {
        if (lessonRecordService == null || failureNormalizer == null) {
            return;
        }
        try {
            for (ToolExecutor.ToolCallResult result : toolResults) {
                if (result == null || !result.isError()) {
                    continue;
                }
                // 提取该工具调用的 arguments（用于归一化参数 + 二级过滤）
                String argumentsJson = findArgumentsForToolCall(completeToolCalls, result.getToolCallId());
                // 归一化：提取错误类别/错误码/结构化参数
                FailureNormalizer.NormalizedFailure nf = failureNormalizer.normalize(
                        result.getToolName(), argumentsJson, result.getContent());
                String projectKey = failureNormalizer.extractProjectKey(projectRoot);
                // 检索提示（F1 双通道：SOLUTION + HINT）
                List<LessonSearchService.LessonHint> hints = lessonSearchService.retrieveLessonHints(
                        projectKey, nf.toolName, nf.errorCode, nf.paramsJson, result.getContent());
                if (hints.isEmpty()) {
                    continue;
                }
                // 注入当前失败对应的提示（最多 SOLUTION 1 条 + HINT 1 条，均由 retrieveLessonHints 保证）
                boolean injectedAny = false;
                for (LessonSearchService.LessonHint hint : hints) {
                    if (hint == null || hint.text == null || hint.text.isBlank()) {
                        continue;
                    }
                    // 会话级去重：conversationId:lessonId:type
                    if (!markLessonHintInjected(conversationId, hint.lessonId, hint.type)) {
                        log.debug("踩坑经验已在本会话注入过同类型提示，跳过: conversationId={}, lessonId={}, type={}",
                                conversationId, hint.lessonId, hint.type);
                        continue;
                    }
                    Map<String, Object> hintMsg = new HashMap<>();
                    hintMsg.put("role", "system");
                    // 标记注入类型：压缩时据此识别并丢弃旧提示，避免与 DB 水位线覆盖后的重建态不一致
                    hintMsg.put("_messageType", MessagePersister.TYPE_INJECT_LESSON);
                    if (LessonSearchService.HINT_TYPE_SOLUTION.equals(hint.type)) {
                        // 措辞刻意弱化为「可选参考」：
                        // 旧文案「请判断是否适用当前场景后参考执行」是对模型的强制指令，
                        // 一旦这条经验与本轮任务无关，模型就会专门输出一段
                        // 「该经验描述的是 X 问题，与本次任务无关，跳过」——纯噪声。
                        // 改为「无关则直接忽略且不要说明」后，模型无需表态。
                        hintMsg.put("content", "[踩坑经验自动检索] 历史经验参考（上一轮 " + result.getToolName()
                                + " 曾失败，可能与本轮任务无关）：\n" + hint.text
                                + "\n无关则直接忽略，不要在回复中说明是否采用；若确实采纳并验证有效，再调用 lesson action=feedback。");
                        // F3 登记：解法注入成功 → 追踪该会话该经验（循环结束时自动验证）
                        trackLessonInjected(conversationId, hint);
                    } else {
                        hintMsg.put("content", "[踩坑经验自动检索] 历史经验库中有同坑草稿（可能与本轮任务无关）：\n" + hint.text
                                + "\n无关则直接忽略，不要在回复中说明。");
                        // HINT 类型不登记追踪（引导≠应用，不自动验证）
                    }
                    // ★ 2026-11-24 修复：不再插入到「system 之后、第一条非 system 之前」。
                    //   那个位置跨轮必然漂移 —— 本轮插入会把后面所有消息整体挤后 1 位，
                    //   而这条提示不落库，下一轮重建时它消失、位置缩回，
                    //   实测 index=2 role: user → system（长度 11772 → 362），
                    //   一次工具失败就让后面十几万字符历史全部重新 prefill。
                    //   现在只写会话级缓存，由请求出口的 placeDynamicBlocksAtTail 统一放到列表绝对末尾。
                    Object hintContent = hintMsg.get("content");
                    if (conversationId != null
                            && hintContent instanceof String hintText
                            && !hintText.isEmpty()) {
                        /*
                         * 统一入口：add + 落库原子完成。
                         *
                         * ⚠️ 绝不走 persistTurnInjection：它的幂等键是 (messageType, turnId)，
                         *    同一轮内第二次工具失败（内容不同、类型相同）会被判为「本轮已存在」
                         *    而跳过落库，但内存仍然 add —— 造成「内存有、DB 无」的中间态。
                         *    下一轮 buildMessagesFromHistory 重建时该条消失，其后所有消息整体前移一位，
                         *    从该位置起全部按未命中重新 prefill（实测 miss 114698 token）。
                         *
                         *    本方法入口已按 (会话, 经验, 类型) 去重（markLessonHintInjected），
                         *    能走到这里的一定是新提示，直接落库即可。
                         */
                        appendAndPersist(messages, hintMsg,
                                () -> messagePersister.saveSystemInjection(
                                        conversationId, MessagePersister.TYPE_INJECT_LESSON, hintText, turnId));
                    }
                    injectedAny = true;
                    log.info("踩坑经验被动注入: conversationId={}, tool={}, lessonId={}, type={}, errorCode={}",
                            conversationId, result.getToolName(), hint.lessonId, hint.type, nf.errorCode);
                }
                if (injectedAny) {
                    break; // 一次失败只注入一轮提示，避免上下文膨胀
                }
            }
        } catch (Exception e) {
            log.warn("踩坑经验被动注入失败（不影响主流程）: {}", e.getMessage());
        }
    }

    /**
     * 标记某条经验已在某会话注入；返回 false 表示重复（应跳过）。
     * key 带 type 维度：同经验「补全引导」和「解法提示」互不干扰（补全后可注入解法）。
     * 容量治理：超过上限时清理过期（>1小时）条目；仍超限则清空最旧一半（保守兜底）。
     */
    private boolean markLessonHintInjected(Long conversationId, Long lessonId, String type) {
        if (conversationId == null || lessonId == null) {
            return true; // 无会话上下文时不启用去重
        }
        String key = conversationId + ":" + lessonId + ":" + (type == null ? "" : type);
        long now = System.currentTimeMillis();
        Long prev = lessonHintInjected.putIfAbsent(key, now);
        if (prev != null) {
            return false; // 已注入过同类型
        }
        // 容量治理：超过上限时清理过期条目
        if (lessonHintInjected.size() > LESSON_HINT_DEDUP_MAX) {
            long cutoff = now - LESSON_HINT_DEDUP_TTL_MS;
            lessonHintInjected.entrySet().removeIf(e -> e.getValue() < cutoff);
            // 仍超限（大量活跃会话）：清空最旧一半（最多丢失去重记录，不影响功能）
            if (lessonHintInjected.size() > LESSON_HINT_DEDUP_MAX) {
                List<Map.Entry<String, Long>> entries = new ArrayList<>(lessonHintInjected.entrySet());
                entries.sort(Map.Entry.comparingByValue());
                int removeCount = entries.size() / 2;
                for (int i = 0; i < removeCount; i++) {
                    lessonHintInjected.remove(entries.get(i).getKey());
                }
            }
        }
        return true;
    }

    /**
     * 从 tool_calls 数组中按 toolCallId 找到对应的 arguments 字符串
     */
    private String findArgumentsForToolCall(JsonNode completeToolCalls, String toolCallId) {
        if (completeToolCalls == null || !completeToolCalls.isArray() || toolCallId == null) {
            return null;
        }
        for (JsonNode call : completeToolCalls) {
            if (toolCallId.equals(call.path("id").asText())) {
                return call.path("function").path("arguments").asText(null);
            }
        }
        return null;
    }

    // ===== F3 被动反馈：注入追踪与自动验证 =====

    /**
     * 登记追踪：SOLUTION 类型经验注入成功后，记录该会话该经验（含计数基线）。
     * 只有「解法」被注入才登记（引导≠应用，不自动验证）。
     */
    private void trackLessonInjected(Long conversationId, LessonSearchService.LessonHint hint) {
        if (conversationId == null || hint == null || hint.lessonId == null) {
            return;
        }
        // P1-2：登记前做容量治理（超上限清最旧一半），防异常中断残留导致内存膨胀
        enforceLessonTrackCapacity();
        lessonTrackTable
                .computeIfAbsent(conversationId, k -> new java.util.concurrent.ConcurrentHashMap<>())
                .put(hint.lessonId, new LessonTrackEntry(hint.lessonId, hint.errorSignature,
                        hint.baselineSuccess, hint.baselineFail));
        log.debug("F3 追踪登记: conversationId={}, lessonId={}, signature={}",
                conversationId, hint.lessonId, hint.errorSignature);
    }

    /**
     * 追踪表容量治理（P1-2）：总条目超过上限时，按注入时间清掉最旧的一半。
     * 只清「仍在追踪中」的条目（会话早该结束却还挂着，最可能是异常中断残留）。
     * P3 优化：移除时直捣所属会话 map（避免对全部会话做无谓遍历），并顺手清理空壳会话。
     */
    private void enforceLessonTrackCapacity() {
        int total = countTrackEntries();
        if (total <= LESSON_TRACK_MAX_ENTRIES) {
            return;
        }
        // 收集所有条目（带所属会话 map），按注入时间排序
        List<TrackRef> refs = new ArrayList<>();
        for (java.util.concurrent.ConcurrentHashMap<Long, LessonTrackEntry> m : lessonTrackTable.values()) {
            for (java.util.Map.Entry<Long, LessonTrackEntry> le : m.entrySet()) {
                refs.add(new TrackRef(m, le.getKey(), le.getValue()));
            }
        }
        refs.sort(Comparator.comparingLong(r -> r.entry.injectTime));
        int removeCount = refs.size() / 2;
        for (int i = 0; i < removeCount; i++) {
            TrackRef r = refs.get(i);
            r.sessionMap.remove(r.lessonId, r.entry); // 按实例移除，避免误删同 id 的新条目
        }
        // 清理空壳会话 Map（与定时清理一致，防空壳会话残留）
        lessonTrackTable.entrySet().removeIf(e -> e.getValue().isEmpty());
        log.warn("F3 追踪表超容量（{} > {}），已清理最旧 {} 条", total, LESSON_TRACK_MAX_ENTRIES, removeCount);
    }

    /** 追踪条目引用（容量治理排序用）：条目 + 所属会话 map + 条目 key */
    private static class TrackRef {
        final java.util.concurrent.ConcurrentHashMap<Long, LessonTrackEntry> sessionMap;
        final Long lessonId;
        final LessonTrackEntry entry;

        TrackRef(java.util.concurrent.ConcurrentHashMap<Long, LessonTrackEntry> sessionMap,
                 Long lessonId, LessonTrackEntry entry) {
            this.sessionMap = sessionMap;
            this.lessonId = lessonId;
            this.entry = entry;
        }
    }

    /**
     * 每轮工具结果检查（F3）：本轮失败项若与追踪中的经验「同错误签名」，判为经验无效 →
     * 自动 feedback(false) 并从追踪移除（客观事实，优先级最高，不依赖 baseline）。
     * 调用点：自动/手动路径的工具结果回填后（与 injectLessonHint 并列）。
     */
    private void checkLessonTracking(Long conversationId,
                                     List<ToolExecutor.ToolCallResult> toolResults,
                                     JsonNode completeToolCalls) {
        if (conversationId == null || lessonRecordService == null || failureNormalizer == null) {
            return;
        }
        java.util.concurrent.ConcurrentHashMap<Long, LessonTrackEntry> sessionTracks =
                lessonTrackTable.get(conversationId);
        if (sessionTracks == null || sessionTracks.isEmpty()) {
            return;
        }
        try {
            for (ToolExecutor.ToolCallResult result : toolResults) {
                if (result == null || !result.isError()) {
                    continue;
                }
                String argumentsJson = findArgumentsForToolCall(completeToolCalls, result.getToolCallId());
                FailureNormalizer.NormalizedFailure nf = failureNormalizer.normalize(
                        result.getToolName(), argumentsJson, result.getContent());
                // P1-1：改用「无项目签名」重算——与 LessonHint.errorSignature（crossProjectSignature）
                // 同算法，保证全局池经验（__global__ 前缀入库签名）也能命中「再次失败 → 判无效」
                String curSignature = failureNormalizer.fingerprintNoProject(nf);
                if (curSignature == null || curSignature.isBlank()) {
                    continue;
                }
                // 与追踪条目比对错误签名（无项目签名：tool|category|code|paramsHash）
                for (LessonTrackEntry entry : sessionTracks.values()) {
                    if (curSignature.equals(entry.errorSignature)) {
                        // 同坑再次失败 → 经验无效（客观事实，即使 LLM 之前反馈过也以再次失败为准）
                        lessonRecordService.feedbackLesson(entry.lessonId, false);
                        sessionTracks.remove(entry.lessonId);
                        log.info("F3 自动反馈(无效): conversationId={}, lessonId={}, signature={}",
                                conversationId, entry.lessonId, curSignature);
                    }
                }
            }
        } catch (Exception e) {
            log.warn("F3 每轮检查失败（不影响主流程）: {}", e.getMessage());
        }
    }

    /**
     * 工具循环结束清算（F3）：会话结束时对剩余追踪条目自动验证。
     * baseline 对比防冲突：LLM 已主动 feedback（success/fail 计数比基线变化）→ 跳过；
     * 计数无变化 → 默认有效 → 自动 feedback(true)。
     * 语义：注入解法后直到会话结束都没再犯同样的错 ≈ 经验有效。
     * P3-8：清算路径不再受 TTL 限制（会话正常结束就该立即清算），
     * TTL 只由后台定时任务兜底清理异常中断的残留条目。
     */

    // ===== 成长体系 C2：对话级复盘 =====

    /**
     * 触发对话级复盘（C2）：工具循环自然结束、LLM 输出最终回复后，
     * 异步扫描本轮工具结果中的「失败信号」（含工具友好提示，不抛异常也能识别），
     * 命中则调 LLM 提炼根因/解法并沉淀经验。全程异步，绝不阻塞主流程。
     */
    private void triggerLessonReview(Long conversationId, Map<String, Object> apiRequest,
                                     List<Map<String, Object>> messages) {
        if (lessonReviewService == null) {
            return;
        }
        try {
            String turnId = (String) apiRequest.get("_turnId");
            String projectRoot = (String) apiRequest.get("_projectRoot");
            String model = (String) apiRequest.get("model");
            LLMClient ctxClient = (LLMClient) apiRequest.get("_llmClient");
            lessonReviewService.reviewTurnAsync(conversationId, turnId, projectRoot, messages, ctxClient, model);
        } catch (Exception e) {
            log.warn("触发对话复盘失败（不影响主流程）: conversationId={}, err={}", conversationId, e.getMessage());
        }
    }

    /**
     * 触发弯路通道（C3）：工具循环自然结束、最终回复已追加到 messages 后调用。
     * ① 先解析【方案取舍】块（LLM 主动汇报 → 直接入库 DETOUR，短路 C3 提炼）；
     * ② 未命中块 → 信号扫描（用户否定 / LLM 自述换方案）→ 命中则异步 LLM 判定提炼。
     * 全程异步，绝不阻塞主流程。
     */
    private void triggerDetourReview(Long conversationId, Map<String, Object> apiRequest,
                                     List<Map<String, Object>> messages) {
        if (lessonDetourService == null) {
            return;
        }
        try {
            String turnId = (String) apiRequest.get("_turnId");
            String projectRoot = (String) apiRequest.get("_projectRoot");
            String model = (String) apiRequest.get("model");
            LLMClient ctxClient = (LLMClient) apiRequest.get("_llmClient");
            String projectKey = failureNormalizer.extractProjectKey(projectRoot);

            // ① 【方案取舍】块：LLM 主动汇报 → 直接入库（source=llm），短路 C3 提炼
            String finalAnswer = extractFinalAssistantContent(messages);
            DetourBlockParser.DetourBlock block = detourBlockParser.parse(finalAnswer);
            if (block != null) {
                lessonDetourService.recordDetourBlock(projectKey, block);
                log.info("方案取舍块入库 DETOUR: project={}, goal={}", projectKey, block.getGoal());
                return;
            }

            // ② 信号扫描 → 异步判定提炼（无信号零成本跳过）
            lessonDetourService.detourReviewAsync(conversationId, turnId, projectKey, messages, ctxClient, model);
        } catch (Exception e) {
            log.warn("触发弯路通道失败（不影响主流程）: conversationId={}, err={}", conversationId, e.getMessage());
        }
    }

    /** 提取最后一条 assistant 消息的 content（供【方案取舍】块解析） */
    private String extractFinalAssistantContent(List<Map<String, Object>> messages) {
        for (int i = messages.size() - 1; i >= 0; i--) {
            Map<String, Object> msg = messages.get(i);
            if ("assistant".equals(msg.get("role"))) {
                Object content = msg.get("content");
                if (content != null && !String.valueOf(content).isBlank()) {
                    return String.valueOf(content);
                }
            }
        }
        return null;
    }

    /**
     * M3：从 API 请求中提取图像块（供工具循环重建消息时复用；不存在/为空返回空列表）
     */
    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> extractImageBlocks(Map<String, Object> apiRequest) {
        Object obj = apiRequest.get("_imageBlocks");
        if (obj instanceof List<?> list && !list.isEmpty()) {
            return (List<Map<String, Object>>) list;
        }
        return List.of();
    }

    /**
     * P2 任务启动 DETOUR 自动注入：新用户消息进入工具循环前，
     * 用用户消息关键词检索弯路经验（type=detour），命中则把弯路预警**追加到当前用户消息末尾**。
     *
     * <p><b>⚠️ 为什么必须追加到 user 消息，而不是新增 system 消息（2026-11-17 修复）</b>：
     * 旧实现把预警作为一条新的 system 消息插到「全部 system 之后、第一条历史消息之前」，
     * 于是后面每一条历史消息都整体后移一位 —— DeepSeek 的前缀缓存要求「本次 prompt 是上次的真前缀」，
     * 从插入点起全部不再匹配。实测后果：{@code llm_token_usage} 里 iteration=0 的
     * {@code cache_hit_tokens} 直接归零，125K 上下文每次首 token 要 30 秒。
     * 追加到 user 消息则只影响「本轮新增内容」，前缀（system + 历史）一字不动，缓存继续命中。</p>
     *
     * <p>同时修复去重失效：旧实现调用 {@link #markDetourHintInjected} 却丢弃返回值，
     * 导致「会话级只注入一次」从未生效 —— 每轮都注入，且检索结果随当前消息变化，
     * 等于每轮都在改写请求。现在先查后写，真正实现会话级去重。</p>
     */
    /**
     * 会话级弯路预警文本缓存：同一会话每轮注入必须<b>一字不差</b>。
     *
     * <p>弯路预警的检索结果依赖「本轮用户消息关键词」，天然不确定；若每轮重新检索，
     * system 段每轮都变 → 前缀缓存全断。这里按会话缓存首次命中文本，后续所有轮次复用同一份字节。</p>
     *
     * <p><b>2026-11-17 升级为跨进程持久化</b>（{@link DetourHintCacheStore}）：原先只用进程内 Map，
     * 进程重启后缓存清空 → 重新检索出不同文本（检索依赖本轮关键词）→ 注入第一条 system →
     * 从第一个 token 起全部不匹配。实测 {@code iteration=0} 全量 miss：
     * {@code 输入=154490(命中0/未命中154490)}、费用 {@code ¥0.155}，是同轮内命中时（{@code ¥0.007}）的 21 倍。
     * 现在文本落盘到 {@code <userData>/runtime/detour-hint-cache.json}（带 24h TTL），
     * 重启后仍复用同一份字节，不再产生「重启即 miss」。</p>
     */
    @Autowired
    private DetourHintCacheStore detourHintCacheStore;

    // sessionLessonHintCache / takeLessonHintOnce 已移除：工具失败提示改为落库 + 直接追加到消息列表。
    // kbSectionSnapshot / resolveKbSectionSnapshot 已移除：任务台账必须每轮反映最新进度，
    // 会话级快照会把「做到第几步」冻结在开工那一刻。

    /**
     * 移除请求体中消息内部的 {@code _} 前缀字段（如 {@code _messageType}），避免发给 LLM。
     *
     * <p>顶层 {@code _} 字段由调用方移除；这里只处理 messages 列表，深拷贝后替换，
     * 不修改原始消息列表，保证后续迭代的指纹与重建态仍能识别注入块。</p>
     */
    @SuppressWarnings("unchecked")
    private void stripInternalMessageFields(Map<String, Object> requestBody) {
        if (requestBody == null) {
            return;
        }
        Object messagesObj = requestBody.get("messages");
        if (!(messagesObj instanceof List<?> messageList)) {
            return;
        }
        List<Map<String, Object>> cleanedMessages = new ArrayList<>(messageList.size());
        for (Object item : messageList) {
            if (item instanceof Map<?, ?> messageMap) {
                /*
                 * ★ 前缀缓存决定性收口（2026-12-01）：
                 *   所有出站消息统一走 OutboundMessageNormalizer.reorder ——
                 *   ① 按 role 固定字段顺序（assistant: role→content?→tool_calls→reasoning_content；
                 *      tool: role→tool_call_id→content）；
                 *   ② 丢弃非协议字段（tool_name、_messageType 等）；
                 *   ③ tool.content 的 null 归一为空串。
                 *   当轮内存态（工具循环追加）与跨轮重建态（DB 历史）都必经此出口，
                 *   出站字节因此逐字节一致，跨轮首枪不再整段失效。
                 */
                cleanedMessages.add(OutboundMessageNormalizer.reorder(messageMap));
            }
        }
        requestBody.put("messages", cleanedMessages);
    }

    /**
     * 取「当前上下文里仍然可见的」上一份项目说明书注入内容；没有或已被压缩覆盖时返回 {@code null}。
     *
     * <p><b>为什么要判断「是否被压缩覆盖」</b>：压缩后那条注入块被水位线挡在上下文之外，
     * 模型已经看不到它了。此时若还按「内容没变」跳过注入，模型会在毫无提示的情况下丢失项目约定——
     * 它不会报错，只会安静地开始不按规矩办事，这是最坏的一种失效方式：
     * 用户以为规矩还在生效，实际早就没了。</p>
     *
     * <p><b>为什么用数据库而不是内存指纹</b>：数据库是「这个会话到底存了什么」的唯一事实来源。
     * 内存方案在服务重启后会丢失（导致重复注入一次全文，虽无害但白花钱），
     * 多会话并发时还容易串味（导致新会话漏注入，属于功能失效）。</p>
     *
     * @param conversationId 会话 ID
     * @return 仍可见的上一份内容；不可见、不存在、或查询失败时返回 {@code null}（宁可多注入一次）
     */
    private String latestVisibleAgentsContent(Long conversationId) {
        if (conversationId == null) {
            return null;
        }
        try {
            ConversationMessage latest = conversationMessageMapper.selectLatestByMessageType(
                    conversationId, MessagePersister.TYPE_INJECT_AGENTS);
            if (latest == null || latest.getContent() == null || latest.getContent().isBlank()) {
                return null;
            }
            long watermark = compactionService.loadSnapshot(conversationId).watermark();
            if (watermark > 0 && latest.getId() != null && latest.getId() <= watermark) {
                // 已被压缩覆盖：模型看不到那条了，必须重新注入
                log.debug("项目说明书注入块已被压缩覆盖（id={} <= 水位线={}），本轮重新注入",
                        latest.getId(), watermark);
                return null;
            }
            return latest.getContent();
        } catch (Exception e) {
            // 查询失败按「需要注入」处理：多注入一次是良性代价，漏注入会让模型丢规矩
            log.debug("检查项目说明书历史注入状态失败（本轮按需注入）: {}", e.getMessage());
            return null;
        }
    }

    /**
     * 保存本轮 SYSTEM 注入块（幂等，失败不影响主流程）。
     *
     * @param conversationId 会话ID（数据库主键）
     * @param messageType    注入类型（MessagePersister.TYPE_INJECT_*）
     * @param content        注入内容
     * @param turnId         轮次编号（可为 null）
     */
    private void persistTurnInjection(Long conversationId, String messageType, String content, String turnId) {
        if (conversationId == null || messageType == null || content == null || content.isEmpty()) {
            return;
        }
        try {
            if (turnId != null && messagePersister.existsSystemInjection(conversationId, messageType, turnId)) {
                log.debug("本轮注入块已存在，跳过: type={}, turnId={}", messageType, turnId);
                return;
            }
            if (turnId == null) {
                log.warn("注入块缺少 turnId，无法按轮次幂等，按每轮落库处理: type={}, conversationId={}",
                        messageType, conversationId);
            }
            messagePersister.saveSystemInjection(conversationId, messageType, content, turnId);
            log.info("SYSTEM注入块已落库: type={}, turnId={}, length={}", messageType, turnId, content.length());
        } catch (Exception e) {
            log.warn("SYSTEM注入块落库失败（不影响主流程）: type={}, turnId={}, err={}",
                    messageType, turnId, e.getMessage());
        }
    }

    /**
     * 构建本轮弯路预警文本（复用会话级缓存，落库后再注入）。
     */
    private String buildDetourHintForTurn(Long conversationId, String userText, String projectRoot) {
        if (lessonRecordService == null || conversationId == null || userText == null || userText.isBlank()) {
            return null;
        }
        try {
            String hintText = detourHintCacheStore.get(conversationId);
            if (hintText == null) {
                String keyword = userText.length() > 300 ? userText.substring(0, 300) : userText;
                String projectKey = failureNormalizer.extractProjectKey(projectRoot);
                String result = lessonSearchService.searchLessons(projectKey, null, null, keyword, null, Lesson.TYPE_DETOUR);
                if (result == null || !result.startsWith("📚")) {
                    detourHintCacheStore.put(conversationId, "");
                    return null;
                }
                hintText = result;
                detourHintCacheStore.put(conversationId, hintText);
            }
            if (hintText.isEmpty()) {
                return null;
            }
            return DETOUR_HINT_MARK + hintText;
        } catch (Exception e) {
            log.warn("弯路预警构建失败（已跳过）: {}", e.getMessage());
            return null;
        }
    }

    /**
     * 构建本轮附件提示文本（旧附件段 + 文档资产段），并把图片资产 ID 收集到 imageAssetIdsOut。
     */
    private String buildAttachmentSectionForTurn(ChatRequest request, Long userId, List<Long> imageAssetIdsOut) {
        StringBuilder attachSection = new StringBuilder();
        List<String> attachmentIds = request.getAttachmentIds();
        if (attachmentIds != null && !attachmentIds.isEmpty()) {
            attachSection.append("\n\n---\n");
            attachSection.append("[系统提示] 用户上传了以下附件，如需读取内容请调用 chat_attachment 工具（action=read_by_attachment）：\n");
            for (String attId : attachmentIds) {
                AttachmentStore.AttachmentMeta meta = attachmentStore.getMeta(attId);
                if (meta != null) {
                    attachSection.append("- attachment_id: ").append(attId)
                            .append(", 文件名: ").append(meta.getFileName())
                            .append(", 类型: ").append(meta.getType())
                            .append(", 大小: ").append(formatFileSize(meta.getSize())).append("\n");
                }
            }
            attachSection.append("---\n");
        }
        List<Long> allFileAssetIds = request.getFileAssetIds();
        if (allFileAssetIds != null && !allFileAssetIds.isEmpty()) {
            List<FileAsset> fileAssets = fileAssetService.getOwnedAssets(allFileAssetIds, userId);
            StringBuilder docLines = new StringBuilder();
            for (FileAsset fa : fileAssets) {
                if (fa.getMimeType() != null && fa.getMimeType().startsWith("image/")) {
                    if (imageAssetIdsOut != null) {
                        imageAssetIdsOut.add(fa.getId());
                    }
                } else {
                    docLines.append("- file_asset_id: ").append(fa.getId())
                            .append(", 文件名: ").append(fa.getFilename())
                            .append(", 类型: ").append(fa.getMimeType())
                            .append(", 大小: ").append(formatFileSize(fa.getSize())).append("\n");
                }
            }
            if (docLines.length() > 0) {
                attachSection.append("\n\n---\n");
                attachSection.append("[系统提示] 用户上传了以下文档附件（本地存储），如需读取内容请调用 chat_attachment 工具（action=read_by_file_asset）：\n");
                attachSection.append(docLines);
                attachSection.append("---\n");
            }
        }
        return attachSection.length() == 0 ? null : attachSection.toString();
    }

    /**
     * 构建图片引用占位文本：只标记「本轮曾有图片」，不保存图片二进制。
     */
    private String buildImageRefMark(List<Long> imageAssetIds) {
        if (imageAssetIds == null || imageAssetIds.isEmpty()) {
            return null;
        }
        StringBuilder ids = new StringBuilder();
        for (Long id : imageAssetIds) {
            if (ids.length() > 0) {
                ids.append(",");
            }
            ids.append(id);
        }
        return "\n\n[图片引用] 本轮用户消息包含 " + imageAssetIds.size()
                + " 张图片（file_asset_id=" + ids + "），图片内容由独立图像通道传输，此处仅保留引用标记。";
    }

    // DYNAMIC_BLOCK_MARK / placeDynamicBlocksAtTail / dynamicBlockMessage 已移除：
    // 执行模式、目录知识库、工具失败提示均改为落库，按数据库 id 顺序固定，不再每次请求前重排。

    /**
     * 把一段文本追加到<b>第一条 system 消息</b>末尾。
     *
     * <p><b>为什么统一走这里（2026-11-24 修复）</b>：这些注入项（执行模式指令、compact 说明、
     * 技能目录、弯路预警、知识库摘要）都不落库，每轮重建后靠内存重新注入。它们的位置必须满足
     * 「绝对固定」，否则跨轮重建时历史里没有它们，位置错位会让断裂点落到上一轮中段
     * （弯路预警 2026-11-17 实测：其后 14 次工具结果 ≈14 万字符全部作废，TTFB 14~25 秒）。
     * 拼到第一条 system 末尾是唯一「位置绝对固定」且「不额外占用消息槽位」的做法。</p>
     *
     * <p>同时要求调用方保证<b>文本稳定 + 拼接顺序稳定</b>：一旦某段文本每轮不同（时间戳、
     * 统计数字、异步刷新的文件内容），这里就会成为全量未命中的起点。</p>
     *
     * @param messages 消息列表（就地修改）
     * @param text     要追加的文本（调用方自行带前导空行）
     * @param tag      日志标签
     */
    private void appendToFirstSystem(List<Map<String, Object>> messages, String text, String tag) {
        if (messages == null || messages.isEmpty() || text == null || text.isEmpty()) {
            return;
        }
        for (Map<String, Object> msg : messages) {
            if (!"system".equals(msg.get("role"))) {
                continue;
            }
            // 只允许追加到真实系统提示词：inject_* 注入块是独立历史消息，禁止把内容合并进去
            Object type = msg.get("_messageType");
            if (type != null && !"base_system".equals(type)) {
                continue;
            }
            Object contentObj = msg.get("content");
            if (contentObj instanceof String contentText && contentText.contains("[动态运行时注入]")) {
                continue;
            }
            if (contentObj instanceof String existing) {
                msg.put("content", existing + text);
                log.info("{}注入(system 段): 长度={}", tag, text.length());
            }
            return;
        }
    }

    // injectDetourHintAtTaskStart 已移除：弯路预警改为 buildDetourHintForTurn 落库注入。

    /** 弯路预警前缀标记：用于幂等判断（同一消息重复拼接会让内容每轮漂移） */
    private static final String DETOUR_HINT_MARK = "[踩坑经验-弯路预警]";

    /**
     * 空回合的可见提示文案（2026-11-18 新增）。
     *
     * <p><b>为什么必须有</b>：模型在超长上下文中偶尔会「思考完直接 stop」——
     * {@code finish_reason=stop}、{@code completion_tokens} 大多花在 {@code reasoning_tokens}、
     * {@code delta.content} 一个字符都没吐（实测 iteration=0 时 reasoning=669~1817 tokens、content 全空）。
     * 旧实现有两条错误兜底：</p>
     * <ol>
     *   <li>把 {@code cleanSseContent(fullResponse)} 的返回值当正文 —— 而它会把「多帧拼接的原始 SSE JSON」
     *       原样返回（实测落库 62,192 字符），用户在前端看到 {@code {"choices":[...}}，
     *       主观就是「输出到一半秒断」；</li>
     *   <li>无工具路径直接保存空消息 —— 前端显示一条空气泡，没有任何线索可查。</li>
     * </ol>
     * <p>工具循环路径已改走「空回合续写」（{@code _finishReason=empty}）；
     * 无工具路径无法续写，因此用本文案替代，让用户明确知道发生了什么以及可以怎么办。</p>
     */
    private static final String EMPTY_ROUND_NOTICE =
            "⚠️ 模型本次未产出正文（思考完直接结束，常见于超长上下文）。"
                    + "可以直接重发一次，或降低思考档位 / 缩短上下文后重试。";


    /** P2 会话级去重：同会话是否已注入过任务启动弯路预警 */
    private boolean isDetourHintInjected(Long conversationId) {
        return lessonHintInjected.containsKey(conversationId + ":detour-start");
    }

    private boolean markDetourHintInjected(Long conversationId) {
        String key = conversationId + ":detour-start";
        long now = System.currentTimeMillis();
        Long prev = lessonHintInjected.putIfAbsent(key, now);
        return prev == null;
    }

    private void settleLessonTracking(Long conversationId) {
        if (conversationId == null || lessonRecordService == null) {
            return;
        }
        java.util.concurrent.ConcurrentHashMap<Long, LessonTrackEntry> sessionTracks =
                lessonTrackTable.remove(conversationId);
        if (sessionTracks == null || sessionTracks.isEmpty()) {
            return;
        }
        for (LessonTrackEntry entry : sessionTracks.values()) {
            try {
                com.example.agentdeepseek.knowledge.model.entity.Lesson current =
                        lessonRecordService.getLesson(entry.lessonId).orElse(null);
                if (current == null) {
                    continue; // 经验已被删除
                }
                int curSuccess = current.getSuccessCount() == null ? 0 : current.getSuccessCount();
                int curFail = current.getFailCount() == null ? 0 : current.getFailCount();
                if (curSuccess != entry.baselineSuccess || curFail != entry.baselineFail) {
                    // LLM 已主动反馈过（计数变化）→ 不重复记账
                    log.debug("F3 清算跳过（LLM 已主动反馈）: lessonId={}", entry.lessonId);
                    continue;
                }
                lessonRecordService.feedbackLesson(entry.lessonId, true);
                log.info("F3 自动反馈(有效): conversationId={}, lessonId={}", conversationId, entry.lessonId);
            } catch (Exception e) {
                log.warn("F3 清算单条失败（不影响其余）: lessonId={}, err={}", entry.lessonId, e.getMessage());
            }
        }
    }

    /**
     * P0-4：中断出口清理（只清理不判账）——会话异常/中断时移除该会话的注入追踪，
     * 不自动判有效（避免「未完成即判有效」的假阳性），也不留残留到 TTL 兜底前
     * 被后续失败误判为「再犯」（防误伤）。
     */
    private void clearLessonTracking(Long storageConversationId) {
        if (storageConversationId != null) {
            lessonTrackTable.remove(storageConversationId);
        }
    }

    /**
     * P1-D：把本会话「LLM 主动 search 命中」并入 F3 追踪表（工具线程经会话队列投递；
     * 已追踪过的条目保留原有基线，不覆盖）。登记后由既有「再犯检查/结束清算」自动验证。
     */
    private void drainSearchHitsToTrack(Long conversationId, Long storageConversationId) {
        if (conversationId == null || storageConversationId == null || lessonRecordService == null) {
            return;
        }
        List<LessonSearchService.SearchHitTrack> hits = lessonSearchService.drainSearchHits(conversationId);
        if (hits.isEmpty()) {
            return;
        }
        java.util.concurrent.ConcurrentHashMap<Long, LessonTrackEntry> sessionTracks =
                lessonTrackTable.computeIfAbsent(storageConversationId,
                        k -> new java.util.concurrent.ConcurrentHashMap<>());
        for (LessonSearchService.SearchHitTrack h : hits) {
            if (h.lessonId == null || h.errorSignature == null || h.errorSignature.isBlank()) {
                continue;
            }
            sessionTracks.putIfAbsent(h.lessonId,
                    new LessonTrackEntry(h.lessonId, h.errorSignature, h.baselineSuccess, h.baselineFail));
            log.info("search 命中并入 F3 追踪: conversationId={}, lessonId={}", storageConversationId, h.lessonId);
        }
    }

    /**
     * F3 后台兜底清理（P1-2）：定时扫描追踪表，清除超过 TTL 的残留条目。
     * 会话正常结束由 settleLessonTracking 即时清算，本任务只兜底异常中断
     * （服务崩溃、流中断、会话未正常结束）留下的过期条目，防内存膨胀。
     * 每 5 分钟执行一次；全程 try-catch，失败不影响主流程。
     */
    @Scheduled(fixedDelay = 5 * 60 * 1000L, initialDelay = 5 * 60 * 1000L)
    public void cleanExpiredLessonTracks() {
        try {
            long cutoff = System.currentTimeMillis() - LESSON_TRACK_TTL_MS;
            int removed = 0;
            for (java.util.concurrent.ConcurrentHashMap<Long, LessonTrackEntry> m : lessonTrackTable.values()) {
                java.util.Iterator<LessonTrackEntry> it = m.values().iterator();
                while (it.hasNext()) {
                    LessonTrackEntry e = it.next();
                    if (e.injectTime < cutoff) {
                        it.remove();
                        removed++;
                    }
                }
            }
            // 清理空的会话 Map，避免空壳会话残留
            lessonTrackTable.entrySet().removeIf(e -> e.getValue().isEmpty());
            if (removed > 0) {
                log.info("F3 定时清理过期追踪: 清理 {} 条, 剩余会话数={}, 剩余条目数={}",
                        removed, lessonTrackTable.size(), countTrackEntries());
            }
        } catch (Exception e) {
            log.warn("F3 定时清理失败（不影响主流程）: {}", e.getMessage());
        }
    }

    /** 统计追踪表总条目数（供日志/容量治理使用） */
    private int countTrackEntries() {
        int total = 0;
        for (java.util.concurrent.ConcurrentHashMap<Long, LessonTrackEntry> m : lessonTrackTable.values()) {
            total += m.size();
        }
        return total;
    }

    // ===== 评委评估（迭代超限处理） =====

    /**

    /**
     * 解析评委 JSON 响应
     * 支持处理被 ```json 代码块包裹的情况
     */
    private ToolLoopManager.JudgeResult parseJudgeResult(String response) {
        return toolLoopManager.parseJudgeResult(response);
    }

    /**
     * 构建评委评估上下文
     * 将消息按轮次拆分（每轮以 user/system 消息开始），
     * 前序轮次仅作简要摘要，当前轮次的工具调用和结果详细展示，
     * 确保评委聚焦于当前伦次的对话和任务。
     */
    private String buildJudgeContext(List<Map<String, Object>> messages) {
        return toolLoopManager.buildJudgeContext(messages);
    }

    /**
     * 调用子 agent 评委评估任务进展
     * 迭代超限时，不直接报错退出，而是让评委分析是否应该继续
     */
    private Flux<String> evaluateWithJudge(Long conversationId, Long storageConversationId,
                                           Map<String, Object> initialApiRequest,
                                           List<Map<String, Object>> messages, int iteration, int maxIterations) {
        // 1. 构建评委上下文
        String judgeContext = buildJudgeContext(messages);

        // 2. 加载评委提示词
        String judgePrompt = PromptUtil.getPrompt("judge_prompt.txt");
        if (judgePrompt == null || judgePrompt.isEmpty()) {
            log.warn("评委提示词加载失败，使用默认拒绝策略");
            return Flux.just(createReasoningSSEEvent("评委提示词加载失败，任务自动终止。"));
        }

        // 3. 调用评委 API（跟随主Agent的Provider选择）
        LLMClient judgeClient = (LLMClient) initialApiRequest.get("_llmClient");
        String judgeProviderCode = judgeClient != null ? judgeClient.getProviderCode() : null;
        return Mono.fromCallable(() -> deepSeekAnalyzer.analyzeWithoutThinking(judgePrompt, judgeContext, 180, judgeProviderCode))
                .subscribeOn(Schedulers.boundedElastic())
                .flatMapMany(response -> {
                    // 4. 解析 JSON 响应
                    ToolLoopManager.JudgeResult result = parseJudgeResult(response);
                    if (result == null) {
                        log.warn("评委响应解析失败，转为询问用户是否继续: {}", response);
                        // 透传失败原因（如 HTTP 401、重试失败等），避免"评估失败无原因"
                        String failReason = (response != null && response.startsWith("错误："))
                                ? response.substring("错误：".length())
                                : "评委响应格式不正确（未返回有效 JSON）";
                        // ★ 需求变更（2026-10-17）：无法判定时不再自动终止，交由用户决定「结束」或「继续并扩容」
                        return askUserForIterationDecision(conversationId, storageConversationId, initialApiRequest,
                                messages, iteration, maxIterations,
                                "评委评估失败（无法判定任务进展）", failReason, null);
                    }

                    if ("extend".equals(result.judgment)) {
                        /*
                          下界必须是 1（2026-12-07 修复）：additional=0 时新上限不增长，重入后
                          iteration >= maxIterations 立刻再次成立 → 反复调用评委；且累计扩容
                          merge(0) 不增长，MAX_JUDGE_GRANTED_ITERATIONS 兜底永不触发，任务不收敛。
                         */
                        int additional = Math.max(1, Math.min(result.additionalIterations, 30)); // 单次 1~30
                        int newMaxIterations = maxIterations + additional;
                        // 累计已批准的扩展次数
                        int newTotalGranted = judgeGrantedIterations.merge(conversationId, additional, Integer::sum);

                        log.info("评委评估：extend +{}，当前累计扩展 {}，新上限 {}",
                                additional, newTotalGranted, newMaxIterations);

                        String extendEvent = createReasoningSSEEvent(
                                "**🤖 评委评估：任务进展正常，继续执行**\n\n" +
                                        "**理由：** " + result.reason + "\n\n" +
                                        "**当前进度：** " + result.summary + "\n\n" +
                                        "**增加 " + additional + " 次迭代**（已累计扩展 " + newTotalGranted + "/" + MAX_JUDGE_GRANTED_ITERATIONS + " 次）");

                        return Flux.just(extendEvent)
                                .concatWith(handleToolCallIteration(
                                        conversationId, storageConversationId, initialApiRequest,
                                        messages, iteration, newMaxIterations));
                    } else {
                        // ★ 需求变更（2026-10-17）：评委否决不再直接终止任务，改为询问用户：
                        //   「结束任务」或「继续执行并扩容 N 次」（用户选择后按其意愿继续/终止）
                        log.info("评委评估：reject，转为询问用户是否继续执行");
                        return askUserForIterationDecision(conversationId, storageConversationId, initialApiRequest,
                                messages, iteration, maxIterations,
                                "评委评估未通过", result.reason, result.summary);
                    }
                })
                .onErrorResume(e -> {
                    log.error("评委评估调用失败，启用降级判定", e);
                    // 降级判定：评委 API 不可用（网络/DNS/HTTP 等异常）时不直接终止任务，
                    // 参考子 Agent 评委逻辑：检查最近是否有实质进展（成功的工具调用）
                    boolean hasProgress = judgeFallbackHasProgress(messages);
                    if (hasProgress) {
                        // 先看当前累计扩容是否已达上限：达到则交给用户决定（不再自动终止）
                        int totalNow = judgeGrantedIterations.getOrDefault(conversationId, 0);
                        if (totalNow >= MAX_JUDGE_GRANTED_ITERATIONS) {
                            log.warn("评委降级扩展累计 {} 次，已达上限，转为询问用户", totalNow);
                            return askUserForIterationDecision(conversationId, storageConversationId, initialApiRequest,
                                    messages, iteration, maxIterations,
                                    "评委调用失败，且累计扩容已达上限", e.getMessage(), null);
                        }
                        // 检测到进展 → 宽松策略：少量扩展迭代继续执行，避免网络抖动误杀任务
                        int additional = 5;
                        int newMaxIterations = maxIterations + additional;
                        int newTotalGranted = judgeGrantedIterations.merge(conversationId, additional, Integer::sum);
                        log.warn("评委降级判定：检测到实质进展，继续执行 +{}，累计扩展 {}", additional, newTotalGranted);
                        String extendEvent = createReasoningSSEEvent(
                                "**🤖 评委评估：调用失败，已降级为本地判定（检测到任务进展，继续执行）**\n\n" +
                                        "**失败原因：** " + e.getMessage() + "\n\n" +
                                        "**判定依据：** 最近有成功的工具调用，判定任务有进展\n\n" +
                                        "**增加 " + additional + " 次迭代**（已累计扩展 " + newTotalGranted + "/" + MAX_JUDGE_GRANTED_ITERATIONS + " 次）");
                        return Flux.just(extendEvent)
                                .concatWith(handleToolCallIteration(
                                        conversationId, storageConversationId, initialApiRequest,
                                        messages, iteration, newMaxIterations));
                    } else {
                        // ★ 需求变更（2026-10-17）：无法判定进展时也不直接终止，交由用户决定
                        log.warn("评委降级判定：最近无成功工具调用，转为询问用户是否继续");
                        return askUserForIterationDecision(conversationId, storageConversationId, initialApiRequest,
                                messages, iteration, maxIterations,
                                "评委调用失败，且本地判定无进展", e.getMessage(), null);
                    }
                });
    }

    /**
     * 迭代上限 / 评委否决时，询问用户「是否继续执行」以及「本次扩容多少次」。
     *
     * <p><b>业务背景（2026-10-17 需求）</b>：评委机制原先是「不通过就直接终止任务」、
     * 「累计扩容达上限也直接终止」。现改为把决定权交给用户：</p>
     * <ul>
     *   <li>评委判定不通过（reject）→ 询问用户：结束任务 / 继续并扩容；</li>
     *   <li>评委评估失败或调用异常（无法判定）→ 同样询问用户，不再自动终止；</li>
     *   <li>累计扩容达到 {@link #MAX_JUDGE_GRANTED_ITERATIONS} → 询问用户，用户同意则继续扩容。</li>
     * </ul>
     *
     * <p><b>交互链路</b>：复用 ask_user 的 pendingQuestion 机制——发送 {@code iteration_confirm}
     * 事件 → 前端渲染「结束任务 / 继续并扩容」面板 → 用户选择后回答 → 唤醒等待的 Flux →
     * 按选择终止或扩容后继续工具循环。等待超时（{@link #AUTH_WAIT_TIMEOUT_MINUTES} 分钟）按「结束任务」处理，
     * 并清理待处理问题，避免悬挂。</p>
     *
     * @param title        面板标题（如「评委评估未通过」「累计扩容已达上限」）
     * @param judgeReason  评委给的理由（可为空）
     * @param judgeSummary 评委给的进度摘要（可为空）
     */
    private Flux<String> askUserForIterationDecision(Long conversationId, Long storageConversationId,
                                                      Map<String, Object> initialApiRequest,
                                                      List<Map<String, Object>> messages,
                                                      int iteration, int maxIterations,
                                                      String title, String judgeReason, String judgeSummary) {
        /*
          委托场景（agent_invoke）不向终端用户弹框。

          B 是被 A 委托执行的，它的上级是 A 而不是用户：
            · 弹框挂在 B 的会话里，用户通常看不到 → 只能干等 AUTH_WAIT_TIMEOUT_MINUTES 分钟超时；
            · A 若 await=true 也在同步阻塞，整条委托链路一起卡住；
            · pending_question_uuid 落库后，用户下次打开 B 会话还会看到一个过期确认框。

          正确语义：B 全程自动，到上限就停，把「到哪里了 / 为什么停」打包回 A，
          由 A 决定「续跑（continue_session + max_iterations）」还是「结束并重新拆解委托」。
         */
        if (Boolean.TRUE.equals(initialApiRequest.get("_internalTrust"))) {
            log.info("委托任务达到迭代上限，跳过用户确认直接结束并回报调用方: conversationId={}, title={}, iteration={}/{}",
                    conversationId, title, iteration, maxIterations);
            return endDelegatedByIterationLimit(conversationId, title, judgeReason, judgeSummary,
                    iteration, maxIterations);
        }
        /*
          无人值守（定时任务，2026-12-08）：没有用户可以回答确认框。

          走到本方法说明评委已否决/无法判定，若仍按用户直聊的流程弹框，
          只会白等 5 分钟超时、任务必然停摆。改为自动决策：
            · 最近有实质进展 + 累计扩容未满 → 自动再续 10 轮（避免小任务被 50 轮误杀）；
            · 无进展或扩容已满 → 明确结束，并把原因/进度写进事件，用户回来能看到为什么停。
          不写 pendingQuestionStore、不落库 —— 没有待回答的问题，就不该留下过期确认框。
         */
        if (Boolean.TRUE.equals(initialApiRequest.get("_unattended"))) {
            int totalNow = judgeGrantedIterations.getOrDefault(conversationId, 0);
            boolean unattendedHasProgress = judgeFallbackHasProgress(messages);
            if (unattendedHasProgress && totalNow < MAX_JUDGE_GRANTED_ITERATIONS) {
                int additional = 10;
                int newMaxIterations = maxIterations + additional;
                int newTotalGranted = judgeGrantedIterations.merge(conversationId, additional, Integer::sum);
                log.info("无人值守任务到达迭代上限，检测到进展，自动续轮 +{}: conversationId={}, 新上限={}, 累计扩展={}/{}",
                        additional, conversationId, newMaxIterations, newTotalGranted, MAX_JUDGE_GRANTED_ITERATIONS);
                return Flux.just(createReasoningSSEEvent(
                                "**🤖 定时任务自动续轮**\n\n"
                                        + "**原因：** " + title + "\n\n"
                                        + "**判定依据：** 最近有成功的工具调用，任务仍在推进\n\n"
                                        + "**增加 " + additional + " 次迭代**（已累计扩展 "
                                        + newTotalGranted + "/" + MAX_JUDGE_GRANTED_ITERATIONS + " 次）"))
                        .concatWith(handleToolCallIteration(conversationId, storageConversationId,
                                initialApiRequest, messages, iteration, newMaxIterations));
            }
            log.warn("无人值守任务到达迭代上限且无进展/扩容已满，明确结束: conversationId={}, title={}, iteration={}/{}, granted={}/{}",
                    conversationId, title, iteration, maxIterations, totalNow, MAX_JUDGE_GRANTED_ITERATIONS);
            return Flux.just(createReasoningSSEEvent(
                    "**🛑 定时任务已结束（到达轮次上限）**\n\n"
                            + "**原因：** " + title + "\n\n"
                            + (judgeReason != null && !judgeReason.isBlank() ? "**评委意见：** " + judgeReason + "\n\n" : "")
                            + (judgeSummary != null && !judgeSummary.isBlank() ? "**当前进度：** " + judgeSummary + "\n\n" : "")
                            + "**迭代：** " + iteration + " / " + maxIterations
                            + (unattendedHasProgress
                                ? "；累计扩容已达上限 " + totalNow + " / " + MAX_JUDGE_GRANTED_ITERATIONS
                                : "；最近无成功工具调用（判定无进展）")
                            + "\n\n无人值守任务不弹确认框。若需要更多轮次，请在任务设置中提高「轮次预算」后重新运行。"));
        }
        int totalGranted = judgeGrantedIterations.getOrDefault(conversationId, 0);
        StringBuilder sb = new StringBuilder();
        // 前缀标记供「页面刷新/切回重连」时识别面板类型（agent_task 只持久化 uuid+文本，不存 askType）
        sb.append("【任务迭代确认】\n");
        sb.append("**").append(title).append("**\n\n");
        if (judgeReason != null && !judgeReason.isBlank()) {
            sb.append("**理由：** ").append(judgeReason).append("\n\n");
        }
        if (judgeSummary != null && !judgeSummary.isBlank()) {
            sb.append("**当前进度：** ").append(judgeSummary).append("\n\n");
        }
        sb.append("**当前迭代：** ").append(iteration).append(" / ").append(maxIterations)
                .append("；**累计扩容：** ").append(totalGranted).append(" / ").append(MAX_JUDGE_GRANTED_ITERATIONS).append(" 次\n\n");
        sb.append("请选择「结束任务」，或「继续执行」并指定本次扩容的迭代次数。");
        String question = sb.toString();

        /*
           无 SSE 通道（2026-12-08 修复「卡住一直等待」）。

           前端已经断开（页面关闭 / 应用重启 / 切换会话后未重连）时，ask_user 事件发不出去——
           用户根本看不到确认框，等待只会白等满 5 分钟超时，期间会话看起来像「卡死」。
           这与「无人值守」是同一类问题：没有能回答问题的人，就不要等。

           处理：不落 pending_question（避免用户回来看到点不动的过期确认框），
           直接按「结束任务」收尾，并把原因写进事件，用户回来能看到为什么停。
         */
        if (!agentEventBus.hasSink(conversationId)) {
            log.warn("无 SSE 通道，跳过迭代确认等待（用户看不到确认框）: conversationId={}, title={}, iteration={}/{}",
                    conversationId, title, iteration, maxIterations);
            return Flux.just(createReasoningSSEEvent(
                    "**🛑 任务已暂停（到达轮次上限）**\n\n"
                            + "**原因：** " + title + "\n\n"
                            + "**说明：** 当前没有已连接的前端会话，无法弹出「继续 / 结束」确认框，"
                            + "因此按结束处理（不会白等 5 分钟超时）。\n\n"
                            + (judgeReason != null && !judgeReason.isBlank() ? "**评委意见：** " + judgeReason + "\n\n" : "")
                            + "**迭代：** " + iteration + " / " + maxIterations + "\n\n"
                            + "如需继续，请重新发送消息（会从当前进度接着做）。"));
        }

        String uuid = java.util.UUID.randomUUID().toString();
        com.example.agentdeepseek.model.dto.PendingQuestion pq =
                new com.example.agentdeepseek.model.dto.PendingQuestion(uuid, question, conversationId);
        pendingQuestionStore.put(uuid, pq);
        // 持久化到 agent_task：页面刷新/切回智能体后仍能弹出该确认框
        updatePendingQuestion(conversationId, uuid, question);

        log.info("等待用户确认是否继续任务: conversationId={}, title={}, iteration={}/{}, granted={}",
                conversationId, title, iteration, maxIterations, totalGranted);

        return Flux.just(createReasoningSSEEvent("⏸️ " + title + "，等待你确认是否继续…"))
                .concatWith(Flux.just(createAskUserEvent(uuid, question, "iteration_confirm")))
                .concatWith(Mono.fromFuture(pq.getFuture())
                        // 超时只覆盖「等待用户确认」阶段，回答后的扩容执行不计入
                        .timeout(java.time.Duration.ofMinutes(AUTH_WAIT_TIMEOUT_MINUTES))
                        .onErrorResume(e -> {
                            log.warn("等待用户迭代确认超时/异常: conversationId={}, title={}, err={}",
                                    conversationId, title, e.getMessage());
                            pendingQuestionStore.remove(uuid);
                            clearPendingQuestionByUuid(conversationId, uuid);
                            return Mono.just("__ITERATION_TIMEOUT__");
                        })
                        .flatMapMany(rawAnswer -> {
                            pendingQuestionStore.remove(uuid);
                            clearPendingQuestionByUuid(conversationId, uuid);

                            boolean keepGoing = false;
                            int additional = 0;
                            // 回答格式由 Controller 统一组合：__ACTION__:actionType:userMessage
                            if (rawAnswer != null && rawAnswer.startsWith("__ACTION__:")) {
                                String[] parts = rawAnswer.split(":", 3);
                                String action = parts.length > 1 ? parts[1] : "";
                                String payload = parts.length > 2 ? parts[2] : "";
                                if ("approve".equalsIgnoreCase(action)) {
                                    keepGoing = true;
                                    additional = parseIterationExtendCount(payload);
                                }
                            }

                            if (!keepGoing) {
                                log.info("用户选择结束任务: conversationId={}, title={}", conversationId, title);
                                return Flux.just(createReasoningSSEEvent(
                                        "**🛑 任务已结束（按你的选择）**\n\n"
                                                + (judgeReason != null && !judgeReason.isBlank()
                                                    ? "**评委意见：** " + judgeReason + "\n\n" : "")
                                                + (judgeSummary != null && !judgeSummary.isBlank()
                                                    ? "**进度摘要：** " + judgeSummary : "")));
                            }

                            int safeAdditional = Math.max(1, Math.min(additional, 200));
                            int newMaxIterations = maxIterations + safeAdditional;
                            int newTotalGranted = judgeGrantedIterations.merge(conversationId, safeAdditional, Integer::sum);
                            log.info("用户选择继续任务: conversationId={}, +{} 次, 新上限={}, 累计扩容={}",
                                    conversationId, safeAdditional, newMaxIterations, newTotalGranted);

                            return Flux.just(createReasoningSSEEvent(
                                            "**▶️ 已按你的选择继续执行**\n\n"
                                                    + "**增加 " + safeAdditional + " 次迭代**（累计扩容 "
                                                    + newTotalGranted + " / " + MAX_JUDGE_GRANTED_ITERATIONS + " 次）"))
                                    .concatWith(handleToolCallIteration(conversationId, storageConversationId,
                                            initialApiRequest, messages, iteration, newMaxIterations));
                        }));
    }

    /**
     * 委托任务（agent_invoke 的 B）达到迭代上限时的收尾。
     *
     * <p><b>为什么不能弹用户确认</b>：B 的会话用户通常不在看，弹框只会让 A 和 B 一起空等
     * {@link #AUTH_WAIT_TIMEOUT_MINUTES} 分钟直到超时；且 pending_question 落库后会在用户下次
     * 打开 B 会话时冒出一个过期确认框。</p>
     *
     * <p><b>这里的处理</b>：不写 pendingQuestionStore、不写 agent_task.pending_question_*，
     * 只把「到上限」的原因写进 agent_task.error_message（前缀 {@code ITERATION_LIMIT}），
     * 由 {@code AgentInvokeServiceImpl.packResult} 识别并打包成结构化结果交回 A；
     * A 据此决定续跑（continue_session + max_iterations）还是重新拆解委托。</p>
     */
    private Flux<String> endDelegatedByIterationLimit(Long conversationId, String title,
                                                      String judgeReason, String judgeSummary,
                                                      int iteration, int maxIterations) {
        StringBuilder reason = new StringBuilder("ITERATION_LIMIT|");
        reason.append("迭代 ").append(iteration).append("/").append(maxIterations);
        if (title != null && !title.isBlank()) {
            reason.append("｜").append(title);
        }
        if (judgeReason != null && !judgeReason.isBlank()) {
            reason.append("｜评委意见：").append(judgeReason.replaceAll("\\s+", " ").trim());
        }
        String msg = reason.length() > 500 ? reason.substring(0, 500) : reason.toString();
        try {
            // 只写原因、不改 status：流正常结束后由完成回调统一置 completed，error_message 会保留
            jdbcTemplate.update(
                    "UPDATE agent_task SET error_message = ?, updated_at = NOW() WHERE conversation_id = ? AND status = 'running'",
                    msg, conversationId);
        } catch (Exception e) {
            log.debug("记录委托迭代上限原因失败（忽略）: conversationId={}, err={}", conversationId, e.getMessage());
        }
        return Flux.just(createReasoningSSEEvent(
                "**⏹️ 委托任务达到迭代上限（" + iteration + "/" + maxIterations + "），已停止并把进度回报给调用方**\n\n"
                        + (judgeSummary != null && !judgeSummary.isBlank()
                            ? "**当前进度：** " + judgeSummary + "\n\n" : "")
                        + "调用方（A）可用 `agent_invoke action=invoke mode=continue_session` 追加 `max_iterations` 续跑，"
                        + "或把未完成部分拆小后重新委托。"));
    }

    /**
     * 解析用户选择的扩容次数；非法/缺省时给默认值 20（前端按钮传 10/20/50）。
     */
    private int parseIterationExtendCount(String payload) {
        try {
            if (payload != null && !payload.isBlank()) {
                return Integer.parseInt(payload.trim());
            }
        } catch (Exception e) {
            log.debug("扩容次数解析失败，使用默认值 20: {}", payload);
        }
        return 20;
    }

    /**
     * 评委降级判定：检查最近是否有实质进展（成功的工具调用）
     * <p>
     * 评委 API 调用失败（DNS/网络/HTTP 异常等）时使用本地启发式逻辑，
     * 避免一次网络抖动直接终止整个任务。与 AgentForkManager 的子 Agent 评委降级逻辑一致。
     * </p>
     */
    private boolean judgeFallbackHasProgress(List<Map<String, Object>> messages) {
        for (int i = messages.size() - 1; i >= Math.max(0, messages.size() - 6); i--) {
            Map<String, Object> msg = messages.get(i);
            if ("tool".equals(msg.get("role"))) {
                String content = (String) msg.get("content");
                if (content != null && !content.contains("错误") && !content.contains("失败")) {
                    return true;
                }
            }
        }
        return false;
    }

    /**
     * 合并工具调用增量：委托 {@link ToolLoopManager#mergeToolCalls}（2026-12-08 抽公共，唯一写法）。
     * 主链路与子Agent 流式聚合器共用同一份实现，避免两份副本漂移。
     */
    private Map<Integer, ObjectNode> mergeToolCalls(Map<Integer, ObjectNode> accumulatedToolCalls, JsonNode deltaToolCalls) {
        return toolLoopManager.mergeToolCalls(accumulatedToolCalls, deltaToolCalls);
    }

    /**
     * 检查累积的工具调用是否完整
     * @param accumulatedToolCalls 累积的工具调用映射
     * @return 是否完整
     */
    private boolean isToolCallsComplete(Map<Integer, ObjectNode> accumulatedToolCalls) {
        return toolLoopManager.isToolCallsComplete(accumulatedToolCalls);
    }

    /** 工具调用累积状态（2026-12-08：区分「参数写错」与「流被截断」，委托 ToolLoopManager 唯一实现） */
    private ToolLoopManager.ToolCallCheckStatus checkToolCallsStatus(Map<Integer, ObjectNode> accumulatedToolCalls) {
        return toolLoopManager.checkToolCallsStatus(accumulatedToolCalls);
    }

    /**
     * 从 API 请求体中解析本次调用实际使用的 Provider 编码。
     *
     * <p>请求体里的 {@code _llmClient} 是内部字段（发送前会被剔除）。选择它的理由：
     * 它代表「本次真正要请求的平台」，比读全局默认 Provider 更准确——用户可以为
     * 不同会话/Agent 绑定不同 Provider，只有从这里取到才能正确套用各自的上下文上限
     * （见 {@link DeepSeekConfig#resolveMaxContextTokens(String)}）。</p>
     *
     * @param apiRequest API 请求体（可为 null）
     * @return Provider 编码；取不到时返回 {@code null}，此时各处回退全局上限
     */
    private String resolveProviderCode(Map<String, Object> apiRequest) {
        if (apiRequest == null) {
            return null;
        }
        Object client = apiRequest.get("_llmClient");
        if (client instanceof LLMClient llmClient) {
            return llmClient.getProviderCode();
        }
        return null;
    }

    /**
     * 将累积的工具调用映射转换为JsonNode数组
     * @param accumulatedToolCalls 累积的工具调用映射
     * @return JsonNode数组
     */
    private JsonNode convertAccumulatedToolCallsToArray(Map<Integer, ObjectNode> accumulatedToolCalls) {
        return toolLoopManager.convertAccumulatedToolCallsToArray(accumulatedToolCalls);
    }

    /**
     * 创建包含reasoning_content的SSE事件
     * @param reasoningContent reasoning_content字段的内容
     * @return SSE格式字符串 "data: {...}"
     */
    private String createReasoningSSEEvent(String reasoningContent) {
        return toolLoopManager.createReasoningSSEEvent(reasoningContent);
    }

    /**
     * 创建压缩状态事件（compaction_status）。
     *
     * <p><b>为什么独立成一个事件类型</b>：前端把 reasoning 当「思考增量」逐条累加，
     * 每 15 秒的心跳会变成「已用 15 秒 / 已用 30 秒…」一串历史。
     * 独立事件携带 status + elapsedSec，前端按会话只保留最新一条，天然「顶掉」旧状态。</p>
     *
     * @param conversationId 会话 ID（可为 null，仅新会话首次请求时）
     * @param status         running / done / failed
     * @param elapsedSeconds 已耗时秒数（running 时有效）
     * @param message        展示文案
     */
    private String createCompactionStatusEvent(Long conversationId, String status,
                                               int elapsedSeconds, String message) {
        return createCompactionStatusEvent(conversationId, status, elapsedSeconds, message, 0, 0);
    }

    /**
     * 创建压缩状态事件（带批次进度）。
     *
     * @param batch        当前第几批（0 表示无批次信息）
     * @param totalBatches 总批数（0 表示无批次信息）
     */
    private String createCompactionStatusEvent(Long conversationId, String status,
                                               int elapsedSeconds, String message,
                                               int batch, int totalBatches) {
        ObjectNode root = objectMapper.createObjectNode();
        root.put("event", "compaction_status");
        if (conversationId != null) {
            root.put("conversationId", conversationId);
        }
        root.put("status", status);
        root.put("elapsedSec", elapsedSeconds);
        root.put("message", message != null ? message : "");
        if (totalBatches > 0) {
            root.put("batch", batch);
            root.put("totalBatches", totalBatches);
        }
        return root.toString();
    }

    /**
     * 生成「技能命中」操作摘要（skill action=load 专用）。
     * 技能目录已改为「全量简介注入」，前端不再展示全量「技能匹配」列表；
     * 本摘要仅在 LLM 真正加载执行某项技能时生成，供前端在「思考过程」横栏动态展示「命中技能」。
     */
    private String buildSkillHitSummary(JsonNode args) {
        if (!"load".equals(args.path("action").asText(""))) return null;
        long skillId = args.path("skill_id").asLong(0);
        if (skillId <= 0) return null;
        String skillName = null;
        try {
            String name = skillService.getSkillById(skillId).getName();
            if (name != null && !name.isBlank()) {
                skillName = name;
            }
        } catch (Exception e) {
            log.debug("技能命中摘要：获取技能名失败 skillId={}, err={}", skillId, e.getMessage());
        }
        return "> **🎯 命中技能:** " + (skillName != null ? skillName : ("#" + skillId)) + "\n\n";
    }

    /**
     * 从 tool_calls JSON 数组中提取工具名称
     */
    private List<String> extractToolNames(JsonNode toolCalls) {
        return toolLoopManager.extractToolNames(toolCalls);
    }

    /**
     * 格式化工具调用结果
     * 格式：前后各加两个换行符，前面拼接虚线包裹的"工具调用:"字符串
     * 虚线长度自适应：每边54个'-'，配合12px字体和800px框体宽度
     * @param toolResult 原始工具调用结果
     * @return 格式化后的工具调用结果
     */
    private String formatToolResult(String toolResult, String toolName) {
        return toolLoopManager.formatToolResult(toolResult, toolName);
    }

    /**
     * 创建工具调用结果的SSE事件（以 thinking 事件发送，前端按标记折叠展示）
     * 在结果内容前插入工具名称行，供前端提取并在缩放条/卡片上展示
     */
    private String createToolResultEvent(String toolName, String toolResult) {
        return toolLoopManager.createToolResultEvent(toolName, toolResult);
    }

    /**
     * 结构化工具结果事件（tool_result）：前端据此把卡片状态置为 success / error / cancelled。
     *
     * <p>与文本包装同源（同一个 ToolCallResult.content），只是额外带了 status / action / meta ——
     * 前端不再需要从「【参数缺失】」这类首行文本里猜成败。</p>
     */
    private String createStructuredToolResultEvent(ToolExecutor.ToolCallResult result) {
        return toolLoopManager.createStructuredToolResultEvent(result);
    }

    /** 追加结构化结果事件（空串不写入：SSE 里空 data 会变成一条无意义帧） */
    private void addStructuredResultEvent(List<String> events, ToolExecutor.ToolCallResult result) {
        String event = createStructuredToolResultEvent(result);
        if (event != null && !event.isEmpty()) {
            events.add(event);
        }
    }

    /**
     * 处理流式阶段（第一阶段和第三阶段）
     */
    private Flux<String> handleStreamingPhase(Long conversationId, Long storageConversationId, Map<String, Object> apiRequest,
                                              List<Map<String, Object>> messages, int iteration, int maxIterations) {
        apiRequest.put("stream", true);

        // ===== 性能诊断：记录请求发起时间 =====
        final long requestStartNanos = System.nanoTime();
        /*
          ★ TTFB 分段埋点（2026-11-24）：把「本地准备」与「网络+服务端」拆开。

          背景：实测 TTFB 出现 10.3~10.7 秒的固定值（10321 / 10325 / 10352 / 10676ms），
          而同一时刻 llm_token_usage 显示 cache_hit 达 99.0~99.2%（miss 仅 1.5K~2K）——
          说明慢的不是 prefill。同时以下环节均已实测排除：
            DNS 9~563ms、TCP 建连 10~90ms（两个 CDN IP 都通）、无 AAAA 记录（不涉及 IPv6）、
            hosts 无条目、系统代理 Direct、LLM 路径未挂 ProxyResolver、限流 maxWaitMs=5s 且超时会抛异常。
          项目里唯一精确等于 10 秒的配置是 CONNECT_TIMEOUT_MILLIS=10000，
          但仅凭一个 TTFB 总值无法判定「卡在建连」还是「卡在服务端等待」，故加此分段。

          时间点：
            phaseNanos[0] 动态块重排后
            phaseNanos[1] 净化 + requestBody.toString() 后（大请求体序列化开销）
            phaseNanos[2] 前缀指纹计算后（SHA-256 + 逐消息 flatten）
            phaseNanos[3] reasoning_content 兜底后（可能深拷贝 messages）
            sendNanos     HTTP 请求被订阅（= 真正开始发送）

          判定：网络段（TTFB - 本地准备）≈10s → 建连/服务端排队；本地段≈10s → 本地处理。
         */
        final long[] phaseNanos = new long[4];
        final java.util.concurrent.atomic.AtomicLong sendNanos =
                new java.util.concurrent.atomic.AtomicLong(0L);
        // 峰谷计价：请求发起时刻（不是 doFinally 的落库时刻；跨 12:00/18:00 边界时按发起时刻计费）
        final java.time.ZonedDateTime requestStartedAt = java.time.ZonedDateTime.now();
        final AtomicBoolean firstChunkLogged = new AtomicBoolean(false);

        // 收集原始响应块，用于调试和保存
        StringBuilder responseBuilder = new StringBuilder();
        // 收集文本内容，用于工具调用前的部分消息
        StringBuilder contentCollector = new StringBuilder();
        // 标志是否应该继续处理事件（检测到工具调用时设为false）
        AtomicBoolean shouldContinue = new AtomicBoolean(true);
        // 工具调用累积状态
        AtomicBoolean accumulatingToolCalls = new AtomicBoolean(false);
        /*
          ⚠️ 本轮流式响应的 finish_reason（2026-11-16 修复「火山跑十几轮就停」的真实根因）

          背景实测（用户 app.log，conversationId=324）：
            - 每一轮都以 [DONE] 正常收尾，无任何 IOException / timeout / connection reset；
            - 但火山方舟每跑到 iteration≈18~19 就「任务完成」，而 DeepSeek 官网同一任务能跑到
              iteration=125 —— 差异不在网络，而在「模型这轮到底回了什么」。

          根因：本项目**从不读取 finish_reason**（全库只有 AgentForkManager 子Agent 路径读了）。
          于是 OpenAI 协议里的三种结束原因被一视同仁：
            stop        → 真的说完了
            tool_calls  → 要调工具
            length      → **输出被 max_tokens 截断**！此时模型的话没说完、tool_calls 也没吐全，
                          但代码把它当成「无工具调用 → 自然结束」→ 保存半截回复 → 任务收尾。
          用户看到的「输出『开始。』后秒断」正是 length 截断的典型形态。

          火山比 DeepSeek 更容易触发 length：思考模式下 reasoning_content 同样消耗输出额度，
          而火山 Coding Plan 的默认输出额度更小，思考链一长就把额度吃光，
          模型来不及输出 tool_calls 就被截断。

          因此这里必须捕获 finish_reason，供收尾分支判断「是不是真的说完了」。
         */
        AtomicReference<String> finishReasonRef = new AtomicReference<>();
        // 使用 ConcurrentHashMap：flatMap 默认并发处理多个 chunk，普通 HashMap 并发写有死循环风险
        Map<Integer, ObjectNode> accumulatedToolCalls = new ConcurrentHashMap<>();

        // 执行模式、目录知识库、工具失败经验提示均已落库，按数据库 id 顺序固定，不再每次请求前重排。
        phaseNanos[0] = System.nanoTime();

        // 移除内部 _ 前缀字段后发送
        Map<String, Object> requestBody = new HashMap<>(apiRequest);
        requestBody.keySet().removeIf(k -> k.startsWith("_"));
        stripInternalMessageFields(requestBody);
        // ★ 每次工具循环迭代的请求出口同样净化（trim/压缩/中断都可能破坏 tool_call 配对，幂等无副作用）
        ToolCallSequenceSanitizer.sanitizeRequestBody(requestBody);
        // 性能诊断：记录请求体大小
        // ⚠️ requestBody.toString() 对大请求体（实测 673K chars）是一次完整序列化，
        //    phaseNanos[1] 专门度量这一步（含它前面的净化）的开销。
        int requestBodySize = requestBody.toString().length();
        phaseNanos[1] = System.nanoTime();
        String turnPart = (String) apiRequest.get("_turnId");
        // 2026-12-08 P4 降级：每轮一条、信息量低于「首字节」日志，30 轮任务能省 30 条 info
        log.debug("[Perf] conversationId={}, iteration={}, 发起LLM请求, requestBodySize={} chars",
                conversationId, iteration, requestBodySize);
        // ★ 上下文转储（排查取证）：把本次「真正出站」的消息落盘，一轮一个文件、只保留最近 3 轮；
        //   一轮内首次全量、后续只输出新增与变化（带长度变化），开关 -Dllm.context-dump.enabled=false。
        LlmContextDumper.dump(conversationId, turnPart, iteration,
                requestBody.get("messages"), requestBody.get("tools"), requestBodySize);
        // ★ 校准兜底（2026-11-17）：工具调用参数一收齐，第 3437 行就把 shouldContinue 置 false，
        //   takeWhile 随即取消上游订阅 —— 而 usage 帧位于流末尾（data: [DONE] 之前），
        //   于是「带 tool_calls 的请求」绝大多数拿不到 usage，doFinally 里 snapshot==null 直接早退，
        //   TokenEstimator 一个校准样本都收不到，比率恒为 1.0（虚高 4 倍 → 每轮误压 → 前缀全断）。
        //   这里把「请求体字符数」留给 doFinally：拿不到 usage 时用它按经验系数反推真实 token。
        //   requestBody 已剔除 _ 前缀字段，故该键不会被发给 API。
        apiRequest.put("_requestChars", requestBodySize);

        // ===== 缓存保护：前缀指纹检查 =====
        // 只盯住「系统提示词」与「工具定义」这两段——它们是缓存前缀的头部，
        // 一旦变化，后面的历史再稳定也全部未命中（未命中单价约为命中的 120 倍）。
        contextFingerprint.check(conversationId, iteration,
                extractSystemPromptForFingerprint(messages),
                extractToolsJsonForFingerprint(requestBody),
                (String) apiRequest.get("_contextMode"));

        // ===== 逐消息前缀指纹（只读观测）=====
        // 上一档只看 system / tools：头部没变、历史里某条被重建改写时完全看不见。
        // 这一档逐条比指纹，直接点名「第一条不一致的 index / role / 长度差」，并落盘两轮完整上下文。
        contextFingerprint.checkMessages(conversationId, turnPart, iteration, messages,
                (String) apiRequest.get("_contextMode"));
        phaseNanos[2] = System.nanoTime();

        // 使用当前 Provider 的 WebClient（从 _llmClient 提取）
        LLMClient ctxClient = (LLMClient) apiRequest.get("_llmClient");
        WebClient activeWebClient = ctxClient != null ? ctxClient.getWebClient() : webClient;

        // ★ 工具循环每轮请求出口兜底：assistant 消息缺 reasoning_content 会被 DeepSeek 直接 400。
        //   本方法用 webClient.bodyValue 直接发送（不经过 AbstractLLMClient#buildRequestBody），
        //   且「关闭思考」「模型本轮无思考内容」两种情况下该字段天然缺失（服务端照样校验），
        //   因此必须在这里显式补齐 —— 这是工具循环续跑报 400 的关键修复点。
        Map<String, Object> preparedBody = ctxClient != null
                ? ctxClient.ensureReasoningContent(requestBody)
                : requestBody;
        phaseNanos[3] = System.nanoTime();

        // ===== 成本可观测：承接本轮请求的 usage 快照 =====
        // Provider 会把完整 usage 挂在最后一帧（data: [DONE] 之前），按官方文档流式请求同样返回，
        // 无需设置 stream_options.include_usage。这里用原子引用承接，流终止时统一落库，
        // 确保「每次迭代请求 = 一条用量记录」，且正常完成/取消/异常三条路径都不遗漏。
        java.util.concurrent.atomic.AtomicReference<TokenUsageParser.UsageSnapshot> usageRef =
                new java.util.concurrent.atomic.AtomicReference<>();
        final String usageProvider = ctxClient != null ? ctxClient.getProviderCode() : null;
        // 用量协议：Anthropic 把输入侧/输出侧拆在两帧、Ollama 走 NDJSON 收尾行，
        // 统一按 OpenAI 的 usage 对象解析会让这两类 Provider 永远统计为 0。
        final String usageProtocol = ctxClient != null
                ? ctxClient.getUsageProtocol() : TokenUsageParser.PROTOCOL_OPENAI;
        final String usageModel = (String) apiRequest.get("model");

        WebClient.RequestBodySpec requestSpec = activeWebClient.post()
                .uri(ctxClient != null ? ctxClient.getChatEndpoint() : "/v1/chat/completions")
                .contentType(MediaType.APPLICATION_JSON);
        // ★ Provider 必需头（如 Anthropic 的 anthropic-version）：
        //   本方法用 webClient 直连发送、不经 AbstractLLMClient#streamChat，
        //   WebClient 又只注入了认证头，缺必需头会直接 400（端点对、请求被拒）。
        if (ctxClient != null) {
            ctxClient.getRequestHeaders().forEach(requestSpec::header);
        }

        return requestSpec
                .bodyValue(preparedBody)
                .accept(MediaType.TEXT_EVENT_STREAM)
                .retrieve()
                .bodyToFlux(String.class)
                // ★ 订阅即开始发送：此后的耗时才是「网络 + 服务端」，之前的都是本地准备
                .doOnSubscribe(s -> {
                    sendNanos.compareAndSet(0L, System.nanoTime());
                    /*
                      请求出口 INFO（2026-12-08 修复可观测性回归）：
                      v4.8.3 把这条降成 debug 后，「工具完成后 172 秒无日志」变得无法区分——
                      是代码卡住，还是请求已发出在等 API 首字节？慢请求的 [Perf] 日志又只在
                      「收到首字节」时才打，如果首字节一直不到，整条链路完全静默。
                      每轮一条 INFO 成本极低（30 轮任务 30 条），却能一眼定位死在哪里。
                     */
                    log.info("[LLM] 请求已发出: conversationId={}, iteration={}, requestBodySize={} chars",
                            conversationId, iteration, requestBodySize);
                })
                .doOnNext(chunk -> {
                    // 性能诊断：首字节到达时间 + 分段（本地准备 / 网络+服务端）
                    if (firstChunkLogged.compareAndSet(false, true)) {
                        long now = System.nanoTime();
                        long ttfbMs = (now - requestStartNanos) / 1_000_000;
                        long sendAt = sendNanos.get();
                        long localMs = sendAt == 0L ? -1L : (sendAt - requestStartNanos) / 1_000_000;
                        long netMs = localMs < 0 ? -1L : ttfbMs - localMs;
                        long p0 = phaseNanos[0] == 0L ? -1L : (phaseNanos[0] - requestStartNanos) / 1_000_000;
                        long p1 = (phaseNanos[0] == 0L || phaseNanos[1] == 0L) ? -1L
                                : (phaseNanos[1] - phaseNanos[0]) / 1_000_000;
                        long p2 = (phaseNanos[1] == 0L || phaseNanos[2] == 0L) ? -1L
                                : (phaseNanos[2] - phaseNanos[1]) / 1_000_000;
                        long p3 = (phaseNanos[2] == 0L || phaseNanos[3] == 0L) ? -1L
                                : (phaseNanos[3] - phaseNanos[2]) / 1_000_000;
                        // 2026-12-08 P4 降采样：常规轮次走 debug，只有「慢」才升 info
                        // （TTFB≥5s / 本地准备≥1s / 网络段≥5s），保留线上排障可用性
                        boolean slowTurn = ttfbMs >= 5000 || localMs >= 1000 || netMs >= 5000;
                        String perfMsg = "[Perf] conversationId={}, iteration={}, LLM首字节到达, TTFB={}ms"
                                + " | 本地准备={}ms[动态块={} 净化序列化={} 指纹={} 兜底={}]"
                                + " | 网络+服务端={}ms{}";
                        String perfHint = netMs >= 5000
                                ? "  ⚠️ 网络段异常(疑似建连超时/服务端排队，对照 CONNECT_TIMEOUT_MILLIS=10000)"
                                : "";
                        if (slowTurn) {
                            log.info(perfMsg, conversationId, iteration, ttfbMs,
                                    localMs, p0, p1, p2, p3, netMs, perfHint);
                        } else if (log.isDebugEnabled()) {
                            log.debug(perfMsg, conversationId, iteration, ttfbMs,
                                    localMs, p0, p1, p2, p3, netMs, perfHint);
                        }
                    }
                    // 成本可观测：捕获 usage 帧（OpenAI 一帧完整；Anthropic 需跨帧合并，
                    // 故用 parseFrame 承接上一帧结果，避免输入侧 token 被后到的输出帧冲掉）
                    // 放在 doOnNext 而非 flatMap 内，是因为 flatMap 之后有 takeWhile，
                    // 工具调用一旦完整会提前终止链路，导致尾部 usage 帧被丢弃。
                    try {
                        TokenUsageParser.UsageSnapshot snap =
                                tokenUsageParser.parseFrame(usageRef.get(), chunk, usageProtocol);
                        if (snap != null) {
                            usageRef.set(snap);
                        }
                    } catch (Exception e) {
                        log.trace("usage 帧解析异常（忽略）: {}", e.getMessage());
                    }
                    // 收集响应块
                    // ★ 2026-12-05：同上（无工具路径），补换行分隔，避免多帧粘连导致正文提取失败
                    responseBuilder.append(chunk).append('\n');
                })
                .filter(chunk -> {
                    String trimmed = chunk.trim();
                    if (trimmed.isEmpty()) {
                        return false;
                    }
                    /*
                      ★ 2026-11-17：真正过滤掉 [DONE] 结束标记。
                      这里的注释一直写着「过滤掉空行和[DONE]事件」，实现却只判断了 isEmpty——
                      于是 `data: [DONE]` 被送进 flatMap 当 JSON 解析，每轮流末尾必抛
                      "Unrecognized token 'DONE'" 并记一条 WARN。该 WARN 每轮都刷，
                      恰好把真正的故障线索（本轮为何空回复 / 为何提前收尾）淹没了，
                      排查时极易被当成无害噪音跳过。
                    */
                    return !trimmed.contains("[DONE]");
                })
                .takeWhile(chunk -> shouldContinue.get())  // 检测到工具调用后停止处理后续事件
                .flatMap(chunk -> {
                    String trimmed = chunk.trim();
                    String data = trimmed.startsWith("data: ") ? trimmed.substring(6).trim() : trimmed;

                    try {
                        JsonNode eventNode = objectMapper.readTree(data);
                        JsonNode choices = eventNode.path("choices");
                        if (choices.isArray() && choices.size() > 0) {
                            JsonNode choice = choices.get(0);
                            JsonNode delta = choice.path("delta");

                            /*
                              ★ 捕获 finish_reason（OpenAI 协议里每帧的 choices[0].finish_reason）
                                取值：null（流中间帧） / "stop"（正常说完） / "length"（输出被截断）
                                      / "tool_calls"（要调工具） / "content_filter" 等。
                                只在非 null 时覆盖，避免中间帧把已经拿到的值冲成空。
                                用途见下方 doOnComplete：length 必须当作「没说完」继续，
                                绝不能像旧实现那样当成「任务自然结束」。
                             */
                            JsonNode finishReasonNode = choice.path("finish_reason");
                            if (!finishReasonNode.isMissingNode() && !finishReasonNode.isNull()) {
                                String fr = finishReasonNode.asText("");
                                if (!fr.isEmpty()) {
                                    finishReasonRef.set(fr);
                                }
                            }

                            /*
                              ★ 2026-11-25 修复「正文丢失 → 模型反复复述初始任务」

                              正文收集必须放在 tool_calls 判断<b>之前</b>。DeepSeek 在并行工具调用时
                              会把正文与 tool_calls 放进同一帧；而下方 tool_calls 完整分支会
                              shouldContinue.set(false) 并直接 return，该帧的 content 就永远进不了
                              contentCollector → assistant 消息正文落库为 NULL →
                              重建历史时这条消息只剩 tool_calls → 模型看不到自己上一轮说过什么
                              → 每轮重新陈述任务目标（用户侧表现为「不停复述初始任务」）。
                            */
                            String chunkContent = ctxClient.extractContentFromStreamChunk(data);
                            if (chunkContent != null && !chunkContent.isEmpty()) {
                                contentCollector.append(chunkContent);
                            }

                            // 检查是否有tool_calls
                            JsonNode toolCalls = delta.path("tool_calls");
                            if (!toolCalls.isMissingNode() && toolCalls.isArray() && toolCalls.size() > 0) {
                                log.debug("检测到工具调用，tool_calls内容: {}", toolCalls.toString());
                                // 开始累积工具调用数据
                                accumulatingToolCalls.set(true);
                                mergeToolCalls(accumulatedToolCalls, toolCalls);
                                log.debug("累积工具调用数据，当前累积数量: {}", accumulatedToolCalls.size());

                                // 检查是否完整
                                if (isToolCallsComplete(accumulatedToolCalls)) {
                                    log.debug("工具调用数据接收完整，执行工具调用");
                                    shouldContinue.set(false);  // 停止处理后续事件
                                    accumulatingToolCalls.set(false);

                                    // 将累积的工具调用转换为JsonNode数组
                                    JsonNode completeToolCalls = convertAccumulatedToolCallsToArray(accumulatedToolCalls);
                                    log.debug("完整tool_calls内容: {}", completeToolCalls.toString());

                                    // 保存当前的assistant消息（包含思考过程和内容）
                                    String fullResponseSoFar = responseBuilder.toString();
                                    Map<String, String> extracted = contextBuilder.extractContentAndReasoningFromStreamResponse(fullResponseSoFar);
                                    String content = extracted.get("content");
                                    String reasoning = extracted.get("reasoning");
                                    if (content == null || content.isEmpty()) {
                                        // 回放解析为空时退回逐帧收集器（两者都是干净正文）
                                        content = contentCollector.toString();
                                    }
                                    /*
                                      ★ 2026-11-25 修复「正文落库为 NULL → 模型反复复述初始任务」

                                      旧实现算出了上面这份带兜底的 content，落库却用
                                      `String collectedContent = contentCollector.toString();` ——
                                      算出来的 content 被直接丢弃。而 contentCollector 只装「不含 tool_calls
                                      的帧」，正文与 tool_calls 同帧时它必然为空 → assistant 正文存成 NULL。

                                      后果链：DB 无正文 → 重建历史时这条消息只剩 tool_calls →
                                      模型看不到自己上一轮说过什么 → 每轮重新陈述任务目标（即「不停复述」）。
                                      实测会话 644：252 条 assistant 中 74 条（29%）content 为 NULL。

                                      ⚠️ 不再保留 `content = fullResponseSoFar` 兜底：那是原始 SSE 协议文本，
                                         写进正文会污染历史（模型会读到 data: {...} 这类垃圾）。
                                         两者都为空说明模型本轮确实只调工具没说话，走 saveAssistantReasoning 即可。
                                    */
                                    String toolCallsJson = completeToolCalls.toString();
                                    // 保存工具调用前的助手思考过程和收集到的文本内容
                                    String collectedContent = content;
                                    if (collectedContent != null && !collectedContent.isEmpty()) {
                                        saveConversationMessage(storageConversationId, MessageRole.ASSISTANT, collectedContent, reasoning, toolCallsJson);
                                        log.debug("保存工具调用前的助手消息（含文本内容），content长度: {}",
                                                collectedContent.length());
                                    } else {
                                        saveAssistantReasoning(storageConversationId, reasoning, toolCallsJson);
                                        log.debug("保存工具调用前的助手思考过程（本轮无正文），reasoning长度: {}",
                                                reasoning != null ? reasoning.length() : 0);
                                    }

                                    /*
                                      工具调用开始事件（2026-12-07）：新增 calls[] 结构化数组。
                                      ★ 关键修复：summaries 必须与 tools **等长**（没有摘要填 null）。
                                      旧实现只把「能生成摘要」的工具塞进 summaries，前端按 index 取 →
                                      从第一个无摘要工具起，后面所有工具的摘要全部错位。
                                    */
                                    List<String> invokingToolNames = extractToolNames(completeToolCalls);
                                    List<ToolLoopManager.ToolCallInfo> toolCallInfos = new ArrayList<>();
                                    List<String> operationSummaryEvents = new ArrayList<>();
                                    for (int i = 0; i < completeToolCalls.size(); i++) {
                                        JsonNode tc = completeToolCalls.get(i);
                                        String tcToolName = tc.path("function").path("name").asText();
                                        String tcCallId = tc.path("id").asText("");
                                        String argsStr = tc.path("function").path("arguments").asText();
                                        String tcAction = "";
                                        String summary = null;
                                        if (!argsStr.isEmpty() && !"null".equals(argsStr)) {
                                            try {
                                                JsonNode args = objectMapper.readTree(argsStr);
                                                tcAction = args.path("action").asText("");
                                                summary = detailGenerator.generate(tcToolName, args);
                                                // ★ 技能加载（skill action=load）→ 生成「命中技能」摘要：
                                                //   技能目录已改为「全量简介注入」，前端不再展示全量匹配列表；
                                                //   仅当 LLM 真正加载执行技能时才动态展示「命中技能」。
                                                if (summary == null && "skill".equals(tcToolName)) {
                                                    summary = buildSkillHitSummary(args);
                                                }
                                                if (summary != null) {
                                                    operationSummaryEvents.add(createReasoningSSEEvent(summary));
                                                }
                                            } catch (Exception e) {
                                                log.debug("生成操作摘要失败: {}", e.getMessage());
                                            }
                                        }
                                        toolCallInfos.add(new ToolLoopManager.ToolCallInfo(tcCallId, tcToolName, tcAction, summary));
                                    }

                                    // 发送工具调用开始事件（calls[] 为权威数据；tools/summaries 保留给旧前端）
                                    String toolCallStartEvent = toolLoopManager.createToolCallStartEventWithCalls(toolCallInfos);
                                    log.debug("发送工具调用开始事件: {}，结构化调用数: {}", invokingToolNames, toolCallInfos.size());

                                    // 提取执行上下文
                                    String currentProjectRoot = (String) apiRequest.get("_projectRoot");
                                    String currentExecutionMode = (String) apiRequest.get("_executionMode");
                                    String agentType = (String) apiRequest.get("_agentType");
                                    Long userId = (Long) apiRequest.get("_userId");
                                    String currentTurnId = (String) apiRequest.get("_turnId");
                                    Long currentAgentConfigId = (Long) apiRequest.get("_agentConfigId");
                                    // ★ 2026-11-25：正文与落库同源。不能用裸 contentCollector ——
                                    //   它只收集「不含 tool_calls 的帧」，正文与 tool_calls 同帧时会漏，
                                    //   导致内存里的 assistant 消息缺正文（模型下一轮看不到自己说过什么）。
                                    String collectedContentStr = content != null ? content : "";

                                    // ===== 权限预检：判断是否需要弹窗审批 =====
                                    // 层面一（manual）：affectsData=true
                                    // 层面二（manual）：isPathSensitive + 路径越界
                                    // 层面三（auto）：highRisk=true
                                    boolean hasRestrictedTools = false;
                                    boolean hasHighRiskTools = false;
                                    for (int i = 0; i < completeToolCalls.size(); i++) {
                                        JsonNode tc = completeToolCalls.get(i);
                                        String tcName = tc.path("function").path("name").asText();
                                        if (permissionRegistry.requiresDataApproval(tcName)) {
                                            hasRestrictedTools = true;
                                        }
                                        if (permissionRegistry.isHighRisk(tcName)) {
                                            hasHighRiskTools = true;
                                        }
                                        if ("manual".equals(currentExecutionMode)
                                                && permissionRegistry.isPathSensitive(tcName)) {
                                            String argsStr = tc.path("function").path("arguments").asText();
                                            if (!argsStr.isEmpty() && !"null".equals(argsStr)) {
                                                try {
                                                    JsonNode tcArgs = objectMapper.readTree(argsStr);
                                                    if (pathSecurityChecker.hasCrossPathViolation(tcName, tcArgs)) {
                                                        hasRestrictedTools = true;
                                                    }
                                                } catch (Exception e) {
                                                    // ignore parse errors
                                                }
                                            }
                                        }
                                    }

                                    // manual 模式需审批 = 有受限制工具；auto 模式需审批 = 有高危工具
                                    boolean needsApproval = ("manual".equals(currentExecutionMode) && hasRestrictedTools)
                                            || ("auto".equals(currentExecutionMode) && hasHighRiskTools);

                                    // 检查会话级别自动批准（用户选择了「全部同意」，会话级持续生效）
                                    boolean isSessionApproved = PermissionContext.isSessionApproved(conversationId);
                                    if (isSessionApproved) {
                                        // 已获本轮对话全部批准，跳过所有权限弹窗
                                        needsApproval = false;
                                        log.debug("会话 {} 已获「全部同意」授权，跳过权限审批", conversationId);
                                    }

                                    // Phase 19 智能体互调：内部委托调用（_internalTrust，信任链已由
                                    // AgentInvokeService 校验：环/深度/B enabled）→ 跳过审批弹窗，
                                    // 按「委托即授权」语义放行 B 工具集内全部操作（下方异步执行路径会 setApproved）
                                    if (Boolean.TRUE.equals(apiRequest.get("_internalTrust"))) {
                                        needsApproval = false;
                                        log.debug("内部委托调用（智能体互调）跳过权限审批: conversationId={}", conversationId);
                                    }

                                    if (needsApproval) {
                                        // 构建授权审批事件流
                                        List<String> approvalEvents = new ArrayList<>();
                                        approvalEvents.add(toolCallStartEvent);
                                        approvalEvents.addAll(operationSummaryEvents);

                                        // 从工具调用参数生成审批摘要文本
                                        StringBuilder summarySb = new StringBuilder();
                                        boolean isAuto = "auto".equals(currentExecutionMode);
                                        String firstToolName = null;
                                        String firstFilePath = null;
                                        String firstFullDetail = null;
                                        for (int i = 0; i < completeToolCalls.size(); i++) {
                                            JsonNode tc = completeToolCalls.get(i);
                                            String tcToolName = tc.path("function").path("name").asText();
                                            // manual 模式：汇总所有受限工具；auto 模式：只汇总高危工具
                                            if (isAuto
                                                    ? !permissionRegistry.isHighRisk(tcToolName)
                                                    : !detailGenerator.isRestricted(tcToolName)) {
                                                continue;
                                            }
                                            String argsStr = tc.path("function").path("arguments").asText();
                                            if (argsStr.isEmpty() || "null".equals(argsStr)) continue;
                                            try {
                                                JsonNode args = objectMapper.readTree(argsStr);
                                                String detail = detailGenerator.generate(tcToolName, args);
                                                if (detail != null) {
                                                    if (firstToolName == null) {
                                                        firstToolName = tcToolName;
                                                        firstFilePath = args.path("file_path").asText("");
                                                        firstFullDetail = detail;
                                                    }
                                                    // 取第一行实质内容（去掉 markdown 区块引用标记和首尾空白）
                                                    String firstLine = detail.lines()
                                                            .map(String::trim)
                                                            .filter(l -> !l.isEmpty() && !l.equals(">"))
                                                            .findFirst().orElse("");
                                                    String plain = firstLine.replaceAll("^>\\s*", "").replaceAll("[*`]", "");
                                                    summarySb.append("• ").append(plain).append("\n");
                                                }
                                            } catch (Exception e) {
                                                // ignore
                                            }
                                        }

                                        String uuid = UUID.randomUUID().toString();
                                        String prefix = isAuto ? "【自动模式 - 高危操作】\n" : "";
                                        String question = prefix + summarySb.toString()
                                                + "需要您的批准，回复「批准」继续或输入其他内容拒绝";
                                        com.example.agentdeepseek.model.dto.PendingQuestion pq =
                                                new com.example.agentdeepseek.model.dto.PendingQuestion(uuid, question, conversationId);
                                        pendingQuestionStore.put(uuid, pq);
                                        // 持久化待审批问题到任务记录（支持页面刷新后重连展示）
                                        updatePendingQuestion(conversationId, uuid, question);
                                        approvalEvents.add(createAskUserEvent(uuid, question, "permission",
                                                firstToolName, firstFilePath, firstFullDetail));

                                        return Flux.fromIterable(approvalEvents)
                                                .concatWith(Mono.fromFuture(pq.getFuture())
                                                        // ★ timeout 只限制"等待用户授权"阶段：
                                                        // 放在 flatMapMany 之前，避免把同步工具执行（command 可能耗时 5-10 分钟）
                                                        // 和后续迭代时间也计入 5 分钟超时，导致用户已授权仍误报"等待用户授权超时"
                                                        // ★ P4 修复：超时不再抛 TimeoutException 终止整个任务，
                                                        // 而是切换到 __AUTH_TIMEOUT__ 标记，按"拒绝"语义跳过该操作继续工具循环（下方处理）
                                                        .timeout(java.time.Duration.ofMinutes(AUTH_WAIT_TIMEOUT_MINUTES),
                                                                Mono.just("__AUTH_TIMEOUT__"))
                                                        // ★ 2026-09-16 修复（错误归因）：错误处理仅覆盖"等待用户授权"阶段。
                                                        // 批准之后（工具执行、后续迭代、下一轮 LLM 调用等）的异常向上传播，
                                                        // 由任务级错误处理上报真实原因（"后台任务失败: xxx"），
                                                        // 不再被误报为"等待用户授权超时 / 处理用户授权时出错"（实测 DNS 失败被误报为授权错误）。
                                                        .onErrorResume(e -> {
                                                            pendingQuestionStore.remove(uuid);
                                                            clearPendingQuestionByUuid(conversationId, uuid);
                                                            if (e instanceof java.util.concurrent.TimeoutException) {
                                                                log.warn("等待用户授权超时: uuid={}", uuid, e);
                                                                return Mono.just("__AUTH_WAIT_TIMEOUT__");
                                                            }
                                                            log.error("等待用户授权阶段出错: uuid={}", uuid, e);
                                                            return Mono.just("__AUTH_WAIT_ERROR__");
                                                        })
                                                        .flatMapMany(answer -> {
                                                            // 等待阶段异常标记：发出提示事件并结束本轮（保持原有用户可见语义）
                                                            if ("__AUTH_WAIT_TIMEOUT__".equals(answer)) {
                                                                return Flux.just(createReasoningSSEEvent("等待用户授权超时，请重新发送消息。"));
                                                            }
                                                            if ("__AUTH_WAIT_ERROR__".equals(answer)) {
                                                                return Flux.just(createReasoningSSEEvent("处理用户授权时出错，请重新发送消息。"));
                                                            }
                                                            pendingQuestionStore.remove(uuid);
                                                            clearPendingQuestionByUuid(conversationId, uuid);

                                                            // P4：授权等待超时（TTL 通知）——emit 提示事件 + 跳过该操作继续循环
                                                            if ("__AUTH_TIMEOUT__".equals(answer)) {
                                                                log.info("授权等待超时（{} 分钟未响应），跳过受限操作: conversationId={}",
                                                                        AUTH_WAIT_TIMEOUT_MINUTES, conversationId);
                                                                String timeoutEvent = createReasoningSSEEvent(
                                                                        "⏰ 授权等待超时（" + AUTH_WAIT_TIMEOUT_MINUTES
                                                                                + " 分钟未响应），该操作已跳过，任务继续执行。");
                                                                return Flux.just(timeoutEvent)
                                                                        .concatWith(continueAfterRejectedTools(
                                                                                conversationId, storageConversationId, apiRequest,
                                                                                messages, iteration, maxIterations,
                                                                                collectedContentStr, reasoning, completeToolCalls,
                                                                                "授权等待超时（" + AUTH_WAIT_TIMEOUT_MINUTES
                                                                                        + " 分钟未响应），该操作已跳过"));
                                                            }

                                                            // 解析 action 和用户实际回答
                                                            // answer 格式: "__ACTION__:actionType:userMessage"
                                                            String action = "approve";
                                                            String userAnswer = answer;
                                                            if (answer != null && answer.startsWith("__ACTION__:")) {
                                                                String[] parts = answer.split(":", 3);
                                                                if (parts.length >= 3) {
                                                                    action = parts[1];
                                                                    userAnswer = parts[2];
                                                                }
                                                            }
                                                            log.info("用户授权结果: action={}, userAnswer={}", action, userAnswer);

                                                            // 对于 reject 和 custom，不执行工具，直接继续工具循环
                                                            if ("reject".equals(action)) {
                                                                log.info("用户拒绝了操作，继续工具循环");
                                                                return continueAfterRejectedTools(
                                                                        conversationId, storageConversationId, apiRequest,
                                                                        messages, iteration, maxIterations,
                                                                        collectedContentStr, reasoning, completeToolCalls,
                                                                        "用户拒绝了该操作");
                                                            }

                                                            if ("custom".equals(action)) {
                                                                log.info("用户输入自定义消息: {}", userAnswer);
                                                                // 将用户输入的自定义消息作为 tool 结果注入到消息列表
                                                                String customMsg = "用户指示: " + userAnswer;
                                                                Map<String, Object> tcMsg = new HashMap<>();
                                                                tcMsg.put("role", "assistant");
                                                                if (!collectedContentStr.isEmpty()) {
                                                                    tcMsg.put("content", collectedContentStr);
                                                                }
                                                                tcMsg.put("tool_calls", completeToolCalls);
                                                                // 【缓存一致性】本轮 assistant 的 reasoning_content 必须与「下一轮重建历史」
                                                                //   取同一个值（见 ReasoningPassback 的长注释）：
                                                                //   full → 真实思考链；balanced/compact → 空串占位。
                                                                //   历史若用全局默认值而非请求生效值，会产生「历史空串 / 本轮真实值」的第三种形态，
                                                                //   使下一次请求的 prompt 不再是本次请求的前缀 → 跨轮全量重新 prefill。
                                                                ReasoningPassback.putCurrentTurn(tcMsg, reasoning,
                                                                        ReasoningPassback.modeOf(apiRequest));
                                                                appendExisting(messages, tcMsg); // exempt: assistant(tool_calls) already persisted by saveAssistantReasoning

                                                                // 为每个工具调用添加 tool 结果消息（内容均为用户自定义指示）
                                                                if (completeToolCalls.isArray()) {
                                                                    for (int i = 0; i < completeToolCalls.size(); i++) {
                                                                        Map<String, Object> toolMsg = new HashMap<>();
                                                                        toolMsg.put("role", "tool");
                                                                        toolMsg.put("content", customMsg);
                                                                        toolMsg.put("tool_call_id",
                                                                                completeToolCalls.get(i).path("id").asText("call_custom_" + i));
                                                                         /*
                                                                          * 统一入口：add + 落库原子完成。
                                                                          * assistant(tool_calls) 已在工具调用完成时落库（saveAssistantReasoning），
                                                                          * 这里补 tool 结果；否则下一轮重建时该 tool_call 无对应结果，
                                                                          * 会被 ToolCallSequenceSanitizer 剔除，assistant 形态改变、前缀断裂。
                                                                          * 落库内容与内存 content 逐字节一致（不带展示包装，重建时 strip 原样返回）。
                                                                          */
                                                                         appendAndPersist(messages, toolMsg,
                                                                                 () -> messagePersister.saveToolMessage(storageConversationId, customMsg));
                                                                     }
                                                                 }

                                                                String customEvent = createReasoningSSEEvent(
                                                                        "用户消息: " + userAnswer);
                                                                return Flux.just(customEvent)
                                                                        .concatWith(handleToolCallIteration(
                                                                                conversationId, storageConversationId, apiRequest,
                                                                                messages, iteration + 1, maxIterations));
                                                            }

                                                            // approve 或 approve_all：执行工具
                                                            boolean approveAll = "approve_all".equals(action);

                                                            /*
                                                              授权等待期间任务可能已被用户停止（2026-12-07 补）。

                                                              取消检查点只在每轮迭代开头；等待授权是长阻塞，期间用户点「停止」
                                                              无法中断它。不在这里补一次检查的话，残留审批弹窗被批准时，
                                                              已取消的任务会继续执行受限工具（取消形同虚设）。
                                                             */
                                                            TaskContext authCtx = (TaskContext) apiRequest.get("_taskContext");
                                                            if (authCtx != null && authCtx.isCancelled()) {
                                                                log.info("任务已取消，跳过授权后的工具执行: conversationId={}", conversationId);
                                                                return Flux.just(createReasoningSSEEvent("【任务已取消】"));
                                                            }

                                                            // 设置工具执行上下文
                                                            if (currentProjectRoot != null && !currentProjectRoot.isEmpty()) {
                                                                ProjectRootContext.set(currentProjectRoot);
                                                            }
                                                            ToolContext.set(currentExecutionMode, conversationId,
                                                                    agentType, userId);
                                                            if (currentTurnId != null) {
                                                                ToolContext.setTurnId(currentTurnId);
                                                            }
                                                            if (currentAgentConfigId != null) {
                                                                ToolContext.setAgentConfigId(currentAgentConfigId);
                                                            }
                                                            ToolContext.setProviderCode(
                                                                    ((LLMClient) apiRequest.get("_llmClient")) != null
                                                                            ? ((LLMClient) apiRequest.get("_llmClient")).getProviderCode()
                                                                            : null);
                                                            // Phase 19：同步信任链（供 agent_invoke 多级委托传递）
                                                            ToolContext.setTrustChain((List<Long>) apiRequest.get("_trustChain"));
                                                            // 2026-09-21：同步当前任务 id（agent_invoke 记录 callerTaskId，供任务级精确级联取消）
                                                            ToolContext.setTaskId((Long) apiRequest.get("_taskId"));
                                                            // ★ 修复（P0 工具授权）：同步允许工具集（请求级授权白名单，供 ToolExecutor 执行前校验）
                                                            ToolContext.setAllowedTools((List<String>) apiRequest.get("_allowedToolNames"));
                                                            ToolContext.setUnattended(Boolean.TRUE.equals(apiRequest.get("_unattended")));
                                                            PermissionContext.set(pendingQuestionStore, objectMapper);
                                                            PermissionContext.setTaskPermissionLevel(
                                                                    (String) apiRequest.get("_permissionLevel"));
                                                            PermissionContext.setApproved();

                                                            // 如果是「全部同意」，设置会话级别授权（会话级持续生效）
                                                            if (approveAll) {
                                                                PermissionContext.setSessionApproved(conversationId);
                                                            }

                                                            List<ToolExecutor.ToolCallResult> innerResults;
                                                            try {
                                                                innerResults = toolExecutor.executeToolCalls(completeToolCalls);
                                                            } finally {
                                                                PermissionContext.clear();
                                                                ProjectRootContext.clear();
                                                                ToolContext.clear();
                                                            }

                                                            // 将工具调用消息添加到消息列表
                                                            Map<String, Object> tcMsg = new HashMap<>();
                                                            tcMsg.put("role", "assistant");
                                                            if (!collectedContentStr.isEmpty()) {
                                                                tcMsg.put("content", collectedContentStr);
                                                            }
                                                            tcMsg.put("tool_calls", completeToolCalls);
                                                            // 【缓存一致性】与下一轮历史重建取同一值（见 ReasoningPassback 长注释）
                                                            ReasoningPassback.putCurrentTurn(tcMsg, reasoning,
                                                                    ReasoningPassback.modeOf(apiRequest));
                                                            appendExisting(messages, tcMsg); // exempt: assistant(tool_calls) already persisted by saveAssistantReasoning

                                                            // 构建工具结果消息并保存（M5：统一封装，含截图等工具的 user 消息注入）
                                                            appendToolResultMessages(messages, completeToolCalls, innerResults,
                                                                    storageConversationId, apiRequest);

                                                            // 📝 成长体系 F3：每轮先检查注入追踪（P1 修复：先检查后注入，
                                                            //    避免「触发注入的失败」被误判为「注入后的再次失败」→ 注入即判无效）
                                                            checkLessonTracking(storageConversationId, innerResults, completeToolCalls);
                                                            // P1-D：LLM 主动 search 命中并入 F3 追踪（先检查后登记，避免当轮误判）
                                                            drainSearchHitsToTrack(conversationId, storageConversationId);

                                                            // 📝 成长体系：工具失败后被动注入相关经验提示（手动授权路径同样生效，会话级去重）
                                                            injectLessonHint(messages, innerResults, completeToolCalls, currentProjectRoot, storageConversationId, (String) apiRequest.get("_turnId"));

                                                            // 创建工具结果事件流（先发 resume 恢复前端流）
                                                            List<String> resultEvents = new ArrayList<>();
                                                            resultEvents.add(createResumeEvent());
                                                            for (ToolExecutor.ToolCallResult tr : innerResults) {
                                                                // 先发结构化状态（前端据此转 success/error/cancelled），再发文本包装（模型上下文/历史）
                                                                addStructuredResultEvent(resultEvents, tr);
                                                                resultEvents.add(createToolResultEvent(tr.getToolName(), tr.getContent()));
                                                            }

                                                            return Flux.fromIterable(resultEvents)
                                                                    .concatWith(handleToolCallIteration(
                                                                            conversationId, storageConversationId, apiRequest,
                                                                            messages, iteration + 1, maxIterations));
                                                        })
                                                );
                                    }

                                    // ---- 自动模式：异步执行工具（先发加载事件，工具执行完再发结果） ----
                                    // ★ 核心优化：把工具调用开始事件+操作摘要作为 preEvents 先发，
                                    //    工具执行通过 Mono.fromCallable 异步化，让前端在工具执行期间显示加载动画

                                    // preEvents：工具调用开始（JSON事件）+ 操作摘要（thinking事件）
                                    Flux<String> preEvents = Flux.just(toolCallStartEvent);
                                    for (String summaryEvent : operationSummaryEvents) {
                                        preEvents = preEvents.concatWith(Flux.just(summaryEvent));
                                    }

                                    // 异步执行工具（在 boundedElastic 线程池中，避免阻塞 Netty 线程）
                                    Mono<List<ToolExecutor.ToolCallResult>> toolExecutionMono = Mono.fromCallable(() -> {
                                        if (currentProjectRoot != null && !currentProjectRoot.isEmpty()) {
                                            ProjectRootContext.set(currentProjectRoot);
                                        }
                                        ToolContext.set(currentExecutionMode, conversationId, agentType, userId);
                                        if (currentTurnId != null) {
                                            ToolContext.setTurnId(currentTurnId);
                                        }
                                        if (currentAgentConfigId != null) {
                                            ToolContext.setAgentConfigId(currentAgentConfigId);
                                        }
                                        // ★ 让 fork/评委跟随主Agent的Provider选择
                                        LLMClient tempCli = (LLMClient) apiRequest.get("_llmClient");
                                        ToolContext.setProviderCode(tempCli != null ? tempCli.getProviderCode() : null);
                                        // Phase 19：同步信任链（供 agent_invoke 多级委托传递）
                                        ToolContext.setTrustChain((List<Long>) apiRequest.get("_trustChain"));
                                        // 2026-09-21：同步当前任务 id（agent_invoke 记录 callerTaskId，供任务级精确级联取消）
                                        ToolContext.setTaskId((Long) apiRequest.get("_taskId"));
                                        // ★ 修复（P0 工具授权）：同步允许工具集（请求级授权白名单，供 ToolExecutor 执行前校验）
                                        ToolContext.setAllowedTools((List<String>) apiRequest.get("_allowedToolNames"));
                                        ToolContext.setUnattended(Boolean.TRUE.equals(apiRequest.get("_unattended")));
                                        PermissionContext.set(pendingQuestionStore, objectMapper);
                                        PermissionContext.setTaskPermissionLevel(
                                                (String) apiRequest.get("_permissionLevel"));
                                        // Phase 19 智能体互调：内部委托调用 → 批次级 approved（三层授权放行），
                                        // 不持久 setSessionApproved，避免污染 B 会话后续手动操作的正常授权流程
                                        if (Boolean.TRUE.equals(apiRequest.get("_internalTrust"))) {
                                            PermissionContext.setApproved();
                                        }
                                        /*
                                          定时任务 full 档（2026-12-08）：用户显式选择「允许高危」时，
                                          与批次级批准等价——三层权限检查全部放行。
                                          安全性由创建任务时的显式选择承担（默认档位 workspace 仍拒绝高危）。
                                         */
                                        if ("full".equals(apiRequest.get("_permissionLevel"))) {
                                            PermissionContext.setApproved();
                                        }
                                        try {
                                            return toolExecutor.executeToolCalls(completeToolCalls);
                                        } finally {
                                            PermissionContext.clear();
                                            ProjectRootContext.clear();
                                            ToolContext.clear();
                                        }
                                    }).subscribeOn(Schedulers.boundedElastic());

                                    // postEvents：处理工具结果（含 askUser 检查、消息持久化、工具结果事件）
                                    Flux<String> postEvents = toolExecutionMono.flatMapMany(toolResults -> {
                                        /*
                                          耗时埋点（2026-12-08，排查「工具完成后 172 秒无日志」）：
                                          旧实现这整段只有 log.debug，INFO 级别下完全不可见——
                                          线上出现「工具卡片已完成、后面没了」时无法定位卡在哪一步。
                                          三个固定埋点（开始 / 结果落库后 / 下一轮入口）成本极低，一出现即能定位。
                                         */
                                        long postStartAt = System.currentTimeMillis();
                                        log.info("[工具循环] 工具结果处理开始: count={}, iteration={}", toolResults.size(), iteration);
                                        log.debug("工具调用执行完成，结果数量: {}", toolResults.size());

                                        // 检查是否有 ask_user 问题
                                        ToolExecutor.ToolCallResult askUserResult = findAskUserResult(toolResults);
                                        if (askUserResult != null) {
                                            // 先发送所有工具的结果事件（含 ask_user），让前端 pending 卡片更新为完成状态，
                                            // 然后再发送 ask_user 问题让用户确认
                                            List<String> allResultEvents = new ArrayList<>();
                                            for (ToolExecutor.ToolCallResult tr : toolResults) {
                                                addStructuredResultEvent(allResultEvents, tr);
                                                allResultEvents.add(createToolResultEvent(tr.getToolName(), tr.getContent()));
                                            }
                                            return Flux.fromIterable(allResultEvents)
                                                    .concatWith(handleAskUserFlow(askUserResult, toolResults, completeToolCalls,
                                                            messages, toolCallStartEvent, collectedContentStr, reasoning,
                                                            conversationId, storageConversationId, apiRequest, iteration, maxIterations));
                                        }

                                        // 将工具调用消息添加到消息列表
                                        Map<String, Object> toolCallMessage = new HashMap<>();
                                        toolCallMessage.put("role", "assistant");
                                        if (!collectedContentStr.isEmpty()) {
                                            toolCallMessage.put("content", collectedContentStr);
                                        }
                                        toolCallMessage.put("tool_calls", completeToolCalls);
                                        // 【缓存一致性】reasoning_content 取值必须与下一轮历史重建完全一致：
                                        //   本轮真实值 / 下轮空串 会让下一次请求断掉前缀关系 → 跨轮全量 prefill
                                        //   （长上下文时表现为首 token 等十几到几十秒）。详见 ReasoningPassback。
                                        ReasoningPassback.putCurrentTurn(toolCallMessage, reasoning,
                                                ReasoningPassback.modeOf(apiRequest));
                                        appendExisting(messages, toolCallMessage); // exempt: assistant(tool_calls) already persisted by saveAssistantReasoning

                                        // 创建工具结果事件流
                                        List<String> toolResultEvents = new ArrayList<>();
                                        for (ToolExecutor.ToolCallResult toolResult : toolResults) {
                                            addStructuredResultEvent(toolResultEvents, toolResult);
                                            String toolResultEvent = createToolResultEvent(toolResult.getToolName(), toolResult.getContent());
                                            toolResultEvents.add(toolResultEvent);
                                            log.debug("创建工具结果事件，内容长度: {}", toolResult.getContent() != null ? toolResult.getContent().length() : 0);
                                        }

                                        // 将工具结果消息添加到消息列表并保存（M5：统一封装，含截图等工具的 user 消息注入）
                                        appendToolResultMessages(messages, completeToolCalls, toolResults,
                                                storageConversationId, apiRequest);

                                        // 📝 成长体系 F3：每轮先检查注入追踪（P1 修复：先检查后注入，
                                        //    避免「触发注入的失败」被误判为「注入后的再次失败」→ 注入即判无效）
                                        checkLessonTracking(storageConversationId, toolResults, completeToolCalls);
                                        // P1-D：LLM 主动 search 命中并入 F3 追踪（先检查后登记，避免当轮误判）
                                        drainSearchHitsToTrack(conversationId, storageConversationId);

                                        // 📝 成长体系：工具失败后被动注入相关经验提示（仅失败轮、仅 Top-1、会话级去重、零常驻成本）
                                        injectLessonHint(messages, toolResults, completeToolCalls, currentProjectRoot, storageConversationId, (String) apiRequest.get("_turnId"));

                                        // 工具结果事件 + 下一轮迭代
                                        log.info("[工具循环] 工具结果已落库，准备下一轮: iteration={} → {}, postEvents 耗时={}ms",
                                                iteration, iteration + 1, System.currentTimeMillis() - postStartAt);
                                        Flux<String> resultFlux = Flux.fromIterable(toolResultEvents);
                                        Flux<String> nextIteration = handleToolCallIteration(
                                                conversationId, storageConversationId, apiRequest,
                                                messages, iteration + 1, maxIterations);
                                        return Flux.concat(resultFlux, nextIteration);
                                    });

                                    // preEvents 先发出（前端收到后显示加载动画），
                                    // 然后 postEvents 在工具执行完成后发出（更新为完成状态）
                                    return Flux.concat(preEvents, postEvents);
                                } else {
                                    // 数据还不完整，继续累积，不转发事件
                                    log.debug("工具调用数据还不完整，继续累积");
                                    return Flux.empty();
                                }
                            }

                            // ★ 正文收集已在 tool_calls 判断之前完成（见上方 chunkContent）。
                            //   此处不再重复收集，否则同一帧会被累加两次导致正文重复。
                            // 检查 reasoning_content（使用 Provider 适配层解析，始终实时流式输出，不过审查）
                            String extractedReasoning = ctxClient.extractReasoningFromStreamChunk(data);
                            if (extractedReasoning != null && !extractedReasoning.isEmpty()) {
                                log.debug("reasoning_content 实时转发: len={}", extractedReasoning.length());
                                return Flux.just(data);
                            }
                        }
                    } catch (Exception e) {
                        log.warn("解析SSE事件失败，可能是不完整的JSON或API返回格式变更: {}, data={}", e.getMessage(), data);
                        // 忽略解析错误，继续转发原始数据
                    }

                    // 如果正在累积工具调用但不完整，不转发事件
                    if (accumulatingToolCalls.get()) {
                        return Flux.empty();
                    }

                    /*
                      过滤 [DONE] 标记，由链路的完成信号（concatWith / onComplete）负责结束。

                      注意（2026-12-08 审查）：[DONE] 在更上面的 filter 里就已被剔除（见「真正过滤掉 [DONE]
                      结束标记」那段注释），能到达这里的 [DONE] 帧几乎不存在，本分支只做防御。
                      真正的「参数不完整自愈」放在 doOnComplete + _finishReason 续写通道里——
                      那里才能拿到完整的累积数据与状态判定，也能安全地交给外层重新发起请求。
                     */
                    if (data.trim().equals("[DONE]")) {
                        return Flux.empty();
                    }
                    // 其他事件实时转发
                    return Flux.just(data);
                })
                .doOnComplete(() -> {
                    // 检查是否有未完成的工具调用累积
                    if (accumulatingToolCalls.get()) {
                        /*
                           区分「模型参数写错」与「流真被截断」（2026-12-08 按用户实时日志定位）。

                           实测用户 app.log（conversationId=1605，deepseek-flash）：
                             arguments = {"action":"read", "file_path":"...", "ranges": 240-360}
                           —— ranges 的值少写引号，不是合法 JSON。旧实现把它当「流没传完」，
                           落库成「连接中断」，用户以为网络断了、排查方向被带偏；实际流是完整的，
                           是模型自己写错了参数。

                           所以这里按状态分流：JSON 非法 → 明确告诉用户「不是网络问题」；
                           其余（缺 id/name、参数为空）才保留「可能被截断」的口径。
                         */
                        ToolLoopManager.ToolCallCheckStatus check = checkToolCallsStatus(accumulatedToolCalls);
                        String finishReasonNow = finishReasonRef.get();
                        log.warn("流式调用在工具调用参数累积过程中结束: 原因={}, finishReason={}, 累积数据={}",
                                check, finishReasonNow, accumulatedToolCalls);
                        /*
                          取解析错误详情（每轮最多一次）：既用于日志定位，也随 _toolArgsJsonError
                          传给外层续写文案。checkToolCallsStatus 为不刷屏而不打异常详情，这里补齐。
                         */
                        String jsonError = "";
                        if (check == ToolLoopManager.ToolCallCheckStatus.INVALID_JSON) {
                            for (ObjectNode tc : accumulatedToolCalls.values()) {
                                String argsText = tc.path("function").path("arguments").asText("");
                                try {
                                    objectMapper.readTree(argsText);
                                } catch (Exception ex) {
                                    jsonError = ex.getMessage();
                                    log.warn("工具参数 JSON 非法位置: name={}, err={}",
                                            tc.path("function").path("name").asText(""), jsonError);
                                    break;
                                }
                            }
                        }
                        // P0-4：中断出口只清理追踪（不判账）——同上（异常中断不承接自动验证）
                        clearLessonTracking(storageConversationId);
                        // 尝试将已累积的部分数据作为最后一条消息保存，避免内容丢失
                        String partialContent = contentCollector.toString();
                        String messageContent;
                        if (check == ToolLoopManager.ToolCallCheckStatus.INVALID_JSON) {
                            /*
                              参数语法错：流其实已完整结束，只是模型把 JSON 写坏了（实测 {"ranges": 240-360}）。
                              不再让用户手动重发——打上 tool_args_invalid_json 标记，
                              由外层续写通道重新发起（与 length/empty 同一条路）。
                             */
                            String tip = "⚠️ 模型生成的工具参数不是合法 JSON（不是网络中断），本次已自动重新发起";
                            messageContent = partialContent.isEmpty()
                                    ? tip + (jsonError == null || jsonError.isEmpty() ? "" : "（错误：" + jsonError + "）")
                                    : partialContent + "\n\n" + tip;
                            apiRequest.put("_finishReason", "tool_args_invalid_json");
                            apiRequest.put("_toolArgsJsonError", jsonError);
                        } else {
                            /*
                              其余不完整（缺 id/name、参数为空、没有 [DONE]、流真被截断）：
                              同样不再判死任务，走 tool_args_incomplete 续写通道重新发起。
                             */
                            String tip = "⚠️ 工具调用参数未接收完整（不是网络中断），本次已自动重新发起";
                            messageContent = partialContent.isEmpty() ? tip : partialContent + "\n\n" + tip;
                            apiRequest.put("_finishReason", "tool_args_incomplete");
                        }
                        messagePersister.saveAssistantMessage(storageConversationId, messageContent, null);
                        log.info("已保存中断的工具调用累积内容: len={}, 原因={}", partialContent.length(), check);
                        /*
                          中断出口到此为止（2026-12-07 修复）。

                          <p>此处 shouldContinue 仍为 true（工具调用没收集完整，从未置 false），
                          继续往下会进入「最终回复」分支，把同一份 content 再落一条 assistant 消息
                          —— 同一条回复在库里出现两次，且本条只落库不进内存，下一轮重建前缀错位。</p>
                         */
                        return;
                    }

                    // 只有在没有检测到工具调用（shouldContinue为true）且流正常完成时才保存助手消息
                    if (shouldContinue.get()) {
                        /*
                          ★★ 关键修复（2026-11-16）：finish_reason=length 绝不能当「任务说完」

                          旧行为：只要本轮没有 tool_calls，就无条件走「保存最终回复 → 任务收尾」。
                          但 finish_reason=length 表示**输出被 max_tokens 截断**，模型话没说完、
                          tool_calls 也根本没机会吐出来。把它当正常结束，用户看到的就是
                          「输出『开始。』后秒断」，而日志里每轮都是漂亮的 [DONE]，完全查不出问题。

                          实测差异（同一任务、同一会话 324）：
                            DeepSeek 官网 → 稳定带 tool_calls 回来，跑到 iteration=125；
                            火山方舟     → 思考链吃掉输出额度，十几轮就碰一次 length，
                                         被当成正常结束 → 每轮都在 iteration≈18~19 收工。

                          处理策略：length 时**不**保存为最终回复，改为「截断续写」——
                          标记 _finishReason=length，交由外层 doOnComplete 之后的兜底逻辑
                          追加一条「继续」的 user 消息重新进入工具循环。
                          这样模型能把没说完的话说完，而不是把任务判死。
                        */
                        String finishReason = finishReasonRef.get();
                        boolean truncated = "length".equals(finishReason);
                        if (truncated) {
                            log.warn("本轮输出被截断（finish_reason=length）：provider={}, iteration={}, " +
                                            "已有 content 长度={}。不判定为任务完成，将追加续写请求。",
                                    resolveProviderCode(apiRequest), iteration,
                                    contentCollector.length());
                            apiRequest.put("_finishReason", "length");
                        }

                        // 📝 成长体系 F3：工具循环自然结束（无工具调用、输出最终回复）→ 清算注入追踪
                        //    剩余追踪条目按 baseline 对比自动反馈有效（LLM 已主动反馈过的跳过）
                        //    ⚠️ 截断场景不结算：任务还没做完，按「当年自然结束」记账会污染经验有效性
                        if (!truncated) {
                            settleLessonTracking(storageConversationId);
                        }

                        // 📝 成长体系 C2：工具循环自然结束 → 异步对话复盘
                        //    工具把错误包装成友好提示（不抛异常）时自动捕获不触发，由复盘兜底提炼经验
                        //    同理，截断场景不做复盘（内容不完整，复盘结论会失真）
                        if (!truncated) {
                            triggerLessonReview(conversationId, apiRequest, messages);
                        }

                        String fullResponse = responseBuilder.toString();
                        Map<String, String> extracted = contextBuilder.extractContentAndReasoningFromStreamResponse(fullResponse);
                        String content = extracted.get("content");
                        String reasoning = extracted.get("reasoning");
                        if (content == null || content.isEmpty()) {
                            content = contentCollector.toString();
                            if (content.isEmpty()) {
                                // 只接受「能提取出正文」的清洗结果：cleanSseContent 遇到
                                // 「多帧拼接的原始 SSE JSON」会返回空串（详见其方法注释）。
                                // 这样下面的空回合检测（emptyRound，以 content 非空为前提）
                                // 才能生效，走 `_finishReason=empty` 追加续写，
                                // 而不是把 6 万字符的原始 JSON 当正文存库（用户侧表现为「秒断 + 一坨 JSON」）。
                                content = contextBuilder.cleanSseContent(fullResponse);
                                if (content == null || content.isBlank()) {
                                    content = "";
                                    log.warn("工具循环中未能提取正文（清洗后无有效文本），将走空回合续写判定");
                                } else {
                                    log.warn("工具循环中未能从流式响应解析出content, 使用清洗后的 fullResponse（len={}）",
                                            content.length());
                                }
                            }
                        }

                        /*
                          ★ 2026-11-17 修复「任务静默中断」（用户侧「真断了」的根因）。

                          现象（实测 conversationId=257 @21:49:48）：
                            finish_reason="stop"、completion_tokens=1850（其中 reasoning_tokens=1817）、
                            delta.content 全为空、也没有 tool_calls —— 模型把输出额度全花在思考链上，
                           正文一个字符都没吐。
                          旧行为：因为「没有 tool_calls」就直接判定「任务说完」，保存一条空 assistant
                          消息并收尾。前端计时器停止、输入框恢复，用户以为任务被中断，实际是被系统
                          判了「已完成」，而日志里 finish_reason 还是漂亮的 stop，毫无线索可查。

                          现在：content 为空且无 tool_calls 视为「空回合」，不保存、不收尾，
                          标记 _finishReason=empty，由外层 handleToolCallIteration 的 concatWith
                          追加续写请求重新进入工具循环（与 finish_reason=length 共用同一重试通道）。
                          连续超过 MAX_EMPTY_ROUNDS 次才真正放弃，避免死循环。

                          注意：本段必须放在下方 truncated 分支之前 —— 那个分支会 return 走截断续写，
                          若空回合落在它之后将永远不执行。
                        */
                        boolean emptyRound = (content == null || content.trim().isEmpty());
                        if (emptyRound) {
                            int emptyRounds = 1;
                            Object prevEmpty = apiRequest.get("_emptyRounds");
                            if (prevEmpty instanceof Number prevNum) {
                                emptyRounds = prevNum.intValue() + 1;
                            }
                            apiRequest.put("_emptyRounds", emptyRounds);
                            if (emptyRounds <= MAX_EMPTY_ROUNDS) {
                                log.warn("检测到空回复（content 为空且无 tool_calls）：provider={}, iteration={}, "
                                                + "reasoning长度={}, 连续第{}次。不判定任务完成，将追加续写请求。",
                                        resolveProviderCode(apiRequest), iteration,
                                        reasoning != null ? reasoning.length() : 0, emptyRounds);
                                apiRequest.put("_finishReason", "empty");
                                // 本轮的空回复与 reasoning 一并入上下文，模型下轮才能接着写
                                Map<String, Object> emptyAssistant = new HashMap<>();
                                emptyAssistant.put("role", "assistant");
                                ReasoningPassback.putHistory(emptyAssistant, reasoning,
                                        ReasoningPassback.modeOf(apiRequest));
                                /*
                                 * 统一入口：add + 落库原子完成。
                                 * 空回合 assistant 是下一轮工具循环历史的一部分；只进内存不落库，
                                 * 下一轮 buildMessagesFromHistory 重建时该条消失，
                                 * 其后所有消息整体前移一位，从该位置起全部重新 prefill。
                                 */
                                appendAndPersist(messages, emptyAssistant,
                                        () -> messagePersister.saveAssistantReasoning(storageConversationId, reasoning, null));
                                return;
                            }
                            log.error("连续 {} 次空回复，放弃续写以免死循环：provider={}, iteration={}，"
                                            + "建议排查 max_tokens 是否过小（思考链可能挤占正文额度）",
                                    emptyRounds, resolveProviderCode(apiRequest), iteration);
                        }

                        /*
                          截断场景（finish_reason=length）走这里的特殊分支：
                          把已输出的半截内容作为 assistant 消息入上下文（模型下轮才能接着写），
                          但**不做**「最终回复」的收尾动作（不复盘、不收尾），
                          由外层 handleToolCallIteration 的 concatWith 检测 _finishReason 后追加续写请求。
                        */
                        if (truncated) {
                            Map<String, Object> partialAssistant = new HashMap<>();
                            partialAssistant.put("role", "assistant");
                            if (content != null && !content.isEmpty()) {
                                partialAssistant.put("content", content);
                            }
                            ReasoningPassback.putHistory(partialAssistant, reasoning,
                                    ReasoningPassback.modeOf(apiRequest));
                            /*
                             * 统一入口：add + 落库原子完成。
                             * 截断续写的半截 assistant 会作为下一轮历史的一部分参与重建；
                             * 只进内存 → 下一轮该条消失 → 其后所有消息整体前移一位、前缀全断。
                             */
                            String partialContent = content != null && !content.isEmpty() ? content : null;
                            appendAndPersist(messages, partialAssistant,
                                    () -> messagePersister.saveConversationMessage(storageConversationId,
                                            MessageRole.ASSISTANT, partialContent, reasoning, null));
                            log.info("截断内容已作为中间 assistant 消息入上下文: content长度={}, provider={}",
                                    content != null ? content.length() : 0, resolveProviderCode(apiRequest));
                            return;
                        }

                        log.debug("流式调用完成，保存助手消息，content长度: {}, reasoning长度: {}",
                                content != null ? content.length() : 0, reasoning != null ? reasoning.length() : 0);
                        // 将助手消息添加到消息列表，以便后续迭代使用（虽然此时应该没有后续迭代）
                        Map<String, Object> assistantMessage = new HashMap<>();
                        assistantMessage.put("role", "assistant");
                        // 只有当有内容时才添加content字段
                        if (content != null && !content.isEmpty()) {
                            assistantMessage.put("content", content);
                        }
                        // 【缓存一致性】assistant 消息一律携带 reasoning_content 字段（缺失即 400）。
                        //   本条是「无工具调用的最终回复」，它会在下一次请求时由
                        //   ContextBuilder 从 DB 重建，因此这里必须用「请求生效的 mode」而不是
                        //   全局配置默认值 —— 否则同一消息会出现第三种取值形态，跨轮前缀再次断裂。
                        ReasoningPassback.putHistory(assistantMessage, reasoning,
                                ReasoningPassback.modeOf(apiRequest));
                        // 统一入口：add + 落库原子完成（落库与内存使用同一份 content/reasoning）
                        String finalContent = content;
                        String finalReasoning = reasoning;
                        appendAndPersist(messages, assistantMessage,
                                () -> saveAssistantMessage(storageConversationId, finalContent, finalReasoning));

                        // 📝 成长体系 C3：弯路通道（最终回复已追加到 messages 后触发——
                        //    先解析【方案取舍】块直接入库短路，再信号扫描异步判定提炼）
                        triggerDetourReview(conversationId, apiRequest, messages);
                    }
                })
                .doOnError(error -> {
                    if (error instanceof WebClientResponseException wcre) {
                        log.error("DeepSeek API {} 调用失败，状态码: {}, 响应体: {}",
                                apiRequest.get("model"), wcre.getStatusCode(), wcre.getResponseBodyAsString());
                    } else {
                        log.error("DeepSeek API 调用失败: {}", error.getMessage());
                    }
                    // P0-4：异常出口只清理追踪（不判账）——中断的会话不承接自动验证
                    clearLessonTracking(storageConversationId);
                })
                // 成本可观测：流终止（正常完成 / 取消 / 异常）统一落库，保证每次请求一条记录
                .doFinally(signalType -> {
                    /*
                      取消/异常出口补落正文（2026-12-07 修复）。

                      工具循环的正文落库只在 doOnComplete（正常完成）里。用户点「停止」时
                      该回调不执行，已流式输出的正文只留在前端内存，刷新/切会话即消失——
                      与无工具路径（doFinally 统一出口）的口径不一致。

                      只在非正常完成信号下调用：正常完成由 doOnComplete 统一落库，不重复写。
                     */
                    if (signalType != reactor.core.publisher.SignalType.ON_COMPLETE) {
                        /*
                          只落「最深层」一条（2026-12-08 修复「中断后回显乱」）。

                          工具循环是递归嵌套的：每层 handleStreamingPhase 都注册了本回调，
                          用户中断 / 余额不足时所有未完成层依次触发 doFinally（内层先、外层后）。
                          旧实现每层各落一条 → 一次中断写出 10 条残片，且内层先落导致
                          内容与 id 完全倒序（实测 15:07:01 一秒内落 10 条，id 越大内容反而越靠前），
                          前端按 id 排序就成了「倒序 + 重复」的回显。

                          前 9 层的内容早已在各自「工具调用前」正常落库，只有最深一层的正文
                          是真正没落过的最后一段——guard 用 compareAndSet 保证只落它。
                          guard 放在 initialApiRequest（各层副本浅拷贝共享同一对象）。
                         */
                        Object guardObj = apiRequest.get("_interruptPersistGuard");
                        boolean shouldPersist = true;
                        if (guardObj instanceof java.util.concurrent.atomic.AtomicBoolean guard) {
                            shouldPersist = guard.compareAndSet(false, true);
                        }
                        if (shouldPersist) {
                            persistPartialReplyOnInterrupt(storageConversationId, contentCollector, responseBuilder);
                        }
                    }
                    // 成本可观测：流终止（正常完成 / 取消 / 异常）统一落库，保证每次请求一条记录
                    persistTokenUsageSafely(
                            conversationId, (String) apiRequest.get("_turnId"), iteration,
                            usageProvider, usageModel, usageRef.get(),
                            readEstimatedPromptTokens(apiRequest), readRequestChars(apiRequest),
                            requestStartedAt);
                });
    }

    /**
     * 取消/异常出口保存已生成正文（工具循环路径，2026-12-07 补）。
     *
     * <p>与无工具路径的 {@link #persistAssistantReplySafely} 同一口径：
     * 只要屏幕上已经出现正文，数据库里就要有一份，否则刷新/切会话后回答消失。</p>
     *
     * <p>只在非正常完成信号下调用；正常完成由 doOnComplete 统一落库，避免双写。</p>
     */
    private void persistPartialReplyOnInterrupt(Long storageConversationId,
                                                StringBuilder contentCollector,
                                                StringBuilder responseBuilder) {
        try {
            String partial = contentCollector == null ? "" : contentCollector.toString();
            if (partial.isBlank() && responseBuilder != null) {
                partial = contextBuilder.extractContentAndReasoningFromStreamResponse(responseBuilder.toString())
                        .get("content");
            }
            if (partial == null || partial.isBlank()) {
                return;
            }
            messagePersister.saveInterruptedAssistantMessage(storageConversationId,
                    partial + "\n\n⚠️ [回答被中断，以上为已生成的部分]");
            log.info("取消/异常出口已保存已生成正文: len={}", partial.length());
        } catch (Exception e) {
            log.warn("取消/异常出口保存正文失败: {}", e.getMessage());
        }
    }

    /**
     * 取视觉判定使用的「主判定键」—— 优先 {@code requestTemplate}，拿不到时才用 {@code code}。
     *
     * <h3>为什么不能直接用 providerCode（T12 修复的真实 BUG）</h3>
     * <p>
     * 视觉规则按<b>平台名</b>注册（{@code deepseek} / {@code volcengine,ark,doubao} /
     * {@code qwen,dashscope,tongyi} …），而 {@code providerCode} 是用户自起的。
     * 典型反例：火山方舟配成 {@code code=huoshan} + {@code requestTemplate=volcengine}。
     * </p>
     * <p>
     * 此时 {@code findVisionRule("huoshan")} 精确不中、前缀也不中（没有别名以 {@code huoshan} 开头）
     * → 返回 {@code null} → 落到全局 {@code defaultAllowVision=true} → 判定「支持」→ <b>放行</b>。
     * 于是 {@code deepseek-v4-pro} / {@code v4-flash}（纯文本）下用户发图不报错，
     * 图片被<b>静默丢弃</b>，日志里没有任何痕迹 —— 最难排查的那类失败。
     * </p>
     *
     * <h3>为什么调用方还额外用 code 判一次</h3>
     * <p>
     * 因为 {@code code} 反映的是「后端实际拦截点会拿到的键」，两者取严可以保证
     * 「界面显示的严格程度不低于实际行为」。这里只负责返回主键，取严逻辑在调用点完成。
     * </p>
     *
     * @param providerCode Provider 编码（可能为用户自起的名字，如 huoshan）
     * @return 判定键：优先模板，其次原编码
     */
    private String resolveVisionTemplateKey(String providerCode) {
        if (providerCode == null || providerCode.isBlank()) {
            return providerCode;
        }
        try {
            ProviderConfig config = llmClientManager.getProviderConfig(providerCode);
            if (config == null) {
                return providerCode;
            }
            /*
              审查补强：改用 ProviderRegistry.resolveFor（模板 → 前缀 → code → baseUrl 域名兜底），
              并返回<b>档案主名</b>作判定键。

              为什么比「直接返回 requestTemplate 字符串」更准：
                ① 视觉规则的 key 就是「档案主名 + 别名」（见 ModelCapabilityConfig#defaultVisionRules，
                  如 "volcengine,ark,doubao"），主名必然精确命中；
                ② 用户把 template 也起成 my-gateway / 我的中转 这类名字时，
                   旧代码返回 "my-gateway" → findVisionRule 落空 → defaultAllowVision=true → 放行
                   → 纯文本模型（v4-pro）下图片被<b>静默丢弃</b>。
                   新代码即使名字识别不出，也能靠 baseUrl 域名认出火山并套用其模型级规则。
             */
            ProviderProfile profile = ProviderRegistry.resolveFor(
                    config.getRequestTemplate(), config.getCode(), config.getBaseUrl());
            if (profile != null && profile.getTemplate() != null) {
                return profile.getTemplate();
            }
            // 档案识别不出（全新平台）：退回模板字符串，仍可经前缀匹配或全局兜底判定
            String template = config.getRequestTemplate();
            if (template == null || template.isBlank()) {
                return providerCode;
            }
            return template;
        } catch (Exception e) {
            // 查配置失败不应阻断发图，退回原编码（等价于旧行为，至少不会更糟）
            log.debug("解析视觉判定模板失败，回退使用 code [{}]: {}", providerCode, e.getMessage());
            return providerCode;
        }
    }

    /**
     * 成本可观测：把单次请求的 usage 落库
     * <p>
     * 刻意保证「任何异常都不影响对话主流程」——观测是旁路能力，绝不能因为写库失败而中断会话。
     * 日志同时输出结构化摘要，便于在没有前端看板时直接从 app.log 里读成本。
     * </p>
     *
     * @param turnId 前端生成的轮次 ID（可空）：工具循环把一次提问拆成多次请求，
     *               只有它能把多次请求归并成「这一轮对话花了多少」，聊天页按它展示每轮成本
     */
    private void persistTokenUsageSafely(Long conversationId, String turnId, int iteration,
                                         String provider, String model,
                                         TokenUsageParser.UsageSnapshot snapshot,
                                         java.time.ZonedDateTime requestStartedAt) {
        persistTokenUsageSafely(conversationId, turnId, iteration, provider, model, snapshot, 0, 0, requestStartedAt);
    }

    /**
     * 成本可观测：把单次请求的 usage 落库，并顺带校准 token 估算比率。
     *
     * @param expectedPromptTokens 发送前 {@link TokenEstimator#estimateMessages(List, String)}
     *                             算出的校准后估算值；{@code <=0} 表示本次不校准
     */
    private void persistTokenUsageSafely(Long conversationId, String turnId, int iteration,
                                         String provider, String model,
                                         TokenUsageParser.UsageSnapshot snapshot,
                                         int expectedPromptTokens,
                                         java.time.ZonedDateTime requestStartedAt) {
        persistTokenUsageSafely(conversationId, turnId, iteration, provider, model, snapshot,
                expectedPromptTokens, 0, requestStartedAt);
    }

    /**
     * 成本可观测 + 在线校准（含「usage 帧丢失」的兜底通道）。
     *
     * @param requestChars 本次请求体字符数（{@code apiRequest._requestChars}）；
     *                     为 0 时兜底通道不生效（只依赖真实 usage）
     */
    private void persistTokenUsageSafely(Long conversationId, String turnId, int iteration,
                                         String provider, String model,
                                         TokenUsageParser.UsageSnapshot snapshot,
                                         int expectedPromptTokens, int requestChars,
                                         java.time.ZonedDateTime requestStartedAt) {
        if (snapshot == null || snapshot.getTotalTokens() <= 0) {
            /*
              ★ usage 帧丢失 → 改走兜底校准（2026-11-17 修复「校准从未生效」）

              handleStreamingPhase 的 takeWhile（第 3397 行）在「工具调用参数收齐」时立刻把
              shouldContinue 置为 false，Reactor 随即取消上游订阅；而 usage 帧排在流末尾
              （data: [DONE] 之前）。实测结果：凡是带 tool_calls 的请求，snapshot 基本都是 null。

              旧实现到这里直接 return —— calibrate 一个样本都收不到，比率恒为 1.0，
              估算虚高 4 倍 → 守卫每轮误判超限 → 每轮压缩 → 前缀每轮重建 → 首 token 18 秒。

              现在改用「请求体字符数 × 0.425」反推真实 prompt_tokens 作为观测值：
              精度不如真实 usage，但足以把比率拉到正确量级（≈0.24），
              让守卫恢复「只在真正接近上限时才压缩」。
              注意：此处不落库 —— 估算值记进成本看板会污染真实计费数据。
            */
            calibrateFromRequestChars(provider, expectedPromptTokens, requestChars);
            return;
        }
        /*
         * ★ 在线校准（2026-11-17 新增）：这是整条链路上唯一能拿到「真实 prompt_tokens」的地方。
         *   TokenEstimator 用 CL100K_BASE 估 DeepSeek token，中文场景实测高估约 3.4 倍
         *   （估算 438225 vs 实际 130290），导致「实际只有 7.5 万 token」就被判成「已超 25.5 万」
         *   → 每轮误触发压缩/裁剪 → 前缀缓存全量失效 → 首 token 30 秒。
         *   这里用真实值反推比率，后续估算自动收敛到真实口径。
         *
         * 放在 try 之外：即使后续落库失败（老库缺列等），校准也不应丢掉。
         */
        if (expectedPromptTokens > 0 && snapshot.getPromptTokens() > 0) {
            try {
                TokenEstimator.calibrate(provider, expectedPromptTokens, snapshot.getPromptTokens());
            } catch (Exception e) {
                log.trace("token 估算校准失败（忽略）: {}", e.getMessage());
            }
        }
        try {
            LlmTokenUsage entity = tokenUsageParser.toEntity(
                    conversationId, turnId, null, iteration, provider, model, snapshot, requestStartedAt);
            try {
                tokenUsageService.recordUsage(entity);
            } catch (Exception insertError) {
                /*
                  老库兜底：llm_token_usage.turn_id 可能没迁移成功（方言差异 / 手工改过表）。
                  此时带 turn_id 的 insert 会整条失败 —— 若直接放弃，成本看板会静默失去全部数据，
                  比「按轮信息缺失」严重得多。这里降级为不带 turn_id 写入：本轮仍计入会话/时间汇总。
                */
                entity.setTurnId(null);
                tokenUsageService.recordUsageWithoutTurn(entity);
                log.warn("turn_id 列不可用，用量已降级写入（本轮成本不参与按轮展示）: conversationId={}, err={}",
                        conversationId, insertError.getMessage());
            }
            log.info("[成本] 会话={} 轮次={} 迭代={} 模型={} 输入={}(命中{}/未命中{}) 输出={}(思考{}) 估算费用=¥{}",
                    conversationId, turnId, iteration, model,
                    snapshot.getPromptTokens(), snapshot.getCacheHitTokens(), snapshot.getCacheMissTokens(),
                    snapshot.getCompletionTokens(), snapshot.getReasoningTokens(),
                    String.format("%.6f", entity.getCostEstimate()));
        } catch (Exception e) {
            log.warn("用量记录落库失败（不影响对话主流程）: conversationId={}, turnId={}, iteration={}, err={}",
                    conversationId, turnId, iteration, e.getMessage());
        }
    }

    /**
     * usage 帧丢失时的兜底校准：用请求体字符数反推真实 prompt_tokens。
     *
     * <p>为什么需要它：{@code persistTokenUsageSafely} 的 {@code snapshot==null} 分支说明了根因 ——
     * {@code takeWhile} 在工具调用收齐时提前取消上游，usage 帧（流末尾）收不到，
     * 真实观测源整体断供，校准永远停在默认比率 1.0。</p>
     *
     * <p>换算规则见 {@link TokenEstimator#estimateFromRequestChars(int)}（系数 0.425，
     * 实测 5 样本波动 ±0.5%）。观测噪声由滑动平均（α=0.3）吸收，
     * 异常值由 {@link TokenEstimator#calibrate} 的 [0.10, 2.00] 区间丢弃。</p>
     *
     * @param provider              Provider 编码（用于分平台隔离比率）
     * @param expectedPromptTokens  本次发送前的校准后估算值（对应实际发出的 messages）
     * @param requestChars          本次请求体字符数（含 tools 定义）
     */
    private void calibrateFromRequestChars(String provider, int expectedPromptTokens, int requestChars) {
        int observedTokens = TokenEstimator.estimateFromRequestChars(requestChars);
        /*
          ★ 诊断日志（2026-11-17）：无条件打印三个关键值。
          线上曾出现「兜底通道看似接了、却一条 [Token校准] 都没有」的情况，
          而两个入参任一为 0 时本方法会静默 return，无法从日志区分「没触发」还是「触发了但被丢」。
          留这一条后，下次只需 grep [Token校准-兜底] 就能判定：
            · requestChars=0        → handleStreamingPhase 的埋点未生效（请求体字符数没传到 doFinally）
            · expectedPromptTokens=0 → 守卫处的估算值没写进 apiRequest（或该请求走了无埋点的旧路径）
            · observedTokens 落在 [0.10, 2.00] 之外的实际比率 → 说明估算口径仍有偏差
        */
        log.info("[Token校准-兜底] provider={} expectedPromptTokens={} requestChars={} observedTokens={}",
                provider, expectedPromptTokens, requestChars, observedTokens);
        if (expectedPromptTokens <= 0 || requestChars <= 0) {
            return;
        }
        if (observedTokens <= 0) {
            return;
        }
        try {
            TokenEstimator.calibrate(provider, expectedPromptTokens, observedTokens);
            log.debug("[Token校准-兜底] provider={} 请求体={} chars → 观测真实值≈{} tokens（usage 帧丢失，走字符数反推）",
                    provider, requestChars, observedTokens);
        } catch (Exception e) {
            log.trace("兜底 token 校准失败（忽略）: {}", e.getMessage());
        }
    }

    /**
     * 缓存保护：从消息列表中取系统提示词原文（用于前缀指纹）
     */
    private String extractSystemPromptForFingerprint(List<Map<String, Object>> messages) {
        // ★ 修复监控盲区：旧实现「只取第一条 system 就 return」。
        //   现在拼接「开头连续的所有 system 消息」（遇到第一条非 system 即停）：
        //   技能目录 / 执行模式指令 / compact 指令都是拼在第一条 system 上的，属于真正的头部内容；
        //   而末尾追加的语言强制指令、项目知识库摘要属于尾部动态内容 ——
        //   按「开头连续」取既覆盖了头部，又不会被每轮追加的尾部内容制造假告警。
        return ContextFingerprint.joinLeadingSystemMessages(messages);
    }

    /**
     * 缓存保护：取本次请求下发的工具定义 JSON（顺序参与指纹，顺序变化即视为变化）
     */
    private String extractToolsJsonForFingerprint(Map<String, Object> requestBody) {
        Object tools = requestBody.get("tools");
        return tools == null ? "" : tools.toString();
    }

    /**
     * 工具名归一化：把历史上独立的工具名映射为合并后的统一工具
     * <p>
     * 背景：AgentConfig.toolNames 是落库保存的，早期版本存的是 git_query / git_submit / ...
     * 六个独立名字。合并为 {@code git} 单工具后，如果不做映射，这些旧配置将彻底看不到 Git 能力。
     * 同理桌面双工具合并为 {@code desktop}。
     * </p>
     * <p>去重并保持首次出现顺序，避免工具定义顺序抖动（顺序影响缓存前缀）。</p>
     */
    private List<String> normalizeToolNames(List<String> toolNames) {
        if (toolNames == null || toolNames.isEmpty()) {
            return toolNames;
        }
        List<String> result = new ArrayList<>();
        for (String name : toolNames) {
            if (name == null || name.isEmpty()) {
                continue;
            }
            String normalized = switch (name) {
                case "git_query", "git_submit", "git_branch", "git_stash", "git_tag", "git_remote" -> "git";
                case "screen_capture", "desktop_control" -> "desktop";
                default -> name;
            };
            if (!result.contains(normalized)) {
                result.add(normalized);
            }
        }
        return result;
    }


    private String[] parseAskResult(String content) {
        if (content == null) {
            return null;
        }
        String prefix;
        if (content.startsWith("__ASK_CLARIFICATION__:")) {
            prefix = "__ASK_CLARIFICATION__:";
        } else if (content.startsWith("__ASK_EXECUTION__:")) {
            // 兼容旧版本 ask_execution 结果
            prefix = "__ASK_EXECUTION__:";
        } else {
            return null;
        }
        int uuidStart = prefix.length();
        int uuidEnd = uuidStart + 36;
        if (content.length() < uuidEnd + 1) {
            log.warn("ask 工具返回格式不完整: {}", content);
            return null;
        }
        String uuid = content.substring(uuidStart, uuidEnd);
        String question = content.substring(uuidEnd + 1);
        return new String[] { uuid, question };
    }
    // ===== ask_user 相关方法 =====

    /**
     * 检查工具结果中是否有 ask_user 问题
     */
    private ToolExecutor.ToolCallResult findAskUserResult(List<ToolExecutor.ToolCallResult> toolResults) {
        for (ToolExecutor.ToolCallResult result : toolResults) {
            if (parseAskResult(result.getContent()) != null) {
                return result;
            }
        }
        return null;
    }

    /**
     * 创建 ask_user SSE 事件
     *
     * @param askType 事件类型：permission（权限授权）或 clarification（询问用户需求）
     */
    private String createAskUserEvent(String uuid, String question, String askType) {
        return createAskUserEvent(uuid, question, askType, null, null, null);
    }

    private String createAskUserEvent(String uuid, String question, String askType,
                                       String toolName, String filePath, String fullDetail) {
        return toolLoopManager.createAskUserEvent(uuid, question, askType, toolName, filePath, fullDetail);
    }

    /**
     * 创建恢复事件的 SSE 事件（通知前端继续接收流）
     */
    private String createResumeEvent() {
        return toolLoopManager.createResumeEvent();
    }

    /**
     * 处理 ask_user 流程：暂停工具循环，等待用户回答，然后继续
     */
    private Flux<String> handleAskUserFlow(
            ToolExecutor.ToolCallResult askUserResult,
            List<ToolExecutor.ToolCallResult> toolResults,
            JsonNode completeToolCalls,
            List<Map<String, Object>> messages,
            String toolCallStartEvent,
            String collectedContent,
            String reasoning,
            Long conversationId,
            Long storageConversationId,
            Map<String, Object> apiRequest,
            int iteration,
            int maxIterations) {

        // 解析 ask_clarification 结果
        String content = askUserResult.getContent();
        String[] parsed = parseAskResult(content);
        if (parsed == null) {
            log.error("无法解析 ask 工具返回结果: {}", content);
            return Flux.just("{\"event\":\"error\",\"message\":\"解析 ask 结果失败\"}");
        }
        String uuid = parsed[0];
        String question = parsed[1];

        // 保存待处理问题
        com.example.agentdeepseek.model.dto.PendingQuestion pq =
                new com.example.agentdeepseek.model.dto.PendingQuestion(uuid, question, conversationId);
        pendingQuestionStore.put(uuid, pq);
        // 持久化待审批问题到任务记录（支持页面刷新后重连展示）
        updatePendingQuestion(conversationId, uuid, question);

        log.info("ask_user 等待回答: uuid={}, question={}", uuid, question);

        // 创建 ask_user SSE 事件
        String questionEvent = createAskUserEvent(uuid, question, "clarification");

        // 返回 Flux：发出问题事件 → 等待回答 → 用答案替换工具结果 → 继续工具循环
        return Flux.just(questionEvent)
                .concatWith(Mono.fromFuture(pq.getFuture())
                        // ★ timeout 只限制"等待用户回答"阶段：放在 flatMapMany 之前，
                        // 避免把回答后继续工具循环（LLM 调用 + 工具执行）的时间计入 5 分钟超时
                        .timeout(java.time.Duration.ofMinutes(5))
                        // ★ 2026-09-16 修复（错误归因）：错误处理仅覆盖"等待用户回答"阶段。
                        // 回答之后（继续工具循环、LLM 调用、工具执行等）的异常向上传播，
                        // 由任务级错误处理上报真实原因，不再被误报为"等待用户回答超时 / 处理用户回答时出错"。
                        .onErrorResume(e -> {
                            pendingQuestionStore.remove(uuid);
                            clearPendingQuestionByUuid(conversationId, uuid);
                            if (e instanceof java.util.concurrent.TimeoutException) {
                                log.warn("等待用户回答超时: uuid={}", uuid, e);
                                return Mono.just("__ASK_WAIT_TIMEOUT__");
                            }
                            log.error("等待用户回答阶段出错: uuid={}", uuid, e);
                            return Mono.just("__ASK_WAIT_ERROR__");
                        })
                        .flatMapMany(answer -> {
                            // 等待阶段异常标记：发出提示事件并结束本轮（保持原有用户可见语义）
                            if ("__ASK_WAIT_TIMEOUT__".equals(answer)) {
                                return Flux.just(createReasoningSSEEvent("等待用户回答超时，请重新发送消息。"));
                            }
                            if ("__ASK_WAIT_ERROR__".equals(answer)) {
                                return Flux.just(createReasoningSSEEvent("处理用户回答时出错，请重新发送消息。"));
                            }
                            log.info("收到用户回答: uuid={}, answer={}", uuid, answer);

                            // 创建替换后的工具结果
                            ToolExecutor.ToolCallResult answeredResult = new ToolExecutor.ToolCallResult(
                                    askUserResult.getToolCallId(),
                                    askUserResult.getToolName(),
                                    answer
                            );

                            // 在 toolResults 中替换 ask_user 的结果
                            List<ToolExecutor.ToolCallResult> modifiedResults = new ArrayList<>(toolResults);
                            int idx = -1;
                            for (int i = 0; i < modifiedResults.size(); i++) {
                                if (modifiedResults.get(i) == askUserResult) {
                                    idx = i;
                                    break;
                                }
                            }
                            if (idx >= 0) {
                                modifiedResults.set(idx, answeredResult);
                            }

                            // 将工具调用消息添加到消息列表
                            Map<String, Object> toolCallMessage = new HashMap<>();
                            toolCallMessage.put("role", "assistant");
                            if (collectedContent != null && !collectedContent.isEmpty()) {
                                toolCallMessage.put("content", collectedContent);
                            }
                            toolCallMessage.put("tool_calls", completeToolCalls);
                            // 【缓存一致性】取值与下一轮历史重建保持一致（见 ReasoningPassback 长注释）
                            ReasoningPassback.putCurrentTurn(toolCallMessage, reasoning,
                                    ReasoningPassback.modeOf(apiRequest));
                            appendExisting(messages, toolCallMessage); // exempt: assistant(tool_calls) already persisted by saveAssistantReasoning

                            // 将包含回答的工具结果添加到消息列表并保存（M5：统一封装，含截图等工具的 user 消息注入）
                            appendToolResultMessages(messages, completeToolCalls, modifiedResults,
                                    storageConversationId, apiRequest);

                            // 发送恢复事件，然后继续工具循环
                            return Flux.just(createResumeEvent())
                                    .concatWith(handleToolCallIteration(
                                            conversationId, storageConversationId, apiRequest,
                                            messages, iteration + 1, maxIterations));
                        })
                );
    }

    /**
     * M5：统一封装"工具结果消息追加"（三处工具执行路径共用：手动授权 / 自动模式 / ask_user 回答后）
     * <ol>
     *   <li>先按现状追加全部 tool 消息（role=tool）+ saveToolMessage（保持原有行为不变）；</li>
     *   <li>再对带 {@code injectUserFileAssetIds} 的工具结果追加上 user 消息（桌面截图等）——
     *       注入消息必须位于<b>全部 tool 消息之后</b>，否则破坏 tool_call/tool 配对关系导致 API 400；</li>
     *   <li>注入的 user 消息同步存库（纯文本）+ 建立 file_reference 关联（供历史回显）。</li>
     * </ol>
     */
    private void appendToolResultMessages(List<Map<String, Object>> messages,
                                          JsonNode toolCalls,
                                          List<ToolExecutor.ToolCallResult> results,
                                          Long storageConversationId,
                                          Map<String, Object> apiRequest) {
        // 1. 工具结果消息（role=tool）+ 存库（保持原有行为）
        List<ObjectNode> toolMessages = toolExecutor.buildToolMessages(results);
        Set<String> answeredIds = new HashSet<>();
        /*
          结构化状态按 tool_call_id 回查后随消息落库（2026-12-07）。
          用 id 而不是下标对齐：buildToolMessages 与 results 的顺序虽然一致，
          但 id 是唯一可靠的配对键——占位补位、ask_user 回填等路径会改变顺序。
         */
        Map<String, ToolExecutor.ToolCallResult> resultById = new HashMap<>();
        if (results != null) {
            for (ToolExecutor.ToolCallResult r : results) {
                if (r != null && r.getToolCallId() != null && !r.getToolCallId().isEmpty()) {
                    resultById.put(r.getToolCallId(), r);
                }
            }
        }
        for (ObjectNode toolMessage : toolMessages) {
            String toolContent = toolMessage.path("content").asText("");
            String toolName = toolMessage.path("tool_name").asText("");
            String tcId = toolMessage.path("tool_call_id").asText("");
            if (tcId != null && !tcId.isEmpty()) {
                answeredIds.add(tcId);
            }
            Map<String, Object> toolMsgMap = objectMapper.convertValue(toolMessage, Map.class);
            ToolExecutor.ToolCallResult matched = resultById.get(tcId);
            final String toolStatus = matched != null ? matched.getStatus() : null;
            final String toolErrorCode = matched != null ? matched.getErrorCode() : null;
            appendAndPersist(messages, toolMsgMap,
                    () -> saveToolMessage(storageConversationId, formatToolResult(toolContent, toolName),
                            toolStatus, toolErrorCode));
        }

        // 1.1 ★ 结构性保证：为「本批次声明了、但没有拿到结果」的 tool_call 补一条占位 tool 消息。
        //     原因：assistant.tool_calls 与 tool 消息必须严格一一配对，缺一条接口就 400，且会永久污染
        //           该会话上下文（表现为"中断后继续聊，整个会话再也发不出消息"）。
        //     典型触发：工具执行途中任务被取消 / 工具返回 null / 结果构建抛异常 / SSE 断开导致部分结果丢失。
        //     这里宁可写入"未执行"占位，也不让序列出现缺口。
        if (toolCalls != null && toolCalls.isArray()) {
            for (JsonNode tc : toolCalls) {
                String tcId = tc.path("id").asText("");
                if (tcId.isEmpty() || "null".equalsIgnoreCase(tcId) || answeredIds.contains(tcId)) {
                    continue;
                }
                String toolName = tc.path("function").path("name").asText("unknown");
                String placeholder = "【工具未执行】任务在该工具返回前被中断，或本次调用没有产生结果，请勿依赖该输出。";
                Map<String, Object> fallback = new HashMap<>();
                fallback.put("role", "tool");
                fallback.put("tool_call_id", tcId);
                fallback.put("content", placeholder);
                answeredIds.add(tcId);
                /*
                  占位消息固定记为失败（error）+ NOT_EXECUTED：
                  它确实「没执行」，与工具自身报错（业务错误 / 异常）是不同类别，
                  前端据此提示「任务被中断」而不是「工具执行失败」。
                 */
                appendAndPersist(messages, fallback,
                        () -> saveToolMessage(storageConversationId, formatToolResult(placeholder, toolName),
                                "error", ToolException.NOT_EXECUTED));
                log.warn("工具结果缺失，已补占位以保持 tool_call 配对: conversationId={}, tool={}, toolCallId={}",
                        storageConversationId, toolName, tcId);
            }
        }

        // 2. M5：桌面截图等工具的 user 消息注入（图片只能进 user 消息）
        appendInjectedUserMessages(messages, results, storageConversationId, apiRequest);
    }

    /**
     * M5：为带注入信息的工具结果追加 user 消息（text 块 + 图像块），并建立 file_reference 关联。
     * <p>图像块复用 vision 链路（{@link FileVisionService#buildFileBlocks}）：Provider 支持 Files API → file 块；
     * 否则自动降级 base64。任一环节失败仅记日志，不影响主链路。</p>
     */
    private void appendInjectedUserMessages(List<Map<String, Object>> messages,
                                            List<ToolExecutor.ToolCallResult> results,
                                            Long storageConversationId,
                                            Map<String, Object> apiRequest) {
        // 收集全部待注入资产ID（同时记录来源：桌面截图带坐标协议，网页截图不带）
        List<Long> assetIds = new ArrayList<>();
        boolean anyBrowserShot = false;
        boolean anyDesktopShot = false;
        for (ToolExecutor.ToolCallResult result : results) {
            if (result.hasInjections()) {
                assetIds.addAll(result.getInjectUserFileAssetIds());
                if ("browser".equalsIgnoreCase(result.getInjectKind())) {
                    anyBrowserShot = true;
                } else {
                    anyDesktopShot = true;
                }
            }
        }
        if (assetIds.isEmpty()) {
            return;
        }
        try {
            Long injectUserId = (Long) apiRequest.get("_userId");
            if (injectUserId == null) {
                log.warn("注入 user 图像消息失败：会话用户缺失（assetIds={}）", assetIds);
                return;
            }
            String injectProviderCode = null;
            Object injectClient = apiRequest.get("_llmClient");
            if (injectClient instanceof LLMClient c) {
                injectProviderCode = c.getProviderCode();
            }
            // 图像块构建（Provider 不支持 Files API 时自动降级 base64；失效项记入 warnings）
            FileVisionService.FileBlocksResult blocksResult =
                    fileVisionService.buildFileBlocks(assetIds, injectUserId, injectProviderCode);
            if (!blocksResult.warnings().isEmpty()) {
                log.warn("注入 user 图像消息警告: {}", blocksResult.warnings());
            }
            if (blocksResult.blocks().isEmpty()) {
                log.warn("注入 user 图像消息失败：图像块为空（assetIds={}）", assetIds);
                return;
            }

            // 构建 user 消息（text + 图像块）——追加在全部 tool 消息之后
            // C 方案：文案含归一化坐标协议说明（固定前缀保留，兼容存量回填判据；v2 起不暴露尺寸元信息）
            // 网页截图（browser）没有叠加网格刻度，必须走另一套文案，否则会诱导模型去数格子
            String noticeText = (anyBrowserShot && !anyDesktopShot)
                    ? buildBrowserInjectNotice()
                    : buildDesktopInjectNotice(storageConversationId);
            List<Object> parts = new ArrayList<>();
            Map<String, Object> textBlock = new HashMap<>();
            textBlock.put("type", "text");
            textBlock.put("text", noticeText);
            parts.add(textBlock);
            parts.addAll(blocksResult.blocks());
            Map<String, Object> injectMsg = new HashMap<>();
            injectMsg.put("role", "user");
            injectMsg.put("content", parts);
            /*
             * 统一入口：add + 落库原子完成。
             * 落库需要回填 messageId（供 file_reference 关联），因此用 AtomicReference 捕获。
             */
            java.util.concurrent.atomic.AtomicReference<Long> injectIdRef = new java.util.concurrent.atomic.AtomicReference<>();
            appendAndPersist(messages, injectMsg,
                    () -> injectIdRef.set(messagePersister.saveInjectedUserMessage(storageConversationId, noticeText)));
            Long injectMessageId = injectIdRef.get();
            if (injectMessageId != null) {
                fileAssetService.linkToMessage(assetIds, injectUserId, storageConversationId, injectMessageId);
            }
            log.info("已注入桌面截图 user 消息: assetIds={}, messageId={}", assetIds, injectMessageId);
        } catch (Exception e) {
            log.warn("注入 user 图像消息失败（不影响主链路）: {}", e.getMessage());
        }
    }

    /**
     * 构建桌面截图注入通知文案（C 方案：固定前缀 + 归一化坐标协议说明；不含图片像素尺寸元信息）。
     *
     * <p>固定前缀 {@code [系统] 桌面截图已由工具自动注入（screen_capture）} 不可变更——存量注入消息
     * 回填判据依赖该前缀（见 {@link #afterPropertiesSet()}）。协议说明用于引导模型：视觉服务端
     * 可能对图片二次压缩、绝对像素不可靠，请按截图上 10×10 网格与四边三级刻度"读数"，以 0~1000
     * 归一化坐标调用 desktop_control / screen_capture(region)，系统自动换算，无需模型自行折算；
     * 并引导用 mark 准星做点击前校验（M6.2 预检闸门：未校验坐标会被拦截，先验证后执行）；
     * ★ 本批新增：引导"#编号徽标/【元素清单】存在时优先使用清单坐标"（SoM，机器计算坐标）。</p>
     *
     * <p>v2 协议下不向模型暴露"标准化尺寸/缩放比"等元信息（与坐标换算完全解耦，避免诱导"像素思维"）。</p>
     */
    /**
     * 构建网页截图注入通知文案（browser screenshot）。
     *
     * <p>与桌面截图文案的关键差异：<b>没有网格刻度、没有归一化坐标协议</b>。
     * 网页截图由浏览器直接渲染，模型不需要（也不应该）据此推算鼠标坐标 ——
     * 后续操作一律用 browser 工具按 ref 进行，所以文案只说明「这是什么」+「怎么继续」。</p>
     *
     * <p>前缀刻意与桌面截图不同：前端渲染时按 message_type 跳过气泡，
     * 而库里存量回填的判据依赖桌面截图那个固定前缀（见 {@link #afterPropertiesSet()}），
     * 两者不共用前缀可避免网页截图被误当成桌面截图回填。</p>
     */
    private String buildBrowserInjectNotice() {
        return "[系统] 网页截图已由 browser 工具自动注入（browser screenshot），请基于此图分析并继续操作。"
                + "\n【说明】这是 AI 浏览器窗口当前的页面画面，未叠加任何网格或刻度，"
                + "因此不要据此估算坐标 —— 需要点击/输入时用 browser 工具的 snapshot 拿元素编号（e1、e2…）再操作。"
                + "\n【适用】布局是否错位、样式是否异常、图表/画布内容、验证码图片等「画出来」的信息。"
                + "\n【局限】截图是静态的：看不到 hover 效果、看不到下一屏内容、也无法据此操作。";
    }

    private String buildDesktopInjectNotice(Long conversationId) {
        String prefix = "[系统] 桌面截图已由工具自动注入（screen_capture），请基于此图分析并继续操作。";
        CaptureContext ctx = captureContextRegistry == null ? null : captureContextRegistry.get(conversationId);
        if (ctx == null) {
            return prefix;
        }
        return prefix
                + "\n【坐标协议】本图叠加了 10×10 网格与四边三级刻度（每 25/50/100，0~1000 刻度）：调用 desktop(action=capture, region=…) 或键鼠动作时，"
                + "请使用 0~1000 归一化坐标——x 读顶部刻度（0=最左、1000=最右），y 读左侧刻度（0=最上、1000=最下），"
                + "取目标位置对应的刻度值即可；只传 0~1000 的数值、不要传像素值——系统会自动换算为屏幕物理坐标，"
                + "无需自行折算，图片被进一步缩放/压缩也不影响。"
                + "\n【元素清单】若截图含 #编号徽标/【元素清单】，点击优先使用清单坐标（机器计算，比目测更准）；"
                + "未在清单中的目标仍用网格刻度读数。"
                + "\n【操作前校验（默认流程）】执行点击/拖拽前先 desktop(action=capture, mark={x,y}) 校验目标坐标：准星正中即执行、"
                + "有偏差按刻度修正后再校验；未校验的坐标执行时会被系统预检拦截（自动返回校验图、不执行动作），"
                + "已校验坐标（3 分钟内）直接放行。"
                + "\n【操作纪律】① 小目标（<50px）先 region 放大到目标占画面 5% 以上，在放大图空间内完成校验与点击（直接用放大图坐标，勿跨图心算）；"
                + "② 图标类/语义不明的目标先 hover 看 tooltip 确认语义后再点击；"
                + "③ 先标定、再批量：批量前先做单点标定（优先用【元素清单】坐标，结合点击回执确认命中），未命中先停下重新校验，不要盲目重试。";
    }

    /**
     * P4：受限操作被拒绝（或授权等待超时）后，以拒绝语义继续工具循环。
     * <p>
     * 与 {@link #handleToolCallIteration} 共用：构建 assistant(tool_calls) 消息 +
     * 每个 tool_call 的拒绝结果消息 + reasoning 事件，然后进入下一轮迭代。
     * 用户拒绝与授权超时走同一条路径，保证消息列表格式一致。
     * </p>
     *
     * @param rejectMsg 注入 tool 结果消息的拒绝原因文案（用户拒绝 / 授权等待超时）
     */
    private Flux<String> continueAfterRejectedTools(Long conversationId, Long storageConversationId,
                                                    Map<String, Object> apiRequest,
                                                    List<Map<String, Object>> messages, int iteration, int maxIterations,
                                                    String collectedContentStr, String reasoning,
                                                    JsonNode completeToolCalls, String rejectMsg) {
        // 先构建 assistant(tool_calls) 消息，确保消息列表格式完整
        Map<String, Object> rejectTcMsg = new HashMap<>();
        rejectTcMsg.put("role", "assistant");
        if (collectedContentStr != null && !collectedContentStr.isEmpty()) {
            rejectTcMsg.put("content", collectedContentStr);
        }
        rejectTcMsg.put("tool_calls", completeToolCalls);
        // 【缓存一致性】拒绝后续跑仍属工具循环，取值规则与历史重建一致（见 ReasoningPassback）
        ReasoningPassback.putCurrentTurn(rejectTcMsg, reasoning, ReasoningPassback.modeOf(apiRequest));
        appendExisting(messages, rejectTcMsg); // exempt: assistant(tool_calls) already persisted by saveAssistantReasoning

        // 为每个工具调用添加 tool 结果消息（内容均为拒绝提示）
        if (completeToolCalls != null && completeToolCalls.isArray()) {
            for (int i = 0; i < completeToolCalls.size(); i++) {
                Map<String, Object> toolMsg = new HashMap<>();
                toolMsg.put("role", "tool");
                toolMsg.put("content", rejectMsg);
                toolMsg.put("tool_call_id",
                        completeToolCalls.get(i).path("id").asText("call_rejected_" + i));
                /*
                 * 统一入口：add + 落库原子完成。
                 * assistant(tool_calls) 已在工具调用完成时落库（saveAssistantReasoning），
                 * 这里补每个 tool 结果；否则下一轮重建时该 tool_call 无对应结果，
                 * 会被 ToolCallSequenceSanitizer 剔除，assistant 消息形态随之改变、前缀断裂。
                 * 落库内容与内存 content 逐字节一致（不带展示包装，重建时 strip 原样返回）。
                 */
                appendAndPersist(messages, toolMsg,
                        () -> messagePersister.saveToolMessage(storageConversationId, rejectMsg));
            }
        }

        String rejectEvent = createReasoningSSEEvent(rejectMsg + "，请重新规划任务。");
        return Flux.just(rejectEvent)
                .concatWith(handleToolCallIteration(
                        conversationId, storageConversationId, apiRequest,
                        messages, iteration + 1, maxIterations));
    }

    /**
     * 从角色性格配置 JSON 构建提示词片段（简洁格式，无特殊符号）
     */
    private String buildCharacterSection(String characterJson) {
        try {
            com.fasterxml.jackson.databind.ObjectMapper mapper = new com.fasterxml.jackson.databind.ObjectMapper();
            com.fasterxml.jackson.databind.JsonNode root = mapper.readTree(characterJson);
            StringBuilder sb = new StringBuilder("\n\n请扮演以下角色设定：\n");
            appendCharField(sb, root, "name", "姓名");
            appendCharField(sb, root, "species", "物种");
            appendCharField(sb, root, "gender", "性别");
            appendCharField(sb, root, "age", "年龄");
            appendCharField(sb, root, "personality", "性格");
            appendCharField(sb, root, "greeting", "对你的称呼");
            appendCharField(sb, root, "background", "背景");
            appendCharField(sb, root, "likes", "喜好");
            appendCharField(sb, root, "style", "说话风格");
            if (sb.length() <= "请扮演以下角色设定：\n".length()) {
                return null;
            }
            return sb.toString();
        } catch (Exception e) {
            log.warn("解析角色性格配置失败", e);
            return null;
        }
    }

    private void appendCharField(StringBuilder sb, com.fasterxml.jackson.databind.JsonNode node, String field, String label) {
        com.fasterxml.jackson.databind.JsonNode value = node.get(field);
        if (value != null && !value.asText().trim().isEmpty()) {
            sb.append("  ").append(label).append(": ").append(value.asText().trim()).append("\n");
        }
    }

    /**
     * 格式化文件大小
     */
    private String formatFileSize(long bytes) {
        if (bytes < 1024) return bytes + "B";
        if (bytes < 1024 * 1024) return String.format("%.1fKB", bytes / 1024.0);
        if (bytes < 1024 * 1024 * 1024) return String.format("%.1fMB", bytes / (1024.0 * 1024));
        return String.format("%.1fGB", bytes / (1024.0 * 1024 * 1024));
    }

}
