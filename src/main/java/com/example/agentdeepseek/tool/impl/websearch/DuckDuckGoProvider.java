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
 * DuckDuckGo 搜索通道（无 JavaScript 的静态结果页）。
 *
 * <p>为什么值得单独接一个源：在主流搜索引擎里，<b>Google 和 Bing 的 HTML 结果页都会拦自动化请求</b>，
 * 而 DuckDuckGo 的 {@code html.duckduckgo.com} 是专门给不支持 JS 的客户端准备的静态页面，
 * 用普通 HTTP 请求就能拿到可解析的结果。业界普遍把它当作「零配置、无密钥」的兜底搜索源。</p>
 *
 * <p>已知限制（必须接受，不是实现缺陷）：</p>
 * <ul>
 *   <li>对请求频率敏感，触发限制后是 <b>IP 级滑动窗口</b>，通常要等一段时间才恢复；</li>
 *   <li>结果条数少于 Bing（一般 10 条以内）；</li>
 *   <li>页面结构仍可能变化，因此解析失败要明确区分「真无结果」和「结构失效」。</li>
 * </ul>
 *
 * <p>结果链接是 {@code //duckduckgo.com/l/?uddg=<编码地址>} 形式，统一交给
 * {@link RedirectUnwrapper} 解包。</p>
 */
@Slf4j
public class DuckDuckGoProvider implements SearchProvider {

    private static final String ID = "duckduckgo";
    private static final String NAME = "DuckDuckGo";
    private static final String ENDPOINT = "https://html.duckduckgo.com/html/?q=";

    private final NetworkToolConfig config;
    private final ProxyResolver proxyResolver;

    private volatile HttpClient client;
    private volatile String clientProxyKey;

    public DuckDuckGoProvider(NetworkToolConfig config, ProxyResolver proxyResolver) {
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
        // 国内直连可达性不稳定，因此只在有代理时启用；无代理时交给 Bing 中国区与百度
        return proxyActive;
    }

    @Override
    public ProviderOutcome search(String query, int maxResults) {
        long start = System.currentTimeMillis();
        String url = ENDPOINT + encode(query);
        boolean chinese = QueryRouter.containsChinese(query);

        try {
            HttpRequest request = HttpRequest.newBuilder(URI.create(url))
                    .timeout(Duration.ofMillis(Math.max(5000, config.getFetchReadTimeout())))
                    .header("User-Agent", resolveUserAgent())
                    .header("Accept", "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8")
                    .header("Accept-Language", chinese ? "zh-CN,zh;q=0.9,en;q=0.8" : "en-US,en;q=0.9,zh-CN;q=0.8")
                    .header("Referer", "https://html.duckduckgo.com/")
                    .GET()
                    .build();

            HttpResponse<String> response = client().send(request, HttpResponse.BodyHandlers.ofString());
            long cost = System.currentTimeMillis() - start;
            int status = response.statusCode();

            if (status == 429 || status == 403) {
                return ProviderOutcome.failed(ID, NAME,
                        "触发访问限制（HTTP " + status + "），请稍后重试", cost);
            }
            if (status >= 400) {
                return ProviderOutcome.failed(ID, NAME, "HTTP " + status, cost);
            }

            String html = response.body();
            if (html == null || html.isBlank()) {
                return ProviderOutcome.failed(ID, NAME, "返回内容为空", cost);
            }

            Document doc = Jsoup.parse(html);
            Elements items = doc.select("div.result");

            if (items.isEmpty()) {
                String text = doc.text().toLowerCase(Locale.ROOT);
                if (text.contains("anomaly") || text.contains("unusual traffic")
                        || text.contains("blocked") || text.contains("异常流量")) {
                    return ProviderOutcome.failed(ID, NAME,
                            "触发访问限制（疑似 IP 级限流），请稍后重试", cost);
                }
                return ProviderOutcome.empty(ID, NAME, "未解析出结果条目（页面结构可能变化）", cost);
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

    /** 解析每条结果：{@code a.result__a} 提供标题与链接，{@code .result__snippet} 提供摘要 */
    List<SearchHit> parseItems(Elements items, int maxResults) {
        List<SearchHit> hits = new ArrayList<>();
        int rank = 1;
        for (Element item : items) {
            if (hits.size() >= maxResults) {
                break;
            }
            Element anchor = item.selectFirst("a.result__a");
            if (anchor == null) {
                continue;
            }
            String title = anchor.text().trim();
            String href = anchor.attr("href");
            String realUrl = RedirectUnwrapper.unwrap(href);
            if (title.isEmpty() && realUrl.isEmpty()) {
                continue;
            }
            Element snippetEl = item.selectFirst(".result__snippet");
            String snippet = snippetEl == null ? "" : snippetEl.text().replaceAll("\\s+", " ").trim();
            hits.add(SearchHit.of(title, realUrl, snippet, ID, rank++));
        }
        return hits;
    }

    private String encode(String query) {
        return URLEncoder.encode(query, StandardCharsets.UTF_8).replace("+", "%20");
    }

    private String resolveUserAgent() {
        String ua = config.getFetchUserAgent();
        return (ua == null || ua.isBlank())
                ? "Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15_7) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Safari/537.36"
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
