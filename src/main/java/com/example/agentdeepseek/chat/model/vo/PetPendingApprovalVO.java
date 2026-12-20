package com.example.agentdeepseek.chat.model.vo;

import lombok.Data;

/**
 * 一条待处理授权（{@code GET /api/pet/approvals/pending} 的元素）。
 *
 * <p><b>不变式（BLK-1）</b>：本 VO 只会包含**当前 userId 名下会话**的待授权 —— 服务层逐条用
 * {@code ConversationService.getOwnedConversation(cid, userId)} 归属过滤，不属本人的条目直接丢弃
 * （既不出现在列表里，也不会返回占位标题）。因此 "uuid 只对本人可见" 成立。</p>
 */
@Data
public class PetPendingApprovalVO {

    private String uuid;
    private Long conversationId;
    private String conversationTitle;
    /** permission | clarification | iteration_confirm | acp_permission | acp_file | acp_terminal | unknown */
    private String askType;
    private String toolName;
    /** 操作摘要（已归一 + 截 120 字） */
    private String summary;
    /** 问题原文（截 120 字） */
    private String question;
    /** ISO-8601 字符串 */
    private String createdAt;
    /** 已等待秒数（服务端算，避免客户端时钟差） */
    private long waitedSeconds;
    /** ★ 只有 askType == "permission" 才是 true —— acp_* / clarification / unknown 一律 false（只展示不代答） */
    private boolean answerable;
}
