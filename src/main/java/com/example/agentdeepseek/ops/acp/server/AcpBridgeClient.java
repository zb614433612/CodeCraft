package com.example.agentdeepseek.ops.acp.server;

import com.example.agentdeepseek.ops.acp.protocol.AcpCodec;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.function.Consumer;

/**
 * 桥进程 ↔ 桌面端后端（{@code 127.0.0.1:<port>}）的回环 HTTP 客户端。
 *
 * <p>只用 JDK 自带的 {@code java.net.http.HttpClient} 与手写 SSE 行解析 —— 桥进程不启容器，
 * 不能引任何 web 框架。不落任何业务库。</p>
 */
public final class AcpBridgeClient {

    /** 握手 token 请求头（与后端 AcpBridgeAuthFilter 约定） */
    public static final String TOKEN_HEADER = "X-Acp-Bridge-Token";

    private static final Duration CONNECT_TIMEOUT = Duration.ofSeconds(5);

    private final String baseUrl;
    private final HttpClient http;
    private volatile String token;

    public AcpBridgeClient(String baseUrl) {
        this.baseUrl = baseUrl.endsWith("/") ? baseUrl.substring(0, baseUrl.length() - 1) : baseUrl;
        this.http = HttpClient.newBuilder().connectTimeout(CONNECT_TIMEOUT).build();
    }

    /** C-0 响应（桥进程所需限额 / 超时全部来自这里，不读配置文件） */
    public record HandshakeInfo(boolean enabled, int protocolVersion, String token,
                                int maxActiveSessions, int permissionTimeoutSec,
                                int heartbeatTimeoutSec, Long agentConfigId) {
    }

    /** C-1 响应 */
    public record SessionInfo(String sessionKey, long conversationId) {
    }

    // ==================== C-0 握手 ====================

    public HandshakeInfo handshake() throws IOException {
        HttpResponse<String> resp = send("POST", "/api/acp/bridge/handshake", null, "");
        JsonNode root = requireOk(resp, "handshake");
        JsonNode d = data(root);
        return new HandshakeInfo(
                d.path("enabled").asBoolean(false),
                d.path("protocolVersion").asInt(0),
                d.path("token").asText(""),
                d.path("maxActiveSessions").asInt(AcpServerSessionRegistry.DEFAULT_MAX),
                d.path("permissionTimeoutSec").asInt(120),
                d.path("heartbeatTimeoutSec").asInt(30),
                d.hasNonNull("agentConfigId") ? d.path("agentConfigId").asLong() : null);
    }

    // ==================== C-1 建会话 ====================

    public SessionInfo createSession(String cwd, String clientName, String clientVersion,
                                     String protocolVersion) throws IOException {
        ObjectNode body = AcpCodec.mapper().createObjectNode();
        body.put("cwd", cwd);
        body.put("clientName", clientName);
        body.put("clientVersion", clientVersion);
        body.put("protocolVersion", protocolVersion);
        HttpResponse<String> resp = send("POST", "/api/acp/bridge/session", token, body.toString());
        JsonNode d = data(requireOk(resp, "session"));
        String key = d.path("sessionKey").asText("");
        long convId = d.path("conversationId").asLong(0L);
        if (key.isEmpty() || convId <= 0) {
            throw new IOException("后端建会话响应缺少 sessionKey / conversationId");
        }
        return new SessionInfo(key, convId);
    }

    // ==================== C-2 一轮 prompt（读 SSE） ====================

    /**
     * 发起一轮 prompt 并<b>阻塞读取</b> SSE 直到流结束（调用方在专用线程里跑）。
     *
     * @param onEvent 每个 SSE 帧（{@code data:} 后的 JSON）回调
     */
    public void promptStream(String sessionKey, String text, Consumer<JsonNode> onEvent) throws IOException {
        ObjectNode body = AcpCodec.mapper().createObjectNode();
        body.put("text", text);
        HttpRequest req = HttpRequest.newBuilder(URI.create(baseUrl + "/api/acp/bridge/session/"
                        + urlEncode(sessionKey) + "/prompt"))
                .timeout(Duration.ofHours(2))
                .header("Content-Type", "application/json")
                .header("Accept", "text/event-stream")
                .header(TOKEN_HEADER, token == null ? "" : token)
                .POST(HttpRequest.BodyPublishers.ofString(body.toString(), StandardCharsets.UTF_8))
                .build();
        HttpResponse<InputStream> resp;
        try {
            resp = http.send(req, HttpResponse.BodyHandlers.ofInputStream());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IOException("prompt 请求被中断", e);
        }
        if (resp.statusCode() / 100 != 2) {
            String err = new String(resp.body().readAllBytes(), StandardCharsets.UTF_8);
            throw new IOException(readableError(resp.statusCode(), err));
        }
        try (BufferedReader in = new BufferedReader(
                new InputStreamReader(resp.body(), StandardCharsets.UTF_8))) {
            String line;
            StringBuilder data = new StringBuilder();
            while ((line = in.readLine()) != null) {
                if (line.startsWith("data:")) {
                    data.append(line.substring(5).trim());
                } else if (line.isEmpty() && data.length() > 0) {
                    emitFrame(data.toString(), onEvent);
                    data.setLength(0);
                }
            }
            if (data.length() > 0) {
                emitFrame(data.toString(), onEvent);
            }
        }
    }

