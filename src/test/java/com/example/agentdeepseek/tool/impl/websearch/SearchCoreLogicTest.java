package com.example.agentdeepseek.tool.impl.websearch;

import com.example.agentdeepseek.config.NetworkToolConfig;
import com.example.agentdeepseek.config.ProxyResolver;
import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
import org.jsoup.select.Elements;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.List;

/**
 * web_search 重构后的核心逻辑回归测试（纯逻辑，无网络依赖）。
 *
 * <p>覆盖范围：跳转链解包（Bing / DuckDuckGo）、去重键规范化、查询分词与文本打分、
 * RRF 融合排序、域多样性软限制、Bing RSS 解析、DuckDuckGo 结果解析、查询路由语言分流。</p>
 *
 * <p>运行方式（main 方法，非 JUnit）：</p>
 * <pre>
 * mvn -q -DskipTests -DskipFrontend=true test-compile &amp;&amp;
 * mvn -q org.codehaus.mojo:exec-maven-plugin:3.1.0:java \
 *   -Dexec.mainClass=com.example.agentdeepseek.tool.impl.websearch.SearchCoreLogicTest \
 *   -Dexec.classpathScope=test -DskipFrontend=true
 * </pre>
 */
public class SearchCoreLogicTest {

    static int passed = 0;
    static int failed = 0;

    /** 直连模式配置，避免测试引入代理探测的不确定性 */
    static NetworkToolConfig directConfig() {
        NetworkToolConfig config = new NetworkToolConfig();
        config.getProxy().setMode("NEVER");
        return config;
    }

