package com.example.agentdeepseek.ops.acp.client;

import com.example.agentdeepseek.agent.service.AgentInvokeService;
import com.example.agentdeepseek.agent.service.SubAgentApprovalService;
import com.example.agentdeepseek.agent.service.SubAgentProgressService;
import com.example.agentdeepseek.ops.acp.AcpProperties;
import com.example.agentdeepseek.ops.acp.mapper.AcpAgentConfigMapper;
import com.example.agentdeepseek.ops.acp.model.dto.AcpAgentDtos;
import com.example.agentdeepseek.ops.acp.model.entity.AcpAgentConfig;
import jakarta.annotation.PreDestroy;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;

import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * 方向 B 的连接管理器：六态状态机 + connect/disconnect/reconnect/试连接 + 任务提交（T13 / T17）。
 *
 * <p><b>线程</b>：spawn + 握手跑在 {@code acp-client-io}（有界固定池），**绝不落在流式线程**；
 * 读循环也在该池；写走 {@code acp-client-writer}；超时走 {@code acp-client-timer}。</p>
 *
 * <p><b>同一配置同一时刻只允许 1 个外部子进程 / 1 个任务</b>（FB13）：{@link #busyCallIds} 做占位。</p>
 */
@Slf4j
@Component
public class AcpClientManager implements AcpLinkState, ApplicationRunner {

    private final AcpAgentConfigMapper mapper;
    private final AcpClientExecutors executors;
    private final AcpProperties properties;
    private final SubAgentProgressService progressService;
    private final SubAgentApprovalService approvalService;
    /**
     * 延迟取 agent 域门面（用 ObjectProvider 打断构造器循环：
     * AgentInvokeServiceImpl → AcpAgentInvokeService → AcpClientManager → AgentInvokeService）。
     */
    private final ObjectProvider<AgentInvokeService> agentInvokeService;

    private final Map<Long, AcpConnection> connections = new ConcurrentHashMap<>();
    private final Map<Long, AcpConnectionState> states = new ConcurrentHashMap<>();
    private final Map<Long, String> failureKinds = new ConcurrentHashMap<>();
    private final Map<Long, String> failureReasons = new ConcurrentHashMap<>();
    private final Map<Long, AcpClientSession> sessions = new ConcurrentHashMap<>();
    private final Map<Long, String> busyCallIds = new ConcurrentHashMap<>();
    private final Map<Long, AtomicBoolean> testing = new ConcurrentHashMap<>();

    /** 外部任务运行态快照（BUG-08：给 agent_invoke poll 读文本结果用；具体实现已抽到 AcpExternalTaskRegistry） */
    private final AcpExternalTaskRegistry externalTaskRegistry = new AcpExternalTaskRegistry();

    public AcpClientManager(AcpAgentConfigMapper mapper, AcpClientExecutors executors, AcpProperties properties,
                            SubAgentProgressService progressService, SubAgentApprovalService approvalService,
                            ObjectProvider<AgentInvokeService> agentInvokeService) {
        this.mapper = mapper;
        this.executors = executors;
        this.properties = properties;
        this.progressService = progressService;
        this.approvalService = approvalService;
        this.agentInvokeService = agentInvokeService;
    }

    // ==================== 启动自动连接（失败不阻塞启动） ====================

    @Override
    @Order(Ordered.LOWEST_PRECEDENCE)
    public void run(ApplicationArguments args) {
        try {
            for (AcpAgentConfig cfg : mapper.selectEnabled()) {
                if (Boolean.TRUE.equals(cfg.getAutoConnect())) {
                    connect(cfg.getId());
                }
            }
        } catch (Exception e) {
            log.warn("[ACP] 启动自动连接失败（不影响启动）: {}", e.getMessage());
        }
    }

    // ==================== 连接控制 ====================

    /** 异步连接：立刻返回，握手在 io 池里做（controller 不阻塞） */
    public void connect(Long id) {
        AcpAgentConfig cfg = mapper.selectById(id);
        if (cfg == null) {
            return;
        }
        if (!Boolean.TRUE.equals(cfg.getEnabled())) {
            states.put(id, AcpConnectionState.DISABLED);
            return;
        }
        AcpConnectionState cur = states.getOrDefault(id, AcpConnectionState.IDLE);
        if (cur == AcpConnectionState.CONNECTED || cur == AcpConnectionState.CONNECTING) {
            return;
        }
        states.put(id, AcpConnectionState.CONNECTING);
        failureKinds.remove(id);
        failureReasons.remove(id);
        try {
            executors.io().submit(() -> doConnect(cfg));
        } catch (Exception e) {
            markFailed(id, AcpFailureKind.OTHER, "无法提交连接任务: " + e.getMessage());
        }
    }

    private void doConnect(AcpAgentConfig cfg) {
        Long id = cfg.getId();
        AcpConnection conn = new AcpConnection(cfg, executors);
        try {
            conn.start();                                  // spawn
            mapper.updateRuntime(id, AcpConnectionState.CONNECTING.name(), conn.pid());
            AcpClientHandshake.HandshakeResult hs = AcpClientHandshake.connect(conn, cfg);
            conn.transitionTo(AcpConnectionState.CONNECTED);
            AcpProcessGuard.recordPid(cfg, conn.pid());
            connections.put(id, conn);
            states.put(id, AcpConnectionState.CONNECTED);
            failureKinds.remove(id);
            failureReasons.remove(id);
            mapper.updateRuntime(id, AcpConnectionState.CONNECTED.name(), conn.pid());
            conn.setExitCallback(code -> onProcessExit(id, code));
            log.info("[ACP] 外部 Agent 已连接: id={}, name={}, sessionId={}",
                    id, cfg.getName(), hs.sessionId());
        } catch (Exception e) {
            AcpFailureKind kind = AcpClientHandshake.classify(e);
            String detail = e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
            log.warn("[ACP] 连接失败: id={}, kind={}, err={}", id, kind, detail);
            try {
                conn.fail(kind, detail);
            } catch (Exception ignored) {
                // 清理失败不影响失败态回写
            }
            markFailed(id, kind, detail);
        }
    }

    private void markFailed(Long id, AcpFailureKind kind, String detail) {
        states.put(id, AcpConnectionState.FAILED);
        failureKinds.put(id, kind.name());
        failureReasons.put(id, kind.text(detail));
        connections.remove(id);
        try {
            mapper.updateRuntime(id, AcpConnectionState.FAILED.name(), null);
        } catch (Exception e) {
            log.debug("[ACP] 回写失败态异常: {}", e.getMessage());
        }
    }

    /** 断开（幂等） */
    public void disconnect(Long id) {
        AcpConnection conn = connections.remove(id);
        AcpClientSession session = sessions.remove(id);
        if (session != null) {
            session.finish("CANCELLED", "用户断开连接");
        }
        if (conn != null) {
            try {
                conn.close();
            } catch (Exception e) {
                log.warn("[ACP] 断开异常: id={}, err={}", id, e.getMessage());
            }
        }
        busyCallIds.remove(id);
        AcpAgentConfig cfg = mapper.selectById(id);
        if (cfg != null && !Boolean.TRUE.equals(cfg.getEnabled())) {
            states.put(id, AcpConnectionState.DISABLED);
        } else {
            states.put(id, AcpConnectionState.IDLE);
        }
        try {
            mapper.updateRuntime(id, states.get(id).name(), null);
        } catch (Exception ignored) {
            // 展示态回写失败不影响内存态
        }
    }

    public void reconnect(Long id) {
        disconnect(id);
        connect(id);
    }

    /** 断开全部（reset-data / 应用关闭） */
    public void disconnectAll() {
        for (Long id : connections.keySet()) {
            try {
                disconnect(id);
            } catch (Exception e) {
                log.warn("[ACP] disconnectAll 失败: id={}, err={}", id, e.getMessage());
            }
        }
        sessions.clear();
        busyCallIds.clear();
    }

    /**
     * B-8 试连接：真实连接尝试（拉起 + 握手 + 立刻回收），**不改状态 / 不改开关 / 不写记录**。
     */
    public AcpAgentDtos.TestResultVO testConnection(Long id) {
        AcpAgentDtos.TestResultVO vo = new AcpAgentDtos.TestResultVO();
        long start = System.currentTimeMillis();
        AcpAgentConfig cfg = mapper.selectById(id);
        if (cfg == null) {
            vo.setOk(false);
            vo.setFailureKind(AcpFailureKind.OTHER.name());
            vo.setMessage("配置不存在");
            return vo;
        }
        AcpConnectionState st = stateOf(id);
        if (st == AcpConnectionState.CONNECTED || st == AcpConnectionState.CONNECTING || busyOf(id)) {
            vo.setOk(false);
            vo.setFailureKind(AcpFailureKind.OTHER.name());
            vo.setMessage("请先断开连接（或在任务结束后）再测试连接");
            return vo;
        }
        AtomicBoolean flag = testing.computeIfAbsent(id, k -> new AtomicBoolean(false));
        if (!flag.compareAndSet(false, true)) {
            vo.setOk(false);
            vo.setFailureKind(AcpFailureKind.OTHER.name());
            vo.setMessage("正在测试连接");
            return vo;
        }
        AcpConnection temp = new AcpConnection(cfg, executors);
        try {
            temp.start();
            AcpClientHandshake.connect(temp, cfg);
            vo.setOk(true);
            vo.setMessage("连接成功");
        } catch (Exception e) {
            AcpFailureKind kind = AcpClientHandshake.classify(e);
            String detail = e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
            vo.setOk(false);
            vo.setFailureKind(kind.name());
            vo.setMessage(kind.text(detail));
        } finally {
            try {
                temp.close();
            } catch (Exception ignored) {
                // 回收失败不影响结果
            }
            flag.set(false);
            vo.setElapsedMs(System.currentTimeMillis() - start);
        }
        return vo;
    }

    // ==================== 任务提交（供 AcpAgentInvokeService 调） ====================

    /**
     * 提交一次外部任务。
     *
     * @return false = 不可提交（未连接 / 正忙）—— 调用方给可读错误
     */
    public boolean submitTask(Long agentConfigId, String callId, Long callerConversationId,
                              String prompt, String agentName) {
        AcpConnection conn = connections.get(agentConfigId);
        if (conn == null || states.get(agentConfigId) != AcpConnectionState.CONNECTED) {
            return false;
        }
        if (busyCallIds.putIfAbsent(agentConfigId, callId) != null) {
            return false;   // FB13：同配置串行
        }
        AcpAgentConfig cfg = mapper.selectById(agentConfigId);
        try {
            AcpClientHandshake.HandshakeResult hs = AcpClientHandshake.connect(conn, cfg);
            AcpPermissionGate gate = new AcpPermissionGate(conn, callId, cfg.getWorkDir(),
                    cfg.getPermissionLevel(),
                    (kind, title, detail, allowAlways) -> approvalService.await(callerConversationId, callId,
                            kind, title, detail, allowAlways, properties.getReverseRequestTimeoutSec()));
            // BUG-08：登记外部任务运行态 + 包一层进度（把 textDelta 累加下来，供 poll 返回文本）
            SubAgentProgressService wrapped = externalTaskRegistry.wrap(callId, agentConfigId, agentName, progressService);
            AcpClientSession session = new AcpClientSession(callId, agentName, hs.sessionId(),
                    callerConversationId, conn, wrapped, this::onSessionTerminal, gate,
                    cfg.getTaskTimeoutSec() == null ? 600 : cfg.getTaskTimeoutSec());
            conn.setReverseHandler(gate);
            conn.setNotificationHandler(session::onNotification);
            sessions.put(agentConfigId, session);
            executors.io().submit(() -> session.startPrompt(prompt));
            log.info("[ACP] 已提交外部任务: agentConfigId={}, callId={}", agentConfigId, callId);
            return true;
        } catch (Exception e) {
            busyCallIds.remove(agentConfigId, callId);
            log.warn("[ACP] 提交外部任务失败: agentConfigId={}, callId={}, err={}",
                    agentConfigId, callId, e.getMessage());
            return false;
        }
    }

    private void onSessionTerminal(AcpClientSession session, String status, String error) {
        externalTaskRegistry.finish(session.callId(), status, error, session.elapsedSec());
        // 落 agent_invoke_log 终态（agent 域门面；延迟解析，避免构造器循环）
        try {
            AgentInvokeService svc = agentInvokeService == null ? null : agentInvokeService.getIfAvailable();
            if (svc != null) {
                svc.completeExternalInvoke(session.callId(), status, error, (int) session.elapsedSec());
            }
        } catch (Exception e) {
            log.warn("[ACP] 回写外部委托终态失败: callId={}, err={}", session.callId(), e.getMessage());
        }
        busyCallIds.values().removeIf(session.callId()::equals);
    }

    /** 取消某配置上的任务 */
    public boolean cancelTask(Long agentConfigId) {
        AcpClientSession session = sessions.get(agentConfigId);
        if (session == null) {
            return false;
        }
        session.cancel();
        return true;
    }

    /** 按 callId 取外部任务运行态快照（BUG-08；null = 内存里没有） */
    public AcpExternalTaskRegistry.View externalTaskOf(String callId) {
        return externalTaskRegistry.get(callId);
    }

    /**
     * 按 callId 取消正在执行的外部任务（BUG-08）：真的走 {@code AcpClientSession.cancel()}
     * （发 {@code session/cancel} 通知 + 终态收敛），不是只改内存状态。
     */
    public boolean cancelTaskByCallId(String callId) {
        if (callId == null) {
            return false;
        }
        for (Map.Entry<Long, AcpClientSession> e : sessions.entrySet()) {
            AcpClientSession s = e.getValue();
            if (s != null && callId.equals(s.callId()) && !s.isFinished()) {
                s.cancel();
                return true;
            }
        }
        return false;
    }

    // ==================== 进程退出 / 关闭 ====================

    private void onProcessExit(Long id, int code) {
        AcpClientSession session = sessions.remove(id);
        if (session != null && !session.isFinished()) {
            session.finish("FAILED", "子进程异常退出（exit=" + code + "）");
        }
        connections.remove(id);
        busyCallIds.remove(id);
        states.put(id, AcpConnectionState.FAILED);
        failureKinds.put(id, AcpFailureKind.PROCESS_EXITED.name());
        failureReasons.put(id, AcpFailureKind.PROCESS_EXITED.text("exit=" + code));
        log.warn("[ACP] 外部 Agent 子进程退出: id={}, exit={}", id, code);
    }

    @PreDestroy
    public void shutdown() {
        disconnectAll();
        executors.shutdown();
    }

    // ==================== AcpLinkState ====================

    @Override
    public AcpConnectionState stateOf(Long agentConfigId) {
        if (agentConfigId == null) {
            return null;
        }
        return states.get(agentConfigId);
    }

    @Override
    public String failureKindOf(Long agentConfigId) {
        return failureKinds.get(agentConfigId);
    }

    @Override
    public String failureReasonOf(Long agentConfigId) {
        return failureReasons.get(agentConfigId);
    }

    @Override
    public boolean busyOf(Long agentConfigId) {
        return agentConfigId != null && busyCallIds.containsKey(agentConfigId);
    }

    @Override
    public String runningCallIdOf(Long agentConfigId) {
        return agentConfigId == null ? null : busyCallIds.get(agentConfigId);
    }

    @Override
    public boolean testingOf(Long agentConfigId) {
        AtomicBoolean flag = testing.get(agentConfigId);
        return flag != null && flag.get();
    }
}
