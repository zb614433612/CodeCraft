package com.example.agentdeepseek.ops.acp.client;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 方向 B 连接六态（2026-12-17 二期 F-75）。
 *
 * <p>盯两件事：① 六态的合法流转全跑一遍；② 非法流转（如 DISABLED → CONNECTED）必须被拒 —— 状态机是
 * 唯一判定，不允许各处 if 各判一套。</p>
 */
class AcpConnectionStateTest {

    @Test
    @DisplayName("六个状态齐全（对齐产品 §6.2）")
    void sixStatesExist() {
        AcpConnectionState[] all = AcpConnectionState.values();
        assertTrue(all.length == 6, "必须是六态");
        // 名称就是前端契约
        assertTrue(AcpConnectionState.valueOf("DISABLED") == AcpConnectionState.DISABLED);
        assertTrue(AcpConnectionState.valueOf("CONNECTING") == AcpConnectionState.CONNECTING);
        assertTrue(AcpConnectionState.valueOf("CONNECTED") == AcpConnectionState.CONNECTED);
        assertTrue(AcpConnectionState.valueOf("FAILED") == AcpConnectionState.FAILED);
        assertTrue(AcpConnectionState.valueOf("DISCONNECTING") == AcpConnectionState.DISCONNECTING);
        assertTrue(AcpConnectionState.valueOf("IDLE") == AcpConnectionState.IDLE);
    }

    @Test
    @DisplayName("合法流转：DISABLED→IDLE→CONNECTING→CONNECTED→DISCONNECTING→IDLE")
    void legalTransitions() {
        assertTrue(AcpConnectionState.DISABLED.canTransitionTo(AcpConnectionState.IDLE));
        assertTrue(AcpConnectionState.IDLE.canTransitionTo(AcpConnectionState.CONNECTING));
        assertTrue(AcpConnectionState.CONNECTING.canTransitionTo(AcpConnectionState.CONNECTED));
        assertTrue(AcpConnectionState.CONNECTING.canTransitionTo(AcpConnectionState.FAILED));
        assertTrue(AcpConnectionState.CONNECTING.canTransitionTo(AcpConnectionState.IDLE));
        assertTrue(AcpConnectionState.CONNECTED.canTransitionTo(AcpConnectionState.DISCONNECTING));
        assertTrue(AcpConnectionState.CONNECTED.canTransitionTo(AcpConnectionState.FAILED));
        assertTrue(AcpConnectionState.DISCONNECTING.canTransitionTo(AcpConnectionState.IDLE));
        assertTrue(AcpConnectionState.FAILED.canTransitionTo(AcpConnectionState.CONNECTING));
        assertTrue(AcpConnectionState.FAILED.canTransitionTo(AcpConnectionState.IDLE));
    }

    @Test
    @DisplayName("非法流转必须被拒：DISABLED→CONNECTED / CONNECTED→CONNECTING / DISCONNECTING→CONNECTED")
    void illegalTransitions() {
        assertFalse(AcpConnectionState.DISABLED.canTransitionTo(AcpConnectionState.CONNECTED));
        assertFalse(AcpConnectionState.DISABLED.canTransitionTo(AcpConnectionState.CONNECTING));
        assertFalse(AcpConnectionState.CONNECTED.canTransitionTo(AcpConnectionState.CONNECTING));
        assertFalse(AcpConnectionState.DISCONNECTING.canTransitionTo(AcpConnectionState.CONNECTED));
        assertFalse(AcpConnectionState.IDLE.canTransitionTo(AcpConnectionState.CONNECTED));
        assertFalse(AcpConnectionState.CONNECTING.canTransitionTo(null));
    }

    @Test
    @DisplayName("同态流转允许（幂等回写用）；canConnect 只放行 IDLE / FAILED / DISABLED")
    void idempotentAndCanConnect() {
        for (AcpConnectionState s : AcpConnectionState.values()) {
            assertTrue(s.canTransitionTo(s), s + " 同态应允许（幂等回写）");
        }
        assertTrue(AcpConnectionState.IDLE.canConnect());
        assertTrue(AcpConnectionState.FAILED.canConnect());
        assertTrue(AcpConnectionState.DISABLED.canConnect());
        assertFalse(AcpConnectionState.CONNECTED.canConnect());
        assertFalse(AcpConnectionState.CONNECTING.canConnect());
        assertFalse(AcpConnectionState.DISCONNECTING.canConnect());
    }

    @Test
    @DisplayName("of()：未知 / 空字符串回退 DISABLED（展示态容错）")
    void ofFallsBackToDisabled() {
        assertTrue(AcpConnectionState.of(null) == AcpConnectionState.DISABLED);
        assertTrue(AcpConnectionState.of("unknown") == AcpConnectionState.DISABLED);
        assertTrue(AcpConnectionState.of("connected") == AcpConnectionState.CONNECTED);
    }

    @Test
    @DisplayName("失败分类 6 类枚举齐全，且都带可读文案")
    void failureKinds() {
        assertTrue(AcpFailureKind.values().length == 6, "失败原因固定 6 类");
        for (AcpFailureKind k : AcpFailureKind.values()) {
            assertTrue(k.text("detail").contains(k.title()), "可读文案要带主原因");
            assertFalse(k.nextStep().isBlank(), "每类都要给下一步建议");
        }
    }
}
