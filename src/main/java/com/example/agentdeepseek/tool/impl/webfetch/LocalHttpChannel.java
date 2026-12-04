package com.example.agentdeepseek.tool.impl.webfetch;

import com.example.agentdeepseek.config.NetworkToolConfig;
import com.example.agentdeepseek.config.ProxyResolver;
import com.example.agentdeepseek.tool.impl.ConnectivityChecker;
import lombok.extern.slf4j.Slf4j;
import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
import org.mozilla.universalchardet.UniversalDetector;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.CookieManager;
import java.net.CookiePolicy;
import java.net.InetSocketAddress;
import java.net.Proxy;
import java.net.ProxySelector;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpHeaders;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Random;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 本地 HTTP 抓取通道（自研兜底路径）。
 *
 * <p>本次重构相对旧实现的关键变化：</p>
 * <ol>
 *   <li><b>换用 JDK 内置 HttpClient</b>：默认走 HTTP/2（真浏览器优先 h2，用 h1 是弱信号），
 *       且无需新增任何第三方依赖。旧实现使用的连接方式只能 HTTP/1.1。</li>
 *   <li><b>Cookie 复用</b>：内置 Cookie 罐按域名自动存取。意义在于——某次通过浏览器通道
 *       过的验证会下发通行 Cookie，后续走本地通道时带上就能放行，不必每次都硬闯。</li>
 *   <li><b>重定向收敛</b>：手动处理跳转，默认只跟随同源跳转；跨源一律中止并上报，
 *       避免被悄悄引到登录页/广告页后「抓取成功但内容不对」。</li>
 *   <li><b>同域限速</b>：按域名维持最小请求间隔并加随机抖动；固定节奏是典型的机器人特征。</li>
 *   <li><b>响应分类驱动重试</b>：不再是「失败就换 UA 重试」，而是按 429/403/挑战页/空壳
 *       分类处理——JS 挑战类重试毫无意义，直接上报由编排器决定是否升级通道。</li>
 *   <li><b>编码识别</b>：响应头 → 字节流自动检测 → UTF-8 兜底，中文站点不乱码。</li>
 * </ol>
 *
 * <p>能力边界（诚实说明）：本通道无法执行 JavaScript，也无法伪装 TLS 指纹。
 * 因此强反爬站点与本通道无缘——这不是实现缺陷，是纯 HTTP 抓取的天花板。</p>
 */
@Slf4j
public class LocalHttpChannel implements FetchChannel {

    private static final String NAME = "本地抓取";

    /** 解压后的响应体上限，防止异常响应耗尽内存 */
    private static final int MAX_BODY_BYTES = 10 * 1024 * 1024;

    private final NetworkToolConfig config;
    private final ProxyResolver proxyResolver;
    private final ConnectivityChecker connectivityChecker;
    private final Random random = new Random();

    /** 按代理状态重建的客户端（代理开关变化无需重启） */
    private volatile HttpClient client;
    private volatile String clientProxyKey;

    /** 按域名隔离的 Cookie 罐（内存态，重启即失效） */
    private final CookieManager cookieManager = new CookieManager(null, CookiePolicy.ACCEPT_ALL);

    /** 各域名上次请求时间，用于同域限速 */
    private final Map<String, Long> lastRequestAt = new ConcurrentHashMap<>();

    public LocalHttpChannel(NetworkToolConfig config,
                            ProxyResolver proxyResolver,
                            ConnectivityChecker connectivityChecker) {
        this.config = config;
        this.proxyResolver = proxyResolver;
        this.connectivityChecker = connectivityChecker;
    }

    @Override
    public String name() {
        return NAME;
    }

    @Override
    public boolean isApplicable(boolean privateTarget) {
        return true;   // 兜底通道，永远可用（内网地址也只可能由它抓）
    }

