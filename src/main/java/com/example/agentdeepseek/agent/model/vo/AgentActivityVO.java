package com.example.agentdeepseek.agent.model.vo;

import lombok.Data;

/**
 * 智能体活动条目（全局活动快照的单条记录）。
 * <p>
 * 两种来源：① 会话任务（agent_task.status='running'，kind=SESSION）；
 * ② 跨智能体委托（agent_invoke 内存注册表，kind=DELEGATION）。
 * 以 conversationId 为唯一键合并：任务行是执行真相，委托记录只补 caller 字段。
 * </p>
 * <p>
 * ⚠️ 本 VO 只描述 agent_invoke（跨智能体委托）与 agent_task（会话任务），
 * 与 fork 子 Agent（sub_agent_log / AgentForkManager）无关。
 * </p>
 */
@Data
public class AgentActivityVO {

    /** 唯一键："task:1284"（会话任务）或 "delegation:call_xxx"（仅注册表有、无任务行） */
    private String key;

    /** 类型：SESSION（会话任务）| DELEGATION（跨智能体委托） */
    private String kind;

    /** 状态：PENDING | RUNNING | COMPLETED | FAILED | TIMEOUT | CANCELLED | STALE */
    private String status;

    /** 执行方智能体 id（agent_task.agent_config_id，为空时取 conversation.agent_config_id） */
    private Long agentId;

    /** 执行方智能体名称 */
    private String agentName;

    /** 执行方会话 id */
    private Long conversationId;

    /** 执行方会话名称（conversation.title） */
    private String conversationName;

    /** 任务 id（agent_task.id；仅注册表有的委托为 null） */
    private Long taskId;

    /** 开始时间（yyyy-MM-dd HH:mm:ss） */
    private String startedAt;

    /** 最近更新时间（yyyy-MM-dd HH:mm:ss） */
    private String updatedAt;

    /** 已运行秒数 */
    private Long elapsedSec;

    /** 事件计数（agent_task.event_count） */
    private Integer eventCount;

    /** 调用方智能体 id（仅 DELEGATION） */
    private Long callerAgentId;

    /** 调用方智能体名称（仅 DELEGATION） */
    private String callerAgentName;

    /** 调用方会话 id（仅 DELEGATION） */
    private Long callerConversationId;

    /** 调用方会话名称（仅 DELEGATION） */
    private String callerConversationName;

    /** 委托调用 id（仅 DELEGATION） */
    private String callId;

    /** 委托模式：create_session | continue_session（仅 DELEGATION） */
    private String mode;

    /** 信任链深度（仅 DELEGATION） */
    private Integer chainDepth;

    /** 指令摘要（截断 60 字，禁止返回全文） */
    private String instructionBrief;

    /** 调用方等待是否已超时（仅表示 A 侧等待超时，不代表任务失败） */
    private Boolean waitTimedOut;
}
