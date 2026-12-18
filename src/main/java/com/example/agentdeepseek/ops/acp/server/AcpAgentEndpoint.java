package com.example.agentdeepseek.ops.acp.server;

import com.example.agentdeepseek.ops.acp.protocol.AcpCodec;
import com.example.agentdeepseek.ops.acp.protocol.AcpErrorCodes;
import com.example.agentdeepseek.ops.acp.protocol.AcpMethods;
import com.example.agentdeepseek.ops.acp.protocol.AcpProtocolVersion;
import com.example.agentdeepseek.ops.acp.protocol.AcpRedactor;
import com.example.agentdeepseek.ops.acp.protocol.JsonRpcMessage;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.io.PrintWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.UUID;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * 桥进程的 ACP 端点：stdin 读循环 → 方法分发 → stdout 单写者。
 *
 * <p>只实现 4 个入口方法：{@code initialize} / {@code session/new} / {@code session/prompt} /
 * {@code session/cancel}（+ 未知方法 → {@code -32601}）。<b>不使用客户端能力</b>：从不发
 * {@code fs/*} 与 {@code terminal/*} 请求（方向 A 的 agentCapabilities 只声明 promptCapabilities）。</p>
 *
 * <p>线程：{@code acp-bridge-stdin}（调用方 main 线程）、{@code acp-bridge-sse}（每会话 1 个，
 * 定长 = 会话上限）、{@code acp-bridge-answer}（1 个）、{@code acp-bridge-timer}（1 个）。
 * 全部有名字；除 stdin 外全部有界。</p>
 */
public final class AcpAgentEndpoint {

    /** 桥进程日志前缀（stderr；stdout 只写协议帧） */
    private static final String LOG = "[acp-bridge] ";

    private final AcpBridgeClient client;
    private final AcpBridgeClient.HandshakeInfo handshake;
    private final AcpServerSessionRegistry registry;
    private final AcpServerEventTranslator translator = new AcpServerEventTranslator();

    private final BufferedReader in;
    private final PrintWriter out;

    private final ThreadPoolExecutor ssePool;
    private final AcpServerPermissionBridge permissionBridge;

    private volatile boolean initialized = false;
    private volatile boolean closed = false;
    private String clientName = "";
    private String clientVersion = "";

    public AcpAgentEndpoint(AcpBridgeClient client, AcpBridgeClient.HandshakeInfo handshake) {
        this.client = client;
        this.handshake = handshake;
        this.registry = new AcpServerSessionRegistry(handshake.maxActiveSessions());
        this.in = new BufferedReader(new InputStreamReader(System.in, StandardCharsets.UTF_8));
        this.out = new PrintWriter(new OutputStreamWriter(System.out, StandardCharsets.UTF_8), false);
        int poolSize = Math.max(1, handshake.maxActiveSessions());
        this.ssePool = new ThreadPoolExecutor(poolSize, poolSize, 0L, TimeUnit.MILLISECONDS,
                new LinkedBlockingQueue<>(), named("acp-bridge-sse"), new ThreadPoolExecutor.AbortPolicy());
        this.permissionBridge = new AcpServerPermissionBridge(client, translator, this::send,
                handshake.permissionTimeoutSec());
    }

    private static ThreadFactory named(String prefix) {
        AtomicInteger seq = new AtomicInteger();
        return r -> {
            Thread t = new Thread(r, prefix + "-" + seq.incrementAndGet());
            t.setDaemon(true);
            return t;
        };
    }

    public AcpServerSessionRegistry registry() {
        return registry;
    }

    // ==================== 主循环 ====================

    /** 阻塞读 stdin 直到 EOF（客户端关闭 / 进程被杀）。 */
    public void serve() {
        try {
            String line;
            while (!closed && (line = in.readLine()) != null) {
                AcpCodec.DecodeResult decoded = AcpCodec.decodeLine(line);
                if (decoded.blank()) {
                    continue;
                }
                if (decoded.error() != null) {
                    logErr("非法报文: " + decoded.error().message()
                            + " | 原文: " + AcpRedactor.clip(line, AcpRedactor.FRAME_CLIP));
                    send(AcpCodec.errorResponse(null, decoded.error()));
                    continue;
                }
                dispatch(decoded.message());
            }
        } catch (IOException e) {
            logErr("读取 stdin 失败: " + e.getMessage());
        } finally {
            shutdown();
        }
    }

    private void dispatch(JsonRpcMessage msg) {
        try {
            JsonRpcMessage.Kind kind = msg.kind();
            if (kind == JsonRpcMessage.Kind.RESPONSE) {
                permissionBridge.onResponse(msg);
                return;
            }
            if (kind == JsonRpcMessage.Kind.NOTIFICATION) {
                if (AcpMethods.SESSION_CANCEL.equals(msg.method())) {
                    handleCancel(msg.params());
                }
                return;   // 通知一律不回包
            }
            handleRequest(msg);
        } catch (Exception e) {
            logErr("处理报文异常: " + e.getMessage());
            if (msg.kind() == JsonRpcMessage.Kind.REQUEST && msg.id() != null) {
                send(AcpCodec.errorResponse(msg.id(),
                        AcpErrorCodes.err(AcpErrorCodes.INTERNAL_ERROR, "内部错误: " + e.getMessage())));
            }
        }
    }

    private void handleRequest(JsonRpcMessage msg) {
        String method = msg.method() == null ? "" : msg.method();
        JsonNode params = msg.params() == null ? AcpCodec.mapper().createObjectNode() : msg.params();
        switch (method) {
            case AcpMethods.INITIALIZE -> handleInitialize(msg.id(), params);
            case AcpMethods.SESSION_NEW -> handleSessionNew(msg.id(), params);
            case AcpMethods.SESSION_PROMPT -> handleSessionPrompt(msg.id(), params);
            // authenticate / session/load / session/set_mode / 其它：能力未声明，一律 -32601
            default -> send(AcpCodec.errorResponse(msg.id(),
                    AcpErrorCodes.err(AcpErrorCodes.METHOD_NOT_FOUND, "Method not found: " + method)));
        }
    }

    // ==================== initialize ====================

    private void handleInitialize(JsonNode id, JsonNode params) {
        int version = params.path("protocolVersion").asInt(-1);
        if (!AcpProtocolVersion.supports(version)) {
            logErr("协议版本不支持: " + version);
            send(AcpCodec.errorResponse(id,
                    AcpErrorCodes.err(AcpErrorCodes.INVALID_PARAMS, AcpErrorCodes.versionUnsupportedText())));
            return;
        }
        JsonNode info = params.path("clientInfo");
        clientName = info.path("name").asText("");
        clientVersion = info.path("version").asText("");

        ObjectNode result = AcpCodec.mapper().createObjectNode();
        result.put("protocolVersion", AcpProtocolVersion.CURRENT);
        ObjectNode caps = AcpCodec.mapper().createObjectNode();
        // 只声明 promptCapabilities：不声明 loadSession，也从不使用客户端 fs/terminal 能力
        caps.set("promptCapabilities", AcpCodec.mapper().createObjectNode());
        result.set("agentCapabilities", caps);
        result.set("authMethods", AcpCodec.mapper().createArrayNode());
        initialized = true;
        send(AcpCodec.response(id, result));
        logErr("initialize 完成: client=" + clientName + "/" + clientVersion
                + ", protocolVersion=" + AcpProtocolVersion.CURRENT);
    }

    // ==================== session/new ====================

    private void handleSessionNew(JsonNode id, JsonNode params) {
        if (!initialized) {
            send(AcpCodec.errorResponse(id,
                    AcpErrorCodes.err(AcpErrorCodes.INVALID_REQUEST, "initialize 尚未完成")));
            return;
        }
        String cwd = params.path("cwd").asText("");
        String cwdError = validateCwd(cwd);
        if (cwdError != null) {
            send(AcpCodec.errorResponse(id,
                    AcpErrorCodes.err(AcpErrorCodes.INVALID_PARAMS, cwdError)));
            return;
        }
        // 先在后端建内部会话（拿 sessionKey 与 conversationId）
        AcpBridgeClient.SessionInfo info;
        try {
            info = client.createSession(cwd, clientName, clientVersion, String.valueOf(AcpProtocolVersion.CURRENT));
        } catch (IOException e) {
            logErr("建会话失败: " + e.getMessage());
            send(AcpCodec.errorResponse(id,
                    AcpErrorCodes.err(AcpErrorCodes.INTERNAL_ERROR, "无法建立 ACP 会话: " + e.getMessage())));
            return;
        }
        AcpServerSession session = registry.tryOpen(info.sessionKey(), info.conversationId(), cwd);
        if (session == null) {
            // 名额已满（RA-7）：把后端刚建好的会话立刻落地终态，避免留下孤儿 RUNNING 记录
            try {
                client.closeSession(info.sessionKey(), "FAILED",
                        AcpErrorCodes.sessionLimitText(registry.max()), 0, 0);
            } catch (IOException e) {
                logErr("回滚超限会话失败: " + e.getMessage());
            }
            send(AcpCodec.errorResponse(id,
                    AcpErrorCodes.err(AcpErrorCodes.SESSION_LIMIT,
                            AcpErrorCodes.sessionLimitText(registry.max()))));
            return;
        }
        ObjectNode result = AcpCodec.mapper().createObjectNode();
        result.put("sessionId", session.sessionKey());
        send(AcpCodec.response(id, result));
        logErr("session/new: sessionId=" + session.sessionKey() + ", cwd=" + cwd
                + ", active=" + registry.activeCount() + "/" + registry.max());
    }

    private static String validateCwd(String cwd) {
        if (cwd == null || cwd.isBlank()) {
            return "会话工作目录 cwd 不能为空";
        }
        try {
            Path p = Path.of(cwd);
            if (!p.isAbsolute()) {
                return "会话工作目录必须是绝对路径：" + cwd;
            }
            if (!Files.isDirectory(p)) {
                return "会话工作目录不存在或不是目录：" + cwd;
            }
            return null;
        } catch (Exception e) {
            return "会话工作目录非法：" + cwd;
        }
    }

    // ==================== session/prompt ====================

    private void handleSessionPrompt(JsonNode id, JsonNode params) {
        String sessionId = params.path("sessionId").asText("");
        AcpServerSession session = registry.get(sessionId);
        if (session == null || session.isClosed()) {
            send(AcpCodec.errorResponse(id,
                    AcpErrorCodes.err(AcpErrorCodes.SESSION_NOT_FOUND, AcpErrorCodes.TEXT_SESSION_NOT_FOUND)));
            return;
        }
        String text = extractPromptText(params.path("prompt"));
        if (text.isBlank()) {
            send(AcpCodec.errorResponse(id,
                    AcpErrorCodes.err(AcpErrorCodes.INVALID_PARAMS, "提示内容为空")));
            return;
        }
        if (!session.tryStartTurn()) {
            send(AcpCodec.errorResponse(id,
                    AcpErrorCodes.err(AcpErrorCodes.SESSION_BUSY, AcpErrorCodes.TEXT_SESSION_BUSY)));
            return;
        }
        try {
            ssePool.submit(() -> runPrompt(session, text, id));
        } catch (Exception e) {
            session.finishTurn();
            send(AcpCodec.errorResponse(id,
                    AcpErrorCodes.err(AcpErrorCodes.INTERNAL_ERROR, "无法受理本轮请求: " + e.getMessage())));
        }
    }

    private static String extractPromptText(JsonNode prompt) {
        if (prompt == null || !prompt.isArray()) {
            return "";
        }
        StringBuilder sb = new StringBuilder();
        for (JsonNode block : prompt) {
            if (block != null && "text".equals(block.path("type").asText())) {
                sb.append(block.path("text").asText(""));
            }
        }
        return sb.toString().trim();
    }

    /** 在 {@code acp-bridge-sse} 线程里跑一轮：读后端 SSE → 翻译 → 写回客户端 */
    private void runPrompt(AcpServerSession session, String text, JsonNode requestId) {
        boolean turnFinished = false;
        try {
            session.addMessage();
            client.promptStream(session.sessionKey(), text, ev -> onBackendEvent(session, ev));
            session.addMessage();
            ObjectNode result = AcpCodec.mapper().createObjectNode();
            result.put("stopReason", AcpMethods.STOP_END_TURN);
            send(AcpCodec.response(requestId, result));
            turnFinished = true;
        } catch (Exception e) {
            logErr("本轮失败: session=" + session.sessionKey() + ", err=" + e.getMessage());
            send(AcpCodec.errorResponse(requestId,
                    AcpErrorCodes.err(AcpErrorCodes.INTERNAL_ERROR, "本轮执行失败: " + e.getMessage())));
        } finally {
            session.finishTurn();
            // 无论成功失败都把终态回写后端（C-5），免得记录停在 RUNNING
            try {
                client.closeSession(session.sessionKey(),
                        turnFinished ? "COMPLETED" : "FAILED",
                        turnFinished ? "" : "一轮执行失败或客户端提前关闭",
                        session.messageCount(), session.toolCallCount());
            } catch (IOException e) {
                logErr("回写会话终态失败: " + e.getMessage());
            }
            registry.close(session.sessionKey());
        }
    }

    /** 后端 SSE 事件 → 客户端。权限类事件发 {@code session/request_permission}，其余发 {@code session/update} */
    private void onBackendEvent(AcpServerSession session, JsonNode ev) {
        AcpServerEventTranslator.PermissionAsk ask = translator.extractPermission(ev);
        if (ask != null) {
            permissionBridge.ask(session.sessionKey(), ask, "tool-" + Math.max(1, session.toolCallCount()));
            return;
        }
        for (JsonRpcMessage notification : translator.toUpdates(session.sessionKey(), ev, session)) {
            send(notification);
        }
    }

    // ==================== session/cancel ====================

    private void handleCancel(JsonNode params) {
        String sessionId = params == null ? "" : params.path("sessionId").asText("");
        AcpServerSession session = registry.get(sessionId);
        if (session == null) {
            return;
        }
        try {
            client.cancel(sessionId);
        } catch (IOException e) {
            logErr("转发取消失败: " + e.getMessage());
        }
        // 挂起的权限问答按「拒绝」收尾（RA-5 / RA-6：立即停本轮、无后台动作）
        permissionBridge.rejectAllPending();
        session.finishTurn();
    }

    // ==================== 写 ====================

    /** 唯一写者：synchronized 保证一帧不撕裂；一帧一行 {@code \n} 并立即 flush */
    public synchronized void send(JsonRpcMessage msg) {
        if (msg == null) {
            return;
        }
        try {
            out.print(AcpCodec.encode(msg));
            out.print('\n');
            out.flush();
        } catch (Exception e) {
            logErr("写 stdout 失败: " + e.getMessage());
        }
    }

    private void sendJson(JsonNode node) {
        if (node == null) {
            return;
        }
        try {
            synchronized (this) {
                out.print(AcpCodec.mapper().writeValueAsString(node));
                out.print('\n');
                out.flush();
            }
        } catch (Exception e) {
            logErr("写 stdout 失败: " + e.getMessage());
        }
    }

    /** 进程退出 / stdin EOF：关掉全部会话（后端记录落终态）、停掉线程池 */
    public void shutdown() {
        if (closed) {
            return;
        }
        closed = true;
        permissionBridge.rejectAllPending();
        for (String key : registry.sessionsSnapshot()) {
            try {
                client.closeSession(key, "DISCONNECTED", "客户端已断开连接",
                        0, 0);
            } catch (IOException e) {
                logErr("断开时回写终态失败: " + e.getMessage());
            }
        }
        registry.closeAll();
        ssePool.shutdownNow();
        permissionBridge.shutdown();
        logErr("桥进程已退出");
    }

    private static void logErr(String msg) {
        System.err.println(LOG + msg);
    }
}
