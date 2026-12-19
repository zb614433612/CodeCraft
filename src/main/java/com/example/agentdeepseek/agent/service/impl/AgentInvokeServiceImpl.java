package com.example.agentdeepseek.agent.service.impl;

import com.example.agentdeepseek.agent.service.AgentInvokeService;
import com.example.agentdeepseek.conversation.service.ConversationService;
import com.example.agentdeepseek.agent.mapper.AgentConfigMapper;
import com.example.agentdeepseek.agent.mapper.AgentInvokeLogMapper;
import com.example.agentdeepseek.agent.model.dto.AgentDelegationCommand;
import com.example.agentdeepseek.agent.model.dto.AgentInvokeRequest;
import com.example.agentdeepseek.agent.model.dto.AgentInvokeResult;
import com.example.agentdeepseek.agent.model.dto.DelegateProgressEvent;
import com.example.agentdeepseek.agent.model.dto.DelegationSnapshot;
import com.example.agentdeepseek.agent.model.entity.AgentConfig;
import com.example.agentdeepseek.agent.model.entity.AgentInvokeLog;
import com.example.agentdeepseek.conversation.model.entity.Conversation;
import com.example.agentdeepseek.chat.service.DeepSeekService;
import com.example.agentdeepseek.chat.service.AgentEventBus;
import com.example.agentdeepseek.ops.acp.model.entity.AcpAgentConfig;
import com.example.agentdeepseek.ops.acp.service.AcpAgentConfigService;
import com.example.agentdeepseek.ops.acp.service.AcpAgentInvokeService;
import com.example.agentdeepseek.ops.acp.service.AcpExternalTask;
import com.example.agentdeepseek.ops.acp.service.AcpServerConfigService;
import com.example.agentdeepseek.ops.service.ConfigService;
import com.example.agentdeepseek.util.TaskDoneSignals;
import com.example.agentdeepseek.agent.model.vo.AgentInvokeVO;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import lombok.extern.slf4j.Slf4j;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 智能体互相调用服务实现（Phase 19 P1）
 * <p>
 * 链路：resolveAgent（B 校验）→ 信任链校验（环/深度）→ 会话准备（create/continue）→
 * 基线消息 id 记录 → 注册 callId → 构造委托命令调 streamAgentDelegation（后台订阅执行）→
 * await=true 轮询 agent_task 至终态 → 结果打包（状态/最终答复/工具轨迹摘要）。
 * </p>
 * <p>
 * 溯源三件套：① 内存注册表（callId → 调用映射，TTL 清理）② 消息溯源注记
 * （B 会话首条 user 消息文本带「由智能体 A 委托」）③ slf4j 审计日志。
 * 模块独立于 AgentForkManager，不 fork、不依赖子 Agent 代码。
 * </p>
 */
@Slf4j
@Service
public class AgentInvokeServiceImpl implements AgentInvokeService {

    /** 同步等待默认/上限秒数 */
    private static final int DEFAULT_AWAIT_SEC = 300;

    /** 时间格式化（历史回看 VO；服务端统一格式化，前端不做时区推断） */
    private static final DateTimeFormatter TIME_FORMATTER = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");
    private static final int MAX_AWAIT_SEC = 600;
    /** 批量等待（wait）默认秒数（上限见 AgentInvokeService.MAX_BATCH_WAIT_SEC） */
    private static final int DEFAULT_BATCH_WAIT_SEC = 120;
    /** 委托进度心跳间隔（毫秒；await 阻塞期间向 A 会话推送，前端委托卡片展示已等待时长） */
    private static final long HEARTBEAT_INTERVAL_MS = 5000;
    /** 结果打包截断参数 */
    private static final int TRACE_PER_LINE_CHARS = 300;
    private static final int TRACE_MAX_LINES = 20;
    private static final int TRACE_FULL_MAX_CHARS = 20000;
    /** 注册表 TTL 与容量保护 */
    private static final long RECORD_TTL_MS = 30 * 60 * 1000L;
    private static final int RECORD_MAX_SIZE = 5000;

    private final AgentConfigMapper agentConfigMapper;
    private final ConversationService conversationService;
    private final DeepSeekService deepSeekService;
    private final JdbcTemplate jdbcTemplate;
    /** 委托进度心跳通道（2026-09-21：await 阻塞期间向 A 会话发 delegate_progress 事件，供前端卡片进度展示） */
    private final AgentEventBus agentEventBus;
    private final ObjectMapper objectMapper;
    /** 委托历史落库（2026-12-08：内存注册表只管运行时，重启/切会话靠本表回看） */
    private final AgentInvokeLogMapper agentInvokeLogMapper;
    /** 调用记录注册表（批次 10d-3a 抽出，使 poll 越权路径可测） */
    private final InvokeRecordRegistry registry;
    /** 进度与结果的消息/任务查询（批次 10d-3b 抽出） */
    private final InvokeMessageQuery messageQuery;
    /** 结果文本打包（批次 10d-3c 抽出，只格式化不改状态） */
    private final InvokeResultPacker resultPacker;
    /**
     * 读 sys_config：只用于「委托目标不得解析到内置 ACP 智能体」（A-07，与
     * {@code AgentConfigServiceImpl} 的可见性过滤同源）。只注入 ConfigService，
     * 不注入 ops 的实现类（避构造器循环依赖，也符合跨域只引接口的硬规则）。
     */
    private final ConfigService configService;
    /** 二期 T12：外部 ACP Agent 目标（未命中内部 agent_config 时的第二跳） */
    private final AcpAgentConfigService acpAgentConfigService;
    private final AcpAgentInvokeService acpAgentInvokeService;
    /** 二期 T14：delegate_progress 唯一发射点 */
    private final com.example.agentdeepseek.agent.service.SubAgentProgressService progressService;



    public AgentInvokeServiceImpl(AgentConfigMapper agentConfigMapper,
                                  ConversationService conversationService,
                                  DeepSeekService deepSeekService,
                                  JdbcTemplate jdbcTemplate,
                                  AgentEventBus agentEventBus,
                                  ObjectMapper objectMapper,
                                  AgentInvokeLogMapper agentInvokeLogMapper,
                                  InvokeRecordRegistry registry,
                                  InvokeMessageQuery messageQuery,
                                  InvokeResultPacker resultPacker,
                                  ConfigService configService,
                                  AcpAgentConfigService acpAgentConfigService,
                                  AcpAgentInvokeService acpAgentInvokeService,
                                  com.example.agentdeepseek.agent.service.SubAgentProgressService progressService) {
        this.agentConfigMapper = agentConfigMapper;
        this.conversationService = conversationService;
        this.deepSeekService = deepSeekService;
        this.jdbcTemplate = jdbcTemplate;
        this.agentEventBus = agentEventBus;
        this.objectMapper = objectMapper;
        this.agentInvokeLogMapper = agentInvokeLogMapper;
        this.registry = registry;
        this.messageQuery = messageQuery;
        this.resultPacker = resultPacker;
        this.configService = configService;
        this.acpAgentConfigService = acpAgentConfigService;
        this.acpAgentInvokeService = acpAgentInvokeService;
        this.progressService = progressService;
    }

    // ==================== invoke ====================

