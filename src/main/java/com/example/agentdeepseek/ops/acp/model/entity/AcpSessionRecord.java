package com.example.agentdeepseek.ops.acp.model.entity;

import lombok.Data;

import java.time.LocalDateTime;

/**
 * ACP 会话记录（表 {@code acp_session_record}，方向 A：外部客户端接入 CodeCraft 的每一次会话）。
 *
 * <p>只留<b>计数与终态原因</b>，不落提示词全文与工具输出原文（FA8）。</p>
 */
@Data
public class AcpSessionRecord {

    private Long id;

    /** ACP 会话标识（session/new 返回的 sessionId），唯一 */
    private String sessionKey;

    /** 客户端名称（握手 clientInfo.name） */
    private String clientName;

    /** 客户端版本 */
    private String clientVersion;

    /** 协商的协议版本（字符串形态落库） */
    private String protocolVersion;

    /** 客户端传入的工作目录 */
    private String workDir;

    /** 消息条数（提示数 + 助手回合数） */
    private Integer messageCount;

    /** 工具调用次数 */
    private Integer toolCallCount;

    /** RUNNING / COMPLETED / DISCONNECTED / FAILED / CANCELLED */
    private String resultStatus;

    /** 结果原因（人话） */
    private String resultReason;

    /** 内部会话 ID（conversation.agent_type = 'acp_session'） */
    private Long conversationId;

    private LocalDateTime startedAt;

    private LocalDateTime endedAt;
}
