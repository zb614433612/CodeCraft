package com.example.agentdeepseek.ops.acp.client;

import com.example.agentdeepseek.ops.acp.model.entity.AcpAgentConfig;
import com.example.agentdeepseek.ops.acp.protocol.AcpCodec;
import com.example.agentdeepseek.ops.acp.protocol.JsonRpcMessage;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import lombok.extern.slf4j.Slf4j;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.Consumer;

/**
 * 方向 B 的一条外部 ACP Agent 连接：子进程 + 读循环 + 写 + 请求-响应配对 + 状态机。
 *
 * <p><b>读线程铁律（K-1 / §10）</b>：{@code acp-client-io} 上的读循环只做「读一行 → 解码 → 完成 future /
 * 交给回调」，<b>任何等待用户审批都不得发生在读线程上</b>（否则用户看不到后续 session/update，
 * 而读线程卡在等用户 → 死锁）。反向请求由 {@link AcpPermissionGate} 挂起，审批回调线程再写回。</p>
 */
@Slf4j
public final class AcpConnection {

    private static final int STDERR_RING = 256;

    private final AcpAgentConfig config;
    private final AcpClientExecutors executors;
    private final AcpPendingRequests pending = new AcpPendingRequests();

    private volatile Process process;
    private volatile AcpConnectionState state = AcpConnectionState.IDLE;
    private volatile String failureKind;
    private volatile String failureReason;
    private volatile boolean closing;

    /** 反向请求（外部 agent 发来的 request）处理者：由 AcpPermissionGate 注入 */
    private volatile Consumer<JsonRpcMessage> reverseHandler;
    /** 通知（session/update 等）处理者：由 AcpClientSession 注入 */
    private volatile Consumer<JsonRpcMessage> notificationHandler;
    /** 进程退出回调（管理器用来推终态 + 收回连接） */
    private volatile Consumer<Integer> exitCallback;

    private final Deque<String> stderrTail = new ArrayDeque<>();
    private final Object writeLock = new Object();

    public AcpConnection(AcpAgentConfig config, AcpClientExecutors executors) {
        this.config = config;
        this.executors = executors;
    }

    public AcpAgentConfig config() {
        return config;
    }

    public Long id() {
        return config.getId();
    }

    public AcpConnectionState state() {
        return state;
    }

    public String failureKind() {
        return failureKind;
    }

    public String failureReason() {
        return failureReason;
    }

    public Long pid() {
        Process p = process;
        return p == null ? null : p.pid();
    }

    public void setReverseHandler(Consumer<JsonRpcMessage> handler) {
        this.reverseHandler = handler;
    }

    public void setNotificationHandler(Consumer<JsonRpcMessage> handler) {
        this.notificationHandler = handler;
    }

    public void setExitCallback(Consumer<Integer> callback) {
        this.exitCallback = callback;
    }

    /** 状态机唯一入口：非法流转抛 IllegalStateException（不要在各处 if 里各判一套） */
    public synchronized void transitionTo(AcpConnectionState to) {
        AcpConnectionState from = state;
        if (!from.canTransitionTo(to)) {
            log.warn("[ACP] 非法连接状态流转: {} → {}（id={}）", from, to, config.getId());
            throw new IllegalStateException("非法连接状态流转: " + from + " → " + to);
        }
        state = to;
    }

    // ==================== 生命周期 ====================

    /** 拉起子进程并开始读循环（调用方在 CONNECTING 态等握手结果） */
    public void start() throws IOException {
        transitionTo(AcpConnectionState.CONNECTING);
        Process p = AcpProcessLauncher.launch(config);
        this.process = p;
        executors.io().submit(this::readLoop);
        executors.io().submit(this::drainStderr);
    }

    /** 立刻失败（握手超时 / 子进程立即退出等），带可读原因 */
    public void fail(AcpFailureKind kind, String detail) {
        this.failureKind = kind == null ? AcpFailureKind.OTHER.name() : kind.name();
        this.failureReason = (kind == null ? AcpFailureKind.OTHER : kind).text(detail);
        pending.failAll(new IOException(failureReason));
        AcpConnectionState cur = state;
        if (cur != AcpConnectionState.FAILED && cur.canTransitionTo(AcpConnectionState.FAILED)) {
            state = AcpConnectionState.FAILED;
        }
        destroyProcess();
    }

