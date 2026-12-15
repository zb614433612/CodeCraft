package com.example.agentdeepseek.llm.support;

import com.example.agentdeepseek.llm.model.entity.ProviderConfig;
import com.example.agentdeepseek.llm.profile.ProviderProfile;
import com.example.agentdeepseek.llm.profile.ProviderRegistry;
import io.netty.channel.ChannelOption;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.client.reactive.ReactorClientHttpConnector;
import org.springframework.stereotype.Component;
import org.springframework.web.reactive.function.client.ClientRequest;
import org.springframework.web.reactive.function.client.ExchangeStrategies;
import org.springframework.web.reactive.function.client.WebClient;
import org.springframework.web.reactive.function.client.WebClientRequestException;
import org.springframework.web.reactive.function.client.WebClientResponseException;
import reactor.core.publisher.Mono;
import reactor.netty.http.HttpProtocol;
import reactor.netty.http.client.HttpClient;
import reactor.netty.http.client.PrematureCloseException;
import reactor.netty.resources.ConnectionProvider;
import reactor.util.retry.Retry;

import java.io.IOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeoutException;
import java.util.function.Function;
import com.example.agentdeepseek.llm.service.ProviderRateLimiter;

/**
 * LLM WebClient 多实例管理器
 * <p>
 * 为每个 Provider 维护独立的 WebClient 实例（独立的连接池、baseUrl、认证），
 * 避免不同 Provider 的请求互相干扰。
 * </p>
 *
 * <p>
 * 核心特性：
 * <ul>
 *   <li>每个 Provider 独立的连接池（最大空闲 40s，最大存活 5min）</li>
 *   <li>支持动态 API Key 解析（通过 apiKeyResolver）</li>
 *   <li>256KB 内存缓冲区，容纳 tool_calls 大 JSON 块</li>
 *   <li>HTTP/2 优先 + HTTP/1.1 兜底</li>
 *   <li>P4 健壮性过滤器链（所有调用路径共用）：并发限流 → 429/5xx 指数退避重试
 *       → 网络类错误固定间隔重试（默认 5 秒 × 3 次，DNS/连接失败等网络波动兜底不中断任务）</li>
 * </ul>
 * </p>
 */
@Slf4j
@Component
public class LLMWebClientManager {

    /** Provider Code → WebClient 缓存 */
    private final Map<String, WebClient> clientCache = new ConcurrentHashMap<>();

    /** 动态 API Key 解析器（由 LLMClientManager 注入） */
    private volatile Function<String, String> apiKeyResolver = code -> null;

    /** P4：LLM 并发限流器（全局并发信号量，DeepSeek 官方仅按并发限制） */
    private final ProviderRateLimiter providerRateLimiter;

    /** P4：429/5xx 重试次数（含首次请求，默认 3 次 = 1 次原始 + 2 次退避重试） */
    @Value("${llm.retry.max-attempts:3}")
    private int retryMaxAttempts;

    /** P4：重试基础延迟（毫秒，指数退避起点） */
    @Value("${llm.retry.base-delay-ms:1000}")
    private long retryBaseDelayMs;

    /** P4：重试最大延迟（毫秒，退避封顶） */
    @Value("${llm.retry.max-delay-ms:10000}")
    private long retryMaxDelayMs;

    /** P4：网络类错误重试次数（DNS 解析失败/连接拒绝/连接超时/读响应头超时等；不含首次请求，默认 3 次） */
    @Value("${llm.retry.network-max-retries:3}")
    private int networkMaxRetries = 3;

    /** P4：网络类错误重试固定间隔（毫秒，默认 5000 = 5 秒） */
    @Value("${llm.retry.network-interval-ms:5000}")
    private long networkIntervalMs = 5000;

    /** IP 健康注册表：由 LlmEndpointHealthChecker 定时填充探测结果，resolver 读取后择优 */
    private final LlmEndpointHealthRegistry endpointHealthRegistry;

    /**
     * 是否启用健康 IP 优选。
     *
     * <p>{@code false} = 完全走 Netty 默认解析（行为与未引入该特性时完全一致），
     * 用于出问题时一键回退：改配置 + 重启即可，无需回滚代码。</p>
     */
    @Value("${llm.resolver.prefer-healthy:true}")
    private boolean preferHealthyIp;

    public LLMWebClientManager(ProviderRateLimiter providerRateLimiter,
                               LlmEndpointHealthRegistry endpointHealthRegistry) {
        this.providerRateLimiter = providerRateLimiter;
        this.endpointHealthRegistry = endpointHealthRegistry;
    }

