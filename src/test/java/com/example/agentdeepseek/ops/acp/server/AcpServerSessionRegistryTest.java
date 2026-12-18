package com.example.agentdeepseek.ops.acp.server;

import com.example.agentdeepseek.ops.acp.protocol.AcpErrorCodes;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 方向 A 会话状态机 + 名额（RA-7 / RA-4 / RA-6）。
 */
class AcpServerSessionRegistryTest {

    @Test
    @DisplayName("名额上限：默认 3，第 4 个被拒；文案里必须带数值（EX-10）")
    void fourthSessionIsRejectedWithReadableText() {
        AcpServerSessionRegistry registry = new AcpServerSessionRegistry(AcpServerSessionRegistry.DEFAULT_MAX);
        assertEquals(3, registry.max());
        for (int i = 1; i <= 3; i++) {
            assertNotNull(registry.tryOpen("s" + i, i, "D:/work"), "第 " + i + " 个应成功");
        }
        assertNull(registry.tryOpen("s4", 4L, "D:/work"), "第 4 个必须被拒");
        String text = AcpErrorCodes.sessionLimitText(registry.max());
        assertTrue(text.contains("3"), "上限文案必须带数值：" + text);
        assertEquals(3, registry.activeCount(), "被拒的会话不得占用名额");
        assertEquals(0, registry.availablePermits());
    }

    @Test
    @DisplayName("终态 / 断开后释放名额，可再建（D-A7 的 P-14 断言）")
    void closingSessionReleasesPermit() {
        AcpServerSessionRegistry registry = new AcpServerSessionRegistry(2);
        assertNotNull(registry.tryOpen("a", 1L, "D:/w"));
        assertNotNull(registry.tryOpen("b", 2L, "D:/w"));
        assertNull(registry.tryOpen("c", 3L, "D:/w"));

        assertNotNull(registry.close("a"));
        assertNull(registry.get("a"), "关闭后会话应移出表");
        AcpServerSession reopened = registry.tryOpen("c", 3L, "D:/w");
        assertNotNull(reopened, "释放名额后应能再建");

        // 重复 close 不得把名额多还（幂等）
        registry.close("a");
        registry.close("a");
        assertEquals(2, registry.activeCount());
        assertEquals(0, registry.availablePermits());
    }

    @Test
    @DisplayName("单会话 busy：IDLE 才能开轮，开轮后第二次被拒；finishTurn 后恢复")
    void singleSessionBusy() {
        AcpServerSessionRegistry registry = new AcpServerSessionRegistry(1);
        AcpServerSession s = registry.tryOpen("s1", 10L, "D:/w");
        assertNotNull(s);
        assertEquals(AcpServerSession.State.IDLE, s.state());

        assertTrue(s.tryStartTurn());
        assertEquals(AcpServerSession.State.RUNNING, s.state());
        assertFalse(s.tryStartTurn(), "一轮未结束时同一会话再开轮必须被拒（RA-4）");

        s.finishTurn();
        assertEquals(AcpServerSession.State.IDLE, s.state());
        assertTrue(s.tryStartTurn(), "上轮结束后可再开轮");
    }

    @Test
    @DisplayName("CLOSED 之后不可再开轮（调用方据此回 -32003）")
    void closedSessionCannotStartTurn() {
        AcpServerSessionRegistry registry = new AcpServerSessionRegistry(1);
        AcpServerSession s = registry.tryOpen("s1", 10L, "D:/w");
        assertNotNull(s);
        registry.close("s1");
        assertTrue(s.isClosed());
        assertFalse(s.tryStartTurn());
        assertEquals(AcpServerSession.State.CLOSED, s.state());
        assertNull(registry.get("s1"));
    }

    @Test
    @DisplayName("计数：消息数与工具数各自累加（用于 acp_session_record 的 message_count / tool_call_count）")
    void countersAccumulate() {
        AcpServerSessionRegistry registry = new AcpServerSessionRegistry(1);
        AcpServerSession s = registry.tryOpen("s1", 10L, "D:/w");
        assertNotNull(s);
        s.addMessage();
        s.addMessage();
        s.addToolCall();
        assertEquals(2, s.messageCount());
        assertEquals(1, s.toolCallCount());
    }

    @Test
    @DisplayName("closeAll 释放全部名额；sessionsSnapshot 返回快照（桥进程退出用）")
    void closeAllReleasesEverything() {
        AcpServerSessionRegistry registry = new AcpServerSessionRegistry(2);
        registry.tryOpen("a", 1L, "D:/w");
        registry.tryOpen("b", 2L, "D:/w");
        assertEquals(2, registry.sessionsSnapshot().size());
        registry.closeAll();
        assertEquals(0, registry.activeCount());
        assertEquals(2, registry.availablePermits());
        assertTrue(registry.sessionsSnapshot().isEmpty());
    }
}
