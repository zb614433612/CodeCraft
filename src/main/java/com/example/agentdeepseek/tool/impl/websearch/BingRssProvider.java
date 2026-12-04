package com.example.agentdeepseek.tool.impl.websearch;

import com.example.agentdeepseek.config.NetworkToolConfig;
import com.example.agentdeepseek.config.ProxyResolver;
import lombok.extern.slf4j.Slf4j;
import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
import org.jsoup.nodes.Element;
import org.jsoup.parser.Parser;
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

/**
 * Bing 搜索通道（使用机器可读的 RSS 输出）。
 *
 * <p><b>这是本次重构最关键的一处改动</b>。旧实现抓的是 Bing 的 HTML 结果页，
 * 需要解析 {@code li.b_algo} 这类样式类选择器——一旦 Bing 返回降级页面或调整样式，
 * 要么解析 0 条、要么把广告模块当成结果。而且 HTML 结果页是反爬的重点目标。</p>
 *
 * <p>RSS 端点（{@code /search?q=...&format=rss}）与 HTML 结果页<b>共用同一索引</b>，
 * 但它是提供给集成方使用的机器可读格式：结构是标准 RSS 2.0、字段稳定、
 * 不会弹人机验证。业界多个项目明确把它当作「无密钥场景的唯一通用搜索入口」。</p>
 *
 * <p>两个必须处理的细节：</p>
 * <ol>
 *   <li><b>区域重定向</b>：{@code www.bing.com} 可能 302 到 {@code cn.bing.com}，
 *       这是正常行为，因此本通道的客户端允许跟随跨域跳转（与网页抓取通道的收紧策略不同）；</li>
 *   <li><b>200 不等于成功</b>：反爬挑战页也可能返回 200。因此必须校验响应体确实是 RSS
 *       （含 {@code <rss} 标记），否则判定为失败而不是「无结果」。</li>
 * </ol>
 */
@Slf4j
public class BingRssProvider implements SearchProvider {

    private final String id;
    private final String displayName;
    private final boolean global;
    private final NetworkToolConfig config;
    private final ProxyResolver proxyResolver;

    private volatile HttpClient client;
    private volatile String clientProxyKey;

    /**
     * @param id          配置中使用的标识（bing-global / bing-cn）
     * @param displayName 展示名
     * @param global      true=全球区（按查询语言选 market），false=中国区
     */
    public BingRssProvider(String id, String displayName, boolean global,
                           NetworkToolConfig config, ProxyResolver proxyResolver) {
        this.id = id;
        this.displayName = displayName;
        this.global = global;
        this.config = config;
        this.proxyResolver = proxyResolver;
    }

    @Override
    public String id() {
        return id;
    }

    @Override
    public String displayName() {
        return displayName;
    }

    @Override
    public boolean isApplicable(boolean proxyActive) {
        // Bing 全球区与国内区在国内均可直连，无需按代理状态过滤
        return true;
    }