    @Override
    public FetchOutcome fetch(String url, boolean privateTarget) {
        long start = System.currentTimeMillis();

        // ---- 阶段一：连通性快速失败（网络不通时无需浪费多次重试） ----
        ConnectivityChecker.CheckResult check = connectivityChecker.check(url);
        if (!check.reachable) {
            log.warn("网页不可达: {} - {}", url, check.error);
            return FetchOutcome.failed(NAME + "（连通性检测失败）",
                    "目标网页不可达：" + (check.error != null ? check.error : "连接失败"),
                    "当前网络模式：" + proxyResolver.describe()
                            + "。建议：1) 使用 check_network 工具检测该网站是否在当前网络可达"
                            + " 2) 如果网站本身正常但不可达，尝试启用代理"
                            + " 3) 检查 URL 是否拼写正确后重试",
                    System.currentTimeMillis() - start);
        }

        URI uri;
        try {
            uri = URI.create(url);
        } catch (Exception e) {
            return FetchOutcome.failed(NAME, "URL 解析失败：" + e.getMessage(), "请检查 URL 格式", 0L);
        }

        String host = uri.getHost();
        int maxRetries = Math.max(0, config.getFetchRetryCount());
        List<String> pool = BrowserIdentity.resolvePool(config);
        int baseIndex = BrowserIdentity.pickIndex(host, 0, pool.size());
        long nextDelayMs = Math.max(0, config.getFetchRetryDelayMs());

        for (int attempt = 0; attempt <= maxRetries; attempt++) {
            if (attempt > 0) {
                sleepQuietly(nextDelayMs);
            }
            nextDelayMs = Math.max(0, config.getFetchRetryDelayMs());
            boolean lastAttempt = attempt >= maxRetries;

            BrowserIdentity.UserAgentProfile profile =
                    BrowserIdentity.UserAgentProfile.of(pool.get((baseIndex + attempt) % pool.size()));

            try {
                awaitDomainRateLimit(host);

                HttpResponse<byte[]> response = sendFollowingSameOrigin(uri, profile, privateTarget);
                long cost = System.currentTimeMillis() - start;

                int status = response.statusCode();
                Map<String, String> responseHeaders = toHeaderMap(response.headers());

                byte[] body = decompress(response.body(),
                        responseHeaders.getOrDefault("content-encoding", ""));
                String html = decode(body, responseHeaders.getOrDefault("content-type", ""));
                String visibleText = quickVisibleText(html);

                ResponseAnalyzer.Challenge challenge = ResponseAnalyzer.classify(
                        status, html, visibleText, responseHeaders,
                        config.getFetchBlockKeywords(), config.getFetchBlockMinTextLength());

                if (challenge.isNone()) {
                    if (html.isBlank()) {
                        return FetchOutcome.failed(NAME,
                                "目标网页返回了空内容（HTTP " + status + " 但响应体为空）",
                                "建议：1) 确认该 URL 在浏览器中能否正常打开 2) 可能是登录墙/付费墙页面"
                                        + " 3) 使用 http_request 工具直接发 GET 请求查看原始响应",
                                cost);
                    }
                    log.info("本地抓取成功: {}（{}ms, {} 字符, 第 {} 次尝试）",
                            url, cost, html.length(), attempt + 1);
                    return FetchOutcome.success(NAME + "（" + proxyResolver.describe() + "）",
                            html, FetchOutcome.ContentKind.HTML, null, cost);
                }

                log.warn("本地抓取失败（{}，第 {}/{} 次尝试）: {}",
                        challenge.type(), attempt + 1, maxRetries + 1, url);

                if (!challenge.retryable() || lastAttempt) {
                    return FetchOutcome.failed(NAME + "（" + challenge.type() + "）",
                            "抓取未获得有效内容：" + challenge.type(),
                            challenge.hint(), cost);
                }

                // 限流时遵循服务端建议的等待时间（上限 10s，避免被异常值卡死）
                if (challenge.type() == ResponseAnalyzer.ChallengeType.RATE_LIMITED) {
                    nextDelayMs = Math.max(nextDelayMs,
                            ResponseAnalyzer.parseRetryAfter(
                                    response.headers().allValues("retry-after"), nextDelayMs));
                }

            } catch (CrossOriginRedirectException e) {
                long cost = System.currentTimeMillis() - start;
                log.warn("跨源重定向已中止: {} → {}", e.from, e.to);
                return FetchOutcome.failed(NAME + "（跨源重定向已中止）",
                        "页面跳转到了其他站点，已中止：" + e.to,
                        "为避免被重定向到登录页/广告页，跨源跳转不做自动跟随。"
                                + "如果目标确实在新地址，请直接用新地址调用本工具："
                                + e.to,
                        cost);

            } catch (TooManyRedirectsException e) {
                return FetchOutcome.failed(NAME + "（重定向次数超限）",
                        "重定向次数超过上限 " + config.getFetchMaxRedirects(),
                        "该地址疑似存在重定向循环，建议检查 URL 或改用其它来源",
                        System.currentTimeMillis() - start);

            } catch (HttpTimeoutException e) {
                log.warn("抓取超时（第 {}/{} 次尝试）: {}", attempt + 1, maxRetries + 1, url);
                if (lastAttempt) {
                    return FetchOutcome.failed(NAME + "（连接超时）",
                            "连接超时或网络不通。当前网络模式：" + proxyResolver.describe(),
                            "建议：1) 使用 check_network 工具检测目标网站可达性"
                                    + " 2) 若 check_network 也不可达，说明该网站被当前网络屏蔽，需启用代理"
                                    + " 3) 若 check_network 可达但本工具失败，可能是页面过大或响应过慢",
                            System.currentTimeMillis() - start);
                }

            } catch (IOException e) {
                log.warn("抓取 IO 异常（第 {}/{} 次尝试）: {} - {}",
                        attempt + 1, maxRetries + 1, url, e.getMessage());
                if (lastAttempt) {
                    return FetchOutcome.failed(NAME + "（连接失败）",
                            "网络请求失败：" + e.getClass().getSimpleName(),
                            "建议：1) 使用 check_network 确认网络可达性"
                                    + " 2) 稍后重试 3) 若持续失败可改用 http_request 查看原始响应",
                            System.currentTimeMillis() - start);
                }

            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return FetchOutcome.failed(NAME, "抓取被中断", "可稍后重试",
                        System.currentTimeMillis() - start);

            } catch (Exception e) {
                log.error("读取网页失败: {}", url, e);
                return FetchOutcome.failed(NAME + "（未知错误）",
                        "抓取异常：" + e.getClass().getSimpleName(),
                        "建议：1) 检查 URL 格式是否正确 2) 稍后重试 3) 改用 http_request 工具",
                        System.currentTimeMillis() - start);
            }
        }

        // 理论上不会走到这里（循环内所有分支均已返回）
        return FetchOutcome.failed(NAME, "多次尝试后仍无法获取网页",
                "建议换一个同类页面，或稍后重试", System.currentTimeMillis() - start);
    }

