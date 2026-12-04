package com.example.agentdeepseek.tool.impl.webfetch;

import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * 响应分析：把「一个 HTTP 响应」翻译成「下一步该做什么」。
 *
 * <p>这是本次重构最关键的改动之一。旧实现遇到失败只会「换 UA 重试」，
 * 但 403、429、JS 挑战、空壳页面对应的处理方式完全不同——不分类型地重试只是白费力气。</p>
 *
 * <p>分类结果直接驱动编排器决策：可重试的换身份重试、JS 挑战升级到渲染通道、
 * 限流则退避等待、确定性错误立即放弃并给出针对性建议。</p>
 */
public final class ResponseAnalyzer {

    private ResponseAnalyzer() {
    }

    /** 挑战/失败类型 */
    public enum ChallengeType {
        /** 正常响应 */
        NONE,
        /** 限流（429）：退避后重试，遵循 Retry-After */
        RATE_LIMITED,
        /** 拒绝访问（401/403）：可能是身份或风控，换身份有限重试 */
        FORBIDDEN,
        /** 资源不存在（404/410）：确定性错误，不重试 */
        NOT_FOUND,
        /** 服务端故障（5xx/503）：可重试 */
        SERVER_ERROR,
        /** JS 挑战 / 人机验证页：换 UA 无用，需要渲染通道 */
        JS_CHALLENGE,
        /** 空壳页面：HTML 有结构但几乎没有文本，典型 SPA 首屏 */
        EMPTY_SHELL,
        /** 未能安全跟随的重定向：3xx 但跳转目标缺失/非法/跨源，不能当作正文 */
        UNRESOLVED_REDIRECT,
        /** 返回的不是可解析的网页内容（PDF / 图片 / JSON 等），按网页解析只会得到乱码 */
        UNSUPPORTED_CONTENT,
        /** 其他 4xx */
        CLIENT_ERROR,
        /** 未知 */
        UNKNOWN
    }

    /**
     * 分类结果。
     *
     * @param type      类型
     * @param retryable 是否值得换身份重试
     * @param hint      给模型的下一步建议
     */
    public record Challenge(ChallengeType type, boolean retryable, String hint) {

        public static Challenge of(ChallengeType type, boolean retryable, String hint) {
            return new Challenge(type, retryable, hint);
        }

        public boolean isNone() {
            return type == ChallengeType.NONE;
        }
    }

    /**
     * 解析 Retry-After（秒数形式）为等待毫秒数；非法值（如 HTTP-date 形式）回退默认值。
     * 上限 10s，避免被服务端异常值长时间阻塞。
     */
    public static long parseRetryAfter(List<String> values, long fallbackMs) {
        if (values != null && !values.isEmpty()) {
            try {
                long seconds = Long.parseLong(values.get(0).trim());
                if (seconds > 0) {
                    return Math.min(seconds * 1000L, 10_000L);
                }
            } catch (NumberFormatException ignore) {
                // HTTP-date 形式暂不支持，回退默认等待
            }
        }
        return fallbackMs;
    }

    /**
     * 反爬拦截页判定：页面命中风控关键词，且正文极短（真拦截页几乎无正文）。
     * 双重条件用于避免误伤「正文里恰好提到关键词」的正常页面。
     */
    public static boolean isBlockPage(String html, String text, List<String> keywords, int minTextLength) {
        if (html == null || keywords == null || keywords.isEmpty()) {
            return false;
        }
        String lower = html.toLowerCase(Locale.ROOT);
        boolean hit = false;
        for (String keyword : keywords) {
            if (keyword == null || keyword.isBlank()) {
                continue;
            }
            if (lower.contains(keyword.toLowerCase(Locale.ROOT))) {
                hit = true;
                break;
            }
        }
        if (!hit) {
            return false;
        }
        int textLen = text == null ? 0 : text.trim().length();
        return textLen < Math.max(1, minTextLength);
    }

