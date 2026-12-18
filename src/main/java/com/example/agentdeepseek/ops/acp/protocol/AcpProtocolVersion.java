package com.example.agentdeepseek.ops.acp.protocol;

import java.util.Set;

/**
 * ACP 协议基线（RK-1 的隔离点：规范演进时只改这里与同包常量类）。
 *
 * <p><b>Q-1 校对已完成（2026-12-17）</b>：以官方 ACP v1 schema（{@code @agentclientprotocol/sdk/schema/v1/schema.json}）
 * 与官方 SDK 的 {@code RequestError} 工厂（{@code dist/core/jsonrpc.js}）为准，逐条核对了版本号、方法名、
 * 错误码、权限选项、{@code stopReason}、能力字段（详见 {@code 06-开发自测报告.md} 的「Q-1 官方 schema 校对结果」）。</p>
 *
 * <p><b>结论</b>：{@code ProtocolVersion} 官方就是整数；官方 SDK 里 {@code PROTOCOL_V1 = 1}（v1 为当前正式版），
 * 另有 {@code PROTOCOL_V2 = 2}（draft / unstable，未发布）→ 本端 {@link #CURRENT} = 1 <b>一致</b>，
 * 且真 {@code claude-agent-acp} 实测回的也是 1。</p>
 */
public final class AcpProtocolVersion {

    /** 当前实现的协议版本（整数，见 04 §4.1 假设 A-1） */
    public static final int CURRENT = 1;

    /** 支持的协议版本集合（不在集合内一律拒绝，不做猜测性兼容） */
    public static final Set<Integer> SUPPORTED = Set.of(1);

    private AcpProtocolVersion() {
    }

    /**
     * 版本是否受支持。null / 非整数 / 不在集合内 → false。
     */
    public static boolean supports(Integer version) {
        return version != null && SUPPORTED.contains(version);
    }
}