    /**
     * 获取或创建指定 Provider 的 WebClient
     *
     * @param config Provider 配置
     * @return 该 Provider 专用的 WebClient 实例
     */
    public WebClient getOrCreate(ProviderConfig config) {
        // 登记端点 host:port，供定时探活（幂等：重复调用只更新端口）
        registerEndpoint(config);
        return clientCache.computeIfAbsent(config.getCode(), code -> buildWebClient(config));
    }

    /**
     * 把 Provider 的端点登记到健康注册表，供 {@link LlmEndpointHealthChecker} 定时探活。
     *
     * <p>只做 URI 解析、不发任何网络请求；baseUrl 非法时静默跳过，不影响 WebClient 创建。
     * 端口推导：显式端口优先，否则 HTTPS→443、HTTP→80（覆盖 Ollama 等自定义端口的场景）。</p>
     */
    private void registerEndpoint(ProviderConfig config) {
        if (config == null || config.getBaseUrl() == null || config.getBaseUrl().isBlank()) {
            return;
        }
        try {
            URI uri = URI.create(config.getBaseUrl().trim());
            String host = uri.getHost();
            if (host == null || host.isBlank()) {
                return;
            }
            int port = uri.getPort();
            if (port <= 0) {
                port = "https".equalsIgnoreCase(uri.getScheme()) ? 443 : 80;
            }
            endpointHealthRegistry.trackHost(host, port);
        } catch (Exception e) {
            log.warn("[LLM-IP] 无法从 baseUrl 解析端点（跳过登记）: baseUrl={}, err={}",
                    config.getBaseUrl(), e.getMessage());
        }
    }

    /**
     * 获取指定 Provider 的 WebClient（若不存在返回 null）
     */
    public WebClient getIfExists(String providerCode) {
        return clientCache.get(providerCode);
    }

    /**
     * 清除指定 Provider 的缓存（配置变更后调用）
     */
    public void evict(String providerCode) {
        WebClient old = clientCache.remove(providerCode);
        if (old != null) {
            log.info("已清除 Provider [{}] 的 WebClient 缓存", providerCode);
        }
    }

    /**
     * 清除所有缓存
     */
    public void evictAll() {
        clientCache.clear();
        log.info("已清除所有 WebClient 缓存");
    }

    /**
     * 设置动态 API Key 解析器
     * <p>
     * 当 Provider 自身没有配置 apiKey 时，通过此解析器动态获取
     * （例如从 sys_config 表读取，或在每次请求时通过 filter 注入）
     * </p>
     */
    public void setApiKeyResolver(Function<String, String> resolver) {
        this.apiKeyResolver = resolver;
    }

    // ==================== 内部方法 ====================