    @Override
    public AgentInvokeResult invoke(AgentInvokeRequest req) {
        long start = System.currentTimeMillis();
        // 基础校验
        if (req == null || req.getTargetAgent() == null || req.getTargetAgent().isBlank()) {
            return resultPacker.fail("ERROR", null, null, "【参数错误】缺少目标智能体 target_agent（agent_config_id 或名称）", start);
        }
        if (req.getInstructions() == null || req.getInstructions().isBlank()) {
            return resultPacker.fail("ERROR", null, null, "【参数错误】缺少任务指令 instructions", start);
        }
        String mode = req.getMode() != null ? req.getMode() : "create_session";
        if (!"create_session".equals(mode) && !"continue_session".equals(mode)) {
            return resultPacker.fail("ERROR", null, null, "【参数错误】mode 仅支持 create_session / continue_session", start);
        }
        String scope = req.getScope() != null ? req.getScope() : "summary";

        // 1. resolveAgent：目标 B（id 数字 or 名称；名称仅查 enabled 配置，沿用 selectByUser 语义）
        AgentConfig target = resolveAgent(req.getTargetAgent());
        if (target == null) {
            // 2026-12-17 二期 T12：未命中内部智能体 → 试一下「外部 ACP Agent」目标（同一个委托入口）
            AgentInvokeResult external = invokeExternalAcp(req, start);
            if (external != null) {
                return external;
            }
            return resultPacker.fail("AGENT_NOT_FOUND", null, null,
                    "❌ 智能体不存在或未启用: " + req.getTargetAgent() + "\n【建议】用名称时确认拼写；用 ID 时确认 agent_config_id", start);
        }
        if (target.getEnabled() == null || target.getEnabled() != 1) {
            return resultPacker.fail("AGENT_DISABLED", null, null,
                    "❌ 智能体「" + target.getName() + "」已停用（enabled=0），无法被调用", start);
        }
        Long callerAgent = req.getCallerAgentConfigId();

        // 2. 信任链校验（环检测 + 深度限制）
        List<Long> chain = new ArrayList<>();
        if (req.getTrustChain() != null) {
            chain.addAll(req.getTrustChain());
        }
        if (callerAgent != null) {
            if (callerAgent.equals(target.getId())) {
                return resultPacker.fail("SELF_INVOKE", null, null,
                        "❌ 智能体不能调用自己（" + target.getName() + "），请选择其他智能体或让上层智能体委托", start);
            }
            if (!chain.contains(callerAgent)) {
                chain.add(callerAgent);
            }
            if (chain.contains(target.getId())) {
                return resultPacker.fail("CYCLE", null, null,
                        "❌ 检测到调用环：信任链 " + chain + " 中已包含目标智能体「" + target.getName()
                                + "」，拒绝调用（防止 A→B→A 死循环）", start);
            }
            if (chain.size() >= MAX_TRUST_DEPTH) {
                return resultPacker.fail("DEPTH_LIMIT", null, null,
                        "❌ 信任链深度已达上限（" + MAX_TRUST_DEPTH + " 层，当前 " + chain + "），拒绝更深层调用", start);
            }
        }
        // 3. 会话准备（create_session 建会话 / continue_session 校验+复用）
        Long sessionId;
        String workDir = (req.getWorkDir() != null && !req.getWorkDir().isBlank())
                ? req.getWorkDir() : target.getWorkDir();
        if ("create_session".equals(mode)) {
            sessionId = createSessionFor(req, target, workDir);
            log.info("[AgentInvoke] 已为智能体 B 创建新会话: caller={}, target={}, sessionId={}, chain={}",
                    callerAgent, target.getId(), sessionId, chain);
        } else {
            Long sid;
            try {
                sid = resolveContinueSession(req, target, callerAgent);
            } catch (BusySessionException e) {
                return resultPacker.fail("BUSY", null, null,
                        "❌ 智能体 B「" + target.getName() + "」的目标会话 #" + e.getSessionId()
                                + " 正忙（有任务在执行），无法继续会话。\n【建议】等待当前任务完成；或改用 create_session 新建会话", start);
            }
            if (sid == null) {
                return resultPacker.fail("SESSION_NOT_FOUND", null, null,
                        "❌ 无法继续会话：会话不存在或不属于智能体「" + target.getName()
                                + "」。\n【建议】确认 session_id 正确；或改用 create_session 新建会话", start);
            }
            sessionId = sid;
        }

        // 4. 记录基线（结果打包消息边界 + 任务行边界：只认本次调用之后的新消息/新任务行）
        Long baselineMsgId = messageQuery.maxMessageId(sessionId);
        Long baselineTaskId = messageQuery.maxTaskId(sessionId);

        // 5. 注册调用记录（callId）
        //    2026-12-03：补 callerAgentName / callerUserId（全局活动快照按用户归属过滤 + 展示调用方名称）
        //    注：此处 callerAgent 是 Long（调用方 agent_config_id），名称取请求携带的 callerAgentName
        String callId = "call_" + UUID.randomUUID().toString().replace("-", "").substring(0, 12);
        String callerAgentName = req.getCallerAgentName();
        Long callerUserId = req.getCallerUserId() != null ? req.getCallerUserId()
                : resolveConversationUserId(req.getCallerConversationId());
        InvokeRecord record = new InvokeRecord(callId, callerAgent, req.getCallerConversationId(), req.getCallerTaskId(),
                req.getCallerTurnId(),
                target.getId(), target.getName(), sessionId, mode, new ArrayList<>(chain),
                callerAgentName, callerUserId);
        record.baselineMsgId = baselineMsgId;
        record.baselineTaskId = baselineTaskId;
        registry.register(record);
        // 历史回看：先落一条 INVOKED，终态再 UPDATE（写入失败不影响主流程）
        persistStart(record);

        // 6. 构造委托命令并派发（后台订阅驱动执行，与 processConversationAsync 同模式；
        //    事件流丢弃——结果从 agent_task + conversation_message 读取；注记携带工作目录，避免 B 找错目录产生迷茫）
        String message = buildInstructionMessage(req, target, chain, workDir);
        AgentDelegationCommand command = new AgentDelegationCommand();
        command.setMessage(message);
        command.setSessionId(sessionId);
        command.setAgentConfigId(target.getId());
        command.setExecutionMode(target.getExecutionMode() != null ? target.getExecutionMode() : "auto");
        if (workDir != null && !workDir.isBlank()) {
            command.setProjectRoot(workDir);
        }
        command.setProviderCode(target.getProviderCode());
        command.setUserId(req.getCallerUserId());
        // 迭代预算（可选）：A 续跑时显式指定，为空沿用服务端默认（50）
        command.setMaxIterations(req.getMaxIterations());
        command.setTurnId(UUID.randomUUID().toString());
        command.setCallerAgentConfigId(record.callerAgentConfigId);
        command.setCallerConversationId(record.callerConversationId);
        command.setTrustChain(record.trustChain);
        try {
            dispatch(command, record);
        } catch (Exception e) {
            /*
              派发同步抛错（2026-12-08 修复）：persistStart 已经 INSERT 过一行，
              这里不落终态的话，委托历史会永远停在 INVOKED（前端一直显示「调用中」）。
             */
            log.error("[AgentInvoke] 委托派发失败: callId={}, target={}",
                    record.callId, record.targetAgentName, e);
            record.status = "FAILED";
            persistTerminal(record);
            return resultPacker.fail("ERROR", record.callId, record.sessionId,
                    "❌ 委托派发失败：" + e.getMessage(), start);
        }

        // 7. await
        boolean await = req.getAwait() == null || req.getAwait();
        if (!await) {
            record.status = "INVOKED";
            AgentInvokeResult r = resultPacker.ok(record, target, null, null, start, buildImmediateMessage(record, target, start));
            log.info("[AgentInvoke] 已异步派发: callId={}, sessionId={}, target={}", callId, sessionId, target.getName());
            return r;
        }
        return awaitCompletion(record, target, baselineMsgId, scope,
                req.getTimeoutSec() != null ? req.getTimeoutSec() : DEFAULT_AWAIT_SEC, start);
    }

    // ==================== poll / cancel ====================

    /** 归属校验：记录存在且调用方为智能体会话时，仅允许操作本会话发起的委托（防跨会话窥探/干扰） */
    private boolean notOwnedBy(InvokeRecord record, Long callerConversationId) {
        return callerConversationId != null && record != null
                && record.callerConversationId != null
                && !callerConversationId.equals(record.callerConversationId);
    }

    @Override
    public AgentInvokeResult poll(String callId, Long sessionId, String scope, int waitSec, Long callerConversationId) {
        long start = System.currentTimeMillis();
        String effScope = scope != null ? scope : "summary";
        int wait = Math.max(0, Math.min(waitSec, MAX_POLL_WAIT_SEC));
        InvokeRecord record = resolveRecord(callId, sessionId, callerConversationId);
        if (record == null) {
            return resultPacker.fail("ERROR", callId, sessionId, "❌ 找不到调用记录（callId/sessionId 均无法定位）", start);
        }
        if (notOwnedBy(record, callerConversationId)) {
            log.warn("[AgentInvoke] poll 归属校验失败: callId={}, sessionId={}, callerConversationId={}, record.callerConversationId={}",
                    callId, sessionId, callerConversationId, record.callerConversationId);
            return resultPacker.fail("NOT_ALLOWED", callId, sessionId,
                    "❌ 无权查询该委托任务（不属于当前会话发起），仅可 poll 本会话通过 agent_invoke 发起的调用", start);
        }
        AgentConfig target = agentConfigMapper.selectById(record.targetAgentConfigId).orElse(null);
        if (record.acpExternal) {
            // BUG-08：外部 ACP 任务没有 B 会话 / agent_task 行 → 走外部分支（读内存快照，返文本）
            return pollExternalAcp(record, effScope, wait, start);
        }
        if (wait <= 0) {
            return pollOnce(record, target, effScope, start);
        }
        // wait_sec>0：短暂等待——期间任务完成立即返回完整结果；到点返回最新进度快照（查 → 等 1s → 再查）
        long deadline = System.currentTimeMillis() + wait * 1000L;
        while (true) {
            AgentInvokeResult current = pollOnce(record, target, effScope, start);
            String code = current.getCode();
            if (!"RUNNING".equals(code) && !"PENDING".equals(code)) {
                return current; // 终态（COMPLETED/FAILED/CANCELLED）或异常语义：立即返回
            }
            long remain = deadline - System.currentTimeMillis();
            if (remain <= 0) {
                return current; // 到点：返回最新进度快照（而非空转）
            }
            sleepQuietly(Math.min(1000, remain));
        }
    }

