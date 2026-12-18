package com.example.agentdeepseek.ops.acp.client;

import com.example.agentdeepseek.agent.model.dto.DelegateProgressEvent;
import com.example.agentdeepseek.agent.service.SubAgentProgressService;
import com.example.agentdeepseek.ops.acp.protocol.AcpCodec;
import com.example.agentdeepseek.ops.acp.protocol.AcpMethods;
import com.example.agentdeepseek.ops.acp.protocol.JsonRpcMessage;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import lombok.extern.slf4j.Slf4j;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * 方向 B 的一次外部任务（callId 维度）：`session/prompt` 生命周期 + `session/update` → 进度增量 + 终态收敛。
 *
 * <p>进度**只走** {@code SubAgentProgressService}（`delegate_progress`），**不用** {@code SubAgentStreamHub}；
 * 节流 ≥1s 或状态变化才推一条（避免刷屏）。</p>
 */
@Slf4j
public final class AcpClientSession {

    /** 终态回调（管理器据此落 agent_invoke_log + 推终态 delegate_progress） */
    public interface TerminalSink {
        void onTerminal(AcpClientSession session, String status, String error);
    }

    private static final long EMIT_INTERVAL_MS = 1000L;

    private final String callId;
    private final String agentName;
    private final String sessionId;
    private final Long callerConversationId;
    private final AcpConnection connection;
    private final SubAgentProgressService progress;
    private final TerminalSink sink;
    private final AcpPermissionGate gate;
    private final int taskTimeoutSec;

    private final long startedAt = System.currentTimeMillis();
    private final AtomicBoolean finished = new AtomicBoolean(false);
    private volatile long lastEmitAt = 0L;
    private volatile String lastStatus = "INVOKED";
    /**
     * 节流窗口内攒下的文本增量（BUG-07）。
     *
     * <p>原先「节流窗口内的文本直接 return」会把真适配器的后续 token 丢掉（实测只收到 "P"）；
     * 现在改成：窗口内先攒，下一次能推时整段推，终态前再兵底 flush。</p>
     */
    private final StringBuilder pendingText = new StringBuilder();

    public AcpClientSession(String callId, String agentName, String sessionId, Long callerConversationId,
                            AcpConnection connection, SubAgentProgressService progress,
                            TerminalSink sink, AcpPermissionGate gate, int taskTimeoutSec) {
        this.callId = callId;
        this.agentName = agentName;
        this.sessionId = sessionId;
        this.callerConversationId = callerConversationId;
        this.connection = connection;
        this.progress = progress;
        this.sink = sink;
        this.gate = gate;
        this.taskTimeoutSec = taskTimeoutSec <= 0 ? 600 : taskTimeoutSec;
    }

    public String callId() {
        return callId;
    }

    public String sessionId() {
        return sessionId;
    }

    public AcpPermissionGate gate() {
        return gate;
    }

    public boolean isFinished() {
        return finished.get();
    }

    public long elapsedSec() {
        return (System.currentTimeMillis() - startedAt) / 1000;
    }

    // ==================== 一轮 prompt ====================

    /** 发起一轮（立刻推第一条 delegate_progress，让前端条目「立即出现」） */
    public void startPrompt(String text) {
        emit("RUNNING", null, null);
        ObjectNode params = AcpCodec.mapper().createObjectNode();
        params.put("sessionId", sessionId);
        ObjectNode block = AcpCodec.mapper().createObjectNode();
        block.put("type", "text");
        block.put("text", text == null ? "" : text);
        params.set("prompt", AcpCodec.mapper().createArrayNode().add(block));
        CompletableFuture<JsonNode> future = connection.sendRequest(AcpMethods.SESSION_PROMPT, params,
                taskTimeoutSec);
        future.whenComplete((result, err) -> {
            if (err != null) {
                finish("FAILED", err.getMessage());
                return;
            }
            String stop = result == null ? "" : result.path("stopReason").asText("");
            if (AcpMethods.STOP_CANCELLED.equals(stop)) {
                finish("CANCELLED", null);
            } else {
                finish("COMPLETED", null);
            }
        });
    }

    /** 收到外部 agent 的通知（session/update）→ 翻译成一行增量并节流推送 */
    public void onNotification(JsonRpcMessage msg) {
        if (!AcpMethods.SESSION_UPDATE.equals(msg.method()) || finished.get()) {
            return;
        }
        AcpEventTranslator.Chunk chunk = AcpEventTranslator.translate(msg.params());
        if (chunk == null) {
            return;
        }
        long now = System.currentTimeMillis();
        boolean throttled = (now - lastEmitAt) < EMIT_INTERVAL_MS;
        if (chunk.phase() == null) {
            // 文本增量不能丢（BUG-07）：节流窗口内先攒着，下一次能推时一起推，终态再兵底 flush
            String delta;
            synchronized (pendingText) {
                pendingText.append(chunk.text());
                if (throttled) {
                    return;
                }
                delta = pendingText.toString();
                pendingText.setLength(0);
            }
            lastEmitAt = now;
            emit("RUNNING", null, delta);
            return;
        }
        if (throttled) {
            return;
        }
        lastEmitAt = now;
        emit("RUNNING", chunk.phase(), chunk.text());
    }

    /** 把节流窗口内攒下的文本增量补出去（幂等：空了就不发） */
    private void flushPendingText(String status) {
        String delta;
        synchronized (pendingText) {
            if (pendingText.length() == 0) {
                return;
            }
            delta = pendingText.toString();
            pendingText.setLength(0);
        }
        emit(status, null, delta);
    }

    /** 取消（用户点「取消」）：发 session/cancel 通知 → 终态由 prompt 回调 / 超时兜底收敛 */
    public void cancel() {
        ObjectNode params = AcpCodec.mapper().createObjectNode();
        params.put("sessionId", sessionId);
        connection.sendNotification(AcpMethods.SESSION_CANCEL, params);
        finish("CANCELLED", null);
    }

    /** 收敛终态（幂等）：清任务内批准 + 回收终端 + 推终态 delegate_progress + 回调 sink */
    public void finish(String status, String error) {
        if (!finished.compareAndSet(false, true)) {
            return;
        }
        // BUG-07：终态之前把节流窗口内攒下的文本增量补出去（否则用户看不到完整回复）
        flushPendingText(status);
        try {
            gate.clearTaskApprovals();
        } catch (Exception e) {
            log.warn("[ACP] 清除任务内批准失败: {}", e.getMessage());
        }
        emit(status, null, null);
        try {
            sink.onTerminal(this, status, error);
        } catch (Exception e) {
            log.warn("[ACP] 终态回调异常: callId={}, err={}", callId, e.getMessage());
        }
    }

    private void emit(String status, String phase, String textDelta) {
        if (progress == null || callerConversationId == null) {
            return;
        }
        lastStatus = status;
        progress.emit(callerConversationId, DelegateProgressEvent.delta(callId, agentName, status,
                elapsedSec(), phase, textDelta));
    }

    public String lastStatus() {
        return lastStatus;
    }
}
