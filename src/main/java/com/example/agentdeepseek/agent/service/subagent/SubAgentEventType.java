package com.example.agentdeepseek.agent.service.subagent;

/**
 * 子Agent实时事件类型（后端与前端共用的唯一来源）。
 *
 * <p>2026-12-08 架构规整：事件类型在 P3 的订阅链路里会被「后端发布 / 后端 SSE 推送 /
 * 前端解析 / 前端渲染」四处消费。如果每处各写字符串，新增一种事件必然漏改一处，
 * 症状是「事件发了但前端不认」。这里集中定义，前端在 {@code utils/collaboration.ts}
 * 的 TS 联合类型里保持同名单一来源。</p>
 *
 * <p>事件体统一为 JSON：{@code {"type":"delta","channel":"content|reasoning","text":"...",
 * "iteration":3,"seq":12}}。{@code seq} 由 Hub 单调分配，供断线重连去重。</p>
 */
public enum SubAgentEventType {

    /** 正文增量（channel=content）或思考增量（channel=reasoning） */
    DELTA("delta"),

    /** 工具开始执行（callId / name / summary / iteration） */
    TOOL_START("tool_start"),

    /** 工具执行完成（callId / status / summary / content 截断） */
    TOOL_RESULT("tool_result"),

    /** 迭代推进（iteration） */
    ITERATION("iteration"),

    /** 状态变化（status：running / completed / failed / timeout） */
    STATUS("status"),

    /** 流结束（前端据此停止渲染并关闭连接） */
    DONE("done"),

    /** 保活帧（前端忽略） */
    PING("ping");

    private final String wireName;

    SubAgentEventType(String wireName) {
        this.wireName = wireName;
    }

    /** 线上传输用的字符串（与前端联合类型逐字对齐） */
    public String wireName() {
        return wireName;
    }
}
