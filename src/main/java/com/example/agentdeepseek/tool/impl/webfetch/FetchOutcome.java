package com.example.agentdeepseek.tool.impl.webfetch;

/**
 * 单个抓取通道的执行结果。
 *
 * <p>设计意图：把「通道执行」与「内容提取」「质量判定」解耦——通道只负责拿到原始内容，
 * 不去关心正文是哪一段、质量够不够。这样新增/替换通道时不影响提取逻辑，
 * 调整提取算法时也不触碰通道。</p>
 *
 * <p>通道之间通过此对象传递结果，编排器（WebFetchTool）负责决定要不要继续降级。</p>
 */
public record FetchOutcome(
        /** 执行状态 */
        Status status,
        /** 通道展示名，会原样出现在工具输出里，便于模型判断内容来源可靠性 */
        String channel,
        /** 原始内容（HTML / Markdown / 纯文本，由 kind 标识） */
        String body,
        /** 内容类型 */
        ContentKind kind,
        /** 页面标题（通道能拿到就带上，拿不到为 null） */
        String title,
        /** 失败原因（面向日志与诊断） */
        String failureReason,
        /** 失败时给模型的下一步建议（面向自救） */
        String failureHint,
        /** 耗时（毫秒） */
        long costMs
) {

    public enum Status {
        /** 成功拿到内容 */
        SUCCESS,
        /** 尝试了但失败 */
        FAILED,
        /** 前置条件不满足，未尝试（如无代理时跳过 Jina、Provider 不匹配时跳过官方通道） */
        SKIPPED
    }

    public enum ContentKind {
        /** 原始 HTML，需要走提取管线 */
        HTML,
        /** 已经是 Markdown 正文（Jina / 官方 API 返回），无需提取，仅做质量判定 */
        MARKDOWN,
        /** 纯文本 */
        TEXT
    }

    public static FetchOutcome success(String channel, String body, ContentKind kind, String title, long costMs) {
        return new FetchOutcome(Status.SUCCESS, channel, body, kind, title, null, null, costMs);
    }

    public static FetchOutcome failed(String channel, String reason, String hint, long costMs) {
        return new FetchOutcome(Status.FAILED, channel, null, null, null, reason, hint, costMs);
    }

    public static FetchOutcome skipped(String channel, String reason) {
        return new FetchOutcome(Status.SKIPPED, channel, null, null, null, reason, null, 0L);
    }

    public boolean isSuccess() {
        return status == Status.SUCCESS && body != null && !body.isBlank();
    }

    /** 失败/跳过是否值得继续往下一个通道走：失败一律继续，跳过也继续，成功则终止 */
    public boolean shouldFallThrough() {
        return !isSuccess();
    }
}
