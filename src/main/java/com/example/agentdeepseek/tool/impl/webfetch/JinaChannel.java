package com.example.agentdeepseek.tool.impl.webfetch;

import com.example.agentdeepseek.config.NetworkToolConfig;
import com.example.agentdeepseek.config.ProxyResolver;
import lombok.extern.slf4j.Slf4j;

import java.net.InetSocketAddress;
import java.net.Proxy;
import java.net.ProxySelector;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;

/**
 * Jina Reader 通道：经第三方渲染服务抓取。
 *
 * <p>能力边界：Jina 侧用无头浏览器渲染页面，因此对「JavaScript 动态渲染」「反爬验证页」
 * 这类本地 HTTP 拿不到的内容有效，返回的已经是干净的 Markdown 正文。</p>
 *
 * <p>启用条件（四条全部满足，缺一不可）：</p>
 * <ol>
 *   <li>配置开关打开；</li>
 *   <li>目标不是内网地址（内网内容不得外发）；</li>
 *   <li>不在配额冷却期内——遇到 429 会进入冷却，期间直接跳过，避免持续消耗额度并拖慢整体链路；</li>
 *   <li>本机有可用代理——Jina 服务国内直连不可达，无代理时调用必然超时，不如直接跳过省一轮等待。</li>
 * </ol>
 *
 * <p>请求身份：必须使用工具型 UA。实测 Jina 对「浏览器 UA 的自动化请求」返回 403，
 * 伪装成浏览器反而会被挡在门外。</p>
 */
@Slf4j
public class JinaChannel implements FetchChannel {

    private static final String NAME = "Jina Reader";

    /** 配置缺失时的兜底地址 */
    private static final String DEFAULT_BASE_URL = "https://r.jina.ai/";

    /** Jina 响应里正文的起始标记 */
    private static final String CONTENT_MARKER = "Markdown Content:";

    /** Jina 响应里标题的标记 */
    private static final String TITLE_MARKER = "Title:";

    private final NetworkToolConfig config;
    private final ProxyResolver proxyResolver;

    /** 按代理状态重建的 HTTP 客户端 */
    private volatile HttpClient client;
    private volatile String clientProxyKey;

    /** 配额受限后的冷却截止时间（epoch ms） */
    private volatile long cooldownUntilMs = 0L;

    public JinaChannel(NetworkToolConfig config, ProxyResolver proxyResolver) {
        this.config = config;
        this.proxyResolver = proxyResolver;
    }

    @Override
    public String name() {
        return NAME;
    }

    @Override
    public boolean isApplicable(boolean privateTarget) {
        if (!config.isFetchJinaEnabled()) {
            return false;
        }
        if (privateTarget) {
            log.debug("目标为内网/私有地址，跳过 Jina Reader（避免内网信息发送给第三方服务）");
            return false;
        }
        if (isCoolingDown()) {
            log.debug("Jina Reader 处于配额冷却期，跳过");
            return false;
        }
        if (!proxyResolver.isProxyActive()) {
            log.debug("未检测到可用本地代理，跳过 Jina Reader（其国内直连不可达）");
            return false;
        }
        return true;
    }

