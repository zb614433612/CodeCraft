package com.example.agentdeepseek.agent.service;

import com.example.agentdeepseek.agent.model.dto.DelegateProgressEvent;

/**
 * 委托进度事件的**唯一发射点**（2026-12-17 二期 T14 / 04 §6.6 / ARCH-12）。
 *
 * <p>为什么要有它：SSE 事件 {@code delegate_progress} 原先只在 {@code AgentInvokeServiceImpl} 的
 * await 心跳里发；而外部 ACP 任务（没有 await、没有 B 会话）也要在同一条通道上推
 * 「条目 + 进度 + 文本增量 + 终态」。把发射逻辑下沉到本接口后：</p>
 * <ul>
 *   <li>既有内部委托心跳（{@code AgentInvokeServiceImpl#emitDelegateProgress}）改为调用它；</li>
 *   <li>外部 ACP 任务由 {@code AcpEventTranslator} 调用它；</li>
 *   <li><b>不允许</b>走 {@code SubAgentStreamHub}（那是 fork 子 Agent 的 {@code agentId} 通道，key 语义不同）。</li>
 * </ul>
 */
public interface SubAgentProgressService {

    /**
     * 发一条 {@code delegate_progress}（payload 字段：event / callId / targetSessionId / targetAgent /
     * status / elapsedSec / phase? / textDelta?）。
     *
     * <p>发起会话没有 SSE 通道时静默忽略（沿用既有语义）。</p>
     */
    void emit(Long callerConversationId, DelegateProgressEvent event);

    /** 该会话当前是否有 SSE 通道（没有就不必费劲构造事件） */
    boolean hasChannel(Long callerConversationId);
}