    public static void main(String[] args) {
        System.out.println("=== web_search 核心逻辑回归测试 ===\n");

        // ==================== 1. 跳转链解包 ====================
        test("解包: DuckDuckGo 协议相对跳转链", () -> {
            String ddg = "//duckduckgo.com/l/?uddg="
                    + URLEncoder.encode("https://example.com/article?id=1", StandardCharsets.UTF_8)
                    + "&rut=abc";
            String real = RedirectUnwrapper.unwrap(ddg);
            return real.startsWith("https://example.com/article");
        });
        test("解包: DuckDuckGo 显式 https 跳转链", () -> {
            String ddg = "https://duckduckgo.com/l/?uddg="
                    + URLEncoder.encode("https://docs.python.org/3/", StandardCharsets.UTF_8);
            return "https://docs.python.org/3/".equals(RedirectUnwrapper.unwrap(ddg));
        });
        test("解包: Bing ck/a base64 跳转链", () -> {
            String real = "https://github.com/example/repo";
            String b64 = java.util.Base64.getUrlEncoder().withoutPadding()
                    .encodeToString(real.getBytes(StandardCharsets.UTF_8));
            String bing = "https://www.bing.com/ck/a?!&&p=xyz&u=a1" + b64 + "&ntb=1";
            return real.equals(RedirectUnwrapper.unwrap(bing));
        });
        test("解包: Bing url 参数形式", () -> {
            String bing = "https://www.bing.com/news/apiclick.aspx?ref=x&url="
                    + URLEncoder.encode("https://news.example.com/a", StandardCharsets.UTF_8);
            return "https://news.example.com/a".equals(RedirectUnwrapper.unwrap(bing));
        });
        test("解包: 普通地址原样返回", () -> {
            String normal = "https://spring.io/projects/spring-boot";
            return normal.equals(RedirectUnwrapper.unwrap(normal));
        });
        test("解包: 非搜索引擎域名即使是 url 参数也不处理", () -> {
            String other = "https://example.com/page?url=https%3A%2F%2Fevil.com";
            return other.equals(RedirectUnwrapper.unwrap(other));
        });
        test("解包: 只有 surl 参数时不被误认作 url（参数边界校验）", () -> {
            // surl 里含 "url=" 的字样，但前面不是 ? 或 &，不应被当成 url 参数
            String bing = "https://www.bing.com/x?surl=https%3A%2F%2Ffake.com%2Fa&ntb=1";
            return bing.equals(RedirectUnwrapper.unwrap(bing));
        });
        test("解包: surl 与真实 url 参数并存时取真实 url", () -> {
            String bing = "https://www.bing.com/x?surl=abc&url="
                    + URLEncoder.encode("https://real.example.com/p", StandardCharsets.UTF_8);
            return "https://real.example.com/p".equals(RedirectUnwrapper.unwrap(bing));
        });
        test("解包: DuckDuckGo 纯路径相对形式 /l/?uddg=", () -> {
            String ddg = "/l/?uddg="
                    + URLEncoder.encode("https://real.example.com/a", StandardCharsets.UTF_8);
            return "https://real.example.com/a".equals(RedirectUnwrapper.unwrap(ddg));
        });
        test("解包: 空值与非法值安全返回", () ->
                RedirectUnwrapper.unwrap(null).isEmpty()
                        && RedirectUnwrapper.unwrap("   ").isEmpty());

        // ==================== 2. 去重键规范化 ====================
        test("去重键: 协议/www/查询参数/锚点/末尾斜杠归一", () -> {
            String a = ResultFuser.canonicalKey("https://www.example.com/path/?a=1", "");
            String b = ResultFuser.canonicalKey("http://example.com/path", "");
            String c = ResultFuser.canonicalKey("https://example.com/path#section", "");
            return a.equals(b) && b.equals(c);
        });
        test("去重键: 地址为空时退化为按标题", () -> {
            String key = ResultFuser.canonicalKey("", "Some Article Title");
            return key.startsWith("title:") && key.contains("some article");
        });

        // ==================== 3. 分词与文本打分 ====================
        test("分词: 英文按空格与标点切分并过滤单字符", () -> {
            List<String> terms = ResultFuser.tokenize("Java 21 virtual threads, best practice");
            return terms.contains("java") && terms.contains("virtual") && terms.contains("threads")
                    && !terms.contains("2");
        });
        test("分词: 中文包含整串与二字组合", () -> {
            List<String> terms = ResultFuser.tokenize("虚拟线程");
            return terms.contains("虚拟线程") && terms.contains("虚拟") && terms.contains("拟线");
        });
        test("文本打分: 标题命中权重高于摘要", () -> {
            SearchHit titleHit = SearchHit.of("Java virtual threads guide", "https://a.com/1", "无关内容", "x", 1);
            SearchHit snippetHit = SearchHit.of("无关标题", "https://a.com/2", "java virtual threads", "x", 1);
            List<String> terms = List.of("java", "virtual", "threads");
            return ResultFuser.rawTextScore(terms, titleHit) > ResultFuser.rawTextScore(terms, snippetHit);
        });

        // ==================== 4. RRF 融合 ====================
        ResultFuser fuser = new ResultFuser(directConfig());

        test("RRF: 多引擎都命中的结果排第一", () -> {
            SearchHit aBing = SearchHit.of("A", "https://a.com/x", "", "bing-global", 2);
            SearchHit aDdg = SearchHit.of("A", "https://a.com/x", "", "duckduckgo", 1);
            SearchHit bBing = SearchHit.of("B", "https://b.com/y", "", "bing-global", 1);

            ProviderOutcome bing = ProviderOutcome.success("bing-global", "Bing",
                    List.of(bBing, aBing), 0);
            ProviderOutcome ddg = ProviderOutcome.success("duckduckgo", "DDG", List.of(aDdg), 0);

            List<SearchHit> fused = fuser.fuse(List.of(bing, ddg), "", 10);
            // A 在 bing 排第 2、ddg 排第 1，双源命中 → 分数应为两源之和，高于只在 bing 排第 1 的 B
            return !fused.isEmpty() && fused.get(0).url().contains("a.com");
        });
        test("RRF: 单引擎时保持原始顺序", () -> {
            SearchHit first = SearchHit.of("1", "https://a.com/1", "", "bing-global", 1);
            SearchHit second = SearchHit.of("2", "https://b.com/2", "", "bing-global", 2);
            SearchHit third = SearchHit.of("3", "https://c.com/3", "", "bing-global", 3);
            ProviderOutcome outcome = ProviderOutcome.success("bing-global", "Bing",
                    List.of(first, second, third), 0);
            List<SearchHit> fused = fuser.fuse(List.of(outcome), "", 10);
            return fused.size() == 3
                    && fused.get(0).url().endsWith("/1")
                    && fused.get(1).url().endsWith("/2")
                    && fused.get(2).url().endsWith("/3");
        });
        test("RRF: 同一地址多引擎命中只保留一条", () -> {
            SearchHit x1 = SearchHit.of("X", "https://www.a.com/p?q=1", "", "bing-global", 1);
            SearchHit x2 = SearchHit.of("X", "http://a.com/p", "", "duckduckgo", 1);
            ProviderOutcome o1 = ProviderOutcome.success("bing-global", "Bing", List.of(x1), 0);
            ProviderOutcome o2 = ProviderOutcome.success("duckduckgo", "DDG", List.of(x2), 0);
            List<SearchHit> fused = fuser.fuse(List.of(o1, o2), "", 10);
            return fused.size() == 1;
        });
        test("RRF: 同引擎返回重复地址时不抛异常（遍历中替换元素）", () -> {
            SearchHit worse = SearchHit.of("X", "https://a.com/p", "摘要", "bing-global", 5);
            SearchHit better = SearchHit.of("X", "https://a.com/p", "摘要", "bing-global", 2);
            ProviderOutcome outcome = ProviderOutcome.success("bing-global", "Bing",
                    List.of(worse, better), 0);
            List<SearchHit> fused = fuser.fuse(List.of(outcome), "", 10);
            return fused.size() == 1;
        });
        test("RRF: 同一结果的摘要取各次命中最长的那条", () -> {
            SearchHit shortSnippet = SearchHit.of("X", "https://a.com/p", "短", "bing-global", 1);
            SearchHit longSnippet = SearchHit.of("X", "https://a.com/p",
                    "这是一段明显更完整的结果摘要", "duckduckgo", 1);
            ProviderOutcome o1 = ProviderOutcome.success("bing-global", "Bing", List.of(shortSnippet), 0);
            ProviderOutcome o2 = ProviderOutcome.success("duckduckgo", "DDG", List.of(longSnippet), 0);
            List<SearchHit> fused = fuser.fuse(List.of(o1, o2), "", 10);
            return fused.size() == 1 && fused.get(0).snippet().contains("更完整");
        });
        test("RRF: 单引擎且文本分量未命中时保持原始顺序", () -> {
            SearchHit a = SearchHit.of("A", "https://a.com/1", "无关内容", "bing-global", 1);
            SearchHit b = SearchHit.of("B", "https://b.com/2", "同样无关", "bing-global", 2);
            ProviderOutcome outcome = ProviderOutcome.success("bing-global", "Bing", List.of(a, b), 0);
            List<SearchHit> fused = fuser.fuse(List.of(outcome), "zzzqqq", 10);
            return fused.size() == 2
                    && fused.get(0).url().endsWith("/1")
                    && fused.get(1).url().endsWith("/2");
        });
        test("域多样性: 结果充足时同域被限制", () -> {
            SearchHit a1 = SearchHit.of("a1", "https://a.com/1", "", "bing-global", 1);
            SearchHit a2 = SearchHit.of("a2", "https://a.com/2", "", "bing-global", 2);
            SearchHit a3 = SearchHit.of("a3", "https://a.com/3", "", "bing-global", 3);
            SearchHit b1 = SearchHit.of("b1", "https://b.com/1", "", "bing-global", 4);
            SearchHit b2 = SearchHit.of("b2", "https://b.com/2", "", "bing-global", 5);
            ProviderOutcome outcome = ProviderOutcome.success("bing-global", "Bing",
                    List.of(a1, a2, a3, b1, b2), 0);
            List<SearchHit> fused = fuser.fuse(List.of(outcome), "", 3);
            // 期望：a1, a2, b1 —— 第三条 a3 因同域超限被跳过
            return fused.size() == 3
                    && fused.get(0).url().contains("a.com")
                    && fused.get(1).url().contains("a.com")
                    && fused.get(2).url().contains("b.com");
        });
        test("域多样性: 结果不足时不硬凑（同域超额项用于补齐）", () -> {
            SearchHit a1 = SearchHit.of("a1", "https://a.com/1", "", "bing-global", 1);
            SearchHit a2 = SearchHit.of("a2", "https://a.com/2", "", "bing-global", 2);
            SearchHit a3 = SearchHit.of("a3", "https://a.com/3", "", "bing-global", 3);
            ProviderOutcome outcome = ProviderOutcome.success("bing-global", "Bing",
                    List.of(a1, a2, a3), 0);
            List<SearchHit> fused = fuser.fuse(List.of(outcome), "", 5);
            return fused.size() == 3;   // 全为同域，也没有别的可选，应全部保留
        });
        test("RRF: 空输入返回空列表", () ->
                fuser.fuse(List.of(), "q", 10).isEmpty()
                        && fuser.fuse(null, "q", 10).isEmpty());
        test("RRF: 无命中的通道被忽略", () -> {
            ProviderOutcome empty = ProviderOutcome.empty("baidu", "百度", "解析 0 条", 0);
            ProviderOutcome failed = ProviderOutcome.failed("duckduckgo", "DDG", "超时", 0);
            return fuser.fuse(List.of(empty, failed), "q", 10).isEmpty();
        });

        // ==================== 5. Bing RSS 解析 ====================
        NetworkToolConfig config = directConfig();
        ProxyResolver resolver = new ProxyResolver(config);
        BingRssProvider bingProvider = new BingRssProvider("bing-global", "Bing全球", true, config, resolver);

        test("Bing RSS: 正常解析标题/链接/摘要", () -> {
            String xml = "<?xml version=\"1.0\"?><rss version=\"2.0\"><channel>"
                    + "<item><title>Java 21 虚拟线程</title>"
                    + "<link>https://example.com/java21</link>"
                    + "<description>虚拟线程是 Java 21 的正式特性</description></item>"
                    + "<item><title>Spring Boot 3</title>"
                    + "<link>https://example.com/spring</link>"
                    + "<description>Spring Boot 3 需要 Java 17+</description></item>"
                    + "</channel></rss>";
            List<SearchHit> hits = bingProvider.parseRss(xml, 10);
            return hits.size() == 2
                    && hits.get(0).title().contains("Java 21")
                    && hits.get(0).url().contains("example.com/java21")
                    && hits.get(0).snippet().contains("虚拟线程")
                    && hits.get(0).rank() == 1
                    && hits.get(1).rank() == 2;
        });
        test("Bing RSS: 摘要中的 HTML 片段被清洗", () -> {
            String xml = "<rss><channel><item><title>T</title><link>https://e.com/a</link>"
                    + "<description>&lt;b&gt;加粗&lt;/b&gt; 正文内容</description></item></channel></rss>";
            List<SearchHit> hits = bingProvider.parseRss(xml, 10);
            return hits.size() == 1 && !hits.get(0).snippet().contains("<b>")
                    && hits.get(0).snippet().contains("正文内容");
        });
        test("Bing RSS: 无 item 时返回空列表", () -> {
            String xml = "<rss><channel><title>No results</title></channel></rss>";
            return bingProvider.parseRss(xml, 10).isEmpty();
        });
        test("Bing RSS: 截断到期望条数", () -> {
            StringBuilder xml = new StringBuilder("<rss><channel>");
            for (int i = 0; i < 10; i++) {
                xml.append("<item><title>t").append(i).append("</title><link>https://e.com/")
                        .append(i).append("</link></item>");
            }
            xml.append("</channel></rss>");
            return bingProvider.parseRss(xml.toString(), 3).size() == 3;
        });

        // ==================== 6. DuckDuckGo 解析 ====================
        DuckDuckGoProvider ddgProvider = new DuckDuckGoProvider(config, resolver);

        test("DuckDuckGo: 解析结果项并解包链接", () -> {
            String encoded = URLEncoder.encode("https://real.example.com/page", StandardCharsets.UTF_8);
            String html = "<html><body>"
                    + "<div class=\"result\">"
                    + "<a class=\"result__a\" href=\"//duckduckgo.com/l/?uddg=" + encoded + "\">标题一</a>"
                    + "<a class=\"result__snippet\">摘要一</a>"
                    + "</div>"
                    + "<div class=\"result\">"
                    + "<a class=\"result__a\" href=\"https://direct.example.com/x\">标题二</a>"
                    + "<a class=\"result__snippet\">摘要二</a>"
                    + "</div>"
                    + "</body></html>";
            Document doc = Jsoup.parse(html);
            Elements items = doc.select("div.result");
            List<SearchHit> hits = ddgProvider.parseItems(items, 10);
            return hits.size() == 2
                    && "https://real.example.com/page".equals(hits.get(0).url())
                    && "https://direct.example.com/x".equals(hits.get(1).url());
        });
        test("DuckDuckGo: 缺少标题锚点的条目被跳过", () -> {
            String html = "<html><body><div class=\"result\"><span>无链接</span></div></body></html>";
            Elements items = Jsoup.parse(html).select("div.result");
            return ddgProvider.parseItems(items, 10).isEmpty();
        });

        // ==================== 7. 查询路由 ====================
        test("路由: 中文识别", () -> {
            QueryRouter router = new QueryRouter(config, resolver);
            return QueryRouter.containsChinese("虚拟线程")
                    && QueryRouter.containsChinese("Java 虚拟线程")
                    && !QueryRouter.containsChinese("virtual threads")
                    && !QueryRouter.containsChinese("");
        });
        test("路由: 直连模式下中文查询优先 bing-cn", () -> {
            QueryRouter router = new QueryRouter(config, resolver);
            List<String> order = router.resolveOrder("Spring Boot 配置");
            return !order.isEmpty() && "bing-cn".equals(order.get(0));
        });
        test("路由: 直连模式下英文查询不含海外独占源", () -> {
            QueryRouter router = new QueryRouter(config, resolver);
            List<String> order = router.resolveOrder("spring boot configuration");
            // 直连默认顺序不含 duckduckgo 与 bing-global（海外可达性差）
            return !order.contains("duckduckgo");
        });

        // ==================== 8. 结果模型 ====================
        test("结果模型: 域名提取去 www 并小写", () -> {
            SearchHit hit = SearchHit.of("t", "https://WWW.Example.COM/path", "", "x", 1);
            return "example.com".equals(hit.domain());
        });
        test("结果模型: 空标题与空地址视为无效", () -> {
            SearchHit empty = SearchHit.of("", "", "", "x", 1);
            SearchHit valid = SearchHit.of("title", "", "", "x", 1);
            return !empty.isValid() && valid.isValid();
        });

        System.out.println("\n=== 结果: " + passed + " 通过 / " + failed + " 失败 ===");
        if (failed > 0) {
            System.exit(1);
        }
    }

    // ==================== 断言辅助 ====================

    interface Assertion {
        boolean check() throws Exception;
    }

    static void test(String name, Assertion assertion) {
        try {
            if (assertion.check()) {
                passed++;
                System.out.println("  [PASS] " + name);
            } else {
                failed++;
                System.out.println("  [FAIL] " + name);
            }
        } catch (Exception e) {
            failed++;
            System.out.println("  [ERROR] " + name + " → " + e.getClass().getSimpleName() + ": " + e.getMessage());
        }
    }
}
