package com.example.agentdeepseek.config;

import io.netty.channel.ChannelOption;
import lombok.Data;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.client.reactive.ReactorClientHttpConnector;
import org.springframework.web.reactive.function.client.ExchangeStrategies;
import org.springframework.web.reactive.function.client.WebClient;
import reactor.netty.http.HttpProtocol;
import reactor.netty.http.client.HttpClient;
import reactor.netty.resources.ConnectionProvider;

import java.time.Duration;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * DeepSeek API配置类
 * 配置API端点、密钥和HTTP客户端
 */
@Slf4j
@Configuration
@ConfigurationProperties(prefix = "deepseek")
@Data
public class DeepSeekConfig {

    /** 内部持有 HttpClient 引用，供 WebClient bean 使用 */
    private HttpClient httpClient;

    /**
     * DeepSeek API基础URL
     */
    private String baseUrl = "https://api.deepseek.com";

    /**
     * DeepSeek API密钥
     */
    private String apiKey;

    /**
     * 默认模型名称
     */
    private String defaultModel = "deepseek-v4-pro";

    /**
     * 思考模式：non-thinking / thinking_low / thinking / thinking_max
     * <p>
     * 与 DeepSeek 官方 {@code reasoning_effort} 四档（none / low / high / max）的映射关系：
     * <ul>
     *   <li>{@code non-thinking} → {@code thinking.type=disabled}（不下发 reasoning_effort，等同 none）</li>
     *   <li>{@code thinking_low}  → {@code thinking.type=enabled} + {@code reasoning_effort=low}（浅思考）</li>
     *   <li>{@code thinking}      → {@code thinking.type=enabled} + {@code reasoning_effort=high}（默认档）</li>
     *   <li>{@code thinking_max}  → {@code thinking.type=enabled} + {@code reasoning_effort=max}（最深思）</li>
     * </ul>
     * </p>
     * <p><b>降档提示</b>：{@code high → low} 只适合简单任务（读文件/改文案/跑命令）。
     * 疑难 bug 根因分析、跨模块重构、多方案权衡类任务降档会明显掉质量，且一旦因降档多跑一轮，
     * 单轮成本（约 0.03~0.04 元）远高于省下的 reasoning 费用，反而更贵。</p>
     */
    private String thinkingMode = "thinking";

    /**
     * 提示词文件与工具组映射
     * key: prompt 文件名, value: 工具名称列表
     */
    private Map<String, List<String>> toolGroups = new HashMap<>();

    // ========== 上下文压缩配置 ==========

    /**
     * 上下文最大 token 数上限（DeepSeek 模型为 1M）
     */
    private int maxContextTokens = 1000000;

    /**
     * Provider 级上下文上限覆盖表（key = Provider code，如 {@code huoshan}；value = token 上限）。
     *
     * <h3>为什么需要（2026-11-16）</h3>
     * <p>此前 {@link #maxContextTokens} 是全局单值，所有 Provider 共用。但不同平台的实际
     * 上下文窗口差异很大：DeepSeek 官方 1M，火山方舟 Coding Plan 档位为 1049K（≈1M），
     * 而部分中转站/小模型只有 128K~256K。用一个全局值管所有 Provider 会两头出错：</p>
     * <ul>
     *   <li><b>全局值偏小</b>（如 300K 管 1M 窗口的平台）→ 提前触发压缩，
     *       压缩动作本身会改变消息前缀，导致前缀缓存失效（单价差约 50 倍），
     *       且每次请求体反复变化、变大，拉长首字节延迟；</li>
     *   <li><b>全局值偏大</b>（如 1M 管 128K 窗口的中转站）→ 真的把超限请求发出去，
     *       直接 API 400。</li>
     * </ul>
     *
     * <p><b>取值语义</b>：未配置的 Provider 回落到 {@link #maxContextTokens}
     * （即「保持既有行为」）；命中覆盖表时以覆盖值为准。</p>
     *
     * <p><b>⚠️ 不要为了「窗口大就该用满」而把值调得过大</b>：请求体越大，prefill 越久，
     * 首字节延迟越长，长任务里流式静默窗口也越长——这会让连接更容易被中间层
     * （代理/防火墙）的空闲判定回收。保守取值（窗口的 25%~40%）通常比用满更稳。</p>
     *
     * <p>配置示例（application.yml）：</p>
     * <pre>
     * deepseek:
     *   max-context-tokens: 300000
     *   provider-max-context-tokens:
     *     huoshan: 400000     # 火山上限 1049K，这里只用到 ~38%，留足 prefill 余量
     *     deepseek: 600000
     * </pre>
     */
    private Map<String, Integer> providerMaxContextTokens = new LinkedHashMap<>();