    /** 单次查询（wait 循环与立即查询共用）：终态 → 结果打包；running → 进度快照；任务行未创建 → PENDING */
    private AgentInvokeResult pollOnce(InvokeRecord record, AgentConfig target, String effScope, long start) {
        Long baseline = record.baselineMsgId != null ? record.baselineMsgId : 0L;
        Long baselineTaskId = record.baselineTaskId != null ? record.baselineTaskId : 0L;
        // 查询当前任务行（只认本次调用之后创建的任务行，防读到 continue_session 历史旧行）
        Map<String, Object> row = messageQuery.queryTaskRowAfter(record.sessionId, baselineTaskId);
        if (row == null) {
            record.status = "PENDING";
            return resultPacker.ok(record, target, null, "PENDING", start,
                    "任务尚未开始（本次调用的任务记录尚未创建），请稍后重试"
                            + (record.degraded ? "\n（注意：内存调用记录缺失，按会话最新任务近似查询）" : ""));
        }
        String status = messageQuery.str(row.get("status"));
        if ("running".equals(status)) {
            record.status = "RUNNING";
            return resultPacker.ok(record, target, messageQuery.num(row.get("id")), "RUNNING", start,
                    messageQuery.buildRunningProgress(record, row, baseline));
        }
        record.status = status.toUpperCase();
        AgentInvokeResult result = resultPacker.packResult(record, target, baseline, messageQuery.num(row.get("id")),
                messageQuery.str(row.get("error_message")), start, effScope);
        markFinishedIfTerminal(record);
        return result;
    }

    // ==================== 批量等待（wait） ====================

    @Override
    public AgentInvokeResult waitBatch(List<String> callIds, String mode, int timeoutSec, String scope, Long callerConversationId) {
        long start = System.currentTimeMillis();
        if (callIds == null || callIds.isEmpty()) {
            return resultPacker.fail("ERROR", null, null, "【参数错误】wait 需要至少一个 callId（invoke 返回的调用 ID）", start);
        }
        String effScope = scope != null ? scope : "summary";
        boolean anyMode = "any".equalsIgnoreCase(mode != null ? mode.trim() : "");
        int timeout = Math.max(1, Math.min(timeoutSec > 0 ? timeoutSec : DEFAULT_BATCH_WAIT_SEC, MAX_BATCH_WAIT_SEC));
        // 解析批次：逐条定位 + 归属校验；失败项记录原因，不阻断整批
        List<InvokeRecord> batch = new ArrayList<>();
        List<String> errors = new ArrayList<>();
        for (String cid : callIds) {
            if (cid == null || cid.isBlank()) {
                continue;
            }
            InvokeRecord rec = resolveRecord(cid.trim(), null, callerConversationId);
            if (rec == null) {
                errors.add("• " + cid.trim() + "：找不到调用记录（callId 无效或记录已过期；可改用 session_id poll）");
                continue;
            }
            if (notOwnedBy(rec, callerConversationId)) {
                errors.add("• " + cid.trim() + "：无权查询（不属于当前会话发起）");
                continue;
            }
            batch.add(rec);
        }
        if (batch.isEmpty()) {
            return resultPacker.fail("ERROR", null, null,
                    "❌ 批次中没有可等待的委托：\n" + String.join("\n", errors), start);
        }
        // 轮询等待：all=全部终态 / any=任一终态；到点返回最新状态快照
        long deadline = System.currentTimeMillis() + timeout * 1000L;
        /*
          2026-12-17：事件驱动等待 —— 任一委托任务进终态立刻唤醒（TaskDoneSignals），
          兜底仍每 1 秒查一次库（通知丢了最多多等一轮），不再靠 sleep 死等。
         */
        List<CompletableFuture<Void>> signals = new ArrayList<>();
        for (InvokeRecord rec : batch) {
            signals.add(TaskDoneSignals.register(rec.sessionId));
        }
        try {
            while (true) {
                int terminal = 0;
                for (InvokeRecord rec : batch) {
                    if (refreshTerminal(rec)) {
                        terminal++;
                    }
                }
                boolean satisfied = anyMode ? terminal >= 1 : terminal == batch.size();
                if (satisfied || System.currentTimeMillis() >= deadline) {
                    break;
                }
                TaskDoneSignals.awaitAny(signals, Math.min(1000, deadline - System.currentTimeMillis()));
                // 被唤醒过的信号已 done，重新登记一个再继续等（否则下一轮立即返回造成空转）
                for (int i = 0; i < signals.size(); i++) {
                    if (signals.get(i).isDone()) {
                        TaskDoneSignals.unregister(batch.get(i).sessionId, signals.get(i));
                        signals.set(i, TaskDoneSignals.register(batch.get(i).sessionId));
                    }
                }
            }
        } finally {
            for (int i = 0; i < signals.size(); i++) {
                TaskDoneSignals.unregister(batch.get(i).sessionId, signals.get(i));
            }
        }
        return buildBatchSummary(batch, errors, anyMode, timeout, effScope, start);
    }

    /** 刷新记录状态：查任务行并同步 rec.status；返回「是否已到终态」（任务行未创建=PENDING 不算终态） */
    private boolean refreshTerminal(InvokeRecord rec) {
        Long baselineTaskId = rec.baselineTaskId != null ? rec.baselineTaskId : 0L;
        Map<String, Object> row = messageQuery.queryTaskRowAfter(rec.sessionId, baselineTaskId);
        if (row == null) {
            rec.status = "PENDING";
            return false;
        }
        String status = messageQuery.str(row.get("status"));
        if (status == null) {
            return false;
        }
        rec.status = "running".equals(status) ? "RUNNING" : status.toUpperCase();
        markFinishedIfTerminal(rec);
        return !"RUNNING".equals(rec.status) && !"PENDING".equals(rec.status);
    }

    /** 批量等待汇总：每个委托一节（终态=状态+最终答复截断；运行中=进度快照）；附解析失败项 */
        private AgentInvokeResult buildBatchSummary(List<InvokeRecord> batch, List<String> errors,
                                                boolean anyMode, int timeout, String effScope, long start) {
        StringBuilder sb = new StringBuilder();
        sb.append("⏱ 批量等待结果（").append(anyMode ? "任一完成即返回" : "全部完成")
                .append("，上限 ").append(timeout).append(" 秒）：\n");
        int done = 0;
        for (int i = 0; i < batch.size(); i++) {
            InvokeRecord rec = batch.get(i);
            Long baselineTaskId = rec.baselineTaskId != null ? rec.baselineTaskId : 0L;
            Map<String, Object> row = messageQuery.queryTaskRowAfter(rec.sessionId, baselineTaskId);
            // 文案交给 packer，状态计数与终态打点留在本类（打点会写库，属于业务副作用）
            InvokeResultPacker.BatchEntry entry = resultPacker.describeBatchEntry(i + 1, rec, row, effScope);
            sb.append(entry.text());
            if (entry.terminal()) {
                done++;
                markFinishedIfTerminal(rec);
            }
        }
        sb.append("──────────\n");
        sb.append("【汇总】共 ").append(batch.size()).append(" 个委托，终态 ").append(done).append(" 个");
        if (done < batch.size()) {
            sb.append("（其余仍在执行，可再次 wait 或 poll）");
        }
        if (!errors.isEmpty()) {
            sb.append("\n【未纳入】\n").append(String.join("\n", errors));
        }
        sb.append("\n【详情】单条完整结果：agent_invoke action=poll call_id=<ID> scope=full");
        return resultPacker.ok(null, null, null, null, start, sb.toString());
    }