    private static void emitFrame(String raw, Consumer<JsonNode> onEvent) {
        if (raw == null || raw.isEmpty() || "[DONE]".equals(raw)) {
            return;
        }
        try {
            onEvent.accept(AcpCodec.mapper().readTree(raw));
        } catch (Exception e) {
            // 非 JSON 的帧（心跳 / 注释）直接忽略，不影响流
        }
    }

    // ==================== C-3 权限回答 ====================

    /**
     * 回答一次 ACP 权限请求。
     *
     * <p><b>只允许 approve / reject</b>：ACP 侧不存在「始终允许」，{@code approve_all} 会打开
     * 会话级免检（拆掉「越界必确认」），所以这里连发送入口都不提供第三个值。</p>
     */
    public boolean answerPermission(String uuid, boolean approve) throws IOException {
        ObjectNode body = AcpCodec.mapper().createObjectNode();
        body.put("action", approve ? "approve" : "reject");
        body.put("answer", approve ? "允许一次" : "拒绝");
        HttpResponse<String> resp = send("POST", "/api/acp/bridge/permission/" + urlEncode(uuid) + "/answer",
                token, body.toString());
        JsonNode d = data(requireOk(resp, "permission answer"));
        return d.path("success").asBoolean(true);
    }

    // ==================== C-4 / C-5 ====================

    public void cancel(String sessionKey) throws IOException {
        send("POST", "/api/acp/bridge/session/" + urlEncode(sessionKey) + "/cancel", token, "");
    }

    public void closeSession(String sessionKey, String resultStatus, String resultReason,
                             int messageCount, int toolCallCount) throws IOException {
        ObjectNode body = AcpCodec.mapper().createObjectNode();
        body.put("resultStatus", resultStatus);
        body.put("resultReason", resultReason);
        body.put("messageCount", messageCount);
        body.put("toolCallCount", toolCallCount);
        send("DELETE", "/api/acp/bridge/session/" + urlEncode(sessionKey), token, body.toString());
    }

    // ==================== 内部 ====================

    private HttpResponse<String> send(String method, String path, String tokenValue, String body)
            throws IOException {
        HttpRequest.Builder b = HttpRequest.newBuilder(URI.create(baseUrl + path))
                .timeout(Duration.ofSeconds(30))
                .header("Content-Type", "application/json");
        if (tokenValue != null && !tokenValue.isEmpty()) {
            b.header(TOKEN_HEADER, tokenValue);
        }
        if ("GET".equals(method)) {
            b.GET();
        } else if ("DELETE".equals(method)) {
            b.method("DELETE", HttpRequest.BodyPublishers.ofString(body == null ? "" : body, StandardCharsets.UTF_8));
        } else {
            b.POST(HttpRequest.BodyPublishers.ofString(body == null ? "" : body, StandardCharsets.UTF_8));
        }
        try {
            return http.send(b.build(), HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IOException("回环请求被中断: " + path, e);
        }
    }

    private JsonNode requireOk(HttpResponse<String> resp, String what) throws IOException {
        if (resp.statusCode() / 100 != 2) {
            throw new IOException(readableError(resp.statusCode(), resp.body()));
        }
        try {
            return AcpCodec.mapper().readTree(resp.body());
        } catch (Exception e) {
            throw new IOException("后端 " + what + " 响应不是合法 JSON");
        }
    }

    /** 后端统一用 ApiResponse 包裹：数据在 data 成员里；没有 data 时退化为整棵树 */
    private static JsonNode data(JsonNode root) {
        if (root != null && root.has("data") && !root.get("data").isNull()) {
            return root.get("data");
        }
        return root == null ? AcpCodec.mapper().createObjectNode() : root;
    }

    private static String readableError(int status, String body) {
        String msg = body == null ? "" : body;
        if (msg.length() > 300) {
            msg = msg.substring(0, 300);
        }
        return "后端返回 HTTP " + status + "：" + msg;
    }

    private static String urlEncode(String s) {
        return java.net.URLEncoder.encode(s == null ? "" : s, StandardCharsets.UTF_8);
    }

    /** 握手成功后由 AcpBridgeMain 写入；之后所有请求自动带上 */
    public void setToken(String token) {
        this.token = token;
    }
}
