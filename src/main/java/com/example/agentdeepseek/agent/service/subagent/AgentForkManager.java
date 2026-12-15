package com.example.agentdeepseek.agent.service.subagent;

import com.example.agentdeepseek.config.DeepSeekConfig;
import com.example.agentdeepseek.agent.mapper.SubAgentLogMapper;
import com.example.agentdeepseek.model.SubAgentResult;
import com.example.agentdeepseek.service.ConfigService;
import com.example.agentdeepseek.model.dto.ForkAgentRequest;
import com.example.agentdeepseek.knowledge.model.entity.Skill;
import com.example.agentdeepseek.agent.model.entity.SubAgentLog;
import com.example.agentdeepseek.knowledge.service.skill.SkillService;
import com.example.agentdeepseek.service.impl.AgentEventBus;
import com.example.agentdeepseek.service.impl.ToolLoopManager;
import com.example.agentdeepseek.model.dto.PendingQuestion;
import com.example.agentdeepseek.projectcontext.ProjectContextProvider;
import com.example.agentdeepseek.service.PendingQuestionStore;
import com.example.agentdeepseek.llm.support.LLMClientManager;
import com.example.agentdeepseek.llm.support.LLMClient;
import com.example.agentdeepseek.tool.PermissionContext;
import com.example.agentdeepseek.tool.Tool;
import com.example.agentdeepseek.tool.ToolExecutor;
import com.example.agentdeepseek.tool.ToolRegistry;
import com.example.agentdeepseek.tool.impl.DeepSeekAnalyzer;
import com.example.agentdeepseek.util.ProjectRootContext;
import com.example.agentdeepseek.util.PromptUtil;
import com.example.agentdeepseek.util.ReasoningPassback;
import com.example.agentdeepseek.util.ToolContext;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.annotation.Lazy;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.time.LocalDateTime;
import java.util.*;
import java.util.concurrent.*;

/**
 * 子Agent调度管理器
 * 负责子Agent的创建、执行、结果收集和详情查询。
 * 子Agent在后台使用独立的工具循环执行任务，完成后结构化摘要回传给主Agent。
 */
@Slf4j
@Component
public class AgentForkManager {

    private final DeepSeekConfig deepSeekConfig;
    private final ObjectMapper objectMapper;
    private final ToolExecutor toolExecutor;
    private final ToolRegistry toolRegistry;
    private final SubAgentLogMapper subAgentLogMapper;
    private final SkillService skillService;
    private final AgentEventBus agentEventBus;
    private final PendingQuestionStore pendingQuestionStore;
    private final ConfigService configService;
    private final DeepSeekAnalyzer deepSeekAnalyzer;
    private final ToolLoopManager toolLoopManager;
    private final LLMClientManager llmClientManager;
    /** 项目说明书（AGENTS.md / CLAUDE.md）注入：子 Agent 必须继承主 Agent 看到的项目约定 */
    private final ProjectContextProvider projectContextProvider;

    /** 子Agent结果存储：agentId → CompletableFuture */
    private final ConcurrentHashMap<String, CompletableFuture<SubAgentResult>> agentFutures = new ConcurrentHashMap<>();

    /** 子Agent执行线程：agentId → Thread（用于超时中断，避免孤儿线程继续占用线程池和消耗 token） */
    private final ConcurrentHashMap<String, Thread> agentThreads = new ConcurrentHashMap<>();

    /** 运行中的子Agent上下文：agentId → SubAgentContext */
    private final ConcurrentHashMap<String, SubAgentContext> runningAgents = new ConcurrentHashMap<>();

    /** 待收集的子Agent跟踪（用于自动收集）：conversationId → Set<agentId> */
    private final ConcurrentHashMap<Long, Set<String>> pendingAgentsByConversation = new ConcurrentHashMap<>();

    /** 子Agent最大并发数 */
    private static final int MAX_CONCURRENT_AGENTS = 20;

    /** 子Agent默认最大迭代次数 */
    private static final int DEFAULT_MAX_ITERATIONS = 30;

    /** 运行中消息快照最多保留多少条（详情页读取；避免 20 并发 × 30 轮把堆吃穿） */
    private static final int LIVE_SNAPSHOT_LIMIT = 40;

    /** 快照里单条工具输出的最大字符数（超出截断，详情页只需要看结论） */
    private static final int LIVE_CONTENT_LIMIT = 4000;

    /** 评委累计扩展上限 */
    private static final int MAX_JUDGE_GRANTED = 100;

    /** 【完成判定】完成标记：子Agent 最终报告须以其开头，作为「显式交差」信号（防止「无工具调用」被误判为任务完成） */
    private static final String COMPLETION_SIGNAL = "【任务完成】";

    /** 子Agent运行线程池（独立于主Agent线程池，避免互相影响）
     *  <p>
     *  corePoolSize = MAX_CONCURRENT_AGENTS 确保所有子Agent立即获得线程并行执行，
     *  不再因队列缓冲导致串行化。使用 SynchronousQueue 避免任务排队；
     *  池满时由 AbortPolicy 明确拒绝，绝不征用调用者线程。
     *  </p>
     */
    private final ExecutorService agentExecutor = createAgentExecutor();

    /** 流式聚合器（2026-12-08）：子Agent 模型调用从阻塞改为流式，由它负责收帧/合并/超时 */
    private final SubAgentStreamAggregator streamAggregator;

    /** 运行中的流式订阅句柄：agentId → Disposable（取消时先断流，再 interrupt 线程） */
    private final ConcurrentHashMap<String, reactor.core.Disposable> agentStreams = new ConcurrentHashMap<>();

    /** 子Agent实时消息流（2026-12-08，P3）：运行中把正文/思考增量推给详情页 */
    private final SubAgentStreamHub streamHub;

    /**
     * 创建子 Agent 线程池。
     *
     * <p>抽成静态方法是为了让自检程序能验证「拒绝策略 = AbortPolicy」这一关键约定，
     * 避免以后有人顺手改回 CallerRunsPolicy 而测试无感知。</p>
     */
    static ThreadPoolExecutor createAgentExecutor() {
        return new ThreadPoolExecutor(
                MAX_CONCURRENT_AGENTS,          // corePoolSize（=20，确保所有子Agent并行启动）
                MAX_CONCURRENT_AGENTS,          // maximumPoolSize（=20，与core一致，无扩容延迟）
                30L,                            // keepAliveTime
                TimeUnit.SECONDS,
                new SynchronousQueue<>(),       // 无缓冲队列：core线程满后直接拒绝
                r -> {
                    Thread t = new Thread(r, "sub-agent-");
                    t.setDaemon(true);
                    return t;
                },
                /*
                  拒绝策略必须是 AbortPolicy（2026-12-05 改）。
                  原 CallerRunsPolicy 的语义是「池满时由提交任务的线程亲自执行」——而提交者是
                  主对话的流式线程（SSE/Reactor），一跑就是整个子 Agent 工具循环（可能几分钟），
                  期间主对话输出、心跳全部停摆，用户只看到「突然卡住」且没有任何提示。
                  改为直接拒绝后，forkAgent 会把「并发已满/线程池繁忙」作为业务错误返回给模型，
                  模型可以自行减少并行数或先 collect，主对话线程始终不被占用。
                 */
                new ThreadPoolExecutor.AbortPolicy()
        );
    }

    /**
     * 收集任务专用线程池（2026-12-06 新增）。
     *
     * <p><b>为什么不能复用 agentExecutor</b>：它是 20 槽 + SynchronousQueue + AbortPolicy，
     * 而 20 个子 Agent 全在跑时，batch_collect 投递收集任务会被直接拒绝 —— 这恰恰是
     * 并发满仓时用户最可能调用的功能（「都跑完了帮我一起收」）。</p>
     *
     * <p><b>为什么用弹性池</b>：{@code collectAgent} 是阻塞等待（future.get(timeout)），
     * 只占线程不烧 CPU；0 个核心线程 + SynchronousQueue 让空闲线程 60 秒后回收，
     * 不会像固定池那样常年占着一批核心线程。</p>
     */
    private final ExecutorService collectExecutor = createCollectExecutor();

    static ThreadPoolExecutor createCollectExecutor() {
        return new ThreadPoolExecutor(
                0, MAX_CONCURRENT_AGENTS + 12,   // 32：单次 batch_collect 通常 ≤ 20，留出余量
                60L, TimeUnit.SECONDS,
                new SynchronousQueue<>(),
                r -> {
                    Thread t = new Thread(r, "sub-agent-collect-");
                    t.setDaemon(true);
                    return t;
                },
                new ThreadPoolExecutor.AbortPolicy()
        );
    }

