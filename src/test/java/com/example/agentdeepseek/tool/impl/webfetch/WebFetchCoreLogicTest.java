package com.example.agentdeepseek.tool.impl.webfetch;

import com.example.agentdeepseek.config.NetworkToolConfig;
import com.example.agentdeepseek.config.ProxyResolver;
import com.example.agentdeepseek.tool.impl.ConnectivityChecker;
import com.example.agentdeepseek.tool.impl.WebFetchTool;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
import org.jsoup.nodes.Element;

import java.io.ByteArrayOutputStream;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.zip.GZIPOutputStream;

/**
 * web_fetch 重构后的核心逻辑回归测试（纯逻辑，无网络依赖）。
 *
 * <p>覆盖范围：URL 安全校验、浏览器身份（UA 档案/选择/请求头）、响应分类与挑战识别、
 * 正文识别算法、Markdown 渲染、内嵌数据提取、质量闸门、解码与解压、输出格式化。</p>
 *
 * <p>运行方式（main 方法，非 JUnit）：</p>
 * <pre>
 * mvn -q -DskipTests -DskipFrontend=true test-compile &amp;&amp;
 * mvn -q org.codehaus.mojo:exec-maven-plugin:3.1.0:java \
 *   -Dexec.mainClass=com.example.agentdeepseek.tool.impl.webfetch.WebFetchCoreLogicTest \
 *   -Dexec.classpathScope=test -DskipFrontend=true
 * </pre>
 */
public class WebFetchCoreLogicTest {

    static int passed = 0;
    static int failed = 0;

    static final ObjectMapper MAPPER = new ObjectMapper();