    @Override
    public FetchOutcome fetch(String url, boolean privateTarget) {
        long start = System.currentTimeMillis();
        String jinaUrl = resolveBaseUrl() + url;

        try {
            HttpRequest.Builder builder = HttpRequest.newBuilder(URI.create(jinaUrl))
                    .timeout(Duration.ofMillis(resolveTimeoutMs()))
                    .header("User-Agent", resolveUserAgent())
                    .header("Accept", "text/plain, text/markdown, */*")
                    .GET();

            String apiKey = config.getFetchJinaApiKey();
            if (apiKey != null && !apiKey.isBlank()) {
                builder.header("Authorization", "Bearer " + apiKey.trim());
            }

            HttpResponse<String> response = client().send(builder.build(), HttpResponse.BodyHandlers.ofString());
            long cost = System.currentTimeMillis() - start;
            int status = response.statusCode();

            if (status == 429) {
                enterCooldown();
                log.warn("Jina Reader 配额受限（HTTP 429），冷却 {}s 内跳过: {}",
                        Math.max(1, config.getFetchJinaCooldownSeconds()), url);
                return FetchOutcome.failed(NAME, "Jina Reader 配额受限（HTTP 429）",
                        "抓取服务额度已用尽，本次已降级为本地抓取", cost);
            }
            if (status >= 400) {
                log.warn("Jina Reader 抓取失败（HTTP {}）: {}", status, url);
                return FetchOutcome.failed(NAME, "Jina Reader 返回 HTTP " + status,
                        "渲染服务不可用，本次已降级为本地抓取", cost);
            }

            String body = response.body();
            if (body == null || body.isBlank()) {
                log.warn("Jina Reader 返回空内容（{}ms）: {}", cost, url);
                return FetchOutcome.failed(NAME, "Jina Reader 返回空内容",
                        "渲染服务未返回内容，本次已降级为本地抓取", cost);
            }

            String title = extractTitle(body);
            String content = extractContent(body);
            if (content.isBlank()) {
                return FetchOutcome.failed(NAME, "Jina Reader 响应中没有正文段",
                        "渲染服务返回格式异常，本次已降级为本地抓取", cost);
            }

            log.info("Jina Reader 抓取成功: {}（{}ms, {} 字符）", url, cost, content.length());
            return FetchOutcome.success(NAME + "（经代理渲染抓取）", content,
                    FetchOutcome.ContentKind.MARKDOWN, title, cost);

        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return FetchOutcome.failed(NAME, "请求被中断", "抓取被中断，可稍后重试",
                    System.currentTimeMillis() - start);
        } catch (Exception e) {
            long cost = System.currentTimeMillis() - start;
            log.warn("Jina Reader 抓取异常（{}）: {} - {}", e.getClass().getSimpleName(), url, e.getMessage());
            return FetchOutcome.failed(NAME, "Jina Reader 请求异常：" + e.getClass().getSimpleName(),
                    "渲染服务暂不可用，本次已降级为本地抓取", cost);
        }
    }

    // ==================== 内部 ====================

    private boolean isCoolingDown() {
        return System.currentTimeMillis() < cooldownUntilMs;
    }

    private void enterCooldown() {
        int seconds = Math.max(1, config.getFetchJinaCooldownSeconds());
        cooldownUntilMs = System.currentTimeMillis() + seconds * 1000L;
    }

    private String resolveBaseUrl() {
        String base = config.getFetchJinaReaderUrl();
        if (base == null || base.isBlank()) {
            base = DEFAULT_BASE_URL;
        }
        return base.endsWith("/") ? base : base + "/";
    }

    private long resolveTimeoutMs() {
        return config.getFetchJinaTimeoutMs() > 0 ? config.getFetchJinaTimeoutMs() : 20_000L;
    }

    private String resolveUserAgent() {
        String ua = config.getFetchJinaUserAgent();
        return (ua == null || ua.isBlank()) ? "CodeCraft-WebFetch/2.0" : ua.trim();
    }

    /** 从 Jina 响应头提取标题（形如 {@code Title: xxx}） */
    static String extractTitle(String body) {
        if (body == null) {
            return null;
        }
        for (String line : body.split("\n", 20)) {
            String trimmed = line.trim();
            if (trimmed.startsWith(TITLE_MARKER)) {
                String title = trimmed.substring(TITLE_MARKER.length()).trim();
                return title.isEmpty() ? null : title;
            }
            if (trimmed.startsWith(CONTENT_MARKER)) {
                break;
            }
        }
        return null;
    }

    /** 只保留 {@code Markdown Content:} 之后的正文，避免把元信息塞给模型 */
    static String extractContent(String body) {
        if (body == null) {
            return "";
        }
        int index = body.indexOf(CONTENT_MARKER);
        if (index < 0) {
            return body.strip();
        }
        return body.substring(index + CONTENT_MARKER.length()).strip();
    }

    /** 按代理状态重建客户端：用户中途开关代理后无需重启即可生效 */
    private HttpClient client() {
        String key = proxyResolver.signature();
        HttpClient current = client;
        if (current != null && key.equals(clientProxyKey)) {
            return current;
        }
        synchronized (this) {
            if (client == null || !key.equals(clientProxyKey)) {
                client = buildClient();
                clientProxyKey = key;
                log.info("Jina 通道网络模式变更: {}", proxyResolver.describe());
            }
            return client;
        }
    }

    private HttpClient buildClient() {
        HttpClient.Builder builder = HttpClient.newBuilder()
                .connectTimeout(Duration.ofMillis(config.getFetchConnectTimeout()))
                .followRedirects(HttpClient.Redirect.NORMAL)
                .version(HttpClient.Version.HTTP_2);

        Proxy proxy = proxyResolver.resolve();
        if (proxy != Proxy.NO_PROXY && proxy.address() instanceof InetSocketAddress address) {
            builder.proxy(ProxySelector.of(address));
        }
        return builder.build();
    }
}
