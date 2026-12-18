package com.example.agentdeepseek.agent.service;

import java.util.concurrent.CompletableFuture;

/**
 * 审批薄门面（2026-12-17 二期 T15）：把「请用户确认一次」收敛成一个异步 future。
 *
 * <p>外部 ACP 任务的反向请求（权限 / 文件 / 终端）走这里，复用既有 ask_user 事件通道与审批卡，
 * **不新造交互**。本接口<b>不阻塞</b>：返回 future，由审批回调线程 complete（读线程绝不等待，防死锁）。</p>
 */
public interface SubAgentApprovalService {

    /**
     * 请求人工确认。
     *
     * @param callerConversationId 发起方会话（审批卡挂在这个会话的 SSE 上）
     * @param callId               任务 callId（留痕用）
     * @param kind                 permission / file / terminal（前端按它决定渲染哪些按钮）
     * @param title                卡片标题
     * @param detail               卡片正文（完整路径 / 完整命令行 + 工作目录等，ARCH-7）
     * @param allowAlwaysInTask    是否允许出现「本次任务内始终允许」（写文件与 terminal 恒 false）
     * @param timeoutSec           超时秒数（超时 = 拒绝）
     * @return true = 批准（一次 / 任务内）；false = 拒绝 / 超时
     */
    CompletableFuture<Boolean> await(Long callerConversationId, String callId, String kind,
                                     String title, String detail, boolean allowAlwaysInTask, int timeoutSec);
}
