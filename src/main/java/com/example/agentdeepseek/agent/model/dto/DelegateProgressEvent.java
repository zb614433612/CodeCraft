package com.example.agentdeepseek.agent.model.dto;

/**
 * 委托进度事件（SSE 事件名固定为 {@code delegate_progress}，2026-12-17 二期 T14）。
 *
 * <p>字段名是**前端既有契约**（`SseParser` / `SubAgentPanel` 的 `delegateMap` 都在读）：
 * {@code callId} / {@code targetSessionId} / {@code targetAgent} / {@code status} / {@code elapsedSec}；
 * 本批新增两个<b>可选</b>字段 {@code phase} 与 {@code textDelta}（旧语义不变，向后兼容）。</p>
 *
 * <p>⚠️ 不要改名成 {@code sessionId} —— 前端 SseParser 会把它当「当前会话 ID」。</p>
 */
public record DelegateProgressEvent(String callId, Long targetSessionId, String targetAgent,
                                    String status, long elapsedSec, String phase, String textDelta) {

    /** 既有内部委托心跳（无文本增量） */
    public static DelegateProgressEvent heartbeat(String callId, Long targetSessionId,
                                                  String targetAgent, long elapsedSec) {
        return new DelegateProgressEvent(callId, targetSessionId, targetAgent, "RUNNING", elapsedSec, null, null);
    }

    /** 外部 ACP 任务：文本/工具增量（phase 可为 null） */
    public static DelegateProgressEvent delta(String callId, String targetAgent, String status,
                                              long elapsedSec, String phase, String textDelta) {
        return new DelegateProgressEvent(callId, null, targetAgent, status, elapsedSec, phase, textDelta);
    }
}
