package com.example.agentdeepseek.ops.acp.client;

import com.example.agentdeepseek.agent.model.dto.DelegateProgressEvent;
import com.example.agentdeepseek.agent.service.SubAgentProgressService;
import com.example.agentdeepseek.ops.acp.AcpProperties;
import com.example.agentdeepseek.ops.acp.model.entity.AcpAgentConfig;
import com.example.agentdeepseek.ops.acp.protocol.AcpCodec;
import com.example.agentdeepseek.ops.acp.protocol.JsonRpcMessage;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * BUG-07：外部 ACP 任务的**文本增量不得被节流丢弃**（2026-12-17，真适配器 prompt 级验证暴露）。
 *
 * <p>现场：真 `claude-agent-acp` 在 1 秒内连发 `agent_message_chunk`，而 {@code AcpClientSession}
 * 原先把节流窗口内的文本直接 `return` → 累计文本只剩第一段（实测只收到 ``P''）。现在窗口内先攒，
 * 下一次能推时整段推，终态前再兜底 flush。本测试不起子进程（直接喂 session/update 通知）。</p>
 */
class AcpClientSessionTextDeltaTest {

    private AcpClientExecutors executors;
    private AcpConnection conn;
    private List<DelegateProgressEvent> events;
    private AcpClientSession session;

    @BeforeEach
    void setUp() {
        AcpProperties props = new AcpProperties();
        props.setClientIoThreads(2);
        props.setClientWriteQueue(32);
        executors = new AcpClientExecutors(props);

        AcpAgentConfig cfg = new AcpAgentConfig();
        cfg.setId(77L);
        cfg.setName("fake-agent");
        cfg.setCommand("node");
        cfg.setWorkDir(System.getProperty("java.io.tmpdir"));
        cfg.setEnabled(true);
        // 只当数据载体用：不 start()，本测试不碰 stdin/stdout
        conn = new AcpConnection(cfg, executors);

        events = new CopyOnWriteArrayList<>();
        SubAgentProgressService progress = new SubAgentProgressService() {
            @Override
            public void emit(Long callerConversationId, DelegateProgressEvent event) {
                events.add(event);
            }

            @Override
            public boolean hasChannel(Long callerConversationId) {
                return true;
            }
        };
        AcpPermissionGate gate = new AcpPermissionGate(conn, "it-call", cfg.getWorkDir(), "MANUAL", null);
        session = new AcpClientSession("it-call", "fake-agent", "sess-1", 1L, conn, progress,
                (s, status, error) -> {
                }, gate, 30);
    }

    @AfterEach
    void tearDown() {
        executors.shutdown();
    }

    private static JsonRpcMessage chunk(String text) {
        String line = "{\"jsonrpc\":\"2.0\",\"method\":\"session/update\",\"params\":{\"sessionId\":\"sess-1\","
                + "\"update\":{\"sessionUpdate\":\"agent_message_chunk\",\"content\":{\"type\":\"text\","
                + "\"text\":\"" + text + "\"}}}}";
        AcpCodec.DecodeResult r = AcpCodec.decodeLine(line);
        return r.message();
    }

    private String allText() {
        StringBuilder sb = new StringBuilder();
        for (DelegateProgressEvent e : events) {
            if (e.textDelta() != null) {
                sb.append(e.textDelta());
            }
        }
        return sb.toString();
    }

    @Test
    @DisplayName("BUG-07：连续两个文本增量（都在 1s 节流窗口内）→ 第二段先攒，终态前 flush，累计=PONG 不丢字")
    void throttledTextIsBufferedAndFlushed() {
        session.onNotification(chunk("P"));
        session.onNotification(chunk("ONG"));

        assertEquals("P", allText(), "第一条立即推；第二条在节流窗口内先攒着（不得丢，也不得硬推）");

        session.finish("COMPLETED", null);

        assertEquals("PONG", allText(), "终态前必须把攒下的文本补出去，累计等于完整回复");
        DelegateProgressEvent last = events.get(events.size() - 1);
        assertEquals("COMPLETED", last.status(), "最后一条是终态进度事件");
        assertTrue(events.size() >= 3, "应有：首段文本 + pending flush + 终态，实际 " + events.size());
    }

    @Test
    @DisplayName("没有待 flush 文本时 finish 不额外发空增量（幂等）")
    void finishWithoutPendingTextDoesNotEmitEmptyDelta() {
        session.finish("COMPLETED", null);
        int before = events.size();
        session.finish("FAILED", "重复 finish 应幂等");
        assertEquals(before, events.size(), "finished 之后再次 finish 不应再发事件");
        for (DelegateProgressEvent e : events) {
            assertTrue(e.textDelta() == null || !e.textDelta().isEmpty(), "不得发空文本增量");
        }
    }
}