    private WebClient buildWebClient(ProviderConfig config) {
        log.info("为 Provider [{}] 创建 WebClient: baseUrl={}", config.getCode(), config.getBaseUrl());

        // 连接池配置（与 DeepSeekConfig 保持一致）
        ConnectionProvider connectionProvider = ConnectionProvider.builder("llm-pool-" + config.getCode())
                .maxIdleTime(Duration.ofSeconds(20))
                .evictInBackground(Duration.ofSeconds(10))
                .maxLifeTime(Duration.ofMinutes(5))
                .build();

        HttpClient httpClient = HttpClient.create(connectionProvider)
                /*
                  ★ 健康 IP 优选（2026-11-25，解决「首 token 偶发卡 10 秒」）

                  【为什么需要】
                  Netty 默认解析走 InetAddress.getByName()，只取 DNS 返回的【第一个】IP，
                  没有 Happy Eyeballs；而 DNS 对同一域名（如 api.deepseek.com）返回多个 CDN IP
                  且顺序会轮换。本机实测：
                    · 20 次全新 TCP 建连：17 次约 50ms，1 次 1057ms，1 次 11073ms
                    · 同一时刻 ping 同一域名 20 次：0% 丢包、7~9ms
                    · Windows：Initial RTO=1000ms、Max SYN Retransmissions=4
                  → ICMP 不丢，丢的是 TCP SYN；内核按 1s→2s→4s→8s 重传，且【最终建连成功、不抛异常】，
                    所以应用层没有任何重试日志，只表现为「首 token 卡 10 秒」
                    （实测 TTFB=10550ms：本地准备 9ms + 网络段 10541ms）。

                  【本 resolver 做什么】
                  只返回「探活通过且最快」的 IP（由 LlmEndpointHealthChecker 每 60 秒填充）；
                  无探测记录时【原样回退默认解析】，行为与未启用时完全一致。

                  【一键回退】
                  application.yml 设 llm.resolver.prefer-healthy=false 即可（重启生效），无需回滚代码。
                 */
                .resolver(new HealthyAddressResolverGroup(endpointHealthRegistry, preferHealthyIp))
                .protocol(HttpProtocol.H2, HttpProtocol.HTTP11)
                // responseTimeout 管的是「发出请求 → 收到响应头」这段，不是流式整体时长。
                // 长上下文（十几万~几十万 token）在共享套餐池（如火山 Coding Plan）里，
                // 仅 prefill + 排队就常超过 2 分钟，120s 会让 Netty 主动断开连接，
                // 前端表现为「莫名其妙的断连」（日志多为 PrematureCloseException / ReadTimeout）。
                // 取 300s 与 AbstractLLMClient.DEFAULT_STREAM_TIMEOUT 对齐：
                // 响应头到达后由业务层的流式超时接管，这里只兜底「迟迟不给响应头」的挂死场景。
                .responseTimeout(Duration.ofSeconds(300))
                .option(ChannelOption.CONNECT_TIMEOUT_MILLIS, 10000)
                .option(ChannelOption.SO_KEEPALIVE, true);

        // 内存缓冲区
        ExchangeStrategies exchangeStrategies = ExchangeStrategies.builder()
                .codecs(codecs -> codecs.defaultCodecs().maxInMemorySize(256 * 1024))
                .build();

        WebClient.Builder builder = WebClient.builder()
                .baseUrl(config.getBaseUrl())
                .defaultHeader("Content-Type", "application/json")
                .exchangeStrategies(exchangeStrategies)
                .clientConnector(new ReactorClientHttpConnector(httpClient));

        // API Key 处理：优先使用 Provider 自身配置，否则通过 filter 动态获取
        // 认证头（名称 + 前缀）由 ProviderRegistry 档案统一声明，创建与刷新共用同一份规格
        ProviderProfile.AuthSpec auth = resolveAuth(config);

        String apiKey = resolveApiKey(config);
        if (apiKey != null && !apiKey.isEmpty()) {
            String value = withPrefix(auth.getHeaderPrefix(), apiKey);
            builder.defaultHeader(auth.getHeaderName(), value);
        }
        // 即使有静态 Key，也添加 filter 作为动态 fallback
        builder.filter((request, next) -> {
            // 动态 API Key（每次请求前检查 resolveApiKey 是否有更新）
            String dynamicKey = resolveApiKey(config);
            if (dynamicKey != null && !dynamicKey.isEmpty()) {
                String dynamicValue = withPrefix(auth.getHeaderPrefix(), dynamicKey);
                // 如果 request 上已有认证头且与动态 Key 不同，替换之
                var existingAuth = request.headers().get(auth.getHeaderName());
                if (existingAuth.isEmpty() || !existingAuth.get(0).equals(dynamicValue)) {
                    return next.exchange(
                            ClientRequest.from(request)
                                    .headers(h -> h.set(auth.getHeaderName(), dynamicValue))
                                    .build()
                    );
                }
            }
            return next.exchange(request);
        });

        // ===== P4：LLM 并发限流过滤器（全局并发信号量，等待策略自动排队） =====
        // 所有经本 WebClient 的请求（含工具循环直连路径、AbstractLLMClient、无工具路径）统一限流。
        // 响应头到达后即释放并发许可（流式 body 下载阶段不算在飞请求）。
        builder.filter((request, next) ->
                providerRateLimiter.acquireAsync(config.getCode())
                        .flatMap(lease -> next.exchange(request)
                                .doFinally(signalType -> lease.close())));

        // ===== P4：429/5xx 指数退避重试过滤器（流式安全） =====
        // 仅在「响应头阶段」判定错误（4xx/5xx 状态码）时重试——此时响应体尚未开始流转，
        // 重试不会导致流式数据重复；一旦 200 响应头到达、body 开始输出，后续断流不会触发重试。
        //
        // 网络类错误兜底（2026-09-16）：DNS 解析失败 / 连接拒绝 / 连接超时 / 读响应头超时等
        // 「响应头到达前」的网络波动同样在此阶段重试（固定间隔 network-interval-ms × network-max-retries），
        // 重试耗尽后包装为明确的中文「网络错误」文案向上传播（不再裸抛英文网络异常）。
        // 两层 retryWhen 串行且 filter 互斥（网络类 vs 状态码类），互不干扰：
        //   - 网络错误 → 内层固定间隔重试，耗尽后包装传播（外层 filter 不匹配）；
        //   - 429/5xx → 内层不匹配直接透传，由外层指数退避重试（现有行为不变）。
        builder.filter((request, next) ->
                Mono.defer(() -> next.exchange(request))
                        .flatMap(response -> {
                            HttpStatusCode status = response.statusCode();
                            if (status.isError()) {
                                // 将错误状态转为异常以触发 retryWhen；读取并释放错误响应体（防连接泄漏）
                                return response.bodyToMono(String.class)
                                        .defaultIfEmpty("")
                                        .flatMap(body -> Mono.error(new WebClientResponseException(
                                                status.value(), status.toString(),
                                                response.headers().asHttpHeaders(),
                                                body.getBytes(StandardCharsets.UTF_8), null)));
                            }
                            return Mono.just(response);
                        })
                        // 内层：网络类错误固定间隔重试（网络波动兜底，防任务中断）
                        .retryWhen(Retry.fixedDelay(Math.max(0, networkMaxRetries),
                                        Duration.ofMillis(Math.max(0, networkIntervalMs)))
                                .filter(this::isRetryableNetworkError)
                                .doBeforeRetry(signal -> log.warn(
                                        "LLM 网络波动 [{}]：将在 {}ms 后进行第 {}/{} 次重试｜原因: {}",
                                        config.getCode(), networkIntervalMs,
                                        signal.totalRetries() + 1, networkMaxRetries,
                                        signal.failure().getMessage()))
                                .onRetryExhaustedThrow((spec, signal) -> {
                                    Throwable failure = signal.failure();
                                    if (networkMaxRetries <= 0) {
                                        // 显式禁用（0）：不重试也不包装，原样抛错
                                        return failure;
                                    }
                                    log.error("LLM 网络连接失败 [{}]：已自动重试 {} 次（间隔 {}ms）仍无法连接｜原因: {}",
                                            config.getCode(), networkMaxRetries, networkIntervalMs,
                                            failure.getMessage());
                                    return new RuntimeException("网络连接失败：LLM API（" + config.getCode()
                                            + "）无法连接，已自动重试 " + networkMaxRetries
                                            + " 次仍失败，请检查本机网络或代理后重试。原因: " + failure.getMessage(),
                                            failure);
                                }))
                        // 外层：429/5xx 指数退避重试（现有）
                        .retryWhen(Retry.backoff(Math.max(0, retryMaxAttempts - 1),
                                        Duration.ofMillis(retryBaseDelayMs))
                                .maxBackoff(Duration.ofMillis(retryMaxDelayMs))
                                .filter(this::isRetryableStatus)
                                .onRetryExhaustedThrow((spec, signal) -> signal.failure())));

        return builder.build();
    }

