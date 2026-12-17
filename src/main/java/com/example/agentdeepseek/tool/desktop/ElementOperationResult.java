package com.example.agentdeepseek.tool.desktop;

/**
 * 一次"免坐标语义操作"的结果。
 *
 * <p>与坐标点击的本质区别：本结果表示"控件自己被触发了"（走 UIA Control Pattern），
 * 不涉及鼠标位置，因此不受窗口遮挡、最小化、DPI 缩放影响；失败的语义也完全不同——
 * 不是"点歪了"，而是"这个控件压根不支持程序化触发"（{@link #isNoPattern()}）。</p>
 *
 * @param ok         是否成功
 * @param reason     失败原因短码：{@code not_found}（找不到控件）/ {@code no_pattern}（控件不支持该操作）/
 *                   {@code stale_snapshot}（元素编号所属快照已失效）/ {@code error}（脚本异常）；成功时为空字符串
 * @param usedPattern 实际使用的控件能力（invoke / value / focus / select / expand / collapse / toggle）
 * @param matchedBy  定位方式（aid / name / nameIgnoreCase / nameContains）
 * @param element    脚本回填的实际命中元素（可能因界面刷新与截图时略有漂移；非空时可用于坐标兜底）
 * @param message    附加说明（脚本原始错误信息）
 */
public record ElementOperationResult(
        boolean ok,
        String reason,
        String usedPattern,
        String matchedBy,
        DetectedElement element,
        String message
) {

    /** 失败原因：控件不存在 */
    public static final String REASON_NOT_FOUND = "not_found";

    /** 失败原因：控件存在但不支持该操作 */
    public static final String REASON_NO_PATTERN = "no_pattern";

    /** 失败原因：执行异常/脚本失败 */
    public static final String REASON_ERROR = "error";

    /** 失败原因：元素快照已失效（worker 重启 / 被新快照顶掉 / 控件已消失） */
    public static final String REASON_STALE_SNAPSHOT = "stale_snapshot";

    public ElementOperationResult {
        reason = reason == null ? "" : reason;
        usedPattern = usedPattern == null ? "" : usedPattern;
        matchedBy = matchedBy == null ? "" : matchedBy;
        message = message == null ? "" : message;
    }

    /** 成功结果 */
    public static ElementOperationResult success(String usedPattern, String matchedBy, DetectedElement element) {
        return new ElementOperationResult(true, "", usedPattern, matchedBy, element, "");
    }

    /** 失败结果（无元素信息） */
    public static ElementOperationResult failure(String reason, String message) {
        return new ElementOperationResult(false, reason, "", "", null, message);
    }

    /** 控件找不到 */
    public boolean isNotFound() {
        return REASON_NOT_FOUND.equals(reason);
    }

    /** 控件不支持该操作（可用坐标点击兜底） */
    public boolean isNoPattern() {
        return REASON_NO_PATTERN.equals(reason);
    }

    /** 快照已失效（必须重新截图 / 读树拿新编号，不能盲重试） */
    public boolean isStaleSnapshot() {
        return REASON_STALE_SNAPSHOT.equals(reason);
    }
}
