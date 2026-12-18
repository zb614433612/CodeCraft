package com.example.agentdeepseek.ops.acp.protocol;

/**
 * ACP 日志脱敏工具（纯函数）。
 *
 * <p>口径（04 §5.7）：提示文本截 120 字符、工具输出截 200 字符；环境变量值（secret）与
 * 握手 token <b>永不进日志</b> —— 用 {@link #mask(String)} 打码，不是截断。</p>
 */
public final class AcpRedactor {

    /** 提示文本日志上限 */
    public static final int PROMPT_CLIP = 120;
    /** 工具输出日志上限 */
    public static final int OUTPUT_CLIP = 200;
    /** 帧日志上限 */
    public static final int FRAME_CLIP = 200;

    private static final String MASK = "***";

    private AcpRedactor() {
    }

    /** 截断到 n 个字符（超长加省略标记；null 安全；顺便去掉换行，保证一条日志一行） */
    public static String clip(String text, int max) {
        if (text == null) {
            return "";
        }
        String flat = text.replace('\r', ' ').replace('\n', ' ');
        if (max <= 0 || flat.length() <= max) {
            return flat;
        }
        return flat.substring(0, max) + "…(共 " + flat.length() + " 字符)";
    }

    /** 完全打码（用于 token / 环境变量值：永不输出原文） */
    public static String mask(String secret) {
        return secret == null || secret.isEmpty() ? "" : MASK;
    }

    /** 打码后输出（带前缀，便于日志辨识） */
    public static String maskWithLabel(String label, String secret) {
        return label + "=" + mask(secret);
    }
}
