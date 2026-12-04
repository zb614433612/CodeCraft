package com.example.agentdeepseek.tool.impl.webfetch;

import java.net.URI;
import java.util.Locale;

/**
 * URL 安全校验：协议白名单 + 主机合法性 + 内网地址识别。
 *
 * <p>内网识别的用途有两个：</p>
 * <ol>
 *   <li><b>隐私闸门</b>：内网地址绝不允许发送给 Jina Reader 等第三方服务，
 *       否则等于把公司内网拓扑与内部页面内容交给外部；</li>
 *   <li><b>降级策略</b>：内网地址直接跳过所有第三方通道，只走本地抓取。</li>
 * </ol>
 *
 * <p>注意：这里的判定是「保守优先」——拿不准的一律按内网处理，宁可少走一条通道，
 * 也不泄露内网信息。</p>
 */
public final class UrlSafety {

    /** URL 长度上限（与主流 agent 工具保持一致，防止超长 URL 触发异常行为） */
    public static final int MAX_URL_LENGTH = 2048;

    private UrlSafety() {
    }

    /**
     * 校验结果。
     *
     * @param ok         是否通过校验
     * @param uri        解析后的 URI（ok=false 时为 null）
     * @param privateHost 是否内网/私有地址（仅 ok=true 时有意义）
     * @param error      校验失败原因（ok=true 时为 null）
     */
    public record CheckResult(boolean ok, URI uri, boolean privateHost, String error) {

        public static CheckResult ok(URI uri, boolean privateHost) {
            return new CheckResult(true, uri, privateHost, null);
        }

        public static CheckResult fail(String error) {
            return new CheckResult(false, null, false, error);
        }
    }

    /**
     * 校验 URL：仅 http/https、必须有主机名、长度不超过上限。
     */
    public static CheckResult check(String url) {
        if (url == null || url.isBlank()) {
            return CheckResult.fail("URL 不能为空。请提供完整地址，例如：{\"url\": \"https://docs.oracle.com/en/java/\"}");
        }
        String trimmed = url.trim();
        if (trimmed.length() > MAX_URL_LENGTH) {
            return CheckResult.fail("URL 过长（" + trimmed.length() + " 字符，上限 " + MAX_URL_LENGTH + "）");
        }

        URI uri;
        try {
            uri = new URI(trimmed);
        } catch (Exception e) {
            return CheckResult.fail("URL 格式不合法（" + e.getMessage() + "）。请检查是否包含协议前缀（如 https://），且不含多余空格或非法字符。");
        }

        String scheme = uri.getScheme() == null ? "" : uri.getScheme().toLowerCase(Locale.ROOT);
        if (!"http".equals(scheme) && !"https".equals(scheme)) {
            return CheckResult.fail("仅支持 http/https 协议的网页地址，当前 URL：" + trimmed);
        }
        if (uri.getHost() == null || uri.getHost().isBlank()) {
            return CheckResult.fail("URL 缺少主机名：" + trimmed);
        }
        // 内嵌凭据的 URL 一律拒绝：这类地址一旦交给第三方抓取服务，等于把账号密码送出去
        if (uri.getUserInfo() != null && !uri.getUserInfo().isBlank()) {
            return CheckResult.fail("URL 中包含账号密码信息，出于安全考虑已拒绝。"
                    + "请改为通过 http_request 携带认证头访问，或使用无需凭据的公开地址");
        }

        return CheckResult.ok(uri, isPrivateHost(uri.getHost()));
    }

    /**
     * 判断主机是否为内网 / 私有地址。
     *
     * <p>覆盖范围：</p>
     * <ul>
     *   <li>保留域名：localhost / *.localhost / *.local / *.internal / *.lan / *.home</li>
     *   <li>IPv4：回环 127.x、10.x、172.16-31.x、192.168.x、链路本地 169.254.x、0.x</li>
     *   <li>IPv6：回环 ::1、ULA fc00::/7、链路本地 fe80::/10</li>
     * </ul>
     *
     * <p>形似 IP 实为域名的（如 {@code 1.2.3.example}）按公网域名处理——解析失败会由连接层兜底。</p>
     */
    public static boolean isPrivateHost(String host) {
        if (host == null || host.isBlank()) {
            return true;
        }
        String h = host.trim().toLowerCase(Locale.ROOT);
        if (h.startsWith("[") && h.endsWith("]") && h.length() > 2) {
            h = h.substring(1, h.length() - 1);   // IPv6 字面量
        }
        if (h.equals("localhost") || h.endsWith(".localhost") || h.endsWith(".local")
                || h.endsWith(".internal") || h.endsWith(".lan") || h.endsWith(".home")) {
            return true;
        }
        if (h.contains(":")) {
            // IPv6：全零、回环
            if (h.equals("::") || h.equals("::1") || h.equals("0:0:0:0:0:0:0:1")) {
                return true;
            }
            // IPv4 映射/兼容地址（如 ::ffff:10.0.0.1、::ffff:192.168.1.1）：
            // 这类地址实际指向 IPv4 主机，必须按内嵌的 IPv4 判定，否则内网地址会被误判为公网
            int lastColon = h.lastIndexOf(':');
            if (lastColon > 0 && lastColon < h.length() - 1) {
                String tail = h.substring(lastColon + 1);
                if (tail.indexOf('.') > 0) {
                    return isPrivateHost(tail);
                }
            }
            // ULA fc00::/7、链路本地 fe80::/10
            return h.startsWith("fc") || h.startsWith("fd") || h.startsWith("fe80");
        }
        String[] parts = h.split("\\.");
        if (parts.length == 4) {
            try {
                int a = Integer.parseInt(parts[0]);
                int b = Integer.parseInt(parts[1]);
                if (a == 127 || a == 10 || a == 0) {
                    return true;                    // 回环 / 10.x / 本网络
                }
                if (a == 172 && b >= 16 && b <= 31) {
                    return true;                    // 172.16-31.x
                }
                if (a == 192 && b == 168) {
                    return true;                    // 192.168.x
                }
                if (a == 169 && b == 254) {
                    return true;                    // 链路本地
                }
                return false;
            } catch (NumberFormatException e) {
                return false;                       // 形似 IP 实为域名，按公网域名处理
            }
        }
        return false;
    }

    /**
     * 判断两个 URL 是否同源（协议 + 端口 + 主机一致，忽略 www. 前缀）。
     * 用于重定向收紧：只跟随同源跳转，跨源一律中止后交由上层决策。
     */
    public static boolean isSameOrigin(URI from, URI to) {
        if (from == null || to == null) {
            return false;
        }
        if (!normalizeScheme(from).equals(normalizeScheme(to))) {
            return false;
        }
        if (effectivePort(from) != effectivePort(to)) {
            return false;
        }
        return normalizeHost(from.getHost()).equals(normalizeHost(to.getHost()));
    }

    private static String normalizeScheme(URI uri) {
        String s = uri.getScheme();
        return s == null ? "" : s.toLowerCase(Locale.ROOT);
    }

    private static String normalizeHost(String host) {
        if (host == null) {
            return "";
        }
        String h = host.toLowerCase(Locale.ROOT);
        return h.startsWith("www.") ? h.substring(4) : h;
    }

    private static int effectivePort(URI uri) {
        if (uri.getPort() > 0) {
            return uri.getPort();
        }
        return "https".equalsIgnoreCase(uri.getScheme()) ? 443 : 80;
    }
}
