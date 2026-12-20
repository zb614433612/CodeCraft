package com.example.agentdeepseek.chat.model.dto;

import lombok.Getter;

/**
 * 待处理审批的**读模型**（{@code PendingQuestionStore.listPending()} 的返回元素）。
 *
 * <p>刻意**不带 {@code future}**：读模型只用于对外展示与归属过滤，拿不到 future 就不可能被误用去
 * {@code complete} 答复（答复的唯一实现是 {@code PendingQuestionServiceImpl.answer}）。</p>
 *
 * <p>⚠️ 本对象**不知道 userId**。{@code listPending()} 的唯一允许调用方是
 * {@code PetApprovalQueryServiceImpl.pending(userId)}，它必须逐条做
 * {@code ConversationService.getOwnedConversation(conversationId, userId)} 归属过滤
 * （红线 19 / check:pet ⑭-c）；不得直接暴露成对外查询。</p>
 */
@Getter
public class PendingApprovalView {

    private final String uuid;
    private final Long conversationId;
    /** 已归一的问题文本（≤120 字，用于列表展示） */
    private final String question;
    /** 毫秒时间戳（服务端算 waitedSeconds 用，不依赖客户端时钟） */
    private final long createdAt;
    private final String askType;
    private final String toolName;
    private final String summary;

    public PendingApprovalView(String uuid, Long conversationId, String question, long createdAt,
                               String askType, String toolName, String summary) {
        this.uuid = uuid;
        this.conversationId = conversationId;
        this.question = question;
        this.createdAt = createdAt;
        this.askType = askType;
        this.toolName = toolName;
        this.summary = summary;
    }
}