    @Override
    public ProviderOutcome search(String query, int maxResults) {
        long start = System.currentTimeMillis();
        boolean chinese = QueryRouter.containsChinese(query);
        String market = global ? (chinese ? "zh-CN" : "en-US") : "zh-CN";
        String lang = global && !chinese ? "en-US" : "zh-CN";

        String url = "https://www.bing.com/search?q=" + encode(query)
                + "&format=rss&mkt=" + market + "&setlang=" + lang;

        try {
            HttpRequest request = HttpRequest.newBuilder(URI.create(url))
                    .timeout(Duration.ofMillis(Math.max(5000, config.getFetchReadTimeout())))
                    .header("User-Agent", resolveUserAgent())
                    .header("Accept", "application/rss+xml, application/xml, text/xml, */*")
                    .header("Accept-Language", chinese ? "zh-CN,zh;q=0.9,en;q=0.8" : "en-US,en;q=0.9,zh-CN;q=0.8")
                    .GET()
                    .build();

            HttpResponse<String> response = client().send(request, HttpResponse.BodyHandlers.ofString());
            long cost = System.currentTimeMillis() - start;
            int status = response.statusCode();

            if (status >= 400) {
                return ProviderOutcome.failed(id, displayName, "HTTP " + status, cost);
            }

            String body = response.body();
            if (body == null || body.isBlank()) {
                return ProviderOutcome.failed(id, displayName, "返回内容为空", cost);
            }

            // 反爬挑战页可能以 200 返回 HTML，必须校验是不是真 RSS
            String lower = body.toLowerCase();
            if (!lower.contains("<rss") && !lower.contains("<feed")) {
                log.warn("{} 返回内容不是 RSS（疑似挑战页），长度={}", displayName, body.length());
                return ProviderOutcome.failed(id, displayName, "返回内容不是 RSS（疑似反爬挑战页）", cost);
            }

            List<SearchHit> hits = parseRss(body, maxResults);
            if (hits.isEmpty()) {
                return ProviderOutcome.empty(id, displayName, "RSS 无结果条目", cost);
            }
            return ProviderOutcome.success(id, displayName, hits, cost);

        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return ProviderOutcome.failed(id, displayName, "请求被中断",
                    System.currentTimeMillis() - start);
        } catch (java.net.http.HttpTimeoutException e) {
            return ProviderOutcome.failed(id, displayName, "连接超时",
                    System.currentTimeMillis() - start);
        } catch (Exception e) {
            long cost = System.currentTimeMillis() - start;
            log.warn("{} 搜索失败: {}", displayName, e.getMessage());
            return ProviderOutcome.failed(id, displayName,
                    "请求失败（" + e.getClass().getSimpleName() + "）", cost);
        }
    }

    /**
     * 解析 RSS 2.0：{@code <item><title>…</title><link>…</link><description>…</description></item>}
     */
    List<SearchHit> parseRss(String xml, int maxResults) {
        List<SearchHit> hits = new ArrayList<>();
        Document doc;
        try {
            doc = Jsoup.parse(xml, "", Parser.xmlParser());
        } catch (Exception e) {
            log.warn("{} RSS 解析失败: {}", displayName, e.getMessage());
            return hits;
        }

        Elements items = doc.select("item");
        int rank = 1;
        for (Element item : items) {
            if (hits.size() >= maxResults) {
                break;
            }
            String title = textOf(item, "title");
            String link = textOf(item, "link");
            if (link.isEmpty()) {
                // 部分 RSS 实现把地址放在 guid 里，link 为空时回退取 guid，
                // 否则会出现「有标题但没链接」的条目，模型拿到也无法访问
                link = textOf(item, "guid");
            }
            String description = textOf(item, "description");

            String realUrl = RedirectUnwrapper.unwrap(link);
            if (realUrl.isEmpty() && title.isEmpty()) {
                continue;
            }
            // description 里可能带 HTML 片段与实体，统一转成纯文本
            String snippet = cleanSnippet(description);

            hits.add(SearchHit.of(title, realUrl, snippet, id, rank++));
        }
        return hits;
    }

    // ==================== 辅助 ====================

    private String textOf(Element item, String tag) {
        Element element = item.selectFirst(tag);
        return element == null ? "" : element.text().trim();
    }

    /** 摘要清洗：剥离 HTML 标签与实体，压缩空白 */
    private String cleanSnippet(String raw) {
        if (raw == null || raw.isBlank()) {
            return "";
        }
        String text = raw.indexOf('<') >= 0 ? Jsoup.parse(raw).text() : raw;
        return text.replaceAll("\\s+", " ").trim();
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
                // 允许跟随区域重定向（www.bing.com → cn.bing.com），这是正常行为
                .followRedirects(HttpClient.Redirect.NORMAL)
                .version(HttpClient.Version.HTTP_2);

        Proxy proxy = proxyResolver.resolve();
        if (proxy != Proxy.NO_PROXY && proxy.address() instanceof InetSocketAddress address) {
            builder.proxy(ProxySelector.of(address));
        }
        return builder.build();
    }
}
