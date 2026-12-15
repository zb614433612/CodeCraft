package com.example.agentdeepseek.workspace.service;

import com.example.agentdeepseek.llm.service.ProviderConfigService;
import com.example.agentdeepseek.llm.model.entity.ProviderConfig;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * FIM（Fill-In-the-Middle）代码补全服务。
 *
 * <p>与聊天补全的区别：聊天补全是「给指令，模型生成回答」，FIM 是「给光标前的内容（prefix）
 * 和光标后的内容（suffix），模型只填中间那一小段」。用在编辑器里就是灰字补全——
 * 所以它必须走独立端点（DeepSeek 是 {@code /beta/completions}），不能走 chat/completions。</p>
 *
 * <p><b>凭据复用聊天配置，不新增任何 yml 配置项</b>：
 * api_key / base_url / model 全部从 {@code llm_provider} 表里那条 DeepSeek 配置读取，
 * 用户在设置页配好的聊天密钥，编辑器直接拿来用。两处的密钥永远只有一个来源，
 * 不会出现「聊天能通、补全 401」这种因为配了两份而只改了一份的错位。</p>
 *
 * <p><b>四个刻意设计</b>：</p>
 * <ol>
 *   <li><b>找不到配置就静默关闭</b>：没有启用中的 DeepSeek provider 时直接返回原因，
 *       一次网络请求都不发。补全跟随输入触发，后端没配好还疯狂请求比没有更糟。</li>
 *   <li><b>失败静默</b>：超时、限流、网络错一律返回空文本 + 原因，不抛异常。
 *       用户正在敲代码，弹「补全失败」的红色错误框是干扰。</li>
 *   <li><b>结果缓存</b>：同一份 prefix+suffix 重复请求直接命中内存。用户停顿时
 *       光标没动、内容没变，会连续问好几次，缓存能省掉绝大部分调用。</li>
 *   <li><b>用 JDK HttpClient 而不是项目里的 WebClient</b>：补全是高频短请求，
 *       且必须不依赖任何既有 LLM 链路（既有链路挂了不该影响编辑器打字）。</li>
 * </ol>
 */
@Service
public class FimService {

    private static final Logger log = LoggerFactory.getLogger(FimService.class);

    /** 缓存上限：超过就整体清空。补全缓存的价值只在「刚才那一下」，做 LRU 不值得。 */
    private static final int CACHE_LIMIT = 500;

    /**
     * 聊天配置里没填模型时的兜底。
     *
     * <p><b>不做模型白名单校验</b>。DeepSeek 的聊天接口和 FIM 接口用的是**同一套模型 ID**
     * ——官方文档里 {@code CreateChatCompletionRequest.model} 和
     * {@code CreateCompletionRequest.model} 的 enum 都是 {@code deepseek-flash} /
     * {@code deepseek-v4-pro}。用户既然在设置页配好了聊天模型，直接拿来用即可。</p>
     *
     * <p>硬编码白名单反而有害：模型升级（如将来出现 {@code deepseek-v5}）时，
     * 白名单会把新模型误判成不合法、悄悄退回旧模型，用户只会觉得「补全好像变笨了」，
     * 却查不出原因。</p>
     */
    private static final String FALLBACK_MODEL = "deepseek-flash";

    /** 补全一般只需要 1~2 行，给多了模型会开始「创作」，反而干扰 */
    private static final int MAX_TOKENS = 128;

    /**
     * 超时必须短。补全是跟随输入的功能，用户等 3 秒等来一段灰字，
     * 那时候他已经自己打完了——宁可没有，也不要迟到。
     */
    private static final int TIMEOUT_MS = 3000;

    private final ObjectMapper objectMapper = new ObjectMapper();
    private final ProviderConfigService providerConfigService;

    /** key = prefix/suffix 的组合 hash，value = 补全文本（空串表示「问过了，没有」） */
    private final Map<Long, String> cache = new ConcurrentHashMap<>();

    private volatile HttpClient httpClient;

    public FimService(ProviderConfigService providerConfigService) {
        this.providerConfigService = providerConfigService;
    }

    /**
     * 请求一次补全。
     *
     * @param prefix   光标之前的文本（调用方负责裁剪到合理长度）
     * @param suffix   光标之后的文本（可以为空）
     * @param language 语言标识（目前只用于日志，DeepSeek FIM 不要求传）
     * @return 永不抛异常；未配置/失败时 {@code text} 为空串，{@code reason} 说明原因
     */
    public Completion complete(String prefix, String suffix, String language) {
        if (prefix == null || prefix.isEmpty()) {
            return Completion.empty();
        }

        ProviderConfig provider = resolveDeepSeekProvider();
        if (provider == null) {
            return Completion.disabled("未找到启用中的 DeepSeek 配置，请先在设置页配置 Provider");
        }
        String apiKey = provider.getApiKey();
        if (apiKey == null || apiKey.isBlank()) {
            return Completion.disabled("DeepSeek Provider 未填写 API Key");
        }

        long cacheKey = cacheKeyOf(prefix, suffix);
        String hit = cache.get(cacheKey);
        if (hit != null) {
            return Completion.of(hit, true);
        }

        try {
            String text = requestRemote(provider, apiKey.trim(), prefix,
                    suffix == null ? "" : suffix, language);
            if (cache.size() >= CACHE_LIMIT) {
                // 简单粗暴：整体清空。做 LRU 要维护访问序，这里不值得。
                cache.clear();
            }
            cache.put(cacheKey, text);
            return Completion.of(text, false);
        } catch (Exception e) {
            // 刻意用 debug 而不是 error：补全失败是常态（超时/限流），
            // 每个停顿打一条 error 日志会把日志淹掉。
            log.debug("FIM 补全失败：{}", e.getMessage());
            return Completion.failed(e.getMessage());
        }
    }