    @Override
    public AgentInvokeResult cancel(String callId, Long sessionId, Long callerConversationId) {
        long start = System.currentTimeMillis();
        InvokeRecord record = resolveRecord(callId, sessionId, callerConversationId);
        if (record == null) {
            return resultPacker.fail("ERROR", callId, sessionId, "❌ 找不到调用记录（callId/sessionId 均无法定位）", start);
        }
        if (notOwnedBy(record, callerConversationId)) {
            log.warn("[AgentInvoke] cancel 归属校验失败: callId={}, sessionId={}, callerConversationId={}, record.callerConversationId={}",
                    callId, sessionId, callerConversationId, record.callerConversationId);
            return resultPacker.fail("NOT_ALLOWED", callId, sessionId,
                    "❌ 无权取消该委托任务（不属于当前会话发起），仅可 cancel 本会话通过 agent_invoke 发起的调用", start);
        }
        // BUG-08：外部 ACP 任务 → 真的调 AcpClientSession.cancel()（发 session/cancel 通知），不是只改状态
        if (record.acpExternal) {
            return cancelExternalAcp(record, start);
        }
        // 走现有会话级取消链路（置位取消标志 + 注销上下文，检查点自然终止）
        try {
            deepSeekService.cancelTask(record.sessionId);
        } catch (Exception e) {
            log.warn("[AgentInvoke] 取消任务异常: callId={}, sessionId={}, error={}", callId, record.sessionId, e.getMessage());
            return resultPacker.fail("ERROR", record.callId, record.sessionId, "❌ 取消失败，请查看服务端日志后重试", start);
        }
        record.status = "CANCELLED";
        markFinishedIfTerminal(record);
        AgentInvokeResult r = resultPacker.ok(record, null, null, null, start,
                "✅ 已请求取消智能体 B「" + record.targetAgentName + "」的任务（callId=" + record.callId
                        + ", sessionId=" + record.sessionId + "），取消检查点将终止工具循环"
                        + (record.degraded ? "\n（注意：内存调用记录缺失，按会话直查降级定位）" : ""));
        log.info("[AgentInvoke] 已取消委托任务: callId={}, sessionId={}, target={}", callId, record.sessionId, record.targetAgentName);
        return r;
    }

    @Override
    public int cancelByCallerConversation(Long callerConversationId, Set<Long> cancelledTaskIds) {
        if (callerConversationId == null || cancelledTaskIds == null || cancelledTaskIds.isEmpty()) {
            return 0;
        }
        // 收集调用方会话名下的未终态委托（非终态：INVOKED/RUNNING/TIMEOUT/PENDING），且「委托发起自本轮被取消的任务」——
        // 任务级精确（2026-09-21）：① A 的普通新消息（无活跃任务→集合为空）不牵连任何委托；
        // ② A 的后续任务被打断时，不误杀其更早回合发起的独立后台委托（await=false / 超时后仍在跑的委托）
        List<String> toCancel = new ArrayList<>();
        for (InvokeRecord rec : registry.snapshot()) {
            if (!callerConversationId.equals(rec.callerConversationId)) {
                continue;
            }
            if ("COMPLETED".equals(rec.status) || "FAILED".equals(rec.status) || "CANCELLED".equals(rec.status)) {
                continue;
            }
            if (rec.callerTaskId == null || !cancelledTaskIds.contains(rec.callerTaskId)) {
                log.debug("[AgentInvoke] 级联取消跳过（委托非本轮被取消任务发起）: callId={}, callerTaskId={}, cancelledTaskIds={}",
                        rec.callId, rec.callerTaskId, cancelledTaskIds);
                continue;
            }
            toCancel.add(rec.callId);
        }
        if (toCancel.isEmpty()) {
            return 0;
        }
        int count = 0;
        for (String callId : toCancel) {
            InvokeRecord rec = registry.get(callId);
            if (rec == null) {
                continue;
            }
            try {
                // 2026-09-21 加固：仅当 B 会话当前确有活跃任务时才需要取消（已完成/未启动的任务无需取消，
                // 避免无谓的 cancelTask 链路副作用——如注销 B 会话事件总线）；
                // 已知限制：会话粒度判断，若 B 会话当前运行的是其他来源的任务（用户手动/他方委托）无法区分
                if (deepSeekService.getActiveTask(rec.sessionId) == null) {
                    log.debug("[AgentInvoke] 级联取消跳过（B 会话无活跃任务）: callId={}, sessionId={}",
                            rec.callId, rec.sessionId);
                    continue;
                }
                // 走现有会话级取消链路（B 会话：置位取消标志 + 注销上下文，检查点自然终止）
                deepSeekService.cancelTask(rec.sessionId);
                rec.status = "CANCELLED";
                markFinishedIfTerminal(rec);
                count++;
                log.info("[AgentInvoke] 级联取消委托任务（调用方会话已取消）: callId={}, callerConversationId={}, "
                                + "targetSessionId={}, target={}",
                        rec.callId, callerConversationId, rec.sessionId, rec.targetAgentName);
            } catch (Exception e) {
                log.warn("[AgentInvoke] 级联取消委托任务异常: callId={}, sessionId={}, err={}",
                        rec.callId, rec.sessionId, e.getMessage());
            }
        }
        log.info("[AgentInvoke] 级联取消完成: callerConversationId={}, cancelled={}", callerConversationId, count);
        return count;
    }

    // ==================== 内部：resolve / 校验 ====================

    /** 解析目标智能体：数字视为 id；否则按名称匹配（仅 enabled 配置，与 selectByUser 语义一致） */
    private AgentConfig resolveAgent(String targetAgent) {
        try {
            Long id = Long.parseLong(targetAgent.trim());
            AgentConfig byId = agentConfigMapper.selectById(id).orElse(null);
            // 内置 ACP 智能体不是委托目标（它只服务方向 A 的内部会话，见 A-07）
            return isAcpBuiltin(byId) ? null : byId;
        } catch (NumberFormatException ignored) {
            // 名称匹配：限定为系统级（user_id IS NULL）+ 名称精确（忽略大小写）
            List<AgentConfig> candidates = agentConfigMapper.selectAllSystem();
            for (AgentConfig cfg : candidates) {
                if (targetAgent.trim().equalsIgnoreCase(cfg.getName()) && !isAcpBuiltin(cfg)) {
                    return cfg;
                }
            }
            return null;
        }
    }

    /**
     * 是否内置 ACP 智能体（A-07）：按名称常量 + {@code sys_config['acp.server.agent-config-id']} 双重判定。
     *
     * <p>为何判两次：名称判定在 sys_config 还没写 id 时（刚建表 / 老库）也能拦住；
     * id 判定在名称被改过时仍能拦住。任一命中即排除。</p>
     */
    private boolean isAcpBuiltin(AgentConfig cfg) {
        if (cfg == null) {
            return false;
        }
        if (AcpServerConfigService.ACP_AGENT_NAME.equals(cfg.getName())) {
            return true;
        }
        if (configService == null || cfg.getId() == null) {
            return false;
        }
        String raw = configService.getValue(AcpServerConfigService.KEY_AGENT_CONFIG_ID);
        return raw != null && raw.trim().equals(String.valueOf(cfg.getId()));
    }

    /**
     * 回写外部 ACP Agent 委托的终态（2026-12-17 二期 T11）。
     *
     * <p>外部委托没有 B 会话 / 没有 agent_task，终态由 ops 域（`AcpAgentInvokeServiceImpl`）回调本方法
     * 落 {@code agent_invoke_log}；内部委托的既有 {@code persistTerminal} 链路完全不受影响。</p>
     */
    @Override
    public boolean completeExternalInvoke(String callId, String status, String errorMessage, int elapsedSec) {
        if (callId == null || callId.isBlank()) {
            return false;
        }
        AgentInvokeLog patch = new AgentInvokeLog();
        patch.setCallId(callId);
        patch.setStatus(status);
        patch.setErrorMessage(errorMessage);
        patch.setElapsedSec(elapsedSec);
        patch.setUpdatedAt(LocalDateTime.now());
        int updated = agentInvokeLogMapper.updateByCallId(patch);
        log.info("[AgentInvoke] 外部 ACP 委托终态: callId={}, status={}, elapsedSec={}",
                callId, status, elapsedSec);
        return updated > 0;
    }

    /** create_session：新建归属调用者的会话（名字带 [A 委托] 前缀，透明可审计） */
    private Long createSessionFor(AgentInvokeRequest req, AgentConfig target, String workDir) {
        Conversation conv = new Conversation();
        conv.setName(buildSessionName(req));
        conv.setUserId(req.getCallerUserId());
        conv.setAgentType("agent_" + target.getId());
        conv.setAgentConfigId(target.getId());
        if (workDir != null && !workDir.isBlank()) {
            conv.setWorkDir(workDir);
        }
        LocalDateTime now = LocalDateTime.now();
        conv.setCreatedAt(now);
        conv.setUpdatedAt(now);
        conversationService.createConversation(conv);
        return conv.getId();
    }

