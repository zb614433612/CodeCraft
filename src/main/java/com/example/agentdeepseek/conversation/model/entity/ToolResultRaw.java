package com.example.agentdeepseek.conversation.model.entity;

import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.LocalDateTime;

/**
 * 工具结果原文存档（tool_result_raw）。
 *
 * <p>工具结果超长被统一截断后，截断版进入上下文与消息表，
 * <b>原文整份存这里</b>（不进上下文），供 read_tool_result 按
 * {@code result_id（= tool_call_id） + offset/limit} 分页读取后续内容。</p>
 */
@Data
@NoArgsConstructor
public class ToolResultRaw {

    /** 主键 */
    private Long id;

    /** 会话ID */
    private Long conversationId;

    /** 工具调用ID（截断标记里的引用号 result_id） */
    private String toolCallId;

    /** 工具名 */
    private String toolName;

    /** 工具结果原文（未截断） */
    private String content;

    /** 原文字符数 */
    private Integer totalChars;

    /** 创建时间 */
    private LocalDateTime createdAt;

    public ToolResultRaw(Long conversationId, String toolCallId, String toolName, String content) {
        this.conversationId = conversationId;
        this.toolCallId = toolCallId;
        this.toolName = toolName;
        this.content = content;
        this.totalChars = content == null ? 0 : content.length();
        this.createdAt = LocalDateTime.now();
    }
}
