package com.example.agentdeepseek.agent.model.entity;

import lombok.Data;

import java.time.LocalDateTime;

/**
 * 跨智能体委托记录（{@code agent_invoke_log}）。
 *
 * <p>内存注册表（{@code AgentInvokeServiceImpl.records}）只用于运行时溯源与 TTL 清理，
 * 进程重启即丢；本表负责「历史回看」：哪一轮、谁委托了谁、B 的会话、本次产出的消息边界。</p>
 */
@Data
public class AgentInvokeLog {

    private Long id;

    /** 调用ID（agent_invoke 返回的 callId） */
    private String callId;

    /** 发起方 A 的会话ID */
    private Long callerConversationId;

    /** 发起该委托的轮次ID（消息行固定入口按它挂载） */
    private String callerTurnId;

    /** 发起方 A 的智能体ID */
    private Long callerAgentConfigId;

    /** 目标智能体 B 的配置ID */
    private Long targetAgentConfigId;

    /** 目标类型：AGENT（内部智能体）/ ACP_AGENT（外部 ACP Agent，2026-12-17 二期） */
    private String targetKind;

    /** 目标外部 ACP 配置ID（target_kind = ACP_AGENT 时；此时 target_agent_config_id 为 null） */
    private Long targetAcpConfigId;

    /** 目标智能体名称 */
    private String targetAgentName;

    /** B 的会话ID（查看聊天记录的入口） */
    private Long targetSessionId;

    /** 本次委托开始前的最后一条消息ID（用于截取本次产出） */
    private Long baselineMessageId;

    /** create_session / continue_session */
    private String mode;

    /** INVOKED / RUNNING / PENDING / COMPLETED / FAILED / CANCELLED / TIMEOUT */
    private String status;

    /** 失败原因 */
    private String errorMessage;

    /** 耗时（秒） */
    private Integer elapsedSec;

    private LocalDateTime createdAt;

    private LocalDateTime updatedAt;
}
