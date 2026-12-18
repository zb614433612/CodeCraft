package com.example.agentdeepseek.ops.acp.client;

import java.util.EnumSet;
import java.util.Map;
import java.util.Set;

/**
 * 方向 B 的连接六态（对齐产品 §6.2 / 02-UI §3.3）。
 *
 * <p>合法流转表写在 {@link #canTransitionTo(AcpConnectionState)} 里 —— <b>状态机是唯一判定</b>，
 * 非法流转一律抛 {@link IllegalStateException} 并记日志（不要在各处 if 里各判一套）。</p>
 */
public enum AcpConnectionState {

    /** 停用（enabled=0） */
    DISABLED,
    /** 未连接（已启用、无活进程） */
    IDLE,
    /** 连接中（spawn 完成、等握手） */
    CONNECTING,
    /** 已连接（握手 + session/new 完成） */
    CONNECTED,
    /** 连接失败（带 failureKind + message） */
    FAILED,
    /** 断开中（正在回收进程） */
    DISCONNECTING;

    private static final Map<AcpConnectionState, Set<AcpConnectionState>> ALLOWED = Map.of(
            DISABLED, EnumSet.of(IDLE),
            IDLE, EnumSet.of(CONNECTING, DISABLED),
            CONNECTING, EnumSet.of(CONNECTED, FAILED, IDLE, DISABLED),
            CONNECTED, EnumSet.of(DISCONNECTING, FAILED, DISABLED),
            FAILED, EnumSet.of(CONNECTING, IDLE, DISABLED, DISCONNECTING),
            DISCONNECTING, EnumSet.of(IDLE, DISABLED, FAILED)
    );

    /** 是否允许从当前状态流转到 {@code to}（同态视为允许，便于幂等回写） */
    public boolean canTransitionTo(AcpConnectionState to) {
        if (to == null) {
            return false;
        }
        if (this == to) {
            return true;
        }
        return ALLOWED.getOrDefault(this, Set.of()).contains(to);
    }

    /** 是否允许操作（02-UI 的可用性矩阵用） */
    public boolean canConnect() {
        return this == IDLE || this == FAILED || this == DISABLED;
    }

    public static AcpConnectionState of(String name) {
        if (name == null || name.isBlank()) {
            return DISABLED;
        }
        try {
            return AcpConnectionState.valueOf(name.trim().toUpperCase());
        } catch (IllegalArgumentException e) {
            return DISABLED;
        }
    }
}