    /**
     * Provider 配置缓存。
     *
     * <p>补全可能每秒触发好几次（用户停顿、移动光标、切文件都会），
     * 每次都去查 {@code llm_provider} 表纯属浪费——这张表一天也改不了一次。
     * 30 秒的窗口足够让「刚在设置页改了 Key」最多等半分钟生效，
     * 又不会让数据库被补全请求打穿。</p>
     *
     * <p>{@code cachedProvider} 允许为 null：表示「查过了，没有可用的 DeepSeek 配置」。
     * 这个"没有"同样要缓存，否则未配置的用户会在每个按键上都触发一轮查库。</p>
     */
    private volatile ProviderConfig cachedProvider;
    private volatile long cachedProviderAt;

    private static final long PROVIDER_CACHE_MS = 30_000L;

    /**
     * 找一条可用的 DeepSeek 配置（带 30 秒缓存）。
     *
     * <p>分两步：先按 code 精确找 {@code deepseek}（绝大多数情况一次命中），
     * 没找到再扫全部启用项，用 requestTemplate / code 里是否含 {@code deepseek} 兜底
     * （用户可能把 provider 命名成 "DeepSeek 官方" 或 code 填成别的）。</p>
     */
    private ProviderConfig resolveDeepSeekProvider() {
        long now = System.currentTimeMillis();
        // cachedProviderAt > 0 表示「已经查过一次」，此时 null 也是一个有效结论
        if (cachedProviderAt > 0 && now - cachedProviderAt < PROVIDER_CACHE_MS) {
            return cachedProvider;
        }

        ProviderConfig found = lookupDeepSeekProvider();
        cachedProvider = found;
        cachedProviderAt = now;
        return found;
    }

    private ProviderConfig lookupDeepSeekProvider() {
        try {
            ProviderConfig byCode = providerConfigService.getByCode("deepseek");
            if (isUsable(byCode)) return byCode;

            List<ProviderConfig> all = providerConfigService.listEnabled();
            if (all == null) return null;
            for (ProviderConfig item : all) {
                if (!isUsable(item)) continue;
                String template = lower(item.getRequestTemplate());
                String code = lower(item.getCode());
                if (template.contains("deepseek") || code.contains("deepseek")) return item;
            }
            return null;
        } catch (Exception e) {
            // 表不存在 / 数据库不可用：补全直接不可用，但绝不能把异常抛到请求线程
            log.debug("读取 Provider 配置失败：{}", e.getMessage());
            return null;
        }
    }

    /**
     * 项目约定的「API Key 待配置」占位符。
     *
     * <p>见 {@code LLMWebClientManager.resolveApiKey} 和 {@code DeepSeekToolsApiClient}：
     * provider 没填 Key 时，库里存的可能是这个占位串而不是空值。只判 null/blank 会漏掉它，
     * 结果就是拿着一个假 Key 去发请求、拿到 401，而用户完全看不出是「没配」而不是「配错了」。</p>
     */
    private static final String PLACEHOLDER_API_KEY = "__MUST_CONFIGURE_API_KEY__";

    private static boolean isUsable(ProviderConfig config) {
        if (config == null) return false;
        // enabled 字段为 null 时按「启用」处理：老数据可能没写这一列
        if (config.getEnabled() != null && config.getEnabled() == 0) return false;
        String key = config.getApiKey();
        if (key == null || key.isBlank()) return false;
        return !PLACEHOLDER_API_KEY.equals(key.trim());
    }

