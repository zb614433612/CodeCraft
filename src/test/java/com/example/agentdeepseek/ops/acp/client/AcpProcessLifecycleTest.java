package com.example.agentdeepseek.ops.acp.client;

import com.example.agentdeepseek.ops.acp.AcpProperties;
import com.example.agentdeepseek.ops.acp.model.entity.AcpAgentConfig;
import com.example.agentdeepseek.ops.acp.protocol.JsonRpcMessage;
import com.example.agentdeepseek.ops.acp.support.AcpAgentConfigCodec;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 方向 B 的进程生命周期（2026-12-17 二期 F-76）：用 {@code src/test/resources/acp/mock-agent.cjs}
 * 真起子进程，覆盖「正常握手+提示」「启动即退出」「非法输出」「命令不存在」「握手超时」。
 *
 * <p>类整体必须 < 60s：握手超时用 2s 的小超时。</p>
 */
class AcpProcessLifecycleTest {

    private static final String MOCK_AGENT = Paths.get("src", "test", "resources", "acp", "mock-agent.cjs")
            .toAbsolutePath().toString();

    private AcpClientExecutors executors;
    private String workDir;

    @BeforeEach
    void setUp() throws Exception {
        AcpProperties props = new AcpProperties();
        props.setClientIoThreads(2);
        props.setClientWriteQueue(64);
        executors = new AcpClientExecutors(props);
        workDir = System.getProperty("java.io.tmpdir");
    }

    @AfterEach
    void tearDown() {
        executors.shutdown();
    }

    private AcpAgentConfig config(String command, String... extraArgs) {
        AcpAgentConfig cfg = new AcpAgentConfig();
        cfg.setId(1L);
        cfg.setName("mock-agent");
        cfg.setCommand(command);
        cfg.setArgs(AcpAgentConfigCodec.toJsonArray(List.of(extraArgs)));
        cfg.setWorkDir(workDir);
        cfg.setConnectTimeoutSec(2);
        cfg.setTaskTimeoutSec(30);
        cfg.setPermissionLevel("MANUAL");
        cfg.setEnabled(true);
        return cfg;
    }

    private AcpAgentConfig mockAgent(String mode) {
        return config("node", MOCK_AGENT, "--mode=" + mode);
    }

    @Test
    @DisplayName("正常链路：拉起 → initialize → session/new → session/prompt，并收到 session/update")
    void normalLifecycle() throws Exception {
        AcpAgentConfig cfg = mockAgent("normal");
        AcpConnection conn = new AcpConnection(cfg, executors);

        List<JsonRpcMessage> notifications = new CopyOnWriteArrayList<>();
        CountDownLatch updateLatch = new CountDownLatch(1);
        conn.setNotificationHandler(msg -> {
            notifications.add(msg);
            updateLatch.countDown();
        });
        conn.start();
        AcpClientHandshake.HandshakeResult hs = AcpClientHandshake.connect(conn, cfg);
        assertEquals("mock-sess-1", hs.sessionId());
        assertEquals(AcpConnectionState.CONNECTING, conn.state(), "握手完成后由管理器转 CONNECTED（本测试直连，仍为 CONNECTING）");

        com.fasterxml.jackson.databind.node.ObjectNode params = com.example.agentdeepseek.ops.acp.protocol.AcpCodec
                .mapper().createObjectNode();
        params.put("sessionId", hs.sessionId());
        com.fasterxml.jackson.databind.JsonNode result = AcpConnection.await(
                conn.sendRequest("session/prompt", params, 5), 5);
        assertEquals("end_turn", result.path("stopReason").asText());
        assertTrue(updateLatch.await(3, TimeUnit.SECONDS), "应收到至少一条 session/update");
        assertTrue(notifications.size() >= 2, "mock agent 会发文本增量 + 工具事件");

        Long pid = conn.pid();
        conn.close();
        assertNotNull(pid);
        assertTrue(ProcessHandle.of(pid).isEmpty() || !ProcessHandle.of(pid).get().isAlive(),
                "关闭后子进程不得残留（AC6）");
    }

    @Test
    @DisplayName("启动即退出 / 非法输出 / 命令不存在：各自归到 6 类失败原因")
    void failureClassified() {
        AcpAgentConfig exitCfg = mockAgent("exit-now");
        Exception exitErr = connectExpectingFailure(exitCfg);
        assertEquals(AcpFailureKind.PROCESS_EXITED, AcpClientHandshake.classify(exitErr),
                "启动即退出 → PROCESS_EXITED");

        AcpAgentConfig badCfg = mockAgent("bad-output");
        Exception badErr = connectExpectingFailure(badCfg);
        assertEquals(AcpFailureKind.INVALID_OUTPUT, AcpClientHandshake.classify(badErr),
                "非法输出 → INVALID_OUTPUT");

        AcpAgentConfig missing = config("definitely-not-a-real-command-xyz");
        Exception missErr = connectExpectingFailure(missing);
        assertEquals(AcpFailureKind.COMMAND_NOT_FOUND, AcpClientHandshake.classify(missErr),
                "命令不存在 → COMMAND_NOT_FOUND");
    }

    @Test
    @DisplayName("握手超时：不回复 initialize 的外部 agent 在 connectTimeoutSec 后失败（CONNECT_TIMEOUT）")
    void handshakeTimeout() {
        AcpAgentConfig cfg = mockAgent("no-handshake");
        long start = System.currentTimeMillis();
        Exception err = connectExpectingFailure(cfg);
        long elapsed = System.currentTimeMillis() - start;
        assertEquals(AcpFailureKind.CONNECT_TIMEOUT, AcpClientHandshake.classify(err), "握手超时 → CONNECT_TIMEOUT");
        assertTrue(elapsed < 20_000, "应在超时附近结束（实测 " + elapsed + "ms）");
    }

    @Test
    @DisplayName("工作目录不存在 → WORKDIR_INVALID")
    void invalidWorkDir() {
        AcpAgentConfig cfg = mockAgent("normal");
        cfg.setWorkDir(Paths.get(workDir, "definitely-not-exists-" + System.nanoTime()).toString());
        Exception err = connectExpectingFailure(cfg);
        assertEquals(AcpFailureKind.WORKDIR_INVALID, AcpClientHandshake.classify(err));
    }

    /** 起连接并走握手；失败时返回异常（成功则视为断言失败） */
    private Exception connectExpectingFailure(AcpAgentConfig cfg) {
        AcpConnection conn = new AcpConnection(cfg, executors);
        try {
            conn.start();
            AcpClientHandshake.connect(conn, cfg);
            return new IllegalStateException("预期失败但握手成功了");
        } catch (Exception e) {
            return e;
        } finally {
            try {
                conn.close();
            } catch (Exception ignored) {
                // 清理失败不影响断言
            }
        }
    }
}