    /**
     * P4：判定错误是否可重试——429（限流）与 5xx（服务端临时错误）可重试；
     * 4xx 业务错误（400/401/403/404）不可重试
     */
    private boolean isRetryableStatus(Throwable ex) {
        if (ex instanceof WebClientResponseException wce) {
            int code = wce.getStatusCode().value();
            boolean retryable = code == 429 || code >= 500;
            if (retryable) {
                log.warn("LLM 调用返回 {}，将指数退避重试: {}", code,
                        wce.getMessage() != null && wce.getMessage().length() > 200
                                ? wce.getMessage().substring(0, 200) : wce.getMessage());
            }
            return retryable;
        }
        return false;
    }

    /**
     * P4：判定是否为「网络类」可重试错误（2026-09-16 网络波动兜底）。
     * <p>
     * 仅覆盖「响应头到达前」的请求阶段错误：DNS 解析失败、连接拒绝/超时、请求写失败、读响应头超时等。
     * 命中类型（沿 cause 链最深 10 层判断）：
     * <ul>
     *   <li>{@link WebClientRequestException} —— Spring WebClient 对请求阶段网络异常的统一定向包装</li>
     *   <li>{@link IOException} —— 含 UnknownHost / ConnectException / SocketException（connection reset 等）</li>
     *   <li>{@link TimeoutException}（java.util.concurrent）与 netty {@code io.netty.handler.timeout.TimeoutException}（Read/Write 超时）</li>
     *   <li>{@link PrematureCloseException} —— reactor-netty 连接被对端提前关闭</li>
     * </ul>
     * 不命中：4xx/5xx 状态码错误（走 {@link #isRetryableStatus} 的 429/5xx 通道）、业务异常。
     * 注意：响应头 200 到达后的流式中途断流不在重试范围——重试会导致流式数据重复，现状保持。
     */
    private boolean isRetryableNetworkError(Throwable ex) {
        Throwable t = ex;
        for (int depth = 0; t != null && depth < 10; depth++) {
            if (t instanceof WebClientRequestException) {
                return true;
            }
            if (t instanceof IOException) {
                return true;
            }
            if (t instanceof TimeoutException) {
                return true;
            }
            if (t instanceof io.netty.handler.timeout.TimeoutException) {
                return true;
            }
            if (t instanceof PrematureCloseException) {
                return true;
            }
            Throwable next = t.getCause();
            if (next == t || next == null) {
                break;
            }
            t = next;
        }
        return false;
    }