    /** 断开：DISCONNECTING → 关 stdin → destroy → 等 3s → destroyForcibly → IDLE */
    public void close() {
        closing = true;
        if (state == AcpConnectionState.CONNECTED || state == AcpConnectionState.FAILED
                || state == AcpConnectionState.CONNECTING) {
            try {
                transitionTo(AcpConnectionState.DISCONNECTING);
            } catch (IllegalStateException e) {
                state = AcpConnectionState.DISCONNECTING;
            }
        }
        pending.failAll(new IOException("连接已断开"));
        destroyProcess();
        state = AcpConnectionState.IDLE;
    }

    private void destroyProcess() {
        Process p = process;
        if (p == null) {
            return;
        }
        try {
            p.getOutputStream().close();
        } catch (Exception ignored) {
            // 已经关闭：忽略
        }
        try {
            if (p.isAlive() && !p.waitFor(3, TimeUnit.SECONDS)) {
                p.descendants().forEach(ProcessHandle::destroyForcibly);
                p.destroyForcibly();
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            p.destroyForcibly();
        } catch (Exception e) {
            log.debug("[ACP] 回收子进程异常: id={}, err={}", config.getId(), e.getMessage());
        }
    }

    // ==================== 读循环 ====================

    private void readLoop() {
        Process p = process;
        if (p == null) {
            return;
        }
        try (BufferedReader in = new BufferedReader(
                new InputStreamReader(p.getInputStream(), StandardCharsets.UTF_8))) {
            String line;
            int bad = 0;
            while ((line = in.readLine()) != null) {
                AcpCodec.DecodeResult decoded = AcpCodec.decodeLine(line);
                if (decoded.blank()) {
                    continue;
                }
                if (decoded.error() != null) {
                    bad++;
                    log.warn("[ACP] 外部 Agent 非法帧（第 {} 次）: id={}", bad, config.getId());
                    if (bad > 3) {
                        fail(AcpFailureKind.INVALID_OUTPUT, "连续非法帧");
                        return;
                    }
                    continue;
                }
                bad = 0;
                dispatch(decoded.message());
            }
        } catch (Exception e) {
            if (!closing) {
                log.warn("[ACP] 读循环异常: id={}, err={}", config.getId(), e.getMessage());
            }
        }
        onExit(exitCode());
    }

    private void dispatch(JsonRpcMessage msg) {
        JsonRpcMessage.Kind kind = msg.kind();
        if (kind == JsonRpcMessage.Kind.RESPONSE) {
            long id;
            try {
                id = Long.parseLong(msg.idText());
            } catch (NumberFormatException e) {
                return;
            }
            if (msg.error() != null) {
                pending.fail(id, new IOException(msg.error().message()));
            } else {
                pending.complete(id, msg.result());
            }
            return;
        }
        if (kind == JsonRpcMessage.Kind.REQUEST) {
            Consumer<JsonRpcMessage> h = reverseHandler;
            if (h != null) {
                h.accept(msg);   // 必须立刻返回（挂起等审批，不能在读线程里等）
            } else {
                sendError(msg, -32601, "Method not found");
            }
            return;
        }
        Consumer<JsonRpcMessage> nh = notificationHandler;
        if (nh != null) {
            nh.accept(msg);
        }
    }

    private void drainStderr() {
        Process p = process;
        if (p == null) {
            return;
        }
        try (BufferedReader in = new BufferedReader(
                new InputStreamReader(p.getErrorStream(), StandardCharsets.UTF_8))) {
            String line;
            while ((line = in.readLine()) != null) {
                synchronized (stderrTail) {
                    if (stderrTail.size() >= STDERR_RING) {
                        stderrTail.pollFirst();
                    }
                    stderrTail.addLast(line.length() > 200 ? line.substring(0, 200) : line);
                }
            }
        } catch (Exception ignored) {
            // 进程退出时流关闭属正常
        }
    }

    /** stderr 尾部（失败原因摘要用：只取最后几行，不进日志原文） */
    public String stderrTail(int lines) {
        synchronized (stderrTail) {
            int skip = Math.max(0, stderrTail.size() - lines);
            return String.join(" | ", stderrTail.stream().skip(skip).toList());
        }
    }

    private int exitCode() {
        Process p = process;
        try {
            return p != null && p.isAlive() ? -1 : (p == null ? -1 : p.exitValue());
        } catch (Exception e) {
            return -1;
        }
    }

    private void onExit(int code) {
        if (closing) {
            return;
        }
        pending.failAll(new IOException("子进程已退出（exit=" + code + "）"));
        AcpConnectionState cur = state;
        if (cur == AcpConnectionState.CONNECTED || cur == AcpConnectionState.CONNECTING) {
            fail(AcpFailureKind.PROCESS_EXITED, "exit=" + code);
        }
        Consumer<Integer> cb = exitCallback;
        if (cb != null) {
            try {
                cb.accept(code);
            } catch (Exception e) {
                log.warn("[ACP] 进程退出回调异常: {}", e.getMessage());
            }
        }
    }

    // ==================== 写 ====================

    /** 发请求：id 由本连接分配；超时由 acp-client-timer 兜（不阻塞调用线程） */
    public CompletableFuture<JsonNode> sendRequest(String method, JsonNode params, int timeoutSec) {
        long id = pending.nextId();
        CompletableFuture<JsonNode> future = pending.register(id);
        ObjectNode idNode = AcpCodec.mapper().createObjectNode();
        JsonRpcMessage msg = AcpCodec.request(AcpCodec.mapper().getNodeFactory().numberNode(id), method, params);
        if (timeoutSec > 0) {
            executors.timer().schedule(() -> pending.timeout(id), timeoutSec, TimeUnit.SECONDS);
        }
        writeAsync(AcpCodec.encode(msg));
        return future;
    }

    public void sendNotification(String method, JsonNode params) {
        writeAsync(AcpCodec.encode(AcpCodec.notification(method, params)));
    }

    /** 回复一条反向请求（result） */
    public void sendResult(JsonRpcMessage request, JsonNode result) {
        writeAsync(AcpCodec.encode(AcpCodec.response(request.id(), result)));
    }

    /** 回复一条反向请求（error） */
    public void sendError(JsonRpcMessage request, int code, String message) {
        writeAsync(AcpCodec.encode(AcpCodec.errorResponse(request.id(),
                com.example.agentdeepseek.ops.acp.protocol.AcpErrorCodes.err(code, message))));
    }

    private void writeAsync(String line) {
        try {
            executors.writer().submit(() -> writeLine(line));
        } catch (Exception e) {
            log.warn("[ACP] 写队列已满/已关闭，丢弃一帧: id={}, err={}", config.getId(), e.getMessage());
        }
    }

    private void writeLine(String line) {
        Process p = process;
        if (p == null) {
            return;
        }
        synchronized (writeLock) {
            try {
                OutputStream out = p.getOutputStream();
                out.write((line + "\n").getBytes(StandardCharsets.UTF_8));
                out.flush();
            } catch (IOException e) {
                log.warn("[ACP] 写子进程 stdin 失败: id={}, err={}", config.getId(), e.getMessage());
            }
        }
    }

    /** 等待一次调用（带超时的阻塞封装；只在非读线程里用 —— 例如握手 / 建会话） */
    public static JsonNode await(CompletableFuture<JsonNode> future, int timeoutSec) throws Exception {
        try {
            return future.get(Math.max(1, timeoutSec), TimeUnit.SECONDS);
        } catch (TimeoutException e) {
            throw new IOException("等待外部 Agent 响应超时（" + timeoutSec + "s）");
        }
    }

    /** 便于日志：写队列积压 */
    public int pendingCount() {
        return pending.size();
    }

    /** 空对象参数（无参请求用） */
    public static ObjectNode emptyParams() {
        return AcpCodec.mapper().createObjectNode();
    }

    static Duration timeoutOf(int sec) {
        return Duration.ofSeconds(Math.max(1, sec));
    }
}
