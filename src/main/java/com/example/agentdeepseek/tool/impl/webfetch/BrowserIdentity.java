package com.example.agentdeepseek.tool.impl.webfetch;

import com.example.agentdeepseek.config.NetworkToolConfig;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * 浏览器身份：UA 池、UA 档案（含配套客户端提示头）、请求头构造。
 *
 * <p>核心设计：<b>UA 与客户端提示头必须互相自洽</b>。现代风控会交叉校验
 * {@code User-Agent} 里的浏览器版本/平台与 {@code sec-ch-ua-*} 是否矛盾——
 * 一个声称 Chrome 131 + Windows 的请求却发了 macOS 的平台提示，等于自己举手说「我是机器人」。
 * 因此这里从 UA 字符串反推品牌、版本、平台，自动生成配套提示头。</p>
 *
 * <p>UA 选择策略：同一域名稳定使用同一条 UA（避免同站 UA 频繁跳变触发风控），
 * 仅在失败重试时按次序轮换（用于突破基于 UA 的黑名单）。</p>
 */
public final class BrowserIdentity {

    /** UA 池为空且兜底 UA 也缺失时的最后防线 */
    private static final String FALLBACK_UA =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Safari/537.36";

    private BrowserIdentity() {
    }

    /**
     * UA 档案：UA 字符串 + 对应客户端提示头。
     *
     * @param userAgent UA 原文
     * @param secChUa   sec-ch-ua 头值；Firefox / Safari 等非 Chromium 系为 null
     * @param platform  sec-ch-ua-platform 值；无提示头时为 null
     */
    public record UserAgentProfile(String userAgent, String secChUa, String platform) {

        /** 依据 UA 字符串推导配套客户端提示头 */
        public static UserAgentProfile of(String ua) {
            String value = ua == null ? "" : ua.trim();
            String brand = null;
            String marker = null;
            if (value.contains("Edg/")) {
                brand = "Microsoft Edge";
                marker = "Edg/";
            } else if (value.contains("Chrome/")) {
                brand = "Google Chrome";
                marker = "Chrome/";
            }
            if (brand == null) {
                return new UserAgentProfile(value, null, null);   // Firefox / Safari 不使用 client hints
            }
            String version = extractDigitsAfter(value, marker);
            if (version == null) {
                return new UserAgentProfile(value, null, null);
            }
            String platform = null;
            if (value.contains("Windows")) {
                platform = "Windows";
            } else if (value.contains("Macintosh") || value.contains("Mac OS X")) {
                platform = "macOS";
            } else if (value.contains("Android")) {
                platform = "Android";
            } else if (value.contains("Linux")) {
                platform = "Linux";
            }
            String secChUa = "\"" + brand + "\";v=\"" + version + "\", \"Chromium\";v=\""
                    + version + "\", \"Not_A Brand\";v=\"24\"";
            return new UserAgentProfile(value, secChUa, platform);
        }

        private static String extractDigitsAfter(String text, String marker) {
            int index = text.indexOf(marker);
            if (index < 0) {
                return null;
            }
            int start = index + marker.length();
            int end = start;
            while (end < text.length() && Character.isDigit(text.charAt(end))) {
                end++;
            }
            return end > start ? text.substring(start, end) : null;
        }
    }

    /**
     * 解析 UA 池：优先配置的多条 UA；为空时回退单值兜底 UA；极端情况用内置常量。
     */
    public static List<String> resolvePool(NetworkToolConfig config) {
        List<String> result = new ArrayList<>();
        if (config.getFetchUserAgents() != null) {
            for (String ua : config.getFetchUserAgents()) {
                if (ua != null && !ua.isBlank()) {
                    result.add(ua.trim());
                }
            }
        }
        if (result.isEmpty()) {
            String fallback = config.getFetchUserAgent();
            result.add(fallback == null || fallback.isBlank() ? FALLBACK_UA : fallback.trim());
        }
        return result;
    }

    /**
     * 选择 UA 下标：同域名基准一致（避免同站 UA 频繁变化触发风控），重试时按 attempt 轮换。
     */
    public static int pickIndex(String host, int attempt, int poolSize) {
        if (poolSize <= 0) {
            return 0;
        }
        String key = host == null ? "" : host;
        int base = Math.floorMod(key.hashCode(), poolSize);
        int offset = Math.floorMod(Math.max(0, attempt), poolSize);
        return (base + offset) % poolSize;
    }

    /**
     * 构造浏览器级请求头。
     *
     * <p>为什么带这么多「无用」的头：真实浏览器导航请求会带 Sec-Fetch-* 系列与
     * Upgrade-Insecure-Requests，缺了它们反而是强信号。这里按真实导航请求的形态补齐。</p>
     *
     * @param profile UA 档案
     * @param referer 可选 Referer（站内跳转链路更可信），为空则不带
     */
    public static Map<String, String> browserHeaders(UserAgentProfile profile, String referer) {
        Map<String, String> headers = new LinkedHashMap<>();
        headers.put("User-Agent", profile.userAgent());
        headers.put("Accept", "text/html,application/xhtml+xml,application/xml;q=0.9,image/avif,image/webp,*/*;q=0.8");
        headers.put("Accept-Language", "zh-CN,zh;q=0.9,en-US;q=0.8,en;q=0.7");
        // 现代浏览器都支持 br；只声明 gzip 是一个弱信号（能否真正解码由客户端能力决定）
        headers.put("Accept-Encoding", "gzip, deflate, br");
        headers.put("Sec-Fetch-Dest", "document");
        headers.put("Sec-Fetch-Mode", "navigate");
        headers.put("Sec-Fetch-Site", referer == null || referer.isBlank() ? "none" : "same-origin");
        headers.put("Sec-Fetch-User", "?1");
        headers.put("Upgrade-Insecure-Requests", "1");
        if (profile.secChUa() != null) {
            headers.put("sec-ch-ua", profile.secChUa());
            headers.put("sec-ch-ua-mobile", "?0");
            if (profile.platform() != null) {
                headers.put("sec-ch-ua-platform", "\"" + profile.platform() + "\"");
            }
        }
        if (referer != null && !referer.isBlank()) {
            headers.put("Referer", referer);
        }
        return headers;
    }

    /** 以域名根地址作为 Referer（比裸请求更接近真实浏览行为） */
    public static String siteRootReferer(String host) {
        if (host == null || host.isBlank()) {
            return null;
        }
        return "https://" + host.trim().toLowerCase(Locale.ROOT) + "/";
    }
}
