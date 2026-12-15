package com.example.agentdeepseek.workspace.service;

/**
 * 编辑器行内补全（FIM，workspace 域）。
 *
 * <p>补全请求带前缀与后缀，用 Fill-In-Middle 口径让模型只产出中间那段；
 * 结果按「前缀 + 补全 + 后缀」能拼回原文校验，不合规的直接丢弃，
 * 避免补全内容在光标处错位。缓存命中时不重复调模型。</p>
 *
 * <p>批次 9b 起为接口，实现见 {@code impl/FimServiceImpl}。</p>
 */
public interface FimService {

    /**
     * 请求行内补全。
     *
     * @param prefix   光标前文本（过长时只取尾部窗口）
     * @param suffix   光标后文本（过长时只取头部窗口）
     * @param language 语言标识（如 java / typescript），可为空
     * @return 补全结果；不满足条件时返回带 reason 的空结果，不抛异常
     */
    Completion complete(String prefix, String suffix, String language);

    /** 补全结果。不可变，直接由 Controller 序列化给前端。 */
    class Completion {
        private final String text;
        private final boolean cached;
        /** 非空表示这次没拿到补全，原因给前端用于提示（前端通常只记日志，不弹框） */
        private final String reason;

        private Completion(String text, boolean cached, String reason) {
            this.text = text;
            this.cached = cached;
            this.reason = reason;
        }

        public static Completion of(String text, boolean cached) {
            return new Completion(text == null ? "" : text, cached, null);
        }

        public static Completion empty() {
            return new Completion("", false, null);
        }

        public static Completion disabled(String reason) {
            return new Completion("", false, reason);
        }

        public static Completion failed(String reason) {
            return new Completion("", false, reason);
        }

        public String getText() {
            return text;
        }

        public boolean isCached() {
            return cached;
        }

        public String getReason() {
            return reason;
        }
    }
}