    /**
     * 综合分类一个响应。
     *
     * @param status            HTTP 状态码
     * @param html              响应体（HTML，可能为 null）
     * @param visibleText       已提取的可见文本（用于长度判断）
     * @param responseHeaders   响应头（用于识别 Cloudflare 等挑战标记，可为 null）
     * @param blockKeywords     拦截页关键词
     * @param blockMinTextLength 拦截页文本长度阈值
     */
    public static Challenge classify(int status,
                                     String html,
                                     String visibleText,
                                     Map<String, String> responseHeaders,
                                     List<String> blockKeywords,
                                     int blockMinTextLength) {
        int textLen = visibleText == null ? 0 : visibleText.trim().length();

        // 3xx：本次未被安全跟随（跳转目标缺失/非法/跨源）。响应体通常是跳转提示页而非正文，
        // 绝不能当作成功内容返回——否则模型会拿到一句「正在跳转…」还以为读到了文章。
        if (status >= 300 && status < 400) {
            return Challenge.of(ChallengeType.UNRESOLVED_REDIRECT, false,
                    "目标页面发生了跳转但未能安全跟随（可能跳转到其他站点、缺少跳转地址，或跳转目标非法）。"
                            + "请直接使用最终的页面地址重新调用本工具");
        }

        if (status == 429) {
            return Challenge.of(ChallengeType.RATE_LIMITED, true,
                    "请求过于频繁（目标站点限流），等待几秒后重试");
        }
        if (status == 401 || status == 403) {
            return Challenge.of(ChallengeType.FORBIDDEN, true,
                    "目标网站拒绝访问或有登录墙，建议换一个公开可访问的同类页面，或稍后重试");
        }
        if (status == 404 || status == 410) {
            return Challenge.of(ChallengeType.NOT_FOUND, false,
                    "页面不存在，请检查 URL 是否拼写正确");
        }
        if (status == 503 || status >= 500) {
            return Challenge.of(ChallengeType.SERVER_ERROR, true,
                    "目标服务器暂时故障，稍后重试或换同类页面");
        }
        if (status >= 400) {
            return Challenge.of(ChallengeType.CLIENT_ERROR, false,
                    "目标网站返回错误，建议稍后重试或换同类页面");
        }

        // ---- 2xx：判断是否被「假内容」糊弄 ----
        // 非网页内容（PDF / 图片 / JSON 等）按 HTML 解析只会得到一堆乱码；
        // 而乱码在「字符数」指标看来内容充足，质量闸门拦不住——必须在这里拦住。
        // 典型触发场景：搜索结果里的 PDF 链接。
        String contentType = headerValue(responseHeaders, "content-type");
        if (!isParseableAsWebPage(contentType)) {
            return Challenge.of(ChallengeType.UNSUPPORTED_CONTENT, false,
                    "目标返回的不是网页内容（Content-Type: " + contentType + "），网页抓取工具无法解析该格式。"
                            + "如果这是 JSON 接口，请改用 http_request；如果是 PDF/图片等文件，请直接让用户下载查看");
        }

        String mitigated = headerValue(responseHeaders, "cf-mitigated");
        if (mitigated != null && mitigated.toLowerCase(Locale.ROOT).contains("challenge")) {
            return Challenge.of(ChallengeType.JS_CHALLENGE, false,
                    "目标站点下发了人机验证挑战（Cloudflare），本地 HTTP 无法通过；"
                            + "建议改用 browser 工具打开该页面（可让用户手动完成验证）");
        }

        if (isBlockPage(html, visibleText, blockKeywords, blockMinTextLength)) {
            return Challenge.of(ChallengeType.JS_CHALLENGE, false,
                    "目标页面疑似触发了网站风控/人机验证，纯 HTTP 换身份无法通过；"
                            + "建议改用 browser 工具渲染打开，或换一个同类内容的公开页面/镜像站");
        }

        if (textLen < 300 && looksLikeSpaShell(html)) {
            return Challenge.of(ChallengeType.EMPTY_SHELL, false,
                    "该页面是 JavaScript 渲染的单页应用，服务端 HTML 只有空容器、没有正文；"
                            + "建议改用 browser 工具打开该页面读取渲染后内容，或用 http_request 直接请求其 JSON 接口");
        }

        return Challenge.of(ChallengeType.NONE, false, null);
    }

    /**
     * 空壳页面特征：HTML 有一定体量（有大量脚本/样式标记）但可见文本极少，
     * 且存在常见前端框架挂载节点。
     */
    static boolean looksLikeSpaShell(String html) {
        if (html == null || html.length() < 500) {
            return false;
        }
        String lower = html.toLowerCase(Locale.ROOT);
        return lower.contains("id=\"app\"") || lower.contains("id=\"root\"")
                || lower.contains("id=\"__next\"") || lower.contains("id=\"__nuxt\"")
                || lower.contains("data-reactroot") || lower.contains("ng-version")
                || (lower.contains("<script") && lower.contains("type=\"module\""));
    }

    /**
     * 判断 Content-Type 是否可按网页解析。
     *
     * <p>缺失或未知类型一律按「可解析」处理——宁可让后续质量闸门去判断，
     * 也不要因为响应头不规范而误杀正常页面。</p>
     *
     * <p>注意不能简单地把 {@code application/x-*} 全判为不可解析：
     * {@code application/xhtml+xml} 恰恰是标准的网页类型。</p>
     */
    static boolean isParseableAsWebPage(String contentType) {
        if (contentType == null || contentType.isBlank()) {
            return true;
        }
        String lower = contentType.toLowerCase(Locale.ROOT);

        // 明确的网页类型优先放行
        if (lower.startsWith("text/html") || lower.startsWith("application/xhtml")
                || lower.startsWith("text/plain") || lower.startsWith("text/xml")
                || lower.startsWith("application/xml")) {
            return true;
        }
        // JSON 接口：能读到内容但结构会丢失，引导改用 http_request 更合适
        if (lower.contains("json")) {
            return false;
        }
        // 二进制与文档类：按文本解码只会得到乱码
        return !(lower.startsWith("application/pdf")
                || lower.startsWith("image/")
                || lower.startsWith("audio/")
                || lower.startsWith("video/")
                || lower.startsWith("application/zip")
                || lower.startsWith("application/gzip")
                || lower.startsWith("application/octet-stream")
                || lower.startsWith("application/msword")
                || lower.startsWith("application/vnd.")
                || lower.startsWith("application/x-msdownload")
                || lower.startsWith("application/x-rar")
                || lower.startsWith("application/x-7z"));
    }

    private static String headerValue(Map<String, String> headers, String name) {
        if (headers == null || headers.isEmpty() || name == null) {
            return null;
        }
        for (Map.Entry<String, String> entry : headers.entrySet()) {
            if (entry.getKey() != null && entry.getKey().equalsIgnoreCase(name)) {
                return entry.getValue();
            }
        }
        return null;
    }
}