    /**
     * continue_session：校验会话归属 B + 空闲。
     * 失败返回 null（调用方给出统一提示）；BUSY 时直接抛业务结果语义——为区分原因，内部返回码通过 record 状态旁路。
     */
    private Long resolveContinueSession(AgentInvokeRequest req, AgentConfig target, Long callerAgent) {
        Long sid = req.getSessionId();
        if (sid == null && req.getCallId() != null) {
            InvokeRecord rec = registry.get(req.getCallId());
            if (rec != null) {
                sid = rec.sessionId;
            }
        }
        if (sid == null) {
            return null;
        }
        Conversation conv = conversationService.getById(sid);
        if (conv == null) {
            log.warn("[AgentInvoke] continue_session 会话不存在: sessionId={}", sid);
            return null;
        }
        // 归属校验：会话必须是目标智能体 B 的
        if (conv.getAgentConfigId() == null || !conv.getAgentConfigId().equals(target.getId())) {
            log.warn("[AgentInvoke] continue_session 归属不匹配: sessionId={}, conv.agentConfigId={}, target={}",
                    sid, conv.getAgentConfigId(), target.getId());
            return null;
        }
        // busy 保护：目标会话有活跃任务则拒绝（不粗暴打断 B 正在干的事）
        if (deepSeekService.getActiveTask(sid) != null) {
            log.warn("[AgentInvoke] continue_session 目标会话正忙: sessionId={}, target={}", sid, target.getId());
            throw new BusySessionException(sid);
        }
        return sid;
    }

    // ==================== 内部：派发 / 等待 / 打包 ====================

    private void dispatch(AgentDelegationCommand command, InvokeRecord record) {
        // 订阅驱动后台执行（事件丢弃；无订阅者时 sink replay buffer 有界，主动消费防堆积）
        deepSeekService.streamAgentDelegation(command)
                .subscribe(data -> {}, err -> log.warn("[AgentInvoke] 委托任务流异常: callId={}, err={}",
                        record.callId, err.getMessage()), () -> log.debug("[AgentInvoke] 委托任务流完成: callId={}", record.callId));
    }

    /** await：轮询 agent_task 至终态；只认「本次调用之后创建」的任务行（baselineTaskId 之后），
     *  防 continue_session 场景读到上一轮任务的终态旧行而误返回旧结果。
     *  阻塞期间每 ~5s 向 A 会话发进度心跳（前端委托卡片展示「已等待时长」并可跳转 B 会话）。 */
    private AgentInvokeResult awaitCompletion(InvokeRecord record, AgentConfig target, Long baselineMsgId,
                                              String scope, int timeoutSec, long start) {
        int timeout = Math.max(1, Math.min(timeoutSec, MAX_AWAIT_SEC));
        long deadline = System.currentTimeMillis() + timeout * 1000L;
        long intervalMs = 500;
        int emptyRetry = 20; // 任务行尚未 INSERT 时的重试次数
        long baselineTaskId = record.baselineTaskId != null ? record.baselineTaskId : 0L;
        // 委托进度心跳（2026-09-21）：进入等待立即发一次（前端尽早拿到 B 会话信息），之后每 ~5s 一次
        long lastHeartbeat = emitDelegateProgress(record, (System.currentTimeMillis() - start) / 1000);
        /*
          2026-12-17：把「每秒查库 + sleep」换成「兜底轮询 + 终态唤醒」——
          B 的任务进终态（完成/失败/取消）时由 TaskDoneSignals 立刻唤醒，不再白等一个轮询周期；
          通知丢失时最多多等一个兜底周期（intervalMs），语义与旧实现一致。
         */
        CompletableFuture<Void> signal = TaskDoneSignals.register(record.sessionId);
        try {
            while (System.currentTimeMillis() < deadline) {
                Map<String, Object> row = messageQuery.queryTaskRowAfter(record.sessionId, baselineTaskId);
                if (row == null) {
                    if (emptyRetry-- > 0) {
                        signal = awaitSignal(record.sessionId, signal,
                                Math.min(300, deadline - System.currentTimeMillis()));
                        continue;
                    }
                    /*
                      任务行始终没出现（2026-12-08 修复）：这条委托不可能再有终态了，
                      必须落一次终态记录，否则历史里会永远停在 INVOKED（前端一直显示「调用中」）。
                     */
                    record.status = "FAILED";
                    persistTerminal(record);
                    return resultPacker.fail("ERROR", record.callId, record.sessionId,
                            "❌ 等待超时：任务记录未创建（B 会话启动失败？或 B 无工具纯文本任务无 agent_task 记录），可查看 B 会话或重试", start);
                }
                String status = messageQuery.str(row.get("status"));
                if ("running".equals(status)) {
                    if (System.currentTimeMillis() - lastHeartbeat >= HEARTBEAT_INTERVAL_MS) {
                        lastHeartbeat = emitDelegateProgress(record, (System.currentTimeMillis() - start) / 1000);
                    }
                    signal = awaitSignal(record.sessionId, signal,
                            Math.min(intervalMs, deadline - System.currentTimeMillis()));
                    intervalMs = Math.min(intervalMs + 300, 2000);
                    continue;
                }
                record.status = status.toUpperCase();
                // 先打包（packResult 会把错误信息写进 record），再打终态点/落库，保证 error_message 不丢
                AgentInvokeResult packed = resultPacker.packResult(record, target, baselineMsgId, messageQuery.num(row.get("id")),
                        messageQuery.str(row.get("error_message")), start, scope);
                markFinishedIfTerminal(record);
                // 审计：委托任务终态（completed/failed/cancelled）
                log.info("[AgentInvoke] 委托任务终态: callId={}, callerConversationId={}, targetSessionId={}, "
                                + "target={}, status={}, elapsedSec={}, code={}",
                        record.callId, record.callerConversationId, record.sessionId,
                        record.targetAgentName, record.status, packed.getElapsedSec(), packed.getCode());
                return packed;
            }
            // 超时：任务不销毁，后台继续跑；A 可 poll（可 wait_sec 短暂等待）/ cancel；超时 ≠ 失败，勿重复委托
            record.status = "TIMEOUT";
            // 超时不是终态（B 仍在跑），单独落库；后续 poll 到终态会再 UPDATE
            persistTerminal(record);
            AgentInvokeResult r = resultPacker.ok(record, target, null, null, start,
                    "⏰ 等待超时（" + timeout + " 秒），B 的任务仍在后台执行（超时≠失败，请勿重复委托）。\n"
                            + "【继续查】agent_invoke action=poll call_id=" + record.callId + " wait_sec=60（等待最多 60 秒，完成立即返回）\n"
                            + "【取消】agent_invoke action=cancel call_id=" + record.callId);
            r.setCode("TIMEOUT");
            return r;
        } finally {
            TaskDoneSignals.unregister(record.sessionId, signal);
        }
    }

    /** 等终态信号（完成/失败/取消唤醒）或超时；返回下一轮要用的登记（已触发过的重新登记，避免空转） */
    private CompletableFuture<Void> awaitSignal(Long conversationId, CompletableFuture<Void> current, long maxWaitMs) {
        CompletableFuture<Void> signal = current != null ? current : TaskDoneSignals.register(conversationId);
        TaskDoneSignals.awaitQuietly(signal, maxWaitMs);
        if (signal.isDone()) {
            TaskDoneSignals.unregister(conversationId, signal);
            return TaskDoneSignals.register(conversationId);
        }
        return signal;
    }

