package com.example.agentdeepseek.llm.service.impl;

import com.example.agentdeepseek.llm.service.ModelListService;
import com.example.agentdeepseek.llm.profile.ProviderProfile;
import com.example.agentdeepseek.llm.profile.ProviderRegistry;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpHeaders;
import org.springframework.stereotype.Service;
import org.springframework.web.reactive.function.client.WebClient;
import org.springframework.web.reactive.function.client.WebClientResponseException;

import java.net.URI;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import com.example.agentdeepseek.llm.support.AnthropicClient;

/**
 * 在线拉取模型列表。
 *
 * <h3>为什么需要它</h3>
 * <p>模型列表一直靠用户手写 JSON（{@code ["model-a","model-b"]}），写错一个字符要等到发消息才暴露。
 * 大多数平台其实提供了「列出模型」的接口，这里把它们归一成一个 {@code List<String>}。</p>
 *
 * <h3>三类协议（与 {@link ProviderProfile.ModelListProvider} 一一对应）</h3>
 * <ul>
 *   <li><b>OpenAI 风格</b>：{@code GET {baseUrl}/models} → {@code {data:[{id}]}}。覆盖 OpenAI 官方、
 *       DeepSeek、Mistral、千问兼容层、以及绝大多数中转站；</li>
 *   <li><b>Anthropic</b>：{@code GET {baseUrl}/v1/models}，必须带 {@code anthropic-version} 头；</li>
 *   <li><b>Ollama</b>：{@code GET {baseUrl}/api/tags} → {@code {models:[{name}]}}，本地无需认证。</li>
 * </ul>
 *
 * <h3>三个刻意的设计选择</h3>
 * <ol>
 *   <li><b>不复用 {@code LLMWebClientManager.getOrCreate}</b>：那个缓存按 provider code 存 WebClient，
 *       试拉用的可能是「表单里还没保存的 baseUrl / apiKey」，写进缓存会污染后续对话请求。
 *       这里每次自己建临时 WebClient。</li>
 *   <li><b>端点靠探测而不是拼死</b>：同为 OpenAI 风格，OpenAI 官方是 {@code /v1/models}，
 *       DeepSeek 官方是 {@code /models}，千问是 {@code /compatible-mode/v1/models}。
 *       所以 baseUrl 没带版本段时，先试 {@code /models} 再试 {@code /v1/models}，以实际响应为准。</li>
 *   <li><b>404 才换下一个路径，401/超时立即失败</b>：路径不存在值得换一条试；
 *       认证失败再试也是 401，只会把用户多等 10 秒。</li>
 * </ol>
 */
@Slf4j
@Service
public class ModelListServiceImpl implements ModelListService {

    /**
     * 单条候选路径的探测超时。
     *
     * <p>取 8 秒而不是 10 秒：OpenAI 风格最多要试两条路径（{@code /models} 再 {@code /v1/models}），
     * 前端默认请求超时是 15 秒 —— 两条各 10 秒会顶到 20 秒，用户看到的是「请求超时」，
     * 而不是后端算出来的「认证失败」等具体原因。</p>
     */
    private static final Duration PROBE_TIMEOUT = Duration.ofSeconds(8);

    private static final String MODELS_PATH = "/models";
    private static final String V1_MODELS_PATH = "/v1/models";
    private static final String OLLAMA_TAGS_PATH = "/api/tags";

    /**
     * 用户可能把「完整的对话端点」直接粘进 baseUrl（复制文档示例时很常见），
     * 这些后缀在探测前必须剥掉，否则会拼成 {@code .../chat/completions/models}。
     */
    private static final List<String> CHAT_ENDPOINT_SUFFIXES =
            List.of("/chat/completions", "/messages", "/responses");

    private final ObjectMapper objectMapper;

    public ModelListServiceImpl(ObjectMapper objectMapper) {
        this.objectMapper = objectMapper;
    }

