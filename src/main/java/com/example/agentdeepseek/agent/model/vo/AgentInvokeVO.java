package com.example.agentdeepseek.agent.model.vo;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Data;

/**
 * 跨智能体委托记录（历史回看视图）。
 *
 * <p>数据源：{@code agent_invoke_log}。只给「谁委托了谁、状态、B 会话、本次产出边界」，
 * 消息正文不在这里返回——前端按 {@code targetSessionId} + {@code baselineMessageId} 拉 B 会话消息。</p>
 */
@Data
@Schema(description = "跨智能体委托记录")
public class AgentInvokeVO {

    private Long id;

    private String callId;

    /** 发起该委托的轮次ID（消息行固定入口按它挂载） */
    private String callerTurnId;

    /** 目标智能体名称 */
    private String targetAgentName;

    /**
     * 目标类型：AGENT（内部智能体，默认）/ ACP_AGENT（外部 ACP Agent，2026-12-17 二期）。
     * 前端按 {@code targetKind==='ACP_AGENT'} 渲染「外部」标签并隐藏「前往 B 会话」入口
     * （外部目标没有 B 会话，targetSessionId 为空）。
     */
    private String targetKind;

    /** B 的会话ID（查看聊天记录入口） */
    private Long targetSessionId;

    /** 本次委托开始前的最后一条消息ID（前端截取本次产出） */
    private Long baselineMessageId;

    /** create_session / continue_session */
    private String mode;

    /** INVOKED / RUNNING / PENDING / COMPLETED / FAILED / CANCELLED / TIMEOUT */
    private String status;

    private String errorMessage;

    /** 耗时（秒） */
    private Integer elapsedSec;

    /** yyyy-MM-dd HH:mm:ss */
    private String createdAt;

    /** yyyy-MM-dd HH:mm:ss（终态后近似为完成时间） */
    private String updatedAt;
}