    /**
     * 解析 API Key：Provider 自身配置 > 动态解析器
     */
    private String resolveApiKey(ProviderConfig config) {
        // 1. Provider 自身配置的 Key
        if (config.getApiKey() != null && !config.getApiKey().isEmpty()
                && !"__MUST_CONFIGURE_API_KEY__".equals(config.getApiKey())) {
            return config.getApiKey();
        }
        // 2. 动态解析器（如从 sys_config 表读取）
        if (apiKeyResolver != null) {
            String dynamicKey = apiKeyResolver.apply(config.getCode());
            if (dynamicKey != null && !dynamicKey.isEmpty()
                    && !"__MUST_CONFIGURE_API_KEY__".equals(dynamicKey)) {
                return dynamicKey;
            }
        }
        return null;
    }

    /**
     * 把前缀与 key 拼成最终认证头值。
     *
     * <p>{@code prefix} 为 null 或空串时<b>直接返回裸 key</b>（不是「不发送认证头」）——
     * 这与改动前的代码行为一致（旧实现 {@code prefix} 为 null 时走
     * {@code builder.defaultHeader(name, apiKey)}）。</p>
     */
    private static String withPrefix(String prefix, String apiKey) {
        return (prefix == null || prefix.isEmpty()) ? apiKey : prefix + apiKey;
    }

    /**
     * 按 Provider 模板获取认证头规格（名称 + 值前缀）—— <b>唯一一份认证规则</b>
     *
     * <h3>T12：为什么合并成一个方法</h3>
     * <p>
     * 改动前是<b>两个各自独立的 switch</b>：
     * {@code getAuthHeaderName}（返回 {@code Authorization} / {@code x-api-key} / {@code api-key}）
     * 与 {@code getAuthHeaderPrefix}（返回 {@code "Bearer "} / {@code null}）。
     * </p>
     * <p>
     * 后果：新增模板时<b>只改了其中一个</b>就会得到自相矛盾的组合 ——
     * 例如只加了 headerName 却没加前缀，就会发出 {@code x-api-key: Bearer sk-xxx}（多了一个 Bearer）；
     * 反之只改前缀没改头名，就是 {@code Authorization: sk-xxx}（少 Bearer）。
     * 两种都表现为「401 认证失败」，但日志里看不出是配置问题还是密钥错误。
     * </p>
     * <p>
     * 现在规则收进 {@code ProviderRegistry} 的 {@code auth} 声明，一处声明两个字段必须成对出现，
     * 结构上不可能只改一半。
     * </p>
     *
     * <h3>⚠️ 一处必须保留的历史行为</h3>
     * <p>
     * 旧注释写「ollama / custom 无前缀时<b>跳过</b>认证头」，但<b>代码实际是「发送裸 key」</b>
     * （{@code prefix} 为 null 时走 {@code builder.defaultHeader(name, apiKey)}）。
     * 这里以<b>代码行为</b>为准（继续发裸 key），不搬错误注释 ——
     * 因为改注释容易，改行为会让本地 Ollama 用户突然收到一个多余的 Authorization 头。
     * </p>
     *
     * @param config Provider 配置
     * @return 认证规格（{@code headerPrefix} 为 null 表示不加前缀，直接放 apiKey —— <b>不是不发送</b>）
     */
    private ProviderProfile.AuthSpec resolveAuth(ProviderConfig config) {
        /*
          用 resolveFor（模板精确 → code 前缀兜底），而不是「template 空才用 code」+ 精确查找。

          原因：后端创建 Provider 时会把 requestTemplate 自动填成 code（见 LLMProviderController#create），
          于是 code=volcengine-custom 这类「平台名在前缀」的自定义命名会让精确查找落空，
          认证头退回默认 Authorization+Bearer —— 对 mimo / anthropic 这类需要专属头的平台
          就是必然 401。resolveFor 补上了前缀这一层，语义与 findByCode 一致。

          另：这里绝不能自己再写「null 就取 code」的分支 —— 两个字段的优先级只应有一处定义。
         */
        ProviderProfile profile = ProviderRegistry.resolveFor(
                config.getRequestTemplate(), config.getCode(), config.getBaseUrl());
        if (profile == null || profile.getAuth() == null) {
            return new ProviderProfile.AuthSpec();
        }
        return profile.getAuth();
    }
}