    /**
     * 外部 ACP Agent 委托（二期 T12）：命中就落记录 + 提交，未命中返回 null（交回内部逻辑的 AGENT_NOT_FOUND）。
     *
     * <p>安全口径：外部 ACP 行 {@code target_agent_config_id = NULL}（没有 {@code callerAgentConfigId}
     * 信任上下文）⇒ <b>不享受「委托即授权」豁免</b>；反向请求依旧逐次人工确认。</p>
     */
    private AgentInvokeResult invokeExternalAcp(AgentInvokeRequest req, long start) {
        AcpAgentConfig acpCfg = acpAgentConfigService == null ? null
                : acpAgentConfigService.findDelegatable(req.getTargetAgent());
        if (acpCfg == null) {
            return null;
        }
        String callId = "acp-" + UUID.randomUUID().toString().replace("-", "").substring(0, 16);
        LocalDateTime now = LocalDateTime.now();

        AgentInvokeLog row = new AgentInvokeLog();
        row.setCallId(callId);
        row.setCallerConversationId(req.getCallerConversationId() == null ? 0L : req.getCallerConversationId());
        row.setCallerTurnId(req.getCallerTurnId());
        row.setCallerAgentConfigId(req.getCallerAgentConfigId());
        row.setTargetKind("ACP_AGENT");
        row.setTargetAcpConfigId(acpCfg.getId());
        row.setTargetAgentName(acpCfg.getName());
        row.setMode(req.getMode() == null ? "create_session" : req.getMode());
        row.setStatus("INVOKED");
        row.setElapsedSec(0);
        row.setCreatedAt(now);
        row.setUpdatedAt(now);
        agentInvokeLogMapper.insert(row);

        String error = acpAgentInvokeService == null ? "外部 ACP 委托服务不可用"
                : acpAgentInvokeService.invoke(callId, acpCfg.getId(), req.getCallerConversationId(),
                        req.getInstructions(), acpCfg.getName());
        if (error != null) {
            AgentInvokeLog patch = new AgentInvokeLog();
            patch.setCallId(callId);
            patch.setStatus("FAILED");
            patch.setErrorMessage(error);
            patch.setElapsedSec(0);
            patch.setUpdatedAt(LocalDateTime.now());
            agentInvokeLogMapper.updateByCallId(patch);
            return resultPacker.fail("ACP_UNAVAILABLE", null, null, "❌ " + error, start);
        }

        // BUG-08：外部委托也要进内存注册表 —— 否则 poll/cancel 的 resolveRecord 找不到记录
        // （外部任务没有 B 会话 → sessionId 传 null；registry.findBySessionId(null) 已做空值保护）
        Long callerUserId = req.getCallerUserId() != null ? req.getCallerUserId()
                : resolveConversationUserId(req.getCallerConversationId());
        InvokeRecord acpRecord = new InvokeRecord(callId, req.getCallerAgentConfigId(), req.getCallerConversationId(),
                req.getCallerTaskId(), req.getCallerTurnId(), null, acpCfg.getName(), null,
                req.getMode() == null ? "create_session" : req.getMode(), List.of(),
                req.getCallerAgentName(), callerUserId);
        acpRecord.acpExternal = true;
        acpRecord.status = "INVOKED";
        registry.register(acpRecord);

        // 条目立即出现（EX-23）：不等任何 await
        if (progressService != null) {
            progressService.emit(req.getCallerConversationId(),
                    DelegateProgressEvent.delta(callId, acpCfg.getName(), "INVOKED", 0, null, null));
        }
        AgentInvokeResult r = new AgentInvokeResult();
        r.setCode("INVOKED");
        r.setCallId(callId);
        r.setTargetAgentName(acpCfg.getName());
        r.setElapsedSec(0);
        r.setMessage("已委托外部 ACP Agent「" + acpCfg.getName() + "」（异步执行，callId=" + callId + "）\n"
                + "【继续查】agent_invoke action=poll call_id=" + callId + "\n"
                + "【取消】agent_invoke action=cancel call_id=" + callId);
        log.info("[AgentInvoke] 外部 ACP 委托已提交: callId={}, acpConfigId={}", callId, acpCfg.getId());
        return r;
    }

    // ==================== 外部 ACP 任务：poll / cancel（BUG-08） ====================

    /** 外部 ACP 任务 callId 前缀（与 invokeExternalAcp 一致） */
    private static final String ACP_CALL_PREFIX = "acp-";

    /** 外部 ACP 任务的 poll：从内存快照读状态与累计文本；waitSec>0 时短暂等到终态 */
    private AgentInvokeResult pollExternalAcp(InvokeRecord record, String effScope, int wait, long start) {
        long deadline = System.currentTimeMillis() + wait * 1000L;
        while (true) {
            AcpExternalTask task = acpAgentInvokeService == null ? null : acpAgentInvokeService.taskOf(record.callId);
            String status = task != null && task.status() != null ? task.status()
                    : (record.status == null ? "INVOKED" : record.status);
            boolean terminal = "COMPLETED".equals(status) || "FAILED".equals(status)
                    || "CANCELLED".equals(status) || "TIMEOUT".equals(status);
            if (terminal || wait <= 0 || System.currentTimeMillis() >= deadline) {
                record.status = status;
                if (task != null && task.error() != null) {
                    record.errorMessage = task.error();
                }
                if (terminal) {
                    markFinishedIfTerminal(record);
                }
                return buildExternalPollResult(record, task, status, terminal, start);
            }
            sleepQuietly(200);
        }
    }

    /** 外部 ACP 任务的结果打包：状态 + 耗时 + 失败原因 + **累计文本输出** */
    private AgentInvokeResult buildExternalPollResult(InvokeRecord record, AcpExternalTask task,
                                                      String status, boolean terminal, long start) {
        StringBuilder sb = new StringBuilder();
        sb.append("外部 ACP Agent\"").append(record.targetAgentName == null ? "?" : record.targetAgentName).append("\"")
                .append(terminal ? "已结束" : "执行中").append("：status=").append(status);
        if (task != null) {
            sb.append("，已耗时 ").append(task.elapsedSec()).append("s");
            if (task.error() != null && !task.error().isBlank()) {
                sb.append("\n失败原因：").append(task.error());
            }
            String text = task.text();
            if (text != null && !text.isBlank()) {
                sb.append("\n【外部 Agent 输出】\n").append(text);
            } else {
                sb.append("\n（尚未收到文本输出）");
            }
        } else {
            sb.append("\n（任务不在内存中：可能进程重启过，或该 callId 已超出保留窗口）");
        }
        if (!terminal) {
            sb.append("\n【继续查】agent_invoke action=poll call_id=").append(record.callId);
            sb.append("\n【取消】agent_invoke action=cancel call_id=").append(record.callId);
        }
        return resultPacker.ok(record, null, null, terminal ? status : "RUNNING", start, sb.toString());
    }

    /** 外部 ACP 任务的 cancel：走 AcpAgentInvokeService（→ AcpClientSession.cancel，真的发 session/cancel） */
    private AgentInvokeResult cancelExternalAcp(InvokeRecord record, long start) {
        boolean ok = acpAgentInvokeService != null && acpAgentInvokeService.cancelByCallId(record.callId);
        if (!ok) {
            return resultPacker.fail("ERROR", record.callId, null,
                    "❌ 取消失败：外部 ACP 任务已不在运行（可能已结束，或进程重启后不在内存中）", start);
        }
        record.status = "CANCELLED";
        markFinishedIfTerminal(record);
        log.info("[AgentInvoke] 已取消外部 ACP 任务: callId={}, target={}", record.callId, record.targetAgentName);
        return resultPacker.ok(record, null, null, "CANCELLED", start,
                "✅ 已请求取消外部 ACP Agent「" + record.targetAgentName + "」的任务（callId=" + record.callId
                        + "）——已向外部 Agent 发 session/cancel 通知");
    }

    /**
     * 委托进度心跳（2026-09-21）：await 阻塞期间向 A 会话发 delegate_progress 事件——
     * A 会话前端据此把委托工具卡更新为「已委托「B」· 已等待 N 秒」并提供「前往 B 会话」入口。
     * 无事件通道（A 会话无 sink）时静默忽略。
     * ⚠️ payload 用 targetSessionId 字段名——前端 SseParser 会把 sessionId 认作「当前会话 ID」，不可占用。
     *
     * @return 本次发送时间戳（毫秒；供节流判断）
     */
    private long emitDelegateProgress(InvokeRecord record, long elapsedSec) {
        long now = System.currentTimeMillis();
        if (record.callerConversationId == null) {
            return now;
        }
        // 2026-12-17 二期 T14：下沉到 SubAgentProgressService（delegate_progress 的**唯一发射点**），
        // 既有内部委托心跳与外部 ACP 任务共用同一实现（payload 字段名与原实现完全一致）
        if (progressService != null) {
            progressService.emit(record.callerConversationId, DelegateProgressEvent.heartbeat(
                    record.callId, record.sessionId, record.targetAgentName, elapsedSec));
        }
        return now;
    }

    /** 结果打包：状态 + 最终答复 + 工具轨迹摘要（注入消息 id 之后的范围） */

    // ==================== 内部：注册表 / 工具方法 ====================


    /**
     * 定位调用记录：内存注册表优先；未命中且给了 sessionId 时按 B 会话直查 DB 降级构建
     * （2026-09-21：兑现设计文档 §3.3「进程重启/注册表丢失后仍可按 session_id 操作」承诺）。
     *
     * @param callerConversationId 调用方（A）会话 ID（降级构建的归属校验依据）
     */
    private InvokeRecord resolveRecord(String callId, Long sessionId, Long callerConversationId) {
        if (callId != null) {
            InvokeRecord rec = registry.get(callId);
            if (rec != null) {
                return rec;
            }
        }
        if (sessionId != null) {
            InvokeRecord rec = registry.findBySessionId(sessionId);
            if (rec != null) {
                return rec;
            }
            // 内存未命中：降级直查（会话 ID 持久化，不依赖注册表）
            return buildDegradedRecord(sessionId, callerConversationId);
        }
        // BUG-08：外部 ACP 任务（acp- 前缀 callId）没有 B 会话 → 按 callId 直查 DB 兜底
        if (callId != null && callId.startsWith(ACP_CALL_PREFIX)) {
            return buildAcpRecordFromDb(callId);
        }
        return null;
    }