    /**
     * 容器关闭时收敛子Agent线程池（2026-11-16 补）。
     *
     * <p>线程虽然是 daemon，但 Spring 上下文重建时旧池会一直持有 20 个核心线程
     * （corePoolSize=20 且 SynchronousQueue 无缓冲，线程常驻不回收），
     * 多刷几次上下文就会累积几十个空闲线程。这里 shutdownNow 中断在途子Agent，
     * 并清空几个跟踪表，让下次上下文重建从干净状态开始。</p>
     */
    @jakarta.annotation.PreDestroy
    public void shutdown() {
        try {
            agentExecutor.shutdownNow();
            if (!agentExecutor.awaitTermination(5, TimeUnit.SECONDS)) {
                log.warn("子Agent线程池在 5 秒内未能完全终止，已强制放弃等待");
            }
            log.info("子Agent线程池已关闭");
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            log.warn("关闭子Agent线程池时被中断");
        }
        try {
            collectExecutor.shutdownNow();
            if (!collectExecutor.awaitTermination(3, TimeUnit.SECONDS)) {
                log.warn("收集线程池在 3 秒内未完全终止，已放弃等待");
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } catch (Exception e) {
            log.warn("关闭收集线程池失败: {}", e.getMessage());
        }
        // 跟踪表均为无界 ConcurrentHashMap，关闭时一并清空，避免残留引用阻止回收
        for (String agentId : new ArrayList<>(agentStreams.keySet())) {
            disposeStream(agentId);
        }
        agentFutures.clear();
        agentThreads.clear();
        runningAgents.clear();
        pendingAgentsByConversation.clear();
    }

    public AgentForkManager(
            DeepSeekConfig deepSeekConfig,
            ObjectMapper objectMapper,
            @Lazy ToolExecutor toolExecutor,
            ToolRegistry toolRegistry,
            SubAgentLogMapper subAgentLogMapper,
            SkillService skillService,
            AgentEventBus agentEventBus,
            PendingQuestionStore pendingQuestionStore,
            ConfigService configService,
            DeepSeekAnalyzer deepSeekAnalyzer,
            ToolLoopManager toolLoopManager,
            LLMClientManager llmClientManager,
            ProjectContextProvider projectContextProvider,
            SubAgentStreamAggregator streamAggregator,
            SubAgentStreamHub streamHub) {
        this.deepSeekConfig = deepSeekConfig;
        this.objectMapper = objectMapper;
        this.toolExecutor = toolExecutor;
        this.toolRegistry = toolRegistry;
        this.subAgentLogMapper = subAgentLogMapper;
        this.skillService = skillService;
        this.agentEventBus = agentEventBus;
        this.pendingQuestionStore = pendingQuestionStore;
        this.configService = configService;
        this.deepSeekAnalyzer = deepSeekAnalyzer;
        this.toolLoopManager = toolLoopManager;
        this.llmClientManager = llmClientManager;
        this.projectContextProvider = projectContextProvider;
        this.streamAggregator = streamAggregator;
        this.streamHub = streamHub;
    }

    // ================================================================
    //  公开接口
    // ================================================================

    /**
     * 创建并启动一个子Agent
     *
     * @param request           创建请求（含agentId, name, instructions, tools, skills等）
     * @param parentConversationId 父会话ID
     * @param parentTurnId        创建该子Agent的消息turnId
     * @param parentContext       父Agent的上下文摘要（用于context_mode=inherit_summary）
     * @return agentId
     */
    public String forkAgent(ForkAgentRequest request, Long parentConversationId,
                            String parentTurnId, String parentContext,
                            Long userId, String mode) {
        // 快速失败：避免白构建提示词/消息（真正的原子占位在下方 runningAgents.put 处）
        if (runningAgents.size() >= MAX_CONCURRENT_AGENTS) {
            throw new IllegalStateException("子Agent并发数已达上限（" + MAX_CONCURRENT_AGENTS
                    + " 个正在运行或待收集），请先 collect 已完成的任务，或减少并行 fork 数量");
        }

        String agentId = request.getAgentId();
        if (agentId == null || agentId.isBlank()) {
            throw new IllegalArgumentException("agent_id 不能为空");
        }
        if (agentFutures.containsKey(agentId)) {
            throw new IllegalArgumentException("agent_id '" + agentId + "' 已存在，请使用唯一ID");
        }

        // 1. 构建子Agent的系统提示词
        String systemPrompt = buildSubAgentSystemPrompt(request, parentContext, userId);

        // 2. 构建初始消息列表
        List<Map<String, Object>> messages = buildSubAgentMessages(systemPrompt, request.getInstructions());

        // 3. 创建结果Future和上下文
        CompletableFuture<SubAgentResult> future = new CompletableFuture<>();
        /*
          原子占位（2026-12-07 修复）：入口处的 containsKey 检查在锁外，两个并发请求
          （模型重试 / 并行 tool_calls）可能同时通过；旧实现直接 put 会让后写覆盖前写，
          第一个 future 再无任何引用可完成，先调用方只能等到超时。
         */
        CompletableFuture<SubAgentResult> existingFuture = agentFutures.putIfAbsent(agentId, future);
        if (existingFuture != null) {
            throw new IllegalArgumentException("agent_id '" + agentId + "' 已存在，请使用唯一ID");
        }

        SubAgentContext context = new SubAgentContext();
        context.setAgentId(agentId);
        context.setName(request.getName());
        context.setStatus("running");
        context.setMessages(messages);
        context.setTools(request.getTools() != null ? request.getTools() : List.of());
        context.setMaxIterations(request.getMaxIterations() != null ? request.getMaxIterations() : DEFAULT_MAX_ITERATIONS);
        context.setUserId(userId);
        context.setMode(mode != null ? mode : "auto");
        context.setConversationId(parentConversationId);
        context.setTemperature(request.getTemperature());
        context.setProviderCode(request.getProviderCode());
        // 思考深度：主Agent在 fork 时显式指定，不继承会话（2026-12-08）
        context.setThinkingMode(request.getThinkingMode());
        /*
          定时任务链路继承（2026-12-08）：子 Agent 必须跟随主 Agent 的权限档位与无人值守标记。

          ToolContext / PermissionContext 都是 ThreadLocal，子 Agent 在独立线程上执行，
          不显式传递的话读到的是空值 —— read 档的定时任务可以 fork 一个子 Agent 绕过档位去写文件，
          且子 Agent 调用询问用户时仍会挂起等一个不会来的回答。
          这里在 fork 发起的线程（主 Agent 工具执行线程）上取值，再带到子 Agent 线程。
         */
        context.setPermissionLevel(PermissionContext.getTaskPermissionLevel());
        context.setUnattended(ToolContext.isUnattended());
        /*
          原子占位（2026-12-05）：检查与注册放在同一把锁内。
          入口处的检查距这里隔着提示词/消息/future/日志的构建（几十行），多个请求可能
          同时看到「19 个」而一起通过；在锁内再判一次，超限立即清理并拒绝。
          锁只在「判 + put」这一小段持有，不影响并发的子 Agent 执行。
         */
        synchronized (runningAgents) {
            if (runningAgents.size() >= MAX_CONCURRENT_AGENTS) {
                IllegalStateException rejected = new IllegalStateException("子Agent并发数已达上限（" + MAX_CONCURRENT_AGENTS
                        + " 个正在运行或待收集），请先 collect 已完成的任务，或减少并行 fork 数量");
                discardFuture(agentId, rejected);
                throw rejected;
            }
            runningAgents.put(agentId, context);
        }

        // 4. 注册到待收集列表（主Agent完成时自动收集）
        pendingAgentsByConversation.computeIfAbsent(parentConversationId, k -> ConcurrentHashMap.newKeySet()).add(agentId);

        // 5. 持久化初始记录
        SubAgentLog logRecord = new SubAgentLog(agentId, parentConversationId, parentTurnId,
                request.getName(), request.getInstructions(), request.getContextMode(),
                toJsonArray(request.getTools()), toJsonArray(request.getSkills()),
                context.getMaxIterations());
        try {
            subAgentLogMapper.insert(logRecord);
            context.setLogId(logRecord.getId());
        } catch (Exception e) {
            log.warn("子Agent记录持久化失败: {}", e.getMessage());
        }

        // 5. 在后台线程执行子Agent工具循环
        // 先获取父线程的项目工作目录，子线程需要继承
        String parentProjectRoot = ProjectRootContext.get();
        Runnable task = () -> {
            // 设置线程名以区分不同子Agent
            String originalThreadName = Thread.currentThread().getName();
            Thread.currentThread().setName("sub-agent-" + agentId);
            try {
                // ★ 先注册执行线程，再检查取消：cancelByConversation 的 interrupt 依赖 agentThreads 注册，
                //   若先检查后注册，注册前的取消会错过 interrupt（TOCTOU 窗口）。
                //   两个机制互补闭合窗口：put 前被取消 → isCancelled 检查兜底；put 后被取消 → interrupt 生效。
                agentThreads.put(agentId, Thread.currentThread());
                if (future.isCancelled()) {
                    log.info("子Agent已被取消，跳过执行: agentId={}", agentId);
                    return;
                }
                // 设置线程级上下文（子Agent需要这些信息来通过权限检查和发送事件）
                ToolContext.set(mode != null ? mode : "auto", parentConversationId,
                        ToolContext.getAgentType(), userId);
                ToolContext.setTurnId(parentTurnId);
                // 子 Agent 跟随主 Agent 的 Provider：
                // 供 web_search / web_fetch 判断是否使用 DeepSeek 官方工具 API（官方 Provider 才启用）
                ToolContext.setProviderCode(context.getProviderCode());
                // 定时任务链路继承（2026-12-08）：档位与无人值守标记必须跟着子 Agent 线程走
                PermissionContext.setTaskPermissionLevel(context.getPermissionLevel());
                ToolContext.setUnattended(context.isUnattended());
                PermissionContext.set(pendingQuestionStore, objectMapper);
                // 继承父Agent的项目工作目录
                ProjectRootContext.set(parentProjectRoot);

                SubAgentResult result = executeSubAgentCycle(context, parentConversationId);
                future.complete(result);
                context.setStatus("completed");
                // 更新持久化记录
                updateLogResult(context, result);
            } catch (Exception e) {
                log.error("子Agent {} 执行异常", agentId, e);
                SubAgentResult failed = SubAgentResult.failed(agentId, e.getMessage());
                future.complete(failed);
                context.setStatus("failed");
                context.setError(e.getMessage());
                updateLogResult(context, failed);
            } finally {
                ToolContext.clear();
                PermissionContext.clear();
                ProjectRootContext.clear();
                agentThreads.remove(agentId);
                agentStreams.remove(agentId);
                // 子Agent结束：给详情页的实时流发完成信号（晚订阅者会改读 /messages）
                streamHub.complete(agentId);
                Thread.currentThread().setName(originalThreadName);
                // M2 修复：清除中断标志——被 cancelByConversation/collectAgent 超时 interrupt 过的线程
                // 回池复用（30s 内）时，残留的中断标志会让新子Agent的 isInterrupted 检查误命中，
                // 导致新任务无理由以「中断」结束
                Thread.interrupted();
            }
        };

        try {
            agentExecutor.submit(task);
        } catch (RejectedExecutionException e) {
            /*
              池满兜底（2026-12-05）：AbortPolicy 抛出 RejectedExecutionException。
              清理已注册的 future / pending / running 占位，并把「繁忙」作为业务错误抛给模型——
              模型能据此减少并行数或先 collect，主对话线程始终不被占用。
              future 必须 completeExceptionally（不能只 remove）：只 remove 的话，
              若已有调用方拿到这个 future 并在 get() 上等待，会永久挂起。
             */
            IllegalStateException busy = new IllegalStateException("子Agent线程池繁忙（并发上限 " + MAX_CONCURRENT_AGENTS
                    + "），请先 collect 已完成的 Agent，或减少并行 fork 数量", e);
            discardFuture(agentId, busy);
            removePending(agentId);
            runningAgents.remove(agentId);
            log.warn("子Agent线程池繁忙，拒绝创建: agentId={}, running={}", agentId, runningAgents.size());
            throw busy;
        }

        log.info("子Agent已创建: agentId={}, name={}, tools={}, skills={}",
                agentId, request.getName(), request.getTools(), request.getSkills());
        return agentId;
    }

    /**
     * 收集子Agent执行结果（阻塞等待）
     *
     * @param agentId  子Agent ID
     * @param timeoutSec 超时秒数
     * @return 子Agent执行结果
     */
    public SubAgentResult collectAgent(String agentId, long timeoutSec) {
        CompletableFuture<SubAgentResult> future = agentFutures.get(agentId);
        if (future == null) {
            // 尝试从数据库查询
            Optional<SubAgentLog> logOpt = subAgentLogMapper.selectByAgentId(agentId);
            if (logOpt.isPresent()) {
                SubAgentResult result = logToResult(logOpt.get());
                removePending(agentId);
                return result;
            }
            return SubAgentResult.notFound(agentId);
        }
        try {
            SubAgentResult result = future.get(timeoutSec, TimeUnit.SECONDS);
            removePending(agentId);
            agentFutures.remove(agentId);
            runningAgents.remove(agentId);
            return result;
        } catch (TimeoutException e) {
            // 超时后清理资源，避免内存泄漏和后续操作失败
            future.cancel(true);
            // 真正中断执行线程：blockingChat 阻塞在 HTTP 调用上时，cancel 只标记 future，
            // 线程仍会继续运行消耗 token。interrupt 配合 executeSubAgentCycle 的中断检查才能停止。
            // 先断流再 interrupt：流式订阅不断开时，interrupt 只能打中等待中的线程，
            // 已排队的帧仍会继续消耗 token（与主链路取消同一套语义）
            disposeStream(agentId);
            Thread worker = agentThreads.get(agentId);
            if (worker != null) {
                worker.interrupt();
                log.warn("子Agent {} 收集超时（{}s），已发送中断信号", agentId, timeoutSec);
            }
            removePending(agentId);
            agentFutures.remove(agentId);
            runningAgents.remove(agentId);
            return SubAgentResult.timeout(agentId, timeoutSec);
        } catch (Exception e) {
            // 异常时也清理资源
            future.cancel(true);
            Thread worker = agentThreads.get(agentId);
            if (worker != null) {
                worker.interrupt();
            }
            removePending(agentId);
            agentFutures.remove(agentId);
            runningAgents.remove(agentId);
            return SubAgentResult.failed(agentId, e.getMessage());
        }
    }

    /**
     * 非阻塞收集子Agent结果：如果已完成则直接返回，否则返回 null
     * 用于 agent action=collect 工具，避免阻塞主Agent的工具循环
     */
    public SubAgentResult collectAgentIfReady(String agentId) {
        CompletableFuture<SubAgentResult> future = agentFutures.get(agentId);
        if (future == null) {
            Optional<SubAgentLog> logOpt = subAgentLogMapper.selectByAgentId(agentId);
            if (logOpt.isPresent()) {
                SubAgentResult result = logToResult(logOpt.get());
                removePending(agentId);
                return result;
            }
            return SubAgentResult.notFound(agentId);
        }
        if (!future.isDone()) {
            return null;
        }
        try {
            SubAgentResult result = future.get();
            removePending(agentId);
            agentFutures.remove(agentId);
            runningAgents.remove(agentId);
            return result;
        } catch (Exception e) {
            return SubAgentResult.failed(agentId, e.getMessage());
        }
    }

    /**
     * 收集指定会话所有待收集的子Agent结果（阻塞等待每个子Agent完成）
     * 主Agent完成时自动调用，确保所有子Agent结果被收集
     */
    public List<SubAgentResult> collectPendingAgents(Long conversationId, long perAgentTimeoutSec) {
        Set<String> pending = pendingAgentsByConversation.get(conversationId);
        if (pending == null || pending.isEmpty()) return List.of();
        return batchCollectAgents(new ArrayList<>(pending), perAgentTimeoutSec);
    }

    /**
     * 批量收集子Agent执行结果（并行阻塞等待所有子Agent完成）
     * <p>
     * 用于 agent action=batch_collect 工具，一次性收集所有指定子Agent的结果，
     * 避免父Agent逐个 collect 导致的 LLM 轮次浪费。
     * 每个子Agent在独立线程上并行等待，超时不互相影响。
     *
     * @param agentIds     要收集的子Agent ID列表
     * @param timeoutSec   每个子Agent的超时秒数
     * @return 每个子Agent的结果列表（顺序与输入一致）
     */
    public List<SubAgentResult> batchCollectAgents(List<String> agentIds, long timeoutSec) {
        if (agentIds.isEmpty()) return List.of();

        // 并行提交每个子Agent的收集任务，保留agentId索引映射
        List<CompletableFuture<SubAgentResult>> futures = new ArrayList<>();
        List<String> futureAgentIds = new ArrayList<>();  // 记录每个future对应的agentId
        for (String agentId : agentIds) {
            CompletableFuture<SubAgentResult> collector;
            try {
                collector = CompletableFuture.supplyAsync(
                        () -> collectAgent(agentId, timeoutSec), collectExecutor);
            } catch (RejectedExecutionException ree) {
                /*
                  收集池也满了（>32 个并发收集请求，正常不会发生）。
                  这时降级为「当前线程直接收这一个」，而不是把整次 batch_collect 打崩 ——
                  调用方要的结果本来就只是「等到子 Agent 完成」，慢一点好过报错。
                 */
                log.warn("收集线程池繁忙，降级为当前线程串行收集: agentId={}", agentId);
                collector = CompletableFuture.completedFuture(collectAgent(agentId, timeoutSec));
            }
            futures.add(collector);
            futureAgentIds.add(agentId);
        }

        // 并行等待所有子Agent完成（每个子Agent内部有 timeoutSec 超时保护）
        try {
            CompletableFuture.allOf(futures.toArray(new CompletableFuture[0]))
                    .get(timeoutSec + 30, TimeUnit.SECONDS);
        } catch (TimeoutException e) {
            log.warn("batchCollectAgents 整体超时: agentIds={}, timeout={}s",
                    agentIds, timeoutSec + 30);
        } catch (Exception e) {
            log.warn("batchCollectAgents 等待异常", e);
        }

        // 收集所有结果（此时每个 future 应已完成或超时）
        List<SubAgentResult> results = new ArrayList<>();
        for (int i = 0; i < futures.size(); i++) {
            String agentId = futureAgentIds.get(i);
            try {
                SubAgentResult result = futures.get(i).getNow(
                        SubAgentResult.failed(agentId, "future not completed"));
                results.add(result);
            } catch (Exception e) {
                results.add(SubAgentResult.failed(agentId, e.getMessage()));
            }
        }
        return results;
    }

    /**
     * 获取指定会话待收集的子Agent数量
     */
    public int getPendingAgentCount(Long conversationId) {
        Set<String> pending = pendingAgentsByConversation.get(conversationId);
        return pending != null ? pending.size() : 0;
    }

    /**
     * 级联取消指定会话的所有子Agent（Phase 18：多 Agent 并行任务）
     * <p>
     * 主任务取消时调用：中断执行线程 + 清理注册表，防止幽灵运行挤占共享线程池（20 并发）。
     * 复用 collectAgent 超时清理逻辑（future.cancel + worker.interrupt），
     * 配合子Agent工具循环的中断检查实现真正停止。
     * </p>
     *
     * @param conversationId 父会话ID
     * @return 被取消的子Agent数量
     */
    public int cancelByConversation(Long conversationId) {
        Set<String> pending = pendingAgentsByConversation.get(conversationId);
        if (pending == null || pending.isEmpty()) return 0;
        int count = 0;
        for (String agentId : new ArrayList<>(pending)) {
            CompletableFuture<SubAgentResult> future = agentFutures.get(agentId);
            if (future != null && !future.isDone()) {
                future.cancel(true);
                disposeStream(agentId);
                Thread worker = agentThreads.get(agentId);
                if (worker != null) {
                    worker.interrupt();
                    log.warn("子Agent已级联取消（中断信号）: agentId={}, conversationId={}", agentId, conversationId);
                }
                count++;
            }
            removePending(agentId);
            agentFutures.remove(agentId);
            runningAgents.remove(agentId);
        }
        pendingAgentsByConversation.remove(conversationId);
        return count;
    }

    /**
     * 断掉某子Agent的流式订阅（取消/超时/容器关闭共用）。
     *
     * <p>流式调用与阻塞调用的中断语义不同：阻塞调用 interrupt 能直接打断等待，
     * 而流式是「订阅持续推帧」，不断开订阅的话中断只能让等待中的线程退出，
     * 上游仍会继续消耗 token。所以取消路径必须先 dispose 再 interrupt。</p>
     */
    private void disposeStream(String agentId) {
        reactor.core.Disposable disposable = agentStreams.remove(agentId);
        if (disposable != null) {
            try {
                disposable.dispose();
                log.debug("子Agent {} 流式订阅已断开", agentId);
            } catch (Exception e) {
                log.debug("子Agent {} 断流失败: {}", agentId, e.getMessage());
            }
        }
        // 取消/超时：实时流一并结束，避免详情页挂着一条永远不会完成的流
        streamHub.complete(agentId);
    }

    /**
     * 移除一个 future 并「异常完成」它（2026-12-05 补）。
     *
     * <p>拒绝创建子 Agent 时不能只 {@code remove}：若有调用方已经拿到这个 future
     * 并在 {@code get()} 上等待，永远等不到结果（永久挂起）。当前两条拒绝路径都是
     * 同步抛异常、暂无实际影响，但把语义补完整，避免以后改成「异步 fork + 等待 future」时踩坑。</p>
     */
    private void discardFuture(String agentId, Throwable cause) {
        CompletableFuture<SubAgentResult> future = agentFutures.remove(agentId);
        if (future != null) {
            future.completeExceptionally(cause);
        }
    }

    /**
     * 从待收集列表中移除指定子Agent
     */
    private void removePending(String agentId) {
        SubAgentContext ctx = runningAgents.get(agentId);
        if (ctx != null && ctx.getConversationId() != null) {
            Long convId = ctx.getConversationId();
            Set<String> pending = pendingAgentsByConversation.get(convId);
            if (pending != null) {
                pending.remove(agentId);
                if (pending.isEmpty()) {
                    pendingAgentsByConversation.remove(convId);
                }
            }
        }
    }

    /**
     * 查看子Agent执行详情
     *
     * @param agentId 子Agent ID
     * @param scope   查看范围：summary / diff / thinking / calls / full_log
     * @return 详情文本
     */
    public String inspectAgent(String agentId, String scope) {
        Optional<SubAgentLog> logOpt = subAgentLogMapper.selectByAgentId(agentId);
        if (logOpt.isEmpty()) {
            return "未找到子Agent记录：" + agentId;
        }
        SubAgentLog log = logOpt.get();

        switch (scope) {
            case "summary": {
                // 重建完整的SubAgentResult并格式化输出
                SubAgentResult result = logToResult(log);
                // 补充文件变更列表（logToResult没有解析fileChangesJSON，这里额外补充）
                if (log.getFileChanges() != null) {
                    try {
                        JsonNode changes = objectMapper.readTree(log.getFileChanges());
                        List<String> created = new ArrayList<>();
                        List<String> modified = new ArrayList<>();
                        List<String> deleted = new ArrayList<>();
                        for (JsonNode n : changes.path("created")) created.add(n.asText());
                        for (JsonNode n : changes.path("modified")) modified.add(n.asText());
                        for (JsonNode n : changes.path("deleted")) deleted.add(n.asText());
                        result.setCreatedFiles(created);
                        result.setModifiedFiles(modified);
                        result.setDeletedFiles(deleted);
                    } catch (Exception ignored) {}
                }
                return result.toResultString();
            }
            case "diff":
                return log.getFileChanges() != null ? log.getFileChanges() : "无文件变更记录";
            case "thinking":
                return extractThinkingFromMessages(log.getFullMessages());
            case "calls":
                return extractToolCallsFromMessages(log.getFullMessages());
            case "full_log":
                return formatFullLog(log);
            default:
                return "未知的scope: " + scope + "，支持：summary / diff / thinking / calls / full_log";
        }
    }

    /**
     * 获取运行中的子Agent上下文（详情页读内存快照用）。
     *
     * <p>返回 null 表示该 agent 不在内存注册表里（从未创建或已被 collect 清理），
     * 调用方应回落到数据库读取。返回对象的 liveMessages / liveIteration 由执行线程
     * 整体替换引用，读取方无需加锁。</p>
     */
    public SubAgentContext getLiveContext(String agentId) {
        return agentId == null ? null : runningAgents.get(agentId);
    }

    /**
     * 获取正在运行中的子Agent数量
     */
    public int getRunningCount() {
        return (int) runningAgents.values().stream().filter(c -> "running".equals(c.getStatus())).count();
    }

    // ================================================================
    //  子Agent工具循环（核心逻辑）
    // ================================================================

    /**
     * 执行子Agent的工具调用循环（非流式）
     * 递归调用DeepSeek API，处理tool_calls，直到完成任务或达到最大迭代次数
     */
    private SubAgentResult executeSubAgentCycle(SubAgentContext context, Long parentConversationId) {
        List<Map<String, Object>> messages = new ArrayList<>(context.getMessages());
        List<String> toolNames = context.getTools();
        int maxIterations = context.getMaxIterations();
        int totalGranted = 0;

        // 工具定义
        ArrayNode toolsDef = buildToolsDefinition(toolNames);
        boolean hasTools = toolsDef != null && toolsDef.size() > 0;

        SubAgentResult result = SubAgentResult.success(context.getAgentId(), "");
        List<String> modifiedFiles = new ArrayList<>();
        List<String> createdFiles = new ArrayList<>();
        List<String> keyDecisions = new ArrayList<>();
        List<String> trialRecords = new ArrayList<>();
        List<String> unexpectedFindings = new ArrayList<>();
        StringBuilder fullMessagesJson = new StringBuilder("[");
        boolean firstMsg = true;
        // 【完成判定】「无工具调用」轮是否已打回一次：防止模型中途停手（打滑/截断）被误判为任务完成
        boolean completionNudged = false;

        for (int iteration = 0; iteration < maxIterations + totalGranted; iteration++) {

            // 详情页快照：每轮开始刷新迭代数与消息（流式改造前，粒度是「每轮一次」）
            context.setLiveIteration(iteration);
            snapshotMessages(context, messages);

            // 检查线程中断（collectAgent 超时后会发送中断信号），避免孤儿线程继续消耗 token
            if (Thread.currentThread().isInterrupted()) {
                log.warn("子Agent {} 收到中断信号，停止执行（已迭代 {} 次）", context.getAgentId(), iteration);
                SubAgentResult interrupted = SubAgentResult.timeout(context.getAgentId(), 0);
                // 覆盖 timeout() 生成的"超时（0秒）"占位文案，语义化为中断原因
                interrupted.setSummary("已被主Agent中断（收集超时）");
                interrupted.setErrorMessage("子Agent被中断，已迭代 " + iteration + " 次");
                interrupted.setIterationsUsed(iteration);
                return interrupted;
            }

            // 检查会话级别批准：如果已获批，设置 PermissionContext 跳过后续所有权限检查
            Long sessionConvId = context.getConversationId();
            if (sessionConvId != null && PermissionContext.isSessionApproved(sessionConvId)) {
                PermissionContext.setApproved();
                log.info("子Agent {} 检测到会话 {} 已获批，跳过所有权限检查", context.getAgentId(), sessionConvId);
            }

            // 构建API请求（传入 providerCode，跟随主Agent的Provider选择）
            Map<String, Object> apiRequest = buildApiRequest(messages, toolsDef, hasTools,
                    context.getTemperature(), context.getProviderCode(), context.getThinkingMode());

            /*
              ★ 2026-11-17（费用泄露修复 · 子Agent通道）：providerCode 为空时不再回退默认 Provider。

              子Agent 的 providerCode 传播链是
                DeepSeekServiceImpl（ToolContext.setProviderCode(_llmClient.getProviderCode())）
                → AgentTool → ForkContext，
              正常情况下必然跟随主会话。但只要 `_llmClient` 缺失，整条链就会传 null，
              而旧实现在这里回退 getDefaultClient() —— 用户 Provider 列表里 deepseek（id=1）
              与 huoshan（id=34）sortOrder 同为 0 → 子Agent 的全部 LLM 调用被发往 api.deepseek.com，
              扣的是官网余额（用户全程用火山方舟，官网余额 1 元多 → 0.21 元）。

              子Agent 没有明确的 Provider 就无法保证「花谁的钱」，这里直接失败，
              让上层看到明确错误，而不是静默扣到另一个账户。
            */
            if (context.getProviderCode() == null || context.getProviderCode().isEmpty()) {
                throw new IllegalStateException("子Agent " + context.getAgentId()
                        + " 缺少 providerCode：拒绝回退默认 Provider（会扣到另一个账户的余额），请检查主会话的 Provider 绑定");
            }
            LLMClient client = llmClientManager.resolveClientByCode(context.getProviderCode());
            if (client == null) {
                throw new IllegalStateException("子Agent " + context.getAgentId()
                        + " 无法解析 Provider [" + context.getProviderCode() + "]，请检查 Provider 是否已启用");
            }

            // 调用 LLM API（流式聚合，2026-12-08）：
            //   子Agent 的工具循环仍需「一次性拿到完整结果」，聚合器负责收帧/合并/超时；
            //   实时增量留给 P3 的订阅通道（listener 传 null）。
            SubAgentStreamAggregator.StreamResult streamResult;
            try {
                streamResult = streamAggregator.aggregate(client, apiRequest, Duration.ofSeconds(300),
                        (channel, text) -> streamHub.push(context.getAgentId(), channel, text),
                        disposable -> agentStreams.put(context.getAgentId(), disposable));
            } catch (Exception e) {
                log.warn("子Agent流式调用失败: agentId={}, err={}", context.getAgentId(), e.getMessage());
                result.setCompileResult("failed");
                result.setErrorMessage("LLM流式调用失败: " + e.getMessage());
                result.setCompletionSuspicious(true);
                break;
            } finally {
                agentStreams.remove(context.getAgentId());
            }

            String assistantContent = streamResult.content() != null ? streamResult.content() : "";
            String reasoningContent = streamResult.reasoning() != null ? streamResult.reasoning() : "";
            JsonNode toolCalls = streamResult.toolCalls();
            // 【完成判定】本轮停止原因：stop=正常结束 / length=被截断 / tool_calls=发起了工具调用
            String finishReason = streamResult.finishReason() != null ? streamResult.finishReason() : "stop";

            // 构建assistant消息并加入历史
            // 【强制回传】assistant 消息一律携带 reasoning_content 字段（缺失即 400，见 ReasoningPassback）：
            //   full 回真实值，balanced/compact 置空串占位（≈3~5 token）。
            //   子 Agent 的完整消息（含 reasoning）仍会写入 fullMessagesJson 供溯源，这里只控制下发给模型的部分。
            Map<String, Object> assistantMsg = new HashMap<>();
            assistantMsg.put("role", "assistant");
            assistantMsg.put("content", assistantContent);
            ReasoningPassback.putHistory(assistantMsg, reasoningContent, deepSeekConfig.resolveContextMode());
            messages.add(assistantMsg);

            // 检查是否有tool_calls（使用前面解析出的 toolCalls 变量）
            // 如果有tool_calls，将tool_calls加入assistant消息（tool消息需要关联tool_call_id）
            if (toolCalls != null && !toolCalls.isMissingNode() && toolCalls.isArray() && toolCalls.size() > 0) {
                assistantMsg.put("tool_calls", toolCalls);
            }

            // 收集完整消息到JSON（包含完整字段，包括tool_calls、reasoning_content等）
            Map<String, Object> fullAssistantMsg = new HashMap<>();
            fullAssistantMsg.put("role", "assistant");
            fullAssistantMsg.put("content", assistantContent);
            if (!reasoningContent.isEmpty()) {
                fullAssistantMsg.put("reasoning_content", reasoningContent);
            }
            if (toolCalls != null && !toolCalls.isMissingNode() && toolCalls.isArray() && toolCalls.size() > 0) {
                fullAssistantMsg.put("tool_calls", toolCalls);
            }
            if (!firstMsg) fullMessagesJson.append(",");
            fullMessagesJson.append(toMessageJson(fullAssistantMsg));
            firstMsg = false;

            if (toolCalls == null || toolCalls.isMissingNode() || !toolCalls.isArray() || toolCalls.isEmpty()) {
                // 【完成判定】不再把「无工具调用」无条件等同于「任务完成」：
                //  - 被截断（finish_reason=length）→ 必须继续，绝不判完成；
                //  - 未携带完成标记 COMPLETION_SIGNAL → 疑似模型中途停手（打滑），先打回一次给补救机会；
                //  - 携带标记、或打回一次后再次出现 → 按完成处理（仍未携带标记时在结果上打警告前缀）。
                // 优先用 assistantContent；如果为空（thinking模式下可能如此），fallback 到 reasoning_content
                String summaryText = assistantContent;
                if (summaryText == null || summaryText.isBlank()) {
                    summaryText = reasoningContent;
                }
                boolean truncated = "length".equals(finishReason);
                boolean signalled = assistantContent != null && assistantContent.contains(COMPLETION_SIGNAL);

                if ((truncated || !signalled) && !completionNudged) {
                    // 疑似中途停手：注入继续提示，给模型一轮补救机会（不退出循环）
                    completionNudged = true;
                    log.info("[完成判定] 子Agent {} 疑似未完成（finishReason={}, 携带完成标记={}, iteration={}），注入继续提示打回重试",
                            context.getAgentId(), finishReason, signalled, iteration);
                    Map<String, Object> nudgeMsg = new HashMap<>();
                    nudgeMsg.put("role", "user");
                    nudgeMsg.put("content", truncated
                            ? "你上一条回复因长度限制被截断。请从断点继续：若有未完成的步骤，直接调用工具继续执行；不要重复已完成的内容。"
                            : "你本轮没有调用任何工具。若任务尚未全部完成，请立即继续调用工具执行剩余步骤（后续每一轮都必须包含工具调用，直到任务全部完成）；"
                                    + "若已全部完成，请重新输出最终报告，且报告第一行必须以【任务完成】开头。");
                    messages.add(nudgeMsg);
                    if (!firstMsg) fullMessagesJson.append(",");
                    fullMessagesJson.append(toMessageJson(nudgeMsg));
                    continue;
                }

                if (!signalled) {
                    // 打回后仍未携带完成标记：放行但打上警告，提示主Agent核验（工作不静默丢弃）
                    summaryText = "⚠️[未检测到完成标记，疑似未完成，请核验目标物] " + (summaryText == null ? "" : summaryText);
                    result.setCompletionSuspicious(true); // 【第二档·保险丝】结构化标记，供下游在收集结果中提示核验
                    log.warn("[完成判定] 子Agent {} 连续两轮未携带完成标记（finishReason={}, iteration={}），按疑似未完成放行",
                            context.getAgentId(), finishReason, iteration);
                } else {
                    log.info("[完成判定] 子Agent {} 收到完成标记，正常完成（iteration={}）", context.getAgentId(), iteration);
                }

                snapshotMessages(context, messages);
                result.setSummary(summaryText);
                result.setIterationsUsed(iteration + 1);
                result.setModifiedFiles(modifiedFiles);
                result.setCreatedFiles(createdFiles);
                result.setKeyDecisions(keyDecisions);
                result.setTrialRecords(trialRecords);
                result.setUnexpectedFindings(unexpectedFindings);
                // 尝试编译验证
                String compileResult = tryCompile();
                result.setCompileResult(compileResult);
                break;
            }

            // 处理工具调用：子Agent直接通过 ToolRegistry 执行工具，跳过 ToolExecutor 的权限拦截
            // 但保留高危工具的手动授权检查，通过 ask_user 弹窗管理权限
            JsonNode originalToolCalls = toolCalls.deepCopy();
            Set<String> highRiskTools = Set.of("file_writer", "execute_sql", "command");
            List<ToolExecutor.ToolCallResult> toolResults = new ArrayList<>();
            for (JsonNode tc : toolCalls) {
                // 防御 NullNode：asText() 对 JSON null 返回字符串 "null"
                String tcId = tc.path("id").asText();
                String tcName = tc.path("function").path("name").asText();
                if (tcId.isEmpty() || "null".equals(tcId) || tcName.isEmpty() || "null".equals(tcName)) {
                    log.warn("子Agent工具调用缺少有效 id/name，跳过: id={}, name={}", tcId, tcName);
                    continue;
                }
                String argsStr = tc.path("function").path("arguments").asText();
                JsonNode args;
                try {
                    args = objectMapper.readTree(argsStr);
                } catch (Exception e) {
                    args = objectMapper.createObjectNode();
                }
                Tool tool = toolRegistry.getTool(tcName);
                // ★ 修复（P0 工具授权）：子Agent仅允许执行其工具集（fork 时指定）内的工具；
                //   未授权工具直接拒绝执行，且不进入高危授权流程（防止经用户批准流程放行授权外工具）。
                if (tool != null && !toolNames.contains(tcName)) {
                    log.warn("子Agent {} 工具 {} 不在其授权工具集内，拒绝执行", context.getAgentId(), tcName);
                    toolResults.add(new ToolExecutor.ToolCallResult(tcId, tcName,
                            "错误：工具 \"" + tcName + "\" 不在本子Agent的授权工具列表内，已拒绝执行", false, ""));
                    continue;
                }
                boolean restricted = highRiskTools.contains(tcName);

                // 对于高危工具，检查会话级别授权
                if (restricted) {
                    Long cId = context.getConversationId();
                    if (cId != null && PermissionContext.isSessionApproved(cId)) {
                        restricted = false; // 已获批，不设为受限
                    }
                }

                String content;
                String displayArgs = "";
                if (tool != null && !restricted) {
                    try {
                        displayArgs = tcName + "(" + (argsStr.length() > 100 ? argsStr.substring(0, 100) : argsStr) + ")";
                        content = tool.execute(args);
                        log.info("子Agent {} 执行工具 {} 成功", context.getAgentId(), tcName);
                    } catch (Exception e) {
                        content = "工具执行异常: " + e.getMessage();
                        log.warn("子Agent {} 执行工具 {} 失败: {}", context.getAgentId(), tcName, e.getMessage());
                    }
                } else if (tool != null) {
                    content = "高危操作未获批准，已取消。工具 " + tcName + " 需要用户授权。";
                    log.warn("子Agent {} 高危工具 {} 被拒绝", context.getAgentId(), tcName);
                    displayArgs = tcName + "(需要授权)";
                } else {
                    content = "错误：未知工具 \"" + tcName + "\"";
                }
                toolResults.add(new ToolExecutor.ToolCallResult(tcId, tcName, content, restricted, displayArgs));
            }

            // 收集工具结果中的文件变更信息
            for (ToolExecutor.ToolCallResult tr : toolResults) {
                String toolName = tr.getToolName();
                String content = tr.getContent();

                // 构建tool消息
                Map<String, Object> toolMsg = new HashMap<>();
                toolMsg.put("role", "tool");
                toolMsg.put("tool_call_id", tr.getToolCallId());
                toolMsg.put("content", content);
                messages.add(toolMsg);

                // 收集完整消息
                fullMessagesJson.append(",");
                fullMessagesJson.append(toMessageJson(toolMsg));

                // 从工具结果中提取文件变更信息（启发式解析）
                if (content != null) {
                    extractFileChanges(toolName, content, modifiedFiles, createdFiles);
                }
            }

            // 工具执行完：刷新快照（详情页能看到最新的工具结果）
            snapshotMessages(context, messages);

            // 检查是否有受限工具需要用户授权
            boolean hasRestricted = false;
            StringBuilder restrictedSummary = new StringBuilder();
            for (ToolExecutor.ToolCallResult tr : toolResults) {
                if (tr.isRestricted()) {
                    hasRestricted = true;
                    restrictedSummary.append("• ").append(tr.getOperationSummary() != null
                            ? tr.getOperationSummary() : tr.getToolName()).append("\n");
                }
            }
            if (hasRestricted) {
                // 通过主Agent事件通道发送 ask_user 事件，等待用户批准
                Long convId = context.getConversationId();
                if (convId != null && agentEventBus.hasSink(convId)) {
                    String uuid = java.util.UUID.randomUUID().toString();
                    String question = restrictedSummary.toString()
                            + "子Agent「" + context.getName() + "」需要您的批准，回复「批准」继续或输入其他内容拒绝";
                    PendingQuestion pq = new PendingQuestion(uuid, question, convId);
                    pendingQuestionStore.put(uuid, pq);
                    boolean sent = agentEventBus.emitAskUser(convId, uuid, question, "permission");
                    if (!sent) {
                        log.warn("子Agent {} 发送授权事件失败，跳过授权等待", context.getAgentId());
                        pendingQuestionStore.remove(uuid);
                    } else {
                        log.info("子Agent {} 等待用户授权: uuid={}, question={}",
                                context.getAgentId(), uuid, question);
                        try {
                            String answer = pq.getFuture().get(120, TimeUnit.SECONDS);
                            // answer 格式: "__ACTION__:actionType:userMessage"
                            // actionType 取值: approve / approve_all / reject / custom
                            boolean isApproved = false;
                            if (answer != null && answer.startsWith("__ACTION__:")) {
                                String[] parts = answer.split(":", 3);
                                if (parts.length >= 3) {
                                    String action = parts[1];
                                    isApproved = "approve".equals(action) || "approve_all".equals(action);
                                }
                            } else if (answer != null) {
                                // 兼容旧格式：纯文本回答
                                isApproved = true;
                            }
                            if (!isApproved) {
                                log.warn("子Agent {} 工具调用被用户拒绝", context.getAgentId());
                                // 用户拒绝，终止工具循环
                                result.setSummary("用户拒绝了子Agent的工具调用");
                                result.setIterationsUsed(iteration + 1);
                                result.setCompileResult("not_run");
                                result.setCompletionSuspicious(true); // 【退出路径收口】工作未完成，统一打疑似未完成标记
                                break;
                            }
                            log.info("子Agent {} 工具调用已获用户批准", context.getAgentId());
                            // 用户批准，设置会话级自动批准
                            PermissionContext.setSessionApproved(convId);
                            // 重新执行被拒绝的工具：遍历原始 toolCalls，找到被拒绝的工具直接执行
                            for (JsonNode originalCall : originalToolCalls) {
                                String origToolName = originalCall.path("function").path("name").asText();
                                String origToolCallId = originalCall.path("id").asText();
                                // 检查这个工具在 toolResults 中是否被拒绝
                                boolean wasRestricted = false;
                                for (ToolExecutor.ToolCallResult tr : toolResults) {
                                    if (tr.getToolName().equals(origToolName) && tr.isRestricted()) {
                                        wasRestricted = true;
                                        break;
                                    }
                                }
                                if (wasRestricted) {
                                    // 直接执行工具（跳过权限检查）
                                    Tool tool = toolRegistry.getTool(origToolName);
                                    if (tool != null) {
                                        try {
                                            String argsStr = originalCall.path("function").path("arguments").asText();
                                            JsonNode args = objectMapper.readTree(argsStr);
                                            log.info("子Agent {} 重新执行被授权工具: {}", context.getAgentId(), origToolName);
                                            String newResult = tool.execute(args);
                                            // 替换原来被拒绝的 tool 消息（不追加，避免同 tool_call_id 重复）
                                            for (int i = messages.size() - 1; i >= 0; i--) {
                                                Map<String, Object> msg = messages.get(i);
                                                if ("tool".equals(msg.get("role"))
                                                        && origToolCallId.equals(msg.get("tool_call_id"))) {
                                                    msg.put("content", newResult);
                                                    break;
                                                }
                                            }
                                            // 更新文件变更信息
                                            if (newResult != null) {
                                                extractFileChanges(origToolName, newResult, modifiedFiles, createdFiles);
                                            }
                                        } catch (Exception e) {
                                            log.warn("子Agent {} 重新执行工具 {} 失败: {}", context.getAgentId(), origToolName, e.getMessage());
                                        }
                                    }
                                }
                            }
                        } catch (java.util.concurrent.TimeoutException e) {
                            log.warn("子Agent {} 等待用户授权超时(120s)，继续执行", context.getAgentId());
                            pendingQuestionStore.remove(uuid);
                        } catch (InterruptedException ie) {
                            /*
                              收集超时/取消会对执行线程 interrupt()，get() 抛出的 InterruptedException
                              会清除中断标志（2026-12-07 修复）。

                              旧实现被下面通用的 catch (Exception) 吞掉且不复位标志，下一轮的
                              isInterrupted() 检查不再命中——取消形同虚设，孤儿线程继续跑完整工具循环烧 token。
                             */
                            Thread.currentThread().interrupt();
                            pendingQuestionStore.remove(uuid);
                            log.warn("子Agent {} 等待用户授权被中断（任务已取消或收集超时），停止执行",
                                    context.getAgentId());
                            SubAgentResult interrupted = SubAgentResult.timeout(context.getAgentId(), 0);
                            interrupted.setSummary("等待用户授权时被主Agent中断（收集超时或取消）");
                            interrupted.setErrorMessage("子Agent被中断，已迭代 " + (iteration + 1) + " 次");
                            interrupted.setIterationsUsed(iteration + 1);
                            return interrupted;
                        } catch (Exception e) {
                            log.warn("子Agent {} 等待用户授权异常: {}", context.getAgentId(), e.getMessage());
                            pendingQuestionStore.remove(uuid);
                        }
                    }
                } else {
                    log.warn("子Agent {} 无SSE事件通道，跳过授权（仅记录日志）", context.getAgentId());
                }
            }

            // 检测重复调用（防止死循环）
            if (hasRepeatedCalls(messages, 4)) {
                // 【修复】此前该路径零日志、状态保持初始值（completed + passed），造成静默"伪装成功"；
                // 现在打警告日志 + 置疑似未完成标记（复用 ⚠️ 核验通道），主Agent须核验目标物后方可采信
                log.warn("[完成判定] 子Agent {} 检测到连续 4 轮重复工具调用（相同工具+相同关键参数），终止循环（iteration={}），结果按疑似未完成处理",
                        context.getAgentId(), iteration);
                keyDecisions.add("检测到重复工具调用，终止循环");
                result.setIterationsUsed(iteration + 1);
                result.setCompileResult("not_run");
                result.setCompletionSuspicious(true);
                break;
            }

            // 到达迭代上限，触发评委
            if (iteration >= maxIterations - 1 + totalGranted) {
                boolean shouldExtend = evaluateWithSubJudge(messages, context.getProviderCode());
                if (shouldExtend && totalGranted < MAX_JUDGE_GRANTED) {
                    int additional = Math.min(10, MAX_JUDGE_GRANTED - totalGranted);
                    totalGranted += additional;
                    log.info("子Agent {} 评委允许扩展 {} 次迭代，累计扩展 {}", context.getAgentId(), additional, totalGranted);
                    keyDecisions.add("评委评估通过，扩展 " + additional + " 次迭代");
                } else {
                    // 【退出路径收口】此前仅写 keyDecisions、无日志；补警告日志 + 疑似标记
                    log.warn("[完成判定] 子Agent {} 评委评估终止（iteration={}，累计扩展={}），未正常收尾，结果按疑似未完成处理",
                            context.getAgentId(), iteration, totalGranted);
                    keyDecisions.add("评委评估终止或已达扩展上限");
                    result.setIterationsUsed(iteration + 1);
                    result.setCompileResult("not_run");
                    result.setCompletionSuspicious(true);
                    break;
                }
            }
        }

        fullMessagesJson.append("]");
        result.setFullMessagesJson(fullMessagesJson.toString());
        // 收尾快照：覆盖「重复调用/评委终止/用户拒绝」等 break 路径，保证详情页能看到最后状态
        snapshotMessages(context, messages);

        // 兜底：如果summary为空（可能在重复调用/评委终止/用户拒绝等路径中未设置），
        // 从最后一条助手消息的内容中提取
        if (result.getSummary() == null || result.getSummary().isBlank()) {
            for (int i = messages.size() - 1; i >= 0; i--) {
                Map<String, Object> msg = messages.get(i);
                if ("assistant".equals(msg.get("role"))) {
                    String content = (String) msg.get("content");
                    if (content != null && !content.isBlank()) {
                        result.setSummary(content);
                        break;
                    }
                    String reasoning = (String) msg.get("reasoning_content");
                    if (reasoning != null && !reasoning.isBlank()) {
                        result.setSummary(reasoning);
                        break;
                    }
                }
            }
        }

        // 持久化完整消息
        context.setResult(result);
        return result;
    }

    // ================================================================
    //  辅助方法
    // ================================================================

    /**
     * 构建子Agent的system prompt
     */
    private String buildSubAgentSystemPrompt(ForkAgentRequest request, String parentContext, Long userId) {
        StringBuilder sb = new StringBuilder();
        sb.append("你是主Agent创建的子Agent「").append(request.getName()).append("」。\n\n");
        sb.append("## 你的任务\n").append(request.getInstructions()).append("\n\n");

        // 注入工作目录信息（让子Agent知道项目根路径）
        String workDir = ProjectRootContext.get();
        sb.append("## 工作目录\n");
        sb.append("当前项目根目录：").append(workDir).append("\n");
        sb.append("所有文件操作（file_explorer/file_writer 等）和命令执行（command）都基于此目录。\n");
        sb.append("使用相对路径时以此目录为基准，例如 \"src/main/java/App.java\" 表示 \"").append(workDir).append("/src/main/java/App.java\"。\n\n");

        // 注入项目说明书（AGENTS.md / CLAUDE.md）：子 Agent 与主 Agent 在同一个项目里干活，
        // 规矩当然一样。不继承会出现「主 Agent 用 pnpm、子 Agent 用 npm」这种自相矛盾的行为，
        // 而这类冲突恰恰是最难排查的——两个 Agent 各说各话，报告都对，产物却互相打架。
        String agentsSection = projectContextProvider.buildAgentsSection(workDir);
        if (agentsSection != null && !agentsSection.isBlank()) {
            sb.append(agentsSection).append("\n");
        }

        // 注入技能（如果指定了skills）
        if (request.getSkills() != null && !request.getSkills().isEmpty()) {
            sb.append("## 可用技能\n");
            sb.append("以下技能可用于指导你的工作流程，根据任务情况自动匹配使用：\n\n");
            try {
                List<Skill> skills = loadSkillsByNameOrId(request.getSkills(), userId);
                for (Skill skill : skills) {
                    sb.append("### ").append(skill.getName()).append("\n");
                    sb.append(skill.getDescription()).append("\n");
                    if (skill.getInstructions() != null && !skill.getInstructions().isBlank()) {
                        sb.append("使用说明：\n").append(skill.getInstructions()).append("\n");
                    }
                    sb.append("\n");
                }
            } catch (Exception e) {
                log.warn("加载技能失败: {}", e.getMessage());
            }
        }

        // 上下文摘要
        if (parentContext != null && !parentContext.isEmpty()) {
            sb.append("## 父Agent上下文摘要\n").append(parentContext).append("\n\n");
        }

        sb.append("## 可用工具\n");
        if (request.getTools() != null) {
            for (String toolName : request.getTools()) {
                Tool tool = toolRegistry.getTool(toolName);
                if (tool != null) {
                    sb.append("- **").append(tool.getName()).append("**：").append(tool.getDescription()).append("\n");
                }
            }
        }

        sb.append("\n## 执行要求\n");
        sb.append("1. 独立完成分配给你的子任务，完成后输出详细的结果报告\n");
        sb.append("2. 报告应包含：完成了什么、修改了哪些文件、关键决策及理由\n");
        sb.append("3. 如果发现现有代码的问题，请在报告中记录\n");
        sb.append("4. 如果尝试了多种方案，请记录试错过程\n");
        sb.append("5. 请使用中文思考和回复\n");
        sb.append("6. **【重要】最终输出的汇总报告必须写在 content 字段中**（而不是只写在 reasoning/思考过程中），\n");
        sb.append("   以确保主Agent能清晰看到你的执行结果。最终报告格式如下：\n");
        sb.append("   【任务完成】（必须作为最终报告的第一行）\n");
        sb.append("   【已完成】简述完成了什么\n");
        sb.append("   【文件变更】列出创建/修改/删除的文件路径\n");
        sb.append("   【关键决策】记录重要方案选择的理由\n");
        sb.append("   【其他说明】试错记录、意外发现等\n");
        sb.append("7. **【完成标记（强制）】任务未全部完成之前，每一轮回复都必须继续调用工具推进任务，禁止只输出计划/小结文字，也不得输出【任务完成】标记；确认全部完成后，最终报告的第一行必须以【任务完成】开头。**\n");

        return sb.toString();
    }

    /**
     * 构建子Agent初始消息列表
     */
    private List<Map<String, Object>> buildSubAgentMessages(String systemPrompt, String instructions) {
        List<Map<String, Object>> messages = new ArrayList<>();

        Map<String, Object> systemMsg = new HashMap<>();
        systemMsg.put("role", "system");
        systemMsg.put("content", systemPrompt);
        messages.add(systemMsg);

        Map<String, Object> userMsg = new HashMap<>();
        userMsg.put("role", "user");
        userMsg.put("content", "请开始执行你的任务：\n" + instructions);
        messages.add(userMsg);

        return messages;
    }

    /**
     * 构建工具定义JSON
     */
    private ArrayNode buildToolsDefinition(List<String> toolNames) {
        return toolExecutor.buildToolDefinitions(toolNames);
    }

    /**
     * 写入运行中消息快照（详情页读取）。
     *
     * <p>只保留最近 {@link #LIVE_SNAPSHOT_LIMIT} 条，工具/正文超长内容截断。
     * 先构造副本再整体替换引用：读方要么看到旧的一份完整快照，要么看到新的一份，
     * 不会读到「正在被修改」的中间态。</p>
     */
    private void snapshotMessages(SubAgentContext context, List<Map<String, Object>> messages) {
        try {
            int from = Math.max(0, messages.size() - LIVE_SNAPSHOT_LIMIT);
            List<Map<String, Object>> copy = new ArrayList<>(messages.size() - from);
            for (int i = from; i < messages.size(); i++) {
                copy.add(truncateForSnapshot(messages.get(i)));
            }
            context.setLiveMessages(copy);
        } catch (Exception e) {
            // 快照失败不能影响主流程：详情页最多看到旧的一份
            log.debug("子Agent {} 消息快照失败: {}", context.getAgentId(), e.getMessage());
        }
    }

    /** 快照单条消息：只截断字符串内容，其余字段（tool_calls 等）原样保留 */
    private Map<String, Object> truncateForSnapshot(Map<String, Object> message) {
        Map<String, Object> copy = new HashMap<>(message);
        Object content = copy.get("content");
        if (content instanceof String text && text.length() > LIVE_CONTENT_LIMIT) {
            copy.put("content", text.substring(0, LIVE_CONTENT_LIMIT) + "\n…（已截断）");
        }
        return copy;
    }

    /**
     * 构建API请求体（使用默认 Provider 的 LLMClient）
     */
    private Map<String, Object> buildApiRequest(List<Map<String, Object>> messages,
                                                ArrayNode toolsDef, boolean hasTools,
                                                Double temperature, String providerCode,
                                                String thinkingMode) {
        // ★ 2026-11-17（费用泄露修复）：子Agent 请求构建同样拒绝回退默认 Provider
        if (providerCode == null || providerCode.isEmpty()) {
            throw new IllegalStateException("子Agent buildApiRequest 缺少 providerCode：拒绝回退默认 Provider（会扣到另一个账户余额）");
        }
        LLMClient client = llmClientManager.resolveClientByCode(providerCode);
        if (client == null) {
            throw new IllegalStateException("子Agent buildApiRequest 无法解析 Provider [" + providerCode + "]");
        }

        List<Map<String, Object>> toolsList = null;
        if (hasTools && toolsDef != null && toolsDef.size() > 0) {
            toolsList = objectMapper.convertValue(
                    toolsDef,
                    objectMapper.getTypeFactory().constructCollectionType(List.class, Map.class)
            );
        }

        // 使用 LLMClient 构建请求体（thinking 参数跟随 Provider 默认值）
        String model = llmClientManager.getDefaultModel(client.getProviderCode());
        // 思考深度透传：auto/空 → null（跟随 Provider 默认），其余交给适配器归一化
        String effectiveThinking = (thinkingMode == null || thinkingMode.isBlank()
                || "auto".equalsIgnoreCase(thinkingMode)) ? null : thinkingMode;
        // stream=true（2026-12-08 实测修复）：子Agent 已改为流式聚合，必须让服务端真的发 SSE。
        // 传 false 时服务端返回完整 JSON（object=chat.completion + choices[0].message），
        // 聚合器按 delta 解析会拿到空正文/空工具调用（实测两次子Agent 全是空回复、
        // 被空回合重试提示反复打回，最后 2 轮就「完成」但没有任何产出）。
        return client.buildRequestBody(messages, model, temperature != null ? temperature : 0.3,
                effectiveThinking, true, toolsList);
    }

    /**
     * 调用 LLM API（非流式）
     * 使用默认 Provider 的 LLMClient，API Key 由 LLMWebClientManager 自动管理
     */
    private String callDeepSeekApi(Map<String, Object> apiRequest, String providerCode) {
        // ★ 2026-11-17（费用泄露修复）：同样拒绝回退默认 Provider
        if (providerCode == null || providerCode.isEmpty()) {
            throw new IllegalStateException("子Agent callDeepSeekApi 缺少 providerCode：拒绝回退默认 Provider（会扣到另一个账户余额）");
        }
        LLMClient client = llmClientManager.resolveClientByCode(providerCode);
        if (client == null) {
            throw new IllegalStateException("子Agent callDeepSeekApi 无法解析 Provider [" + providerCode + "]");
        }
        return client.blockingChat(apiRequest, Duration.ofSeconds(300));
    }

    /**
     * 通过名称或ID加载技能
     */
    private List<Skill> loadSkillsByNameOrId(List<String> skillRefs, Long userId) {
        if (skillRefs == null || skillRefs.isEmpty()) return List.of();
        List<Skill> result = new ArrayList<>();
        List<Skill> allSkills = null;  // 延迟加载，只在需要按名称匹配时加载
        
        for (String ref : skillRefs) {
            try {
                Long id = Long.parseLong(ref);
                Skill skill = skillService.getSkillById(id);
                if (skill != null) {
                    result.add(skill);
                }
            } catch (NumberFormatException e) {
                // 按名称匹配
                if (allSkills == null) {
                    // 延迟加载当前用户的技能
                    allSkills = skillService.listSkills(userId);
                }
                boolean found = false;
                for (Skill skill : allSkills) {
                    if (ref.equals(skill.getName())) {
                        result.add(skill);
                        found = true;
                        break;
                    }
                }
                if (!found) {
                    log.warn("技能引用未找到: {}", ref);
                }
            }
        }
        return result;
    }

    /**
     * 从工具结果中提取文件变更信息
     * 支持：file_writer（写入成功：路径 / 编辑成功：路径 / 文件已删除：路径）
     */
    private void extractFileChanges(String toolName, String content,
                                     List<String> modifiedFiles, List<String> createdFiles) {
        if (content == null || content.isBlank()) return;
        if (!"file_writer".equals(toolName)) return;

        // file_writer action=write：✅ 写入成功：/path/to/file
        if (content.contains("写入成功")) {
            String path = extractPathAfterPrefix(content, "写入成功：");
            if (path != null) { createdFiles.add(normalizePath(path)); }
            return;
        }
        // file_writer action=edit：✅ 编辑成功：/path/to/file
        if (content.contains("编辑成功")) {
            String path = extractPathAfterPrefix(content, "编辑成功：");
            if (path == null) path = extractPathAfterPrefix(content, "编辑成功（宽松匹配）：");
            if (path != null) { modifiedFiles.add(normalizePath(path)); }
            return;
        }
        // file_writer action=delete：✅ 文件已删除：/path/to/file
        if (content.contains("文件已删除") || content.contains("目录已删除")) {
            String path = extractPathAfterPrefix(content, "文件已删除：");
            if (path == null) path = extractPathAfterPrefix(content, "目录已删除：");
            if (path != null) { modifiedFiles.add("[已删除] " + normalizePath(path)); }
        }
    }

    /**
     * 从文本中提取指定前缀后的文件路径（取到行尾或第一个空白/换行符）
     */
    private String extractPathAfterPrefix(String text, String prefix) {
        int idx = text.indexOf(prefix);
        if (idx < 0) return null;
        int start = idx + prefix.length();
        if (start >= text.length()) return null;
        // 取到行尾
        int end = text.indexOf('\n', start);
        if (end < 0) end = text.indexOf('\r', start);
        if (end < 0) end = text.length();
        String path = text.substring(start, end).trim();
        return path.isEmpty() ? null : path;
    }

    /**
     * 规范化文件路径：如果路径在项目根目录下，转为相对路径
     */
    private String normalizePath(String absPath) {
        if (absPath == null) return null;
        String projectRoot = ProjectRootContext.get();
        if (projectRoot != null && absPath.startsWith(projectRoot)) {
            String relative = absPath.substring(projectRoot.length());
            // 去掉前导分隔符
            if (relative.startsWith("/") || relative.startsWith("\\")) {
                relative = relative.substring(1);
            }
            return relative;
        }
        return absPath;
    }

    /**
     * 检测最近工具调用是否重复
     * <p>
     * 【修复（P0）】委托 ToolLoopManager 的判据（「相同工具 + 相同关键参数」才计为重复），
     * 与主Agent循环及 DeepSeekServiceImpl 保持一致；原实现仅比对第一个工具调用的「工具名」，
     * 连续读取不同文件等正常批处理（每轮首个工具都是 file_explorer）会被误判为死循环。
     * </p>
     */
    private boolean hasRepeatedCalls(List<Map<String, Object>> messages, int threshold) {
        return toolLoopManager.hasRepeatedCalls(messages, threshold);
    }

    /**
     * 子Agent评委评估（复用主Agent评委机制）
     * <p>
     * 调用 DeepSeek API 分析子Agent的任务进展，判断是否应继续执行。
     * API 调用失败时自动降级到本地简化逻辑，确保子Agent不被误杀。
     * </p>
     */
    private boolean evaluateWithSubJudge(List<Map<String, Object>> messages, String providerCode) {
        // 1. 加载评委提示词
        String judgePrompt = PromptUtil.getPrompt("judge_prompt.txt");
        if (judgePrompt == null || judgePrompt.isEmpty()) {
            log.warn("子Agent评委提示词加载失败，使用降级逻辑");
            return evaluateWithSubJudgeFallback(messages);
        }

        // 2. 构建评委上下文（复用 ToolLoopManager）
        String judgeContext = toolLoopManager.buildJudgeContext(messages);

        // 3. 调用评委 API（禁用 thinking 以获得更快响应，超时 180s，跟随子Agent的Provider选择）
        String response = deepSeekAnalyzer.analyzeWithoutThinking(judgePrompt, judgeContext, 180, providerCode);

        // 4. 检查是否返回错误
        /*
          ★ 2026-11-17：analyzeWithoutThinking 在 providerCode 为空时会返回 null
          （评审通道已改为「拒绝回退默认 Provider」，避免扣到另一个账户）。这里必须先判空，
          否则下面的 response.startsWith 会 NPE，把「可降级」变成「子Agent 崩溃」。
        */
        if (response == null || response.isEmpty()) {
            log.warn("子Agent评委跳过：无有效 Provider 或评委响应为空，使用降级逻辑");
            return evaluateWithSubJudgeFallback(messages);
        }
        if (response.startsWith("错误：")) {
            log.warn("子Agent评委 API 调用失败，使用降级逻辑: {}", response);
            return evaluateWithSubJudgeFallback(messages);
        }

        // 5. 解析评委响应（复用 ToolLoopManager）
        ToolLoopManager.JudgeResult result = toolLoopManager.parseJudgeResult(response);
        if (result == null) {
            log.warn("子Agent评委响应解析失败，使用降级逻辑");
            return evaluateWithSubJudgeFallback(messages);
        }

        // 6. 根据判断结果返回
        if ("extend".equals(result.judgment)) {
            log.info("子Agent评委评估：extend，理由: {}", result.reason);
            return true;
        } else {
            log.info("子Agent评委评估：reject，理由: {}", result.reason);
            return false;
        }
    }

    /**
     * 降级评估逻辑：当评委 API 不可用时使用
     * 检查最近是否有实质进展（工具调用是否成功）
     */
    private boolean evaluateWithSubJudgeFallback(List<Map<String, Object>> messages) {
        for (int i = messages.size() - 1; i >= Math.max(0, messages.size() - 6); i--) {
            Map<String, Object> msg = messages.get(i);
            if ("tool".equals(msg.get("role"))) {
                String content = (String) msg.get("content");
                if (content != null && !content.contains("错误") && !content.contains("失败")) {
                    return true;
                }
            }
        }
        // 记录降级判定终止的原因（最近3条消息的 role + 内容摘要），避免"评估失败无原因"无法排查
        StringBuilder tail = new StringBuilder();
        for (int i = Math.max(0, messages.size() - 3); i < messages.size(); i++) {
            Map<String, Object> m = messages.get(i);
            // M3：兼容多模态数组（图片注入后 user content 为数组；此处仅日志摘要，非字符串时 String.valueOf 兜底）
            Object rawContent = m.get("content");
            String c = (rawContent instanceof String s) ? s : (rawContent == null ? null : String.valueOf(rawContent));
            tail.append(m.get("role")).append(": ")
                    .append(c != null && c.length() > 80 ? c.substring(0, 80) + "..." : c)
                    .append(" | ");
        }
        log.warn("子Agent评委降级判定终止: 最近6条消息中无成功工具调用（尾部={}）", tail);
        return false;
    }

    /**
     * 尝试编译验证（简化版）
     */
    private String tryCompile() {
        // 此处应由T8/T9/T10中的实际工具调用触发编译
        // 简化实现返回not_run
        return "not_run";
    }

    /**
     * 将JSON数组转换为字符串
     */
    private String toJsonArray(List<String> list) {
        if (list == null || list.isEmpty()) return "[]";
        try {
            ArrayNode arr = objectMapper.createArrayNode();
            for (String s : list) arr.add(s);
            return objectMapper.writeValueAsString(arr);
        } catch (Exception e) {
            return "[]";
        }
    }

    /**
     * 将消息转换为JSON字符串
     */
    private String toMessageJson(Map<String, Object> msg) {
        try {
            return objectMapper.writeValueAsString(msg);
        } catch (Exception e) {
            return "{}";
        }
    }

    /**
     * 更新持久化记录
     */
    private void updateLogResult(SubAgentContext context, SubAgentResult result) {
        if (context.getLogId() == null) return;
        try {
            SubAgentLog log = new SubAgentLog();
            log.setId(context.getLogId());
            log.setStatus(result.getStatus());
            log.setSummary(result.getSummary());
            log.setFullMessages(result.getFullMessagesJson());
            log.setIterationsUsed(result.getIterationsUsed());
            log.setCompileResult(result.getCompileResult());
            log.setErrorMessage(result.getErrorMessage());
            log.setCompletedAt(LocalDateTime.now());
            log.setUpdatedAt(LocalDateTime.now());

            // 文件变更
            Map<String, List<String>> changes = new HashMap<>();
            changes.put("created", result.getCreatedFiles());
            changes.put("modified", result.getModifiedFiles());
            changes.put("deleted", result.getDeletedFiles());
            try {
                log.setFileChanges(objectMapper.writeValueAsString(changes));
            } catch (Exception e) {
                log.setFileChanges("{}");
            }

            subAgentLogMapper.update(log);
        } catch (Exception e) {
            log.warn("更新子Agent持久化记录失败: {}", e.getMessage());
        }
    }

    /**
     * 将数据库记录转换为SubAgentResult
     */
    private SubAgentResult logToResult(SubAgentLog log) {
        SubAgentResult result = new SubAgentResult();
        result.setAgentId(log.getAgentId());
        result.setStatus(log.getStatus());
        result.setSummary(log.getSummary());
        result.setCompileResult(log.getCompileResult());
        result.setIterationsUsed(log.getIterationsUsed() != null ? log.getIterationsUsed() : 0);
        result.setErrorMessage(log.getErrorMessage());
        result.setFullMessagesJson(log.getFullMessages());
        // 【第二档·保险丝】从落库摘要恢复「疑似未完成」标记（库表无独立列，以摘要前缀为准）
        if (log.getSummary() != null && log.getSummary().contains("未检测到完成标记")) {
            result.setCompletionSuspicious(true);
        }
        return result;
    }

    /**
     * 从完整消息中提取thinking内容
     */
    private String extractThinkingFromMessages(String fullMessagesJson) {
        if (fullMessagesJson == null || fullMessagesJson.isEmpty()) return "无thinking记录";
        try {
            JsonNode msgs = objectMapper.readTree(fullMessagesJson);
            StringBuilder sb = new StringBuilder();
            for (JsonNode msg : msgs) {
                JsonNode reasoning = msg.path("reasoning_content");
                if (!reasoning.isMissingNode() && !reasoning.asText().isEmpty()) {
                    sb.append(reasoning.asText()).append("\n---\n");
                }
            }
            return sb.length() > 0 ? sb.toString() : "无thinking记录";
        } catch (Exception e) {
            return "解析thinking失败: " + e.getMessage();
        }
    }

    /**
     * 从完整消息中提取工具调用记录
     */
    private String extractToolCallsFromMessages(String fullMessagesJson) {
        if (fullMessagesJson == null || fullMessagesJson.isEmpty()) return "无工具调用记录";
        try {
            JsonNode msgs = objectMapper.readTree(fullMessagesJson);
            StringBuilder sb = new StringBuilder();
            for (JsonNode msg : msgs) {
                JsonNode toolCalls = msg.path("tool_calls");
                if (!toolCalls.isMissingNode() && toolCalls.isArray()) {
                    for (JsonNode tc : toolCalls) {
                        String name = tc.path("function").path("name").asText("");
                        String args = tc.path("function").path("arguments").asText("");
                        sb.append("🔧 ").append(name);
                        if (args.length() > 100) args = args.substring(0, 100) + "...";
                        sb.append("(").append(args).append(")\n");
                    }
                }
                JsonNode content = msg.path("content");
                if (!content.isMissingNode() && "tool".equals(msg.path("role").asText())) {
                    String c = content.asText();
                    if (c.length() > 200) c = c.substring(0, 200) + "...";
                    sb.append("  → ").append(c).append("\n");
                }
            }
            return sb.length() > 0 ? sb.toString() : "无工具调用记录";
        } catch (Exception e) {
            return "解析工具调用失败: " + e.getMessage();
        }
    }

    /**
     * 格式化为完整日志
     */
    private String formatFullLog(SubAgentLog log) {
        StringBuilder sb = new StringBuilder();
        sb.append("═══════════════════════════════════════════\n");
        sb.append("子Agent: ").append(log.getAgentId()).append("（").append(log.getName()).append("）\n");
        sb.append("状态: ").append(log.getStatus()).append("\n");
        sb.append("任务: ").append(log.getInstructions()).append("\n");
        sb.append("迭代: ").append(log.getIterationsUsed()).append(" / ").append(log.getMaxIterations()).append(" 次\n");
        sb.append("编译: ").append(log.getCompileResult()).append("\n");
        sb.append("创建: ").append(log.getCreatedAt()).append("\n");
        sb.append("完成: ").append(log.getCompletedAt()).append("\n");
        sb.append("───────────────────────────────────────────\n");

        // 摘要
        if (log.getSummary() != null && !log.getSummary().isEmpty()) {
            sb.append("【执行摘要】").append(log.getSummary()).append("\n\n");
        }

        // 文件变更（解析JSON展示）
        if (log.getFileChanges() != null) {
            try {
                JsonNode changes = objectMapper.readTree(log.getFileChanges());
                int total = changes.path("created").size() + changes.path("modified").size() + changes.path("deleted").size();
                if (total > 0) {
                    sb.append("【文件变更】共 ").append(total).append(" 个\n");
                    if (changes.path("created").size() > 0) {
                        sb.append("  新增：");
                        List<String> files = new ArrayList<>();
                        for (JsonNode n : changes.path("created")) files.add(n.asText());
                        sb.append(String.join(", ", files)).append("\n");
                    }
                    if (changes.path("modified").size() > 0) {
                        sb.append("  修改：");
                        List<String> files = new ArrayList<>();
                        for (JsonNode n : changes.path("modified")) files.add(n.asText());
                        sb.append(String.join(", ", files)).append("\n");
                    }
                    if (changes.path("deleted").size() > 0) {
                        sb.append("  删除：");
                        List<String> files = new ArrayList<>();
                        for (JsonNode n : changes.path("deleted")) files.add(n.asText());
                        sb.append(String.join(", ", files)).append("\n");
                    }
                }
            } catch (Exception e) {
                sb.append("【文件变更】").append(log.getFileChanges()).append("\n");
            }
        }

        // 错误信息
        if (log.getErrorMessage() != null && !log.getErrorMessage().isEmpty()) {
            sb.append("【错误信息】").append(log.getErrorMessage()).append("\n");
        }

        // 工具/技能
        if (log.getTools() != null) {
            sb.append("【可用工具】").append(log.getTools()).append("\n");
        }
        if (log.getSkills() != null) {
            sb.append("【可用技能】").append(log.getSkills()).append("\n");
        }
        if (log.getContextMode() != null) {
            sb.append("【上下文模式】").append(log.getContextMode()).append("\n");
        }

        sb.append("═══════════════════════════════════════════\n");
        return sb.toString();
    }
}
