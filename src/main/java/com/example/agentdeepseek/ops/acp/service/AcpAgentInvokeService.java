package com.example.agentdeepseek.ops.acp.service;

/**
 * 外部 ACP Agent 委托门面（2026-12-17 二期 T12）。
 *
 * <p>供 {@code agent} 域（{@code AgentInvokeServiceImpl}）调用：把「委托给外部 ACP Agent」这件事
 * 收在 ops 域内（连接检查 / 忙碌占位 / 进度推送 / 终态回写都在 ops 侧）。</p>
 */
public interface AcpAgentInvokeService {

    /**
     * 提交一次外部委托。
     *
     * @param callId               落 {@code agent_invoke_log} 的 callId
     * @param acpConfigId          外部 ACP 配置 id
     * @param callerConversationId 发起方会话（进度事件按它会话发）
     * @param prompt               任务指令
     * @param agentName            展示名（进度事件用）
     * @return null = 提交成功；非 null = 可读错误（未连接 / 正在执行任务 / 连接不可用）
     */
    String invoke(String callId, Long acpConfigId, Long callerConversationId, String prompt, String agentName);

    /** 取消某配置上正在执行的外部任务（没有在跑则 false） */
    boolean cancel(Long acpConfigId);

    /**
     * 按 callId 取外部任务的当前快照（agent_invoke poll 读文本结果用，BUG-08）。
     *
     * @return null = 内存里没有这条任务（已超出保留窗口 / 进程重启过）
     */
    AcpExternalTask taskOf(String callId);

    /**
     * 按 callId 取消正在执行的外部任务（BUG-08）：
     * 真的走 {@code AcpClientSession.cancel()}（发 {@code session/cancel} 通知 + 收敛终态），不是只改状态。
     *
     * @return false = 没有在跑的任务（已结束 / 不在内存中）
     */
    boolean cancelByCallId(String callId);
}
