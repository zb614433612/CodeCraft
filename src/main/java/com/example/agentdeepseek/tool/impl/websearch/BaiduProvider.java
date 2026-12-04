package com.example.agentdeepseek.tool.impl.websearch;

import com.example.agentdeepseek.config.NetworkToolConfig;
import com.example.agentdeepseek.config.ProxyResolver;
import lombok.extern.slf4j.Slf4j;
import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
import org.jsoup.nodes.Element;
import org.jsoup.select.Elements;

import java.net.InetSocketAddress;
import java.net.Proxy;
import java.net.ProxySelector;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * 百度搜索通道（HTML 结果页）。
 *
 * <p>百度没有公开的机器可读结果端点，只能解析 HTML，因此它是三个通道里最脆弱的一个，
 * 定位是<b>中文兜底</b>——只有当 Bing 中国区与 DuckDuckGo 都没给出足够结果时才轮到它。</p>
 *
 * <p>一个已知限制：百度的结果链接是 {@code www.baidu.com/link?url=...} 形式的跳转链，
 * 解包它需要额外发起一次请求（成本与延迟都不划算），因此这里<b>保留原始链接</b>。
 * 上层若用网页抓取工具打开这类链接，会因为跨域限制被中止——但提示里会给出最终地址，
 * 属于可接受的降级路径。</p>
 */
@Slf4j
public class BaiduProvider implements SearchProvider {

    private static final String ID = "baidu";
    private static final String NAME = "百度";
    private static final String ENDPOINT = "https://www.baidu.com/s?wd=";

    /** 反爬/验证页特征词 */
    private static final List<String> ANTI_BOT_MARKERS = List.of(
            "请输入验证码", "安全验证", "人机验证", "异常流量", "unusual traffic", "verify you are human");

    private final NetworkToolConfig config;
    private final ProxyResolver proxyResolver;

    private volatile HttpClient client;
    private volatile String clientProxyKey;

    public BaiduProvider(NetworkToolConfig config, ProxyResolver proxyResolver) {
        this.config = config;
        this.proxyResolver = proxyResolver;
    }

    @Override
    public String id() {
        return ID;
    }

    @Override
    public String displayName() {
        return NAME;
    }

    @Override
    public boolean isApplicable(boolean proxyActive) {
        // 百度国内可直连；走海外代理时反而容易被风控，因此仅在国内直连模式启用
        return !proxyActive;
    }

    @Override
    public ProviderOutcome search(String query, int maxResults) {
        long start = System.currentTimeMillis();
        String url = ENDPOINT + encode(query);

        try {
            HttpRequest request = HttpRequest.newBuilder(URI.create(url))
                    .timeout(Duration.ofMillis(Math.max(5000, config.getFetchReadTimeout())))
                    .header("User-Agent", resolveUserAgent())
                    .header("Accept", "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8")
                    .header("Accept-Language", "zh-CN,zh;q=0.9")
                    .GET()
                    .build();

            HttpResponse<String> response = client().send(request, HttpResponse.BodyHandlers.ofString());
            long cost = System.currentTimeMillis() - start;
            int status = response.statusCode();

            if (status >= 400) {
                return ProviderOutcome.failed(ID, NAME, "HTTP " + status, cost);
            }

            String html = response.body();
            if (html == null || html.isBlank()) {
                return ProviderOutcome.failed(ID, NAME, "返回内容为空", cost);
            }

            Document doc = Jsoup.parse(html);

            if (isAntiBotPage(doc)) {
                return ProviderOutcome.failed(ID, NAME, "触发反爬/验证页", cost);
            }

            Elements items = doc.select("div.result, div.c-container");
            if (items.isEmpty()) {
                items = doc.select("#content_left > div");
            }
            if (items.isEmpty()) {
                return ProviderOutcome.empty(ID, NAME, "解析 0 条（选择器可能失效）", cost);
            }

            List<SearchHit> hits = parseItems(items, maxResults);
            if (hits.isEmpty()) {
                return ProviderOutcome.empty(ID, NAME, "解析 0 条（选择器可能失效）", cost);
            }
            return ProviderOutcome.success(ID, NAME, hits, cost);

        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return ProviderOutcome.failed(ID, NAME, "请求被中断", System.currentTimeMillis() - start);
        } catch (java.net.http.HttpTimeoutException e) {
            return ProviderOutcome.failed(ID, NAME, "连接超时", System.currentTimeMillis() - start);
        } catch (Exception e) {
            long cost = System.currentTimeMillis() - start;
            log.warn("{} 搜索失败: {}", NAME, e.getMessage());
            return ProviderOutcome.failed(ID, NAME,
                    "请求失败（" + e.getClass().getSimpleName() + "）", cost);
        }
    }

    List<SearchHit> parseItems(Elements items, int maxResults) {
        List<SearchHit> hits = new ArrayList<>();
        int rank = 1;
        for (Element item : items) {
            if (hits.size() >= maxResults) {
                break;
            }
            Element titleEl = item.selectFirst("h3 a, .t a, a.c-title");
            if (titleEl == null) {
                continue;
            }
            String title = titleEl.text().trim();
            String href = titleEl.attr("href");
            if (title.isEmpty() && href.isEmpty()) {
                continue;
            }
            Element snippetEl = item.selectFirst(".c-abstract, .c-span-last, .c-color-text");
            String snippet = snippetEl == null ? "" : snippetEl.text().replaceAll("\\s+", " ").trim();
            hits.add(SearchHit.of(title, href, snippet, ID, rank++));
        }
        return hits;
    }

    private boolean isAntiBotPage(Document doc) {
        if (doc == null) {
            return false;
        }
        String title = doc.title() == null ? "" : doc.title().toLowerCase(Locale.ROOT);
        if (title.contains("captcha") || title.contains("验证")) {
            return true;
        }
        String text = doc.text();
        // 正常结果页通常很长，且页面里可能带有「安全验证」之类的链接文案；
        // 只有在页面整体偏短时才用关键词判定，避免把正常结果页误判为验证页
        if (text.length() > 5000) {
            return false;
        }
        String lower = text.toLowerCase(Locale.ROOT);
        for (String marker : ANTI_BOT_MARKERS) {
            if (lower.contains(marker)) {
                return true;
            }
        }
        return false;
    }

    private String encode(String query) {
        return URLEncoder.encode(query, StandardCharsets.UTF_8).replace("+", "%20");
    }

    private String resolveUserAgent() {
        String ua = config.getFetchUserAgent();
        return (ua == null || ua.isBlank())
                ? "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Safari/537.36"
                : ua;
    }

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