    /**
     * 拉取模型列表。
     *
     * @param template 请求模板（可为空，此时按 code / baseUrl 兜底识别）
     * @param code     Provider 编码（可为空）
     * @param baseUrl  Base URL（可以是表单里尚未保存的值）
     * @param apiKey   API Key（同上；为空时只发协议必需头，不发认证头）
     * @return 模型 ID 列表（去重、保留服务端顺序）
     * @throws IllegalArgumentException 平台不支持 / 认证失败 / 端点不存在 / 超时（文案可直接展示给用户）
     */
    public List<String> fetch(String template, String code, String baseUrl, String apiKey) {
        if (baseUrl == null || baseUrl.isBlank()) {
            throw new IllegalArgumentException("请先填写 Base URL，再拉取模型列表");
        }
        ProviderProfile profile = ProviderRegistry.resolveFor(template, code, baseUrl);
        ProviderProfile.ModelListProvider kind = (profile == null || profile.getModelList() == null
                || profile.getModelList().getProvider() == null)
                ? ProviderProfile.ModelListProvider.NONE
                : profile.getModelList().getProvider();

        String platformName = profile == null
                ? (template == null || template.isBlank() ? code : template)
                : profile.getDisplay() != null && profile.getDisplay().getLabel() != null
                    ? profile.getDisplay().getLabel()
                    : profile.getTemplate();

        if (kind == ProviderProfile.ModelListProvider.NONE) {
            throw new IllegalArgumentException("「" + platformName
                    + "」没有公开的模型列表接口，请手动填写模型名");
        }

        String base = stripChatEndpoint(baseUrl);
        String customPath = profile.getModelList().getPath();

        return switch (kind) {
            case OPENAI_STYLE -> {
                List<String> paths = resolvePaths(base, customPath, MODELS_PATH);
                yield fetchByPaths(base, profile, apiKey, paths, false);
            }
            case ANTHROPIC_STYLE -> {
                List<String> paths = resolvePaths(base, customPath, V1_MODELS_PATH);
                yield fetchByPaths(base, profile, apiKey, paths, false);
            }
            case OLLAMA_TAGS -> {
                String tagsBase = ollamaBase(base);
                List<String> paths = resolvePaths(tagsBase, customPath, OLLAMA_TAGS_PATH);
                yield fetchByPaths(tagsBase, profile, apiKey, paths, true);
            }
            case NONE -> throw new IllegalArgumentException("「" + platformName
                    + "」没有公开的模型列表接口，请手动填写模型名");
        };
    }

    // ==================== 端点推导 ====================

    /**
     * 候选路径。
     *
     * <p>baseUrl 已带版本段（{@code /v1}、{@code /compatible-mode/v1} 等）时只试一条；
     * 没带版本段时按「先短后长」依次试 —— DeepSeek 官方接口在 {@code /models}，
     * OpenAI 官方在 {@code /v1/models}，两者只能靠实际响应区分。</p>
     */
    private static List<String> resolvePaths(String base, String customPath, String defaultPath) {
        if (customPath != null && !customPath.isBlank()) {
            String path = customPath.startsWith("/") ? customPath : "/" + customPath;
            return List.of(path);
        }
        /*
          ⚠️ 2026-12-10 修复（自查发现的 P0）：原实现只在「OpenAI 风格的两种路径」之间猜，
          Ollama 传进来的 /api/tags 从未被使用 —— 它永远返回 [/models, /v1/models]，
          结果是所有本地 Ollama 都提示「该地址没有模型列表接口」。
          判定改为：defaultPath 不是 OpenAI 那两个之一 → 路径固定，不参与版本段猜测。
         */
        if (!MODELS_PATH.equals(defaultPath) && !V1_MODELS_PATH.equals(defaultPath)) {
            return List.of(defaultPath);
        }
        if (base.matches(".*/v\\d+$")) {
            // 已含版本段：直接拼在它后面
            return List.of(MODELS_PATH);
        }
        if (V1_MODELS_PATH.equals(defaultPath)) {
            // Anthropic 的版本段是协议硬要求，不做"先短后长"的猜测
            return List.of(defaultPath);
        }
        return List.of(MODELS_PATH, V1_MODELS_PATH);
    }

    /** 剥掉尾部斜杠与「完整对话端点」后缀 */
    private static String stripChatEndpoint(String baseUrl) {
        String base = baseUrl.trim();
        // 先切掉明显的路径尾巴，再统一去尾斜杠，顺序反了会留下 "/chat/completions"
        for (String suffix : CHAT_ENDPOINT_SUFFIXES) {
            if (base.toLowerCase(Locale.ROOT).endsWith(suffix)) {
                base = base.substring(0, base.length() - suffix.length());
                break;
            }
        }
        return trimTrailingSlash(base);
    }

    /** Ollama 的 baseUrl 有些用户会填成 {@code .../api}，拼 tags 前要剥掉，避免 {@code /api/api/tags} */
    private static String ollamaBase(String base) {
        String trimmed = trimTrailingSlash(base);
        if (trimmed.toLowerCase(Locale.ROOT).endsWith("/api")) {
            return trimTrailingSlash(trimmed.substring(0, trimmed.length() - "/api".length()));
        }
        return trimmed;
    }

    private static String trimTrailingSlash(String value) {
        String out = value;
        while (out.endsWith("/")) {
            out = out.substring(0, out.length() - 1);
        }
        return out;
    }

    // ==================== 请求与解析 ====================