    public static void main(String[] args) {
        System.out.println("=== web_fetch 核心逻辑回归测试 ===\n");

        // ==================== 1. URL 安全 ====================
        test("私有地址: localhost/127/10/192.168/172.16-31/169.254 → 私有", () ->
                UrlSafety.isPrivateHost("localhost")
                        && UrlSafety.isPrivateHost("127.0.0.1")
                        && UrlSafety.isPrivateHost("10.1.2.3")
                        && UrlSafety.isPrivateHost("192.168.1.100")
                        && UrlSafety.isPrivateHost("172.16.0.1")
                        && UrlSafety.isPrivateHost("172.31.255.254")
                        && UrlSafety.isPrivateHost("169.254.1.1"));
        test("私有地址: 公网 IP / 域名 / 172.32.x → 公网", () ->
                !UrlSafety.isPrivateHost("8.8.8.8")
                        && !UrlSafety.isPrivateHost("example.com")
                        && !UrlSafety.isPrivateHost("172.32.0.1")
                        && !UrlSafety.isPrivateHost("1.2.3.example"));
        test("私有地址: null/空白 保守判私有", () ->
                UrlSafety.isPrivateHost(null) && UrlSafety.isPrivateHost("  "));
        test("私有地址: .local 与 IPv6 回环/ULA", () ->
                UrlSafety.isPrivateHost("myhost.local")
                        && UrlSafety.isPrivateHost("[::1]")
                        && UrlSafety.isPrivateHost("::1")
                        && UrlSafety.isPrivateHost("fd00::1"));
        test("URL 校验: 合法 https 通过且识别公网", () -> {
            UrlSafety.CheckResult result = UrlSafety.check("https://example.com/a?b=1");
            return result.ok() && !result.privateHost() && result.uri() != null;
        });
        test("URL 校验: 非 http/https 被拒", () -> {
            UrlSafety.CheckResult result = UrlSafety.check("file:///etc/passwd");
            return !result.ok() && result.error() != null;
        });
        test("URL 校验: 缺少协议前缀被拒", () -> !UrlSafety.check("example.com").ok());
        test("URL 校验: 超长 URL 被拒", () -> {
            String longUrl = "https://example.com/" + "a".repeat(UrlSafety.MAX_URL_LENGTH);
            return !UrlSafety.check(longUrl).ok();
        });
        test("同源判定: www 前缀忽略、协议/端口不同则不同源", () -> {
            boolean sameHost = UrlSafety.isSameOrigin(
                    java.net.URI.create("https://example.com/a"),
                    java.net.URI.create("https://www.example.com/b"));
            boolean diffScheme = UrlSafety.isSameOrigin(
                    java.net.URI.create("https://example.com/a"),
                    java.net.URI.create("http://example.com/a"));
            boolean diffHost = UrlSafety.isSameOrigin(
                    java.net.URI.create("https://example.com/a"),
                    java.net.URI.create("https://other.com/a"));
            return sameHost && !diffScheme && !diffHost;
        });
        test("私有地址: IPv4 映射的 IPv6 按内嵌 IPv4 判定", () ->
                UrlSafety.isPrivateHost("::ffff:10.0.0.1")
                        && UrlSafety.isPrivateHost("::ffff:192.168.1.1")
                        && UrlSafety.isPrivateHost("[::ffff:172.16.0.1]")
                        && !UrlSafety.isPrivateHost("::ffff:8.8.8.8"));
        test("URL 校验: 内嵌账号密码被拒绝（避免凭据外泄给第三方）", () -> {
            UrlSafety.CheckResult result = UrlSafety.check("https://user:pass@example.com/page");
            return !result.ok() && result.error().contains("账号密码");
        });

        // ==================== 2. 浏览器身份 ====================
        String chromeWin = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36";
        String edgeWin = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36 Edg/131.0.0.0";
        String firefox = "Mozilla/5.0 (Windows NT 10.0; Win64; x64; rv:133.0) Gecko/20100101 Firefox/133.0";
        String safari = "Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15_7) AppleWebKit/605.1.15 (KHTML, like Gecko) Version/17.6 Safari/605.1.15";
        String chromeMac = "Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15_7) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36";

        test("UA 档案: Chrome/131 生成配套 client hints 与 Windows 平台", () -> {
            BrowserIdentity.UserAgentProfile profile = BrowserIdentity.UserAgentProfile.of(chromeWin);
            String sec = profile.secChUa();
            return sec != null && sec.contains("Google Chrome\";v=\"131")
                    && sec.contains("Chromium\";v=\"131")
                    && "Windows".equals(profile.platform());
        });
        test("UA 档案: Edge 识别为 Microsoft Edge", () -> {
            String sec = BrowserIdentity.UserAgentProfile.of(edgeWin).secChUa();
            return sec != null && sec.contains("Microsoft Edge\";v=\"131");
        });
        test("UA 档案: Firefox/Safari 不下发 client hints", () ->
                BrowserIdentity.UserAgentProfile.of(firefox).secChUa() == null
                        && BrowserIdentity.UserAgentProfile.of(safari).secChUa() == null);
        test("UA 档案: Chrome macOS 平台为 macOS", () ->
                "macOS".equals(BrowserIdentity.UserAgentProfile.of(chromeMac).platform()));

        test("UA 选择: 同域同 attempt 稳定且下标合法", () -> {
            int a = BrowserIdentity.pickIndex("example.com", 0, 6);
            int b = BrowserIdentity.pickIndex("example.com", 0, 6);
            return a == b && a >= 0 && a < 6;
        });
        test("UA 选择: 重试轮换且不越界", () -> {
            int prev = -1;
            for (int attempt = 0; attempt < 6; attempt++) {
                int index = BrowserIdentity.pickIndex("zhihu.com", attempt, 6);
                if (index < 0 || index >= 6 || (attempt > 0 && index == prev)) {
                    return false;
                }
                prev = index;
            }
            return true;
        });
        test("UA 选择: 单元素池恒为 0", () ->
                BrowserIdentity.pickIndex("a.com", 3, 1) == 0
                        && BrowserIdentity.pickIndex("a.com", 5, 0) == 0);

        test("UA 池: 默认配置含多条 UA", () ->
                BrowserIdentity.resolvePool(new NetworkToolConfig()).size() >= 5);
        test("UA 池: 配置为空时回退单值兜底 UA", () -> {
            NetworkToolConfig config = new NetworkToolConfig();
            config.setFetchUserAgents(new java.util.ArrayList<>());
            config.setFetchUserAgent("MyCustomUA/1.0");
            List<String> pool = BrowserIdentity.resolvePool(config);
            return pool.size() == 1 && "MyCustomUA/1.0".equals(pool.get(0));
        });

        test("请求头: 含导航类 Sec-Fetch 头与 gzip 压缩声明、client hints", () -> {
            Map<String, String> headers = BrowserIdentity.browserHeaders(
                    BrowserIdentity.UserAgentProfile.of(chromeWin), "https://example.com/");
            return "navigate".equals(headers.get("Sec-Fetch-Mode"))
                    && "document".equals(headers.get("Sec-Fetch-Dest"))
                    && headers.containsKey("Accept-Encoding")
                    && headers.containsKey("sec-ch-ua")
                    && "https://example.com/".equals(headers.get("Referer"));
        });
        test("请求头: 无 Referer 时 Sec-Fetch-Site 为 none", () -> {
            Map<String, String> headers = BrowserIdentity.browserHeaders(
                    BrowserIdentity.UserAgentProfile.of(firefox), null);
            return "none".equals(headers.get("Sec-Fetch-Site")) && !headers.containsKey("Referer");
        });

        // ==================== 3. 响应分析 ====================
        List<String> keywords = List.of("just a moment", "cf-browser-verification", "zse-ck", "安全验证");

        test("Retry-After: 秒数转毫秒", () ->
                ResponseAnalyzer.parseRetryAfter(List.of("3"), 500L) == 3000L);
        test("Retry-After: 超过 10s 截断", () ->
                ResponseAnalyzer.parseRetryAfter(List.of("999"), 500L) == 10_000L);
        test("Retry-After: HTTP-date/null/负值回退默认", () ->
                ResponseAnalyzer.parseRetryAfter(List.of("Wed, 21 Oct 2026 07:28:00 GMT"), 500L) == 500L
                        && ResponseAnalyzer.parseRetryAfter(null, 500L) == 500L
                        && ResponseAnalyzer.parseRetryAfter(List.of("-1"), 500L) == 500L);

        test("拦截页: Cloudflare 挑战（短文本+关键词）→ 拦截", () -> {
            String html = "<html><head><title>Just a moment...</title></head>"
                    + "<body>Enable JavaScript and cookies to continue</body></html>";
            return ResponseAnalyzer.isBlockPage(html,
                    "Just a moment... Enable JavaScript and cookies to continue", keywords, 1500);
        });
        test("拦截页: 长正文含关键词 → 不误伤", () -> {
            String text = "安全\n".repeat(800) + "本文讨论 security check 机制";
            return !ResponseAnalyzer.isBlockPage("<html><body>安全 讨论 security check</body></html>",
                    text, keywords, 1500);
        });
        test("拦截页: 短页无关键词 → 不判定", () ->
                !ResponseAnalyzer.isBlockPage("<html><body>hello world</body></html>",
                        "hello world", keywords, 1500));
        test("拦截页: 空关键词列表 → 不判定", () ->
                !ResponseAnalyzer.isBlockPage("<html>just a moment</html>", "x", List.of(), 1500));

        test("分类: 429 → 限流且可重试", () -> {
            ResponseAnalyzer.Challenge challenge = ResponseAnalyzer.classify(
                    429, "<html></html>", "", null, keywords, 1500);
            return challenge.type() == ResponseAnalyzer.ChallengeType.RATE_LIMITED && challenge.retryable();
        });
        test("分类: 403 → 拒绝且可重试", () ->
                ResponseAnalyzer.classify(403, "", "", null, keywords, 1500)
                        .type() == ResponseAnalyzer.ChallengeType.FORBIDDEN);
        test("分类: 404 → 不存在且不重试", () -> {
            ResponseAnalyzer.Challenge challenge = ResponseAnalyzer.classify(
                    404, "", "", null, keywords, 1500);
            return challenge.type() == ResponseAnalyzer.ChallengeType.NOT_FOUND && !challenge.retryable();
        });
        test("分类: 503 → 服务端故障且可重试", () ->
                ResponseAnalyzer.classify(503, "", "", null, keywords, 1500)
                        .type() == ResponseAnalyzer.ChallengeType.SERVER_ERROR);
        test("分类: 3xx 未跟随 → 未解决重定向且不重试（不得当作正文返回）", () -> {
            ResponseAnalyzer.Challenge challenge = ResponseAnalyzer.classify(
                    302, "<html>正在跳转</html>", "正在跳转", null, keywords, 1500);
            return challenge.type() == ResponseAnalyzer.ChallengeType.UNRESOLVED_REDIRECT
                    && !challenge.retryable();
        });
        test("分类: 301 同样判为未解决重定向", () ->
                ResponseAnalyzer.classify(301, "<html>Moved</html>", "Moved", null, keywords, 1500)
                        .type() == ResponseAnalyzer.ChallengeType.UNRESOLVED_REDIRECT);
        test("分类: PDF 响应 → 不支持的内容（避免按网页解析出乱码）", () -> {
            ResponseAnalyzer.Challenge challenge = ResponseAnalyzer.classify(
                    200, "%PDF-1.4 binary payload", "二进制乱码内容".repeat(200),
                    Map.of("content-type", "application/pdf"), keywords, 1500);
            return challenge.type() == ResponseAnalyzer.ChallengeType.UNSUPPORTED_CONTENT
                    && !challenge.retryable();
        });
        test("分类: JSON 响应 → 不支持的内容且提示改用 http_request", () -> {
            ResponseAnalyzer.Challenge challenge = ResponseAnalyzer.classify(
                    200, "{\"a\":1}", "{\"a\":1}".repeat(100),
                    Map.of("content-type", "application/json; charset=utf-8"), keywords, 1500);
            return challenge.type() == ResponseAnalyzer.ChallengeType.UNSUPPORTED_CONTENT
                    && challenge.hint() != null && challenge.hint().contains("http_request");
        });
        test("分类: xhtml 与缺失 content-type 仍按网页处理", () -> {
            String body = "<p>正常网页正文内容，用于验证类型判定不会误杀。</p>".repeat(60);
            String text = "正常网页正文内容，用于验证类型判定不会误杀。".repeat(60);
            return ResponseAnalyzer.classify(200, body, text,
                            Map.of("content-type", "application/xhtml+xml"), keywords, 1500)
                            .type() == ResponseAnalyzer.ChallengeType.NONE
                    && ResponseAnalyzer.classify(200, body, text, null, keywords, 1500)
                            .type() == ResponseAnalyzer.ChallengeType.NONE;
        });
        test("内容类型判定: 网页类型放行、二进制类型拒绝", () ->
                ResponseAnalyzer.isParseableAsWebPage("text/html; charset=utf-8")
                        && ResponseAnalyzer.isParseableAsWebPage("application/xhtml+xml")
                        && ResponseAnalyzer.isParseableAsWebPage("text/plain")
                        && ResponseAnalyzer.isParseableAsWebPage(null)
                        && !ResponseAnalyzer.isParseableAsWebPage("application/pdf")
                        && !ResponseAnalyzer.isParseableAsWebPage("image/png")
                        && !ResponseAnalyzer.isParseableAsWebPage("application/json"));
        test("分类: cf-mitigated 挑战头 → JS 挑战且不重试", () -> {
            ResponseAnalyzer.Challenge challenge = ResponseAnalyzer.classify(
                    200, "<html><body>正常内容</body></html>", "内容".repeat(300),
                    Map.of("cf-mitigated", "challenge"), keywords, 1500);
            return challenge.type() == ResponseAnalyzer.ChallengeType.JS_CHALLENGE && !challenge.retryable();
        });
        test("分类: 空壳 SPA → EMPTY_SHELL 且不重试", () -> {
            String spaHtml = "<html><head></head><body><div id=\"app\"></div>"
                    + "<script src=\"bundle.js\"></script>".repeat(30)
                    + "</body></html>";
            ResponseAnalyzer.Challenge challenge = ResponseAnalyzer.classify(
                    200, spaHtml, "加载中", null, keywords, 1500);
            return challenge.type() == ResponseAnalyzer.ChallengeType.EMPTY_SHELL && !challenge.retryable();
        });
        test("分类: 正常长文 → NONE", () -> {
            String body = "<p>这是一段正常的正文内容。</p>".repeat(80);
            ResponseAnalyzer.Challenge challenge = ResponseAnalyzer.classify(
                    200, "<html><body>" + body + "</body></html>", "这是一段正常的正文内容。".repeat(80),
                    null, keywords, 1500);
            return challenge.type() == ResponseAnalyzer.ChallengeType.NONE;
        });

        // ==================== 4. 正文识别 ====================
        ContentExtractor extractor = new ContentExtractor();

        test("正文识别: 从导航噪声中提取文章正文", () -> {
            String html = "<html><head><title>测试文章</title></head><body>"
                    + "<nav><a href='/a'>导航一</a><a href='/b'>导航二</a></nav>"
                    + "<div class='sidebar'><a href='/c'>侧栏链接</a></div>"
                    + "<article class='post-content'><h1>文章标题</h1>"
                    + "<p>这是第一段正文内容，包含足够多的字符以便被识别为正文块。这里再补充一些内容让它更长一些。</p>"
                    + "<p>这是第二段正文内容，同样包含足够多的字符，并且带有一些标点符号，用来验证评分算法是否有效。</p>"
                    + "</article></body></html>";
            ExtractedContent content = extractor.extract(html, "https://example.com");
            return content.plainText().contains("第一段正文")
                    && content.plainText().contains("第二段正文")
                    && !content.plainText().contains("导航一")
                    && !content.fallbackToFullText()
                    && content.markdown().contains("## ") || content.markdown().contains("# ");
        });

        test("正文识别: 优先正文容器而非侧栏", () -> {
            String html = "<html><body>"
                    + "<div class='sidebar'><p>侧栏里的短文字内容，用来干扰识别算法。</p></div>"
                    + "<div class='article-content'>"
                    + "<p>真正的正文第一段，内容足够长，包含标点，便于被识别。再补充一点文字凑长度。</p>"
                    + "<p>真正的正文第二段，同样足够长，包含标点，让整个容器的得分明显高于侧栏。</p>"
                    + "<p>真正的正文第三段，继续增加正文容器的累计得分，确保它胜出。</p>"
                    + "</div></body></html>";
            ExtractedContent content = extractor.extract(html, "https://example.com");
            return content.plainText().contains("真正的正文第一段")
                    && content.plainText().contains("真正的正文第三段");
        });

        test("正文识别: 空 HTML 返回空结果", () ->
                extractor.extract("", null).isEmpty() && extractor.extract(null, null).isEmpty());

        test("正文识别: 纯导航页退化为全文兜底", () -> {
            String html = "<html><body>" + "<a href='/x'>链接项</a>".repeat(50) + "</body></html>";
            ExtractedContent content = extractor.extract(html, "https://example.com");
            return content.fallbackToFullText() && content.linkDensity() > 0.5;
        });

        test("链接密度: 链接文字占比计算正确", () -> {
            Element element = Jsoup.parse("<div><a href='#'>链接文字</a>普通文字</div>").body().child(0);
            double density = ContentExtractor.linkDensity(element);
            return Math.abs(density - 0.5) < 0.01;
        });
        test("标点计数: 中文全角标点计入", () ->
                ContentExtractor.countPunctuation("你好，世界。这是一个测试！") == 3);

        // ==================== 5. Markdown 渲染 ====================
        test("Markdown: 标题层级与段落", () -> {
            Element article = Jsoup.parse("<article><h2>小标题</h2><p>段落正文</p></article>")
                    .selectFirst("article");
            String markdown = MarkdownRenderer.render(article, "页面标题");
            return markdown.startsWith("# 页面标题")
                    && markdown.contains("## 小标题")
                    && markdown.contains("段落正文");
        });
        test("Markdown: 链接与加粗", () -> {
            Element article = Jsoup.parse(
                    "<article><p>见<a href='https://x.com'>链接</a>与<strong>粗体</strong></p></article>")
                    .selectFirst("article");
            String markdown = MarkdownRenderer.render(article, null);
            return markdown.contains("[链接](https://x.com)") && markdown.contains("**粗体**");
        });
        test("Markdown: 代码块与列表", () -> {
            Element article = Jsoup.parse("<article><pre>int a = 1;</pre>"
                    + "<ul><li>第一项</li><li>第二项</li></ul></article>").selectFirst("article");
            String markdown = MarkdownRenderer.render(article, null);
            return markdown.contains("```") && markdown.contains("int a = 1;")
                    && markdown.contains("- 第一项") && markdown.contains("- 第二项");
        });
        test("Markdown: 排除脚本与样式内容", () -> {
            Element article = Jsoup.parse("<article><p>正文</p><script>var x=1;</script></article>")
                    .selectFirst("article");
            String markdown = MarkdownRenderer.render(article, null);
            return markdown.contains("正文") && !markdown.contains("var x=1");
        });

        // ==================== 6. 内嵌数据提取 ====================
        String longBody = "这是内嵌数据中的正文内容，用于验证提取器能否从脚本里挖出正文。".repeat(10);
        EmbeddedDataExtractor embedded = new EmbeddedDataExtractor(MAPPER);

        test("内嵌数据: JSON-LD 的 articleBody", () -> {
            String html = "<html><body><script type='application/ld+json'>"
                    + "{\"@type\":\"Article\",\"headline\":\"内嵌标题\",\"articleBody\":\"" + longBody + "\"}"
                    + "</script></body></html>";
            ExtractedContent content = embedded.extract(Jsoup.parse(html));
            return content != null && content.charCount() >= 200
                    && content.markdown().contains("内嵌标题")
                    && content.method().contains("JSON-LD");
        });
        test("内嵌数据: Next.js 数据字段", () -> {
            String html = "<html><body><script id='__NEXT_DATA__' type='application/json'>"
                    + "{\"props\":{\"pageProps\":{\"content\":\"" + longBody + "\"}}}"
                    + "</script></body></html>";
            ExtractedContent content = embedded.extract(Jsoup.parse(html));
            return content != null && content.charCount() >= 200 && content.method().contains("Next.js");
        });
        test("内嵌数据: 无可用数据返回 null", () ->
                embedded.extract(Jsoup.parse("<html><body><p>普通页面</p></body></html>")) == null);

        // ==================== 7. 质量闸门 ====================
        NetworkToolConfig defaults = new NetworkToolConfig();

        test("闸门: 字符数不足 → 不通过", () -> {
            ExtractedContent weak = new ExtractedContent(
                    null, "短", "短", 1, 0.1d, 0.1d, false, "正文识别");
            QualityGate.Verdict verdict = QualityGate.evaluate(weak, defaults);
            return !verdict.pass() && verdict.hint() != null;
        });
        test("闸门: 链接密度过高 → 不通过", () -> {
            String text = "链接文字".repeat(200);
            ExtractedContent linkHeavy = new ExtractedContent(
                    null, text, text, 800, 0.8d, 0.9d, false, "正文识别");
            QualityGate.Verdict verdict = QualityGate.evaluate(linkHeavy, defaults);
            return !verdict.pass()
                    && verdict.failures().stream().anyMatch(failure -> failure.contains("链接密度"));
        });
        test("闸门: 正常文章 → 通过", () -> {
            String text = "这是一段正常的测试正文内容，用于验证质量闸门可以通过。".repeat(30);
            ExtractedContent good = new ExtractedContent(
                    "标题", "# 标题\n\n" + text, text, 870, 0.05d, 0.8d, false, "正文识别");
            return QualityGate.evaluate(good, defaults).pass();
        });
        test("闸门: 空内容 → 不通过并给出建议", () -> {
            QualityGate.Verdict verdict = QualityGate.evaluate(ExtractedContent.empty(), defaults);
            return !verdict.pass() && verdict.hint().contains("browser");
        });
        test("阈值: 通道直出阈值应低于本地提取阈值（避免误杀短页面）", () ->
                defaults.getFetchChannelMinContentChars() > 0
                        && defaults.getFetchChannelMinContentChars() < defaults.getFetchMinContentChars());

        // ==================== 8. 解码与解压 ====================
        test("解码: UTF-8 正常", () -> {
            byte[] bytes = "中文内容测试".getBytes(StandardCharsets.UTF_8);
            return "中文内容测试".equals(LocalHttpChannel.decode(bytes, "text/html; charset=utf-8"));
        });
        test("解码: GBK 声明正确解码", () -> {
            byte[] bytes = "中文内容测试".getBytes(Charset.forName("GBK"));
            return "中文内容测试".equals(LocalHttpChannel.decode(bytes, "text/html; charset=gbk"));
        });
        test("解码: gb2312 声明按 GBK 处理（避免缺字）", () -> {
            byte[] bytes = "镕".getBytes(Charset.forName("GBK"));
            return "镕".equals(LocalHttpChannel.decode(bytes, "text/html; charset=gb2312"));
        });
        test("解压: gzip 响应体", () -> {
            byte[] raw = "hello world".getBytes(StandardCharsets.UTF_8);
            byte[] compressed = gzip(raw);
            return "hello world".equals(new String(
                    LocalHttpChannel.decompress(compressed, "gzip"), StandardCharsets.UTF_8));
        });
        test("解压: 未声明的编码原样返回", () -> {
            byte[] raw = "plain".getBytes(StandardCharsets.UTF_8);
            return new String(LocalHttpChannel.decompress(raw, ""), StandardCharsets.UTF_8).equals("plain");
        });

        // ==================== 9. 输出格式化 ====================
        test("格式化: 超长内容截断并标注抓取方式", () -> {
            NetworkToolConfig config = new NetworkToolConfig();
            config.setFetchMaxContentLength(10);
            ProxyResolver resolver = new ProxyResolver(config);
            WebFetchTool tool = new WebFetchTool(MAPPER, new ConnectivityChecker(config, resolver),
                    config, resolver, null, null, null);
            String output = tool.formatResult("https://example.com", "本地抓取（直连）", "0123456789ABCDEFGHIJ");
            return output.contains("[抓取方式] 本地抓取（直连）")
                    && output.contains("仅显示前 10 字符")
                    && !output.contains("ABCDEFGHIJ");
        });
        test("格式化: 短内容完整保留", () -> {
            NetworkToolConfig config = new NetworkToolConfig();
            ProxyResolver resolver = new ProxyResolver(config);
            WebFetchTool tool = new WebFetchTool(MAPPER, new ConnectivityChecker(config, resolver),
                    config, resolver, null, null, null);
            String output = tool.formatResult("https://example.com", "官方抓取 API", "短内容");
            return output.startsWith("--- 网页内容: https://example.com ---")
                    && output.contains("短内容")
                    && !output.contains("仅显示前");
        });

        System.out.println("\n=== 结果: " + passed + " 通过 / " + failed + " 失败 ===");
        if (failed > 0) {
            System.exit(1);
        }
    }

    private static byte[] gzip(byte[] raw) throws Exception {
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        try (GZIPOutputStream gzip = new GZIPOutputStream(output)) {
            gzip.write(raw);
        }
        return output.toByteArray();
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