    // ==================== 请求发送与重定向 ====================

    /**
     * 发送请求并处理重定向：默认只跟随同源跳转。
     *
     * <p>为什么不让客户端自动跟随：自动跟随会把「跳转到登录页/广告页」也当作成功，
     * 结果抓回来的是登录表单而不是文章——这类「假成功」比失败更难排查。</p>
     */
    private HttpResponse<byte[]> sendFollowingSameOrigin(URI uri,
                                                         BrowserIdentity.UserAgentProfile profile,
                                                         boolean privateTarget)
            throws IOException, InterruptedException {
        URI current = uri;
        int hops = 0;
        int maxRedirects = Math.max(0, config.getFetchMaxRedirects());

        while (true) {
            String referer = BrowserIdentity.siteRootReferer(current.getHost());
            Map<String, String> headerMap = BrowserIdentity.browserHeaders(profile, referer);
            // JDK 客户端不会自动解压，因此只声明本实现真正能解开的编码
            headerMap.put("Accept-Encoding", "gzip, deflate");

            HttpRequest.Builder builder = HttpRequest.newBuilder(current)
                    .timeout(Duration.ofMillis(config.getFetchReadTimeout()))
                    .GET();
            headerMap.forEach(builder::header);

            HttpResponse<byte[]> response = client().send(builder.build(), HttpResponse.BodyHandlers.ofByteArray());
            int status = response.statusCode();

            if (status < 300 || status >= 400) {
                return response;
            }

            String location = response.headers().firstValue("location").orElse(null);
            if (location == null || location.isBlank()) {
                return response;
            }

            URI next;
            try {
                next = current.resolve(location.trim());
            } catch (Exception e) {
                return response;
            }

            // 跳转目标同样要做安全校验：协议白名单 + 内网识别
            UrlSafety.CheckResult nextCheck = UrlSafety.check(next.toString());
            if (!nextCheck.ok()) {
                log.warn("重定向目标未通过安全校验，已中止: {}", next);
                return response;
            }

            if (config.isFetchSameOriginRedirectOnly() && !UrlSafety.isSameOrigin(current, next)) {
                throw new CrossOriginRedirectException(current.toString(), next.toString());
            }

            if (++hops > maxRedirects) {
                throw new TooManyRedirectsException();
            }
            current = next;
        }
    }

    // ==================== 客户端管理 ====================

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
                log.info("网页读取工具网络模式变更: {}", proxyResolver.describe());
            }
            return client;
        }
    }

    private HttpClient buildClient() {
        HttpClient.Builder builder = HttpClient.newBuilder()
                .connectTimeout(Duration.ofMillis(config.getFetchConnectTimeout()))
                .followRedirects(HttpClient.Redirect.NEVER)   // 重定向由本类手动处理
                .version(HttpClient.Version.HTTP_2)           // 真浏览器优先 h2，自动降级 h1.1
                .cookieHandler(cookieManager);                // 按域名隔离的 Cookie 复用

        Proxy proxy = proxyResolver.resolve();
        if (proxy != Proxy.NO_PROXY && proxy.address() instanceof InetSocketAddress address) {
            builder.proxy(ProxySelector.of(address));
        }
        return builder.build();
    }

    // ==================== 限速 ====================

    /** 同域最小请求间隔 + 随机抖动（固定节奏是机器人特征） */
    private void awaitDomainRateLimit(String host) throws InterruptedException {
        int minInterval = config.getFetchDomainMinIntervalMs();
        if (minInterval <= 0 || host == null || host.isBlank()) {
            return;
        }
        long now = System.currentTimeMillis();
        Long last = lastRequestAt.get(host);
        if (last != null) {
            long elapsed = now - last;
            long wait = minInterval - elapsed;
            if (wait > 0) {
                int jitter = random.nextInt(Math.max(1, minInterval / 3));
                Thread.sleep(wait + jitter);
            }
        }
        lastRequestAt.put(host, System.currentTimeMillis());
    }

    // ==================== 解码与解压 ====================

    /** 解压 gzip / deflate 响应体；不支持的编码原样返回 */
    static byte[] decompress(byte[] bytes, String contentEncoding) {
        if (bytes == null || bytes.length == 0) {
            return bytes;
        }
        String encoding = contentEncoding == null ? "" : contentEncoding.toLowerCase(Locale.ROOT);
        try {
            if (encoding.contains("gzip")) {
                return readAll(new java.util.zip.GZIPInputStream(new ByteArrayInputStream(bytes)));
            }
            if (encoding.contains("deflate")) {
                return readAll(new java.util.zip.InflaterInputStream(new ByteArrayInputStream(bytes)));
            }
        } catch (Exception e) {
            // 解压失败回退原始字节（部分服务端会错误声明编码）
            return bytes;
        }
        return bytes;
    }

    private static byte[] readAll(InputStream input) throws IOException {
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        byte[] buffer = new byte[8192];
        int read;
        int total = 0;
        while ((read = input.read(buffer)) != -1) {
            total += read;
            if (total > MAX_BODY_BYTES) {
                break;
            }
            output.write(buffer, 0, read);
        }
        return output.toByteArray();
    }

    /**
     * 解码响应字节：优先 HTTP 头声明的 charset，其次用字符集检测库，最后 UTF-8 兜底。
     */
    static String decode(byte[] bytes, String contentType) {
        if (bytes == null || bytes.length == 0) {
            return "";
        }
        Charset charset = charsetFromContentType(contentType);
        if (charset == null) {
            charset = detectCharset(bytes);
        }
        return new String(bytes, charset == null ? StandardCharsets.UTF_8 : charset);
    }

    private static Charset charsetFromContentType(String contentType) {
        if (contentType == null || contentType.isBlank()) {
            return null;
        }
        String lower = contentType.toLowerCase(Locale.ROOT);
        int index = lower.indexOf("charset=");
        if (index < 0) {
            return null;
        }
        String name = lower.substring(index + "charset=".length()).trim();
        int end = name.indexOf(';');
        if (end > 0) {
            name = name.substring(0, end);
        }
        name = name.replace("\"", "").replace("'", "").trim();
        if (name.isEmpty()) {
            return null;
        }
        // GB2312 声明在实际站点中常承载 GBK 内容，统一按 GBK 解码避免缺字
        if ("gb2312".equals(name) || "gbk".equals(name)) {
            name = "GBK";
        }
        try {
            return Charset.forName(name);
        } catch (Exception e) {
            return null;
        }
    }

    private static Charset detectCharset(byte[] bytes) {
        try {
            UniversalDetector detector = new UniversalDetector(null);
            detector.handleData(bytes, 0, bytes.length);
            detector.dataEnd();
            String detected = detector.getDetectedCharset();
            if (detected != null) {
                return Charset.forName(detected);
            }
        } catch (Exception ignore) {
            // 检测失败走 UTF-8 兜底
        }
        return null;
    }

    // ==================== 辅助 ====================

    /** 粗提取可见文本，仅用于反爬/空壳判定（精细提取交给 ContentExtractor） */
    static String quickVisibleText(String html) {
        if (html == null || html.isBlank()) {
            return "";
        }
        try {
            Document doc = Jsoup.parse(html);
            doc.select("script, style, noscript").remove();
            return doc.body() == null ? "" : doc.body().text();
        } catch (Exception e) {
            return "";
        }
    }

    private static Map<String, String> toHeaderMap(HttpHeaders headers) {
        Map<String, String> map = new HashMap<>();
        if (headers == null) {
            return map;
        }
        headers.map().forEach((name, values) -> {
            if (values != null && !values.isEmpty()) {
                map.put(name.toLowerCase(Locale.ROOT), values.get(0));
            }
        });
        return map;
    }

    private void sleepQuietly(long ms) {
        if (ms <= 0) {
            return;
        }
        try {
            Thread.sleep(Math.min(ms, 30_000L));
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    // ==================== 内部异常 ====================

    /** 跨源重定向：默认不跟随，交由上层决定 */
    static class CrossOriginRedirectException extends IOException {
        final String from;
        final String to;

        CrossOriginRedirectException(String from, String to) {
            super("跨源重定向已中止: " + from + " → " + to);
            this.from = from;
            this.to = to;
        }
    }

    /** 重定向次数超限 */
    static class TooManyRedirectsException extends IOException {
        TooManyRedirectsException() {
            super("重定向次数超限");
        }
    }
}