    /**
     * 按候选路径逐个尝试。
     *
     * <p>只有「路径不存在」（404/405）才继续试下一个；401/403/超时/解析失败一律立即抛出 ——
     * 认证失败再换路径也还是失败，多试只是让用户白等。</p>
     */
    private List<String> fetchByPaths(String base, ProviderProfile profile, String apiKey,
                                      List<String> paths, boolean ollamaStyle) {
        IllegalArgumentException emptyResult = null;
        WebClient client = WebClient.builder().build();
        HttpHeaders headers = buildHeaders(profile, apiKey);

        for (String path : paths) {
            String url = base + path;
            String body;
            try {
                body = client.get()
                        .uri(URI.create(url))
                        .headers(h -> h.addAll(headers))
                        .retrieve()
                        .bodyToMono(String.class)
                        .block(PROBE_TIMEOUT);
            } catch (WebClientResponseException e) {
                int status = e.getStatusCode().value();
                if (status == 404 || status == 405) {
                    log.debug("模型列表探测: {} 不存在（HTTP {}），尝试下一个候选路径", url, status);
                    continue;
                }
                throw toUserFacingException(profile, status, url);
            } catch (Exception e) {
                throw new IllegalArgumentException("拉取模型列表失败（" + url + "）："
                        + (e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage()));
            }

            List<String> models = ollamaStyle ? parseOllama(body) : parseOpenAiStyle(body);
            if (!models.isEmpty()) {
                log.info("模型列表拉取成功: url={}, count={}", url, models.size());
                return models;
            }
            emptyResult = new IllegalArgumentException("接口返回成功，但没有解析到任何模型（" + url
                    + "）。请确认该地址返回的是模型清单，而不是一个静态页或错误提示");
        }

        if (emptyResult != null) {
            throw emptyResult;
        }
        throw new IllegalArgumentException("该地址下没有找到模型列表接口（已试过 " + String.join(" / ", paths)
                + "）。请确认 Base URL 是否正确；若平台不提供该接口，请手动填写模型名");
    }

    /** 认证头 + 协议必需头（Anthropic 的 anthropic-version） */
    private HttpHeaders buildHeaders(ProviderProfile profile, String apiKey) {
        HttpHeaders headers = new HttpHeaders();
        ProviderProfile.AuthSpec auth = profile == null ? null : profile.getAuth();
        if (auth != null && apiKey != null && !apiKey.isBlank()) {
            // headerPrefix 为 null 表示「发裸 key」（ollama / custom），不是「不发送」
            String value = auth.getHeaderPrefix() == null ? apiKey : auth.getHeaderPrefix() + apiKey;
            headers.set(auth.getHeaderName(), value);
        }
        if (isAnthropic(profile)) {
            headers.set("anthropic-version", AnthropicClient.API_VERSION);
        }
        return headers;
    }

    private static boolean isAnthropic(ProviderProfile profile) {
        return profile != null
                && ProviderProfile.AdapterType.ANTHROPIC == profile.getAdapterType();
    }

    private static IllegalArgumentException toUserFacingException(ProviderProfile profile, int status, String url) {
        if (status == 401 || status == 403) {
            return new IllegalArgumentException("认证失败（HTTP " + status + "），请检查 API Key 是否有效、"
                    + "以及它是否属于这个 Base URL 对应的平台");
        }
        return new IllegalArgumentException("拉取模型列表失败（" + url + "）：HTTP " + status);
    }

    /** OpenAI / Anthropic 同构：{@code {data:[{id}]}} */
    private List<String> parseOpenAiStyle(String body) {
        List<String> out = new ArrayList<>();
        if (body == null || body.isBlank()) {
            return out;
        }
        try {
            JsonNode root = objectMapper.readTree(body);
            JsonNode data = root.path("data");
            if (data.isArray()) {
                for (JsonNode node : data) {
                    String id = node.path("id").asText("");
                    if (!id.isBlank()) {
                        out.add(id);
                    }
                }
            }
        } catch (Exception e) {
            // 不是 JSON / 结构不符：交给上层按「没解析到模型」统一提示，这里不抛
            log.debug("模型列表响应解析失败: {}", e.getMessage());
        }
        return dedupe(out);
    }

    /** Ollama：{@code {models:[{name}]}} */
    private List<String> parseOllama(String body) {
        List<String> out = new ArrayList<>();
        if (body == null || body.isBlank()) {
            return out;
        }
        try {
            JsonNode root = objectMapper.readTree(body);
            JsonNode models = root.path("models");
            if (models.isArray()) {
                for (JsonNode node : models) {
                    String name = node.path("name").asText("");
                    if (name.isBlank()) {
                        name = node.path("model").asText("");
                    }
                    if (!name.isBlank()) {
                        out.add(name);
                    }
                }
            }
        } catch (Exception e) {
            log.debug("Ollama 模型列表响应解析失败: {}", e.getMessage());
        }
        return dedupe(out);
    }

    /** 去重但保留服务端顺序（新模型排在前面是平台的表达，不要拿字母序覆盖它） */
    private static List<String> dedupe(List<String> models) {
        return new ArrayList<>(new LinkedHashSet<>(models));
    }
}