    /** 真正的 HTTP 调用。返回补全文本，没有补全时返回空串。 */
    private String requestRemote(ProviderConfig provider, String apiKey,
                                 String prefix, String suffix, String language) throws Exception {
        String model = resolveModel(provider.getDefaultModel());
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("model", model);
        body.put("prompt", prefix);
        body.put("suffix", suffix);
        body.put("max_tokens", MAX_TOKENS);
        // 补全要的是「最可能的续写」，不是「有创意的续写」，温度必须压到 0
        body.put("temperature", 0.0);
        body.put("stream", false);

        String endpoint = fimBaseUrl(provider.getBaseUrl()) + "/completions";
        HttpRequest request = HttpRequest.newBuilder()
                .uri(URI.create(endpoint))
                .timeout(Duration.ofMillis(TIMEOUT_MS))
                .header("Content-Type", "application/json")
                .header("Authorization", "Bearer " + apiKey)
                .POST(HttpRequest.BodyPublishers.ofString(objectMapper.writeValueAsString(body)))
                .build();

        HttpResponse<String> response = client().send(request, HttpResponse.BodyHandlers.ofString());
        if (response.statusCode() != 200) {
            throw new IllegalStateException("HTTP " + response.statusCode() + " " + abbreviate(response.body()));
        }

        JsonNode root = objectMapper.readTree(response.body());
        JsonNode choices = root.path("choices");
        if (!choices.isArray() || choices.isEmpty()) {
            return "";
        }
        String text = choices.get(0).path("text").asText("");
        log.debug("FIM 补全成功 model={} language={} prefixLen={} textLen={}",
                model, language, prefix.length(), text.length());
        return text;
    }

    /**
     * 取模型名：直接用聊天配置里配好的那个。
     *
     * <p>只有配置为空时才退回 {@link #FALLBACK_MODEL}。不做任何"合法性判断"——
     * 判断错的成本（悄悄用错模型）远高于判断对的收益。</p>
     */
    private static String resolveModel(String chatDefaultModel) {
        if (chatDefaultModel == null || chatDefaultModel.isBlank()) {
            return FALLBACK_MODEL;
        }
        return chatDefaultModel.trim();
    }

    /**
     * 把聊天用的 base_url 改写成 FIM 端点前缀。
     *
     * <p>聊天配置里常见三种写法：{@code https://api.deepseek.com}、
     * {@code https://api.deepseek.com/v1}、{@code https://api.deepseek.com/v1/chat/completions}。
     * FIM 需要 {@code https://api.deepseek.com/beta}，所以统一做一次归一：
     * 砍掉 {@code /v1} 及其之后的一切，再补 {@code /beta}。</p>
     */
    static String fimBaseUrl(String chatBaseUrl) {
        String url = (chatBaseUrl == null || chatBaseUrl.isBlank())
                ? "https://api.deepseek.com"
                : chatBaseUrl.trim();
        while (url.endsWith("/")) {
            url = url.substring(0, url.length() - 1);
        }
        if (url.endsWith("/beta")) {
            return url;
        }
        int v1 = url.indexOf("/v1");
        if (v1 > 0) {
            url = url.substring(0, v1);
        }
        return url + "/beta";
    }

    private HttpClient client() {
        HttpClient local = httpClient;
        if (local == null) {
            synchronized (this) {
                local = httpClient;
                if (local == null) {
                    local = HttpClient.newBuilder()
                            .connectTimeout(Duration.ofMillis(Math.min(TIMEOUT_MS, 2000)))
                            .build();
                    httpClient = local;
                }
            }
        }
        return local;
    }

    private static String lower(String value) {
        return value == null ? "" : value.toLowerCase();
    }

    /**
     * 组合 prefix / suffix 生成缓存 key。
     *
     * <p><b>这里原先有个隐蔽 bug</b>：写成 {@code ((long) prefix.hashCode() << 32) ^ suffix.hashCode()}，
     * 看起来是把两个 32 位 hash 拼成 64 位，实际上——{@code suffix.hashCode()} 是 {@code int}，
     * 参与 {@code ^} 运算时会**符号扩展**：负数变成 {@code 0xFFFFFFFF_xxxxxxxx}，
     * 用 {@code 0xFFFFFFFF} 把高 32 位的 prefix hash 全部异或污染掉。
     * 结果是某些 prefix 组合会算出同一个 key，命中别人的补全。</p>
     *
     * <p>换成标准的 64 位滚动 hash（大素数种子 + 乘 31 累加），纯加法运算、没有位污染，
     * 碰撞率回到正常的 ~1/2^32 水平。</p>
     */
    private static long cacheKeyOf(String prefix, String suffix) {
        long h = 1125899906842597L;
        h = 31 * h + prefix.hashCode();
        h = 31 * h + (suffix == null ? 0 : suffix.hashCode());
        return h;
    }

    private static String abbreviate(String s) {
        if (s == null) return "";
        return s.length() > 200 ? s.substring(0, 200) + "…" : s;
    }

    /** 补全结果。不可变，直接由 Controller 序列化给前端。 */
    public static class Completion {
        private final String text;
        private final boolean cached;
        /** 非空表示这次没拿到补全，原因给前端用于提示（前端通常只记日志，不弹框） */
        private final String reason;

        private Completion(String text, boolean cached, String reason) {
            this.text = text;
            this.cached = cached;
            this.reason = reason;
        }

        public static Completion of(String text, boolean cached) {
            return new Completion(text == null ? "" : text, cached, null);
        }

        public static Completion empty() {
            return new Completion("", false, null);
        }

        public static Completion disabled(String reason) {
            return new Completion("", false, reason);
        }

        public static Completion failed(String reason) {
            return new Completion("", false, reason);
        }

        public String getText() { return text; }
        public boolean isCached() { return cached; }
        public String getReason() { return reason; }
    }
}
