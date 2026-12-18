package com.example.agentdeepseek.ops.acp.service;

/**
 * 外部 ACP 任务的运行态快照（2026-12-17，BUG-08）。
 *
 * <p>为什么需要它：外部任务没有 B 会话、没有 {@code agent_task} 行，{@code agent_invoke poll}
 * 无法像内部委托那样从消息/任务表读结果 —— 只能读内存里这份快照（文本 = 外部 Agent 的累计输出）。</p>
 *
 * <p>❗ 进程内状态：进程重启即丢（poll 会如实回「任务不在内存中」）。</p>
 *
 * @param callId     委托 callId（{@code acp-} 前缀）
 * @param acpConfigId 外部 ACP 配置 id
 * @param agentName  外部 Agent 展示名
 * @param status     INVOKED / RUNNING / COMPLETED / FAILED / CANCELLED / TIMEOUT
 * @param text       累计文本输出（已截断，最长 8000 字）
 * @param error      失败原因（成功为 null）
 * @param elapsedSec 已耗时（秒）
 */
public record AcpExternalTask(String callId, Long acpConfigId, String agentName, String status,
                              String text, String error, long elapsedSec) {
}
