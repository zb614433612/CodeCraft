package com.example.agentdeepseek.tool.impl.websearch;

import java.net.URI;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.Locale;

/**
 * 搜索引擎跳转链解包器。
 *
 * <p>为什么必须解包：搜索引擎返回的结果链接绝大多数是自家跳转链。若原样交给上层，
 * 使用者拿到的是一串看着像广告的地址；更严重的是，网页抓取工具对跨域跳转默认是收紧的
 * （只跟随同源），跳转链会导致抓取被中止，白绕一圈。</p>
 *
 * <p>覆盖的三种形态：</p>
 * <ul>
 *   <li><b>Bing ck/a</b>：{@code bing.com/ck/a?...&u=a1<base64url>}（老式，需 base64 解码）</li>
 *   <li><b>Bing url 参数</b>：部分场景用 {@code ?url=<编码后的真实地址>}</li>
 *   <li><b>DuckDuckGo</b>：{@code //duckduckgo.com/l/?uddg=<编码后的真实地址>}（协议相对地址）</li>
 * </ul>
 *
 * <p>解包失败一律回退原地址——宁可给一个跳转链，也不能丢结果。</p>
 */
public final class RedirectUnwrapper {

    private RedirectUnwrapper() {
    }

    /** 统一入口：识别并解包各引擎跳转链；识别不出则原样返回 */
    public static String unwrap(String url) {
        if (url == null || url.isBlank()) {
            return "";
        }
        String current = url.trim();

        // 协议相对地址（DuckDuckGo 常见 //duckduckgo.com/...）补全协议
        if (current.startsWith("//")) {
            current = "https:" + current;
        }

        String afterDdg = unwrapDuckDuckGo(current);
        if (!afterDdg.equals(current)) {
            return afterDdg;
        }
        return unwrapBing(afterDdg);
    }

    /**
     * DuckDuckGo：{@code //duckduckgo.com/l/?uddg=<URL编码的真实地址>&rut=...}
     */
    static String unwrapDuckDuckGo(String url) {
        // 结果页里除协议相对（//…）外，还存在只含路径的相对形式（/l/?uddg=…），
        // 这类地址无法从自身推断主机，而它必然属于引擎自身域名，直接补全后继续解析
        String candidate = url;
        if (candidate.startsWith("/") && !candidate.startsWith("//")) {
            candidate = "https://duckduckgo.com" + candidate;
        }
        if (!isHost(candidate, "duckduckgo.com")) {
            return url;
        }
        String encoded = extractParam(candidate, "uddg");
        if (encoded == null || encoded.isBlank()) {
            return url;
        }
        try {
            String decoded = URLDecoder.decode(encoded, StandardCharsets.UTF_8);
            return looksLikeHttpUrl(decoded) ? decoded : url;
        } catch (Exception e) {
            return url;
        }
    }

    /**
     * Bing 跳转链：
     * <ol>
     *   <li>{@code ck/a?...&u=a1<base64url>} —— base64 解出真实地址</li>
     *   <li>{@code apiclick.aspx?...&url=<编码后的真实地址>} —— 直接取 url 参数</li>
     * </ol>
     */
    static String unwrapBing(String url) {
        if (!isHost(url, "bing.com")) {
            return url;
        }

        // 形态一：u=a1<base64url>
        int ckIdx = url.indexOf("&u=a1");
        if (ckIdx >= 0) {
            String b64 = url.substring(ckIdx + 5);
            int amp = b64.indexOf('&');
            if (amp >= 0) {
                b64 = b64.substring(0, amp);
            }
            try {
                // base64url 补齐 padding
                int pad = b64.length() % 4;
                if (pad == 1) {
                    return url;            // 长度非法，无法解码
                }
                if (pad == 2) {
                    b64 += "==";
                } else if (pad == 3) {
                    b64 += "=";
                }
                byte[] decoded = Base64.getUrlDecoder().decode(b64);
                String real = new String(decoded, StandardCharsets.UTF_8);
                if (looksLikeHttpUrl(real)) {
                    return real;
                }
            } catch (Exception ignore) {
                // 回退下方的 url 参数形态
            }
        }

        // 形态二：url=<编码后的真实地址>
        String encoded = extractParam(url, "url");
        if (encoded != null && !encoded.isBlank()) {
            try {
                String decoded = URLDecoder.decode(encoded, StandardCharsets.UTF_8);
                if (looksLikeHttpUrl(decoded)) {
                    return decoded;
                }
            } catch (Exception ignore) {
                // 保持原样
            }
        }
        return url;
    }

    // ==================== 辅助 ====================

    /**
     * 按参数名精确取值。
     *
     * <p>必须校验参数边界（前面是 {@code ?} 或 {@code &}）：否则 {@code surl=} 会被
     * 当成 {@code url=} 命中，解出一段错误地址——而 Bing 的结果链接里确实存在
     * 以 {@code url} 结尾的其他参数名。</p>
     */
    private static String extractParam(String url, String name) {
        String needle = name + "=";
        int from = 0;
        while (from < url.length()) {
            int idx = url.indexOf(needle, from);
            if (idx < 0) {
                return null;
            }
            boolean boundary = idx == 0
                    || url.charAt(idx - 1) == '?'
                    || url.charAt(idx - 1) == '&';
            if (boundary) {
                String value = url.substring(idx + needle.length());
                int amp = value.indexOf('&');
                if (amp >= 0) {
                    value = value.substring(0, amp);
                }
                return value;
            }
            from = idx + 1;
        }
        return null;
    }

    /** 判断地址是否属于指定域名（含子域） */
    private static boolean isHost(String url, String domain) {
        try {
            String host = URI.create(url).getHost();
            if (host == null) {
                return false;
            }
            String lower = host.toLowerCase(Locale.ROOT);
            return lower.equals(domain) || lower.endsWith("." + domain);
        } catch (Exception e) {
            return false;
        }
    }

    private static boolean looksLikeHttpUrl(String value) {
        if (value == null || value.isBlank()) {
            return false;
        }
        String lower = value.toLowerCase(Locale.ROOT);
        return lower.startsWith("http://") || lower.startsWith("https://");
    }
}
