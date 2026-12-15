package com.example.agentdeepseek.agent.model.dto;

import lombok.Data;

/**
 * 活跃委托快照（只读投影，供全局活动快照聚合使用）。
 * <p>
 * 由 {@code AgentInvokeService#listActiveDelegations} 从内存注册表投影而来，
 * 不落库、不反查消息表；归属过滤由调用方（AgentActivityService）保证。
 * </p>
 */
@Data
public class DelegationSnapshot {

    /** 委托调用 id（call_xxx） */
    private String callId;

    /** 调用方（A）智能体 id */
    private Long callerAgentId;

    /** 调用方（A）智能体名称 */
    private String callerAgentName;

    /** 调用方（A）会话 id */
    private Long callerConversationId;

    /** 目标（B）智能体 id */
    private Long targetAgentId;

    /** 目标（B）智能体名称 */
    private String targetAgentName;

    /** 目标（B）会话 id（与 agent_task.conversation_id 对齐，用于合并去重） */
    private Long targetSessionId;

    /** 委托模式：create_session | continue_session */
    private String mode;

    /** 信任链深度（trustChain.size()） */
    private Integer chainDepth;

    /** 注册表状态：INVOKED | RUNNING | COMPLETED | FAILED | CANCELLED | TIMEOUT */
    private String status;

    /** 委托创建时间戳（毫秒） */
    private Long startedAtMs;

    /** 已运行秒数 */
    private Long elapsedSec;

    /** 指令摘要（可为空：注册表不保存指令原文） */
    private String instructionBrief;

    /** 调用方等待是否已超时（status=TIMEOUT 仅表示 A 侧等待超时，不代表任务失败） */
    private Boolean waitTimedOut;
}
