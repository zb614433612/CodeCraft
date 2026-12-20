package com.example.agentdeepseek.chat.model.dto;

import lombok.Getter;

/**
 * 待处理审批的**元数据侧表**值对象（不可变）。
 *
 * <p>为什么要单独一张侧表，而不是给 {@link PendingQuestion} 加字段：
 * {@code PendingQuestion} 全字段 final 且持有 {@code CompletableFuture}，重建对象会造出**新的 future**，
 * 等待中的工具循环永远收不到答复（直接把审批链路打挂）。所以元数据旁挂在
 * {@code PendingQuestionStore} 的 {@code ConcurrentHashMap<String, PendingApprovalMeta>} 里。</p>
 *
 * <p>⚠️ {@code askType} 必须**原样**保存调用方给的取值（含 {@code acp_permission} / {@code acp_file} /
 * {@code acp_terminal} 这类子 Agent 外部审批的类型）—— 对外可见口径 {@code answerable} 是
 * {@code "permission".equals(askType)}，把 {@code acp_*} 改写成 {@code permission} 会让值守错误地
 * 代答 ACP 反向请求（本期最大风险，见 04 §13 R1）。</p>
 */
@Getter
public class PendingApprovalMeta {

    /** 问题类型：permission | clarification | iteration_confirm | acp_permission | acp_file | acp_terminal | unknown */
    private final String askType;

    /** 工具名（可为 null：澄清类、部分子 Agent 审批） */
    private final String toolName;

    /** 操作摘要（已归一 + 截 120 字，见 {@code PendingQuestionStore.annotate}） */
    private final String summary;

    public PendingApprovalMeta(String askType, String toolName, String summary) {
        this.askType = askType == null || askType.isBlank() ? "unknown" : askType;
        this.toolName = toolName == null || toolName.isBlank() ? null : toolName;
        this.summary = summary;
    }
}
