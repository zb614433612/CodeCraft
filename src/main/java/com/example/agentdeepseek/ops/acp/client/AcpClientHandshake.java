package com.example.agentdeepseek.ops.acp.client;

import com.example.agentdeepseek.ops.acp.model.entity.AcpAgentConfig;
import com.example.agentdeepseek.ops.acp.protocol.AcpCodec;
import com.example.agentdeepseek.ops.acp.protocol.AcpMethods;
import com.example.agentdeepseek.ops.acp.protocol.AcpProtocolVersion;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.io.IOException;

/**
 * 方向 B 的握手：{@code initialize} → {@code session/new}。
 *
 * <p><b>失败分类的唯一产出方</b>（P-11）：真实连接与「测试连接」共用 {@link #classify(Throwable)}，
 * 不存在第二套分类代码。</p>
 */
public final class AcpClientHandshake {

    private AcpClientHandshake() {
    }

    /** 握手结果：外部 agent 的 sessionId + 其自报名称（展示用） */
    public record HandshakeResult(String sessionId, String agentName) {
    }

    /**
     * 走完握手（阻塞等待，仅供非读线程调用：连接线程 / 试连接）。
     *
     * @throws IOException 握手失败（由 {@link #classify(Throwable)} 归类）
     */
    public static HandshakeResult connect(AcpConnection conn, AcpAgentConfig cfg) throws IOException {
        int timeout = cfg.getConnectTimeoutSec() == null ? 30 : cfg.getConnectTimeoutSec();
        String cwd = cfg.getWorkDir();

        ObjectNode init = AcpCodec.mapper().createObjectNode();
        init.put("protocolVersion", AcpProtocolVersion.CURRENT);
        ObjectNode caps = AcpCodec.mapper().createObjectNode();
        ObjectNode fs = AcpCodec.mapper().createObjectNode();
        fs.put("readTextFile", true);
        fs.put("writeTextFile", true);
        caps.set("fs", fs);
        caps.put("terminal", true);
        init.set("clientCapabilities", caps);
        ObjectNode info = AcpCodec.mapper().createObjectNode();
        info.put("name", "CodeCraft");
        info.put("version", "5.1.5");
        init.set("clientInfo", info);

        JsonNode initResult = awaitOrThrow(conn, AcpMethods.INITIALIZE, init, timeout);
        int version = initResult.path("protocolVersion").asInt(0);
        if (version != AcpProtocolVersion.CURRENT) {
            throw new IOException("外部 Agent 协议版本不支持：" + version
                    + "（本端要求 " + AcpProtocolVersion.CURRENT + "）");
        }

        ObjectNode session = AcpCodec.mapper().createObjectNode();
        session.put("cwd", cwd);
        session.set("mcpServers", AcpCodec.mapper().createArrayNode());
        JsonNode sessionResult = awaitOrThrow(conn, AcpMethods.SESSION_NEW, session, timeout);
        String sessionId = sessionResult.path("sessionId").asText("");
        if (sessionId.isEmpty()) {
            throw new IOException("session/new 未返回 sessionId");
        }
        String agentName = initResult.path("agentInfo").path("name").asText("");
        return new HandshakeResult(sessionId, agentName);
    }

    private static JsonNode awaitOrThrow(AcpConnection conn, String method, JsonNode params, int timeoutSec)
            throws IOException {
        try {
            return AcpConnection.await(conn.sendRequest(method, params, timeoutSec), timeoutSec);
        } catch (IOException e) {
            throw e;
        } catch (Exception e) {
            throw new IOException(method + " 失败：" + (e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage()), e);
        }
    }

    /**
     * 把异常归类成 6 类固定失败原因（唯一映射）。
     */
    public static AcpFailureKind classify(Throwable error) {
        if (error == null) {
            return AcpFailureKind.OTHER;
        }
        String msg = error.getMessage() == null ? "" : error.getMessage();
        String lower = msg.toLowerCase();
        if (lower.contains("cannot run program") || lower.contains("no such file")
                || msg.contains("启动命令为空") || msg.contains("找不到")) {
            return AcpFailureKind.COMMAND_NOT_FOUND;
        }
        if (msg.contains("工作目录")) {
            return AcpFailureKind.WORKDIR_INVALID;
        }
        if (msg.contains("超时") || lower.contains("timeout")) {
            return AcpFailureKind.CONNECT_TIMEOUT;
        }
        if (msg.contains("exit=") || msg.contains("子进程")) {
            return AcpFailureKind.PROCESS_EXITED;
        }
        if (msg.contains("非法帧") || msg.contains("响应格式")) {
            return AcpFailureKind.INVALID_OUTPUT;
        }
        return AcpFailureKind.OTHER;
    }
}
