package com.example.agentdeepseek.ops.acp.client;

/**
 * 方向 B 连接实时态的只读视图（由 {@link AcpClientManager} 实现）。
 *
 * <p>为什么抽这层：配置服务（`AcpAgentConfigServiceImpl`）要把实时六态 / 是否正忙 / 失败原因
 * 填进 VO，但它不应该直接依赖「连接管理器」这个有状态大对象；用该接口解耦，
 * 且调用方可以用 {@code ObjectProvider} 容忍「连接管理器尚未装配」的场景。</p>
 */
public interface AcpLinkState {

    /** 实时六态（未连接过时返回 {@link AcpConnectionState#IDLE} / {@code DISABLED}） */
    AcpConnectionState stateOf(Long agentConfigId);

    /** 失败分类（state=FAILED 时有值，否则 null） */
    String failureKindOf(Long agentConfigId);

    /** 失败原因（可读文案） */
    String failureReasonOf(Long agentConfigId);

    /** 是否正在执行任务（FB13 同配置串行） */
    boolean busyOf(Long agentConfigId);

    /** 正在执行的任务 callId（busy 时有值） */
    String runningCallIdOf(Long agentConfigId);

    /** 是否正在测试连接（B-8 期间其它操作置灰的判据） */
    default boolean testingOf(Long agentConfigId) {
        return false;
    }
}