    /**
     * 外部 ACP 委托记录（按 callId 直查 DB 构建，BUG-08）：进程重启 / 注册表淘汰后仍可 poll / cancel。
     * 归属校验交由调用方（{@code notOwnedBy}）拿 row 里的 callerConversationId 比。
     */
    private InvokeRecord buildAcpRecordFromDb(String callId) {
        try {
            AgentInvokeLog row = agentInvokeLogMapper.selectByCallId(callId).orElse(null);
            if (row == null || !"ACP_AGENT".equals(row.getTargetKind())) {
                return null;
            }
            InvokeRecord rec = new InvokeRecord(callId, row.getCallerAgentConfigId(), row.getCallerConversationId(),
                    null, row.getCallerTurnId(), null, row.getTargetAgentName(), null,
                    row.getMode() == null ? "create_session" : row.getMode(), List.of(), null,
                    resolveConversationUserId(row.getCallerConversationId()));
            rec.acpExternal = true;
            rec.status = row.getStatus() == null ? "INVOKED" : row.getStatus();
            rec.errorMessage = row.getErrorMessage();
            rec.degraded = true;
            return rec;
        } catch (Exception e) {
            log.warn("[AgentInvoke] 按 callId 直查外部 ACP 委托记录失败: callId={}, err={}", callId, e.getMessage());
            return null;
        }
    }

    /**
     * 降级构建调用记录（内存未命中时）：按 B 会话直查 DB 恢复查询/取消能力。
     * <p>近似项：baselineMsgId=最后一条 USER 消息（委托指令边界）；baselineTaskId=0（取会话最新任务行）——
     * 结果中带 degraded 提示，多任务历史会话时建议核对。归属校验：B 会话与调用方会话 userId 一致
     * （均为空视为系统级放行；调用方不可解析时拒绝）。</p>
     */
    private InvokeRecord buildDegradedRecord(Long sessionId, Long callerConversationId) {
        try {
            Conversation conv = conversationService.getById(sessionId);
            if (conv == null || conv.getAgentConfigId() == null) {
                return null; // 非「智能体会话」（非委托目标）或已删除
            }
            if (callerConversationId == null) {
                return null; // 无调用方上下文：无从校验归属
            }
            Conversation callerConv = conversationService.getById(callerConversationId);
            if (callerConv == null) {
                return null;
            }
            if (conv.getUserId() != null && callerConv.getUserId() != null
                    && !conv.getUserId().equals(callerConv.getUserId())) {
                log.warn("[AgentInvoke] 降级查询归属校验失败: sessionId={}, conv.userId={}, caller.userId={}",
                        sessionId, conv.getUserId(), callerConv.getUserId());
                return null;
            }
            AgentConfig target = agentConfigMapper.selectById(conv.getAgentConfigId()).orElse(null);
            String targetName = (target != null && target.getName() != null && !target.getName().isBlank())
                    ? target.getName() : ("Agent#" + conv.getAgentConfigId());
            InvokeRecord record = new InvokeRecord("degraded-" + sessionId, null, callerConversationId, null, null,
                    conv.getAgentConfigId(), targetName, sessionId, "unknown", List.of(),
                    null, callerConv.getUserId());
            record.degraded = true;
            record.baselineMsgId = messageQuery.maxUserMessageId(sessionId); // 近似：最后一条 user 消息（委托指令）
            record.baselineTaskId = 0L;                         // 近似：会话最新任务行
            log.info("[AgentInvoke] 内存记录未命中，按会话降级查询: sessionId={}, callerConversationId={}, target={}",
                    sessionId, callerConversationId, targetName);
            return record;
        } catch (Exception e) {
            log.warn("[AgentInvoke] 降级构建调用记录失败: sessionId={}, err={}", sessionId, e.getMessage());
            return null;
        }
    }

    /**
     * 解析会话归属用户 id（全局活动快照归属过滤用）。
     * <p>失败返回 null（调用方按「不按用户过滤」处理，仅记 debug 日志，不影响委托主流程）。</p>
     */
    private Long resolveConversationUserId(Long conversationId) {
        if (conversationId == null) {
            return null;
        }
        try {
            return jdbcTemplate.queryForObject(
                    "SELECT user_id FROM conversation WHERE id = ?", Long.class, conversationId);
        } catch (Exception e) {
            log.debug("[AgentInvoke] 解析调用方会话归属用户失败（忽略）: conversationId={}, err={}",
                    conversationId, e.getMessage());
            return null;
        }
    }

    /** 终态（COMPLETED / FAILED / CANCELLED）：活动快照与清理策略共用口径 */
    private static boolean isTerminalStatus(String status) {
        return "COMPLETED".equals(status) || "FAILED".equals(status) || "CANCELLED".equals(status);
    }

    /**
     * 终态打点：状态落到 COMPLETED/FAILED/CANCELLED 时记录完成时间。
     * <p>全局活动快照的「最近终态窗口」按完成时间计算，避免跑了很久刚结束的委托被窗口过滤掉。
     * 幂等：已打过点不覆盖（保留首次进入终态的时间）。</p>
     */
    private void markFinishedIfTerminal(InvokeRecord rec) {
        if (rec == null || rec.finishedAt != null) {
            return;
        }
        String s = rec.status;
        if ("COMPLETED".equals(s) || "FAILED".equals(s) || "CANCELLED".equals(s)) {
            rec.finishedAt = System.currentTimeMillis();
            // 历史回看：终态落库（幂等——finishedAt 已挡住重复进入）
            persistTerminal(rec);
        }
    }

    // ==================== 历史回看（agent_invoke_log） ====================

    @Override
    public List<AgentInvokeVO> listByConversation(Long conversationId, String turnId, Long userId) {
        List<AgentInvokeVO> result = new ArrayList<>();
        if (conversationId == null || userId == null) return result;
        Long owner = resolveConversationUserId(conversationId);
        if (owner == null || !owner.equals(userId)) {
            return result; // 无权访问：返回空列表，不泄露「该会话存在」
        }
        try {
            List<AgentInvokeLog> rows = agentInvokeLogMapper.selectByConversation(conversationId, turnId);
            if (rows != null) {
                for (AgentInvokeLog row : rows) {
                    result.add(toVO(row));
                }
            }
        } catch (Exception e) {
            log.warn("[AgentInvokeLog] 查询委托历史失败（返回空列表）: conversationId={}, err={}",
                    conversationId, e.getMessage());
        }
        return result;
    }

    @Override
    public AgentInvokeVO getByCallId(String callId, Long userId) {
        if (callId == null || callId.isBlank() || userId == null) return null;
        try {
            AgentInvokeLog row = agentInvokeLogMapper.selectByCallId(callId).orElse(null);
            if (row == null) return null;
            Long owner = resolveConversationUserId(row.getCallerConversationId());
            if (owner == null || !owner.equals(userId)) return null;
            return toVO(row);
        } catch (Exception e) {
            log.warn("[AgentInvokeLog] 查询委托详情失败: callId={}, err={}", callId, e.getMessage());
            return null;
        }
    }

    @Override
    public int deleteByCallerTurnId(String turnId) {
        if (turnId == null || turnId.isBlank()) return 0;
        try {
            return agentInvokeLogMapper.deleteByCallerTurnId(turnId);
        } catch (Exception e) {
            log.warn("[AgentInvokeLog] 删除轮次委托记录失败（不影响主流程）: turnId={}, err={}", turnId, e.getMessage());
            return 0;
        }
    }

    @Override
    public int deleteByCallerConversationId(Long conversationId) {
        if (conversationId == null) return 0;
        try {
            return agentInvokeLogMapper.deleteByCallerConversationId(conversationId);
        } catch (Exception e) {
            log.warn("[AgentInvokeLog] 删除会话委托记录失败（不影响主流程）: conversationId={}, err={}",
                    conversationId, e.getMessage());
            return 0;
        }
    }