    /**
     * 取指定 Provider 实际生效的上下文 token 上限。
     *
     * <p>命中 {@link #providerMaxContextTokens} 则用覆盖值，否则回落全局
     * {@link #maxContextTokens}。所有「按 token 上限做压缩决策」的位置都必须走
     * 本方法，不要再直接读 {@code getMaxContextTokens()}，否则 Provider 覆盖会失效。</p>
     *
     * @param providerCode Provider 编码（可为 null / 空白，此时直接回落全局值）
     * @return 生效的 token 上限
     */
    public int resolveMaxContextTokens(String providerCode) {
        if (providerCode != null && !providerCode.isBlank() && !providerMaxContextTokens.isEmpty()) {
            String key = providerCode.trim().toLowerCase();
            Integer override = providerMaxContextTokens.get(key);
            /*
              ⚠️ 大小写不一致时不能静默回落（2026-11-16 修复）。

              Spring 绑定 Map<String, Integer> 时**原样保留** yml 里的 key（不做小写化），
              而 providerCode 理论上也可能带大小写。此前只做 providerCode 这一侧 toLowerCase，
              一旦 yml 写成 `HuoShan:` / `DeepSeek:`（首字母大写很常见），
              map 里存的是 "HuoShan"，查的是 "huoshan" → 查不到 → 静默回落到全局上限，
              用户完全无感知（表现为「配了 400000 却仍按 300000 提前压缩」）。
              因此查不到时再做一次忽略大小写的兜底匹配，命中即视为有效配置。
             */
            if (override == null) {
                for (Map.Entry<String, Integer> entry : providerMaxContextTokens.entrySet()) {
                    if (entry.getKey() != null && entry.getKey().trim().equalsIgnoreCase(key)) {
                        override = entry.getValue();
                        break;
                    }
                }
                if (override != null) {
                    log.warn("provider-max-context-tokens 的 key '{}' 大小写与 Provider code '{}' 不一致，" +
                                    "已按忽略大小写匹配生效。建议在 application.yml 中统一使用小写 key 以避免歧义。",
                            providerCode, key);
                }
            }
            if (override != null && override > 0) {
                return override;
            }
        }
        return maxContextTokens;
    }

    /**
     * 上下文压缩配置
     */
    private CompactionConfig compaction = new CompactionConfig();

    @Data
    public static class CompactionConfig {
        /**
         * 是否启用智能压缩
         */
        private boolean enabled = true;

        /**
         * 黄色预警阈值（token 用量比例），达到此值标记下次需要压缩
         */
        private double warningThreshold = 0.7;

        /**
         * 橙色压缩阈值（token 用量比例），达到此值立即触发 LLM 压缩
         */
        private double compactThreshold = 0.85;

        /**
         * 保护带轮数：最近 N 轮对话不压缩。
         *
         * <p><b>为什么是 2 而不是更大的值</b>：一轮工具循环可能包含几十上百条消息
         * （实测某个会话 8 轮 = 194 条消息 / 53 万字符 ≈ 22 万 token，而单轮长任务
         * 就能吃掉几万 token）。保护轮数调大 → 压缩后剩下的部分更大，
         * 极端情况下保护带本身就顶到窗口上限，压缩等于没压，反而更容易 400。</p>
         */
        private int protectRounds = 2;

        /**
         * 一次性压缩请求的「摘要 token 上限」：写进提示词要求，并作为请求 max_tokens 硬限。
         *
         * <p><b>这里没有「压缩模型」配置了</b>：压缩请求必须与主对话共用同一份前缀（system + tools + messages）
         * 与同一个模型，否则前缀缓存会全部失效（60 万 token 无缓存输入 = 费用与耗时都爆炸）。</p>
         */
        private int summaryMaxTokens = 8000;

        /** 一次性压缩请求的超时（秒） */
        private int timeoutSeconds = 180;

        /**
         * 是否启用异步预压缩（请求返回后后台压缩，下次请求直接使用）
         */
        private boolean asyncPrecompress = true;
    }

    /**
     * 创建WebClient Bean用于流式请求，配置连接池和超时防止死连接导致长时间阻塞。
     *
     * 核心策略：客户端空闲超时（40s）< 服务端 keepalive（~60s），
     * 确保客户端始终先关闭连接，永不拿到被服务端关闭的"死连接"。
     */
    @Bean
    public WebClient deepSeekWebClient(WebClient.Builder webClientBuilder) {
        // ===== 连接池配置：核心！预防死连接问题 =====
        ConnectionProvider connectionProvider = ConnectionProvider.builder("deepseek-pool")
                .maxIdleTime(Duration.ofSeconds(20))       // 空闲20s后客户端主动关闭（服务端 keepalive 实测可能短于预期，缩小死连接窗口）
                .evictInBackground(Duration.ofSeconds(10))  // 每10s后台清理过期连接
                .maxLifeTime(Duration.ofMinutes(5))         // 连接最大存活5分钟，强制轮换
                .build();

        // ===== HttpClient 配置：超时 + TCP keepalive + HTTP/2 兜底 =====
        this.httpClient = HttpClient.create(connectionProvider)
                .protocol(HttpProtocol.H2, HttpProtocol.HTTP11)       // 优先HTTP/2（401不关连接）
                .responseTimeout(Duration.ofSeconds(120))              // 请求级响应超时
                .option(ChannelOption.CONNECT_TIMEOUT_MILLIS, 10000)   // TCP连接超时10s
                .option(ChannelOption.SO_KEEPALIVE, true);             // OS级TCP keepalive兜底

        // 配置内存缓冲区，256KB 可容纳 tool_calls 等大 JSON 块
        // 流式实时性由 HTTP chunked 和 SSE 协议决定，不受缓冲区大小影响
        ExchangeStrategies exchangeStrategies = ExchangeStrategies.builder()
                .codecs(configurer -> configurer.defaultCodecs().maxInMemorySize(256 * 1024))
                .build();

        return webClientBuilder
                .baseUrl(baseUrl)
                .defaultHeader("Content-Type", "application/json")
                .exchangeStrategies(exchangeStrategies)
                .clientConnector(new ReactorClientHttpConnector(this.httpClient))
                .build();
    }
}