    /** 开始落库：invoke 派发前先写一条 INVOKED（写入失败不影响主流程） */
    private void persistStart(InvokeRecord record) {
        try {
            AgentInvokeLog row = new AgentInvokeLog();
            row.setCallId(record.callId);
            row.setCallerConversationId(record.callerConversationId);
            row.setCallerTurnId(record.callerTurnId);
            row.setCallerAgentConfigId(record.callerAgentConfigId);
            row.setTargetAgentConfigId(record.targetAgentConfigId);
            row.setTargetAgentName(record.targetAgentName);
            row.setTargetSessionId(record.sessionId);
            row.setBaselineMessageId(record.baselineMsgId);
            row.setMode(record.mode);
            row.setStatus(record.status);
            row.setElapsedSec(0);
            LocalDateTime now = LocalDateTime.now();
            row.setCreatedAt(now);
            row.setUpdatedAt(now);
            agentInvokeLogMapper.insert(row);
        } catch (Exception e) {
            log.warn("[AgentInvokeLog] 委托记录写入失败（不影响主流程）: callId={}, err={}",
                    record.callId, e.getMessage());
        }
    }

    /** 终态/超时落库：状态 + 错误信息 + 耗时（按 callId 定位） */
    private void persistTerminal(InvokeRecord record) {
        try {
            AgentInvokeLog row = new AgentInvokeLog();
            row.setCallId(record.callId);
            row.setStatus(record.status);
            row.setErrorMessage(record.errorMessage);
            row.setElapsedSec((int) Math.max(0, (System.currentTimeMillis() - record.createdAt) / 1000));
            row.setUpdatedAt(LocalDateTime.now());
            agentInvokeLogMapper.updateByCallId(row);
        } catch (Exception e) {
            log.warn("[AgentInvokeLog] 委托记录更新失败（不影响主流程）: callId={}, err={}",
                    record.callId, e.getMessage());
        }
    }

    private AgentInvokeVO toVO(AgentInvokeLog row) {
        AgentInvokeVO vo = new AgentInvokeVO();
        vo.setId(row.getId());
        vo.setCallId(row.getCallId());
        vo.setCallerTurnId(row.getCallerTurnId());
        vo.setTargetAgentName(row.getTargetAgentName());
        // BUG-09：targetKind 必须回（否则 GET /api/agent-invokes 的 targetKind 恒为 null）
        vo.setTargetKind(row.getTargetKind());
        vo.setTargetSessionId(row.getTargetSessionId());
        vo.setBaselineMessageId(row.getBaselineMessageId());
        vo.setMode(row.getMode());
        vo.setStatus(row.getStatus());
        vo.setErrorMessage(row.getErrorMessage());
        vo.setElapsedSec(row.getElapsedSec());
        vo.setCreatedAt(formatTime(row.getCreatedAt()));
        vo.setUpdatedAt(formatTime(row.getUpdatedAt()));
        return vo;
    }

    private String formatTime(LocalDateTime time) {
        return time == null ? null : TIME_FORMATTER.format(time);
    }

    // ==================== 全局活动快照：活跃委托只读投影 ====================

    @Override
    public List<DelegationSnapshot> listActiveDelegations(Long userId, boolean includeRecentTerminal, long recentWindowMs) {
        List<DelegationSnapshot> result = new ArrayList<>();
        long now = System.currentTimeMillis();
        for (InvokeRecord rec : registry.snapshot()) {
            if (rec == null) {
                continue;
            }
            // 归属过滤（fail-closed）：userId 非空时必须严格匹配，callerUserId 未知的记录不返回
            if (userId != null && !userId.equals(rec.callerUserId)) {
                continue;
            }
            /*
              2026-12-18 修复（「产品任务都结束了，选择器还显示被委托 · 34m」）：
              内部委托的终态原本只在 A 侧 poll / await 时才会写回记录 ——
              A 用 await=false 派发后不再 poll、或 A 的任务被打断 / 会话已结束，记录就永远停在
              INVOKED / RUNNING，全局活动快照会一直把它当「被委托执行中」。
              这里按 B 会话的任务行真相补一次终态刷新（与 pollOnce / refreshTerminal 同一口径，
              终态会顺带落库）；外部 ACP 委托不走 agent_task（状态由 AcpExternalTask 维护），跳过。
            */
            if (!rec.acpExternal && rec.sessionId != null && !isTerminalStatus(rec.status)) {
                try {
                    refreshTerminal(rec);
                } catch (Exception e) {
                    log.debug("[AgentInvoke] 活动快照刷新委托状态失败（忽略）: callId={}, err={}",
                            rec.callId, e.getMessage());
                }
            }
            String status = rec.status;
            boolean terminal = "COMPLETED".equals(status) || "FAILED".equals(status) || "CANCELLED".equals(status);
            if (terminal) {
                if (!includeRecentTerminal) {
                    continue;
                }
                // 终态窗口按「完成时间」计算：跑了很久刚结束的委托也应可见（无 finishedAt 时退回 createdAt）
                long finished = rec.finishedAt != null ? rec.finishedAt : rec.createdAt;
                if (now - finished > recentWindowMs) {
                    continue;
                }
            }
            DelegationSnapshot d = new DelegationSnapshot();
            d.setCallId(rec.callId);
            d.setCallerAgentId(rec.callerAgentConfigId);
            d.setCallerAgentName(rec.callerAgentName);
            d.setCallerConversationId(rec.callerConversationId);
            d.setTargetAgentId(rec.targetAgentConfigId);
            d.setTargetAgentName(rec.targetAgentName);
            d.setTargetSessionId(rec.sessionId);
            d.setMode(rec.mode);
            d.setChainDepth(rec.trustChain == null ? 0 : rec.trustChain.size());
            d.setStatus(status);
            d.setStartedAtMs(rec.createdAt);
            d.setElapsedSec(Math.max(0L, (now - rec.createdAt) / 1000));
            // 注册表不保存指令原文：留空，不为摘要反查消息表
            d.setInstructionBrief(null);
            // TIMEOUT 仅表示 A 侧等待超时，不代表任务失败
            d.setWaitTimedOut("TIMEOUT".equals(status));
            result.add(d);
        }
        return result;
    }

    /** 会话最后一条 USER 消息 id（降级模式的近似委托边界；UPPER 兼容枚举名大小写） */

    private String buildSessionName(AgentInvokeRequest req) {
        String raw = req.getInstructions().replaceAll("\\s+", " ").trim();
        String prefix = req.getCallerAgentName() != null && !req.getCallerAgentName().isBlank()
                ? "[" + req.getCallerAgentName() + " 委托] " : "[A 委托] ";
        return prefix + (raw.length() > 20 ? raw.substring(0, 20) : raw);
    }

    /** 溯源注记：B 的 user 消息自带「受托」语境与工作目录信息（2026-09-18 增强），历史持久化后可审计 */
    private String buildInstructionMessage(AgentInvokeRequest req, AgentConfig target, List<Long> chain, String workDir) {
        // 工作目录告知（2026-09-18）：B 默认按自己的 workDir 找文件易迷失，注记显式告知本会话实际生效的工作目录
        String dirPart = (workDir != null && !workDir.isBlank()) ? "，工作目录：" + workDir : "";
        String note;
        if (req.getCallerAgentName() != null && !req.getCallerAgentName().isBlank()) {
            note = "（由智能体「" + req.getCallerAgentName() + "」委托执行" + (chain.isEmpty() ? "" : "，信任链 " + chain) + dirPart + "。"
                    + "请以专业身份完成任务，并在最终答复中说明：做了什么、改了哪些文件、结果与注意事项。）";
        } else {
            note = "（系统委托任务" + dirPart + "。请在最终答复中说明：做了什么、改了哪些文件、结果与注意事项。）";
        }
        return note + "\n\n" + req.getInstructions().trim();
    }

    private String buildImmediateMessage(InvokeRecord record, AgentConfig target, long start) {
        return "✅ 已向智能体 B「" + record.targetAgentName + "」异步派发任务（任务在后台执行，你可继续其他工作）\n"
                + "【B 会话 ID】" + record.sessionId + "\n"
                + "【调用 ID】" + record.callId + "\n"
                + "【查进度/结果】agent_invoke action=poll call_id=" + record.callId + "（可加 wait_sec=60 短暂等待，完成立即返回）\n"
                + "【批量等待】多个委托就绪后：agent_invoke action=wait call_ids=[...] wait_mode=all\n"
                + "【取消】agent_invoke action=cancel call_id=" + record.callId;
    }



    private void sleepQuietly(long ms) {
        try {
            Thread.sleep(ms);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }




    /** BUSY 会话异常（内部旁路 continue_session 的 busy 语义） */
    private static class BusySessionException extends RuntimeException {
        private final Long sessionId;

        BusySessionException(Long sessionId) {
            super("busy:" + sessionId);
            this.sessionId = sessionId;
        }

        Long getSessionId() {
            return sessionId;
        }
    }

}
