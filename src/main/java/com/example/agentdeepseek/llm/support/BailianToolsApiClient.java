package com.example.agentdeepseek.llm.support;

import com.example.agentdeepseek.llm.model.entity.ProviderConfig;
import com.example.agentdeepseek.llm.profile.ProviderProfile;
import com.example.agentdeepseek.llm.profile.ProviderProfile.AdapterType;
import com.example.agentdeepseek.llm.profile.ProviderRegistry;
import com.example.agentdeepseek.util.ToolContext;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.reactive.function.client.WebClient;

import java.net.URI;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;

/**
 * 阿里云百炼「模型内置工具」客户端：联网搜索（{@code web_search}）与网页抓取（{@code web_extractor}）。
 *
 * <h3>与 {@link DeepSeekToolsApiClient} 的本质区别</h3>
 * <p>DeepSeek 官方是「给定 query 返回 JSON 结果列表」的独立 REST（{@code /v1/tools/search}）；</p>
 * <p>百炼的官方搜索/抓取是<b>模型内置工具</b>：没有独立 REST，而是通过 <b>Responses API</b>
 * （{@code POST {baseUrl}/responses}）在 {@code tools} 里声明
 * {@code {"type":"web_search"}} / {@code {"type":"web_extractor"}}，由模型在一次响应里调用。
 * 官方文档明确：<b>Token Plan 只有 Responses API 才会触发内置工具</b>
 * （Chat Completions 不会自动调用；按 Credits 抵扣）；按量付费同样支持 Responses 内置工具
 * （另有 Chat Completions 的 {@code enable_search} 对话级能力，见 {@link BailianClient}）。</p>
 *
 * <h3>解析口径（官方 Responses 输出结构）</h3>
 * <ul>
 *   <li>{@code output[].type == "message"} → {@code content[].type == "output_text"} 的 {@code text}：模型整合回答；</li>
 *   <li>{@code output[].type == "web_search_call"} → {@code action.sources[].url}：搜索来源 URL；</li>
 *   <li>{@code output[].type == "web_extractor_call"} → {@code output}：抓取到的网页正文。</li>
 * </ul>
 *
 * <h3>可用性（自动检测，无需用户配置）</h3>
 * <ol>
 *   <li>当前工具执行上下文（{@link ToolContext#getProviderCode()}）的 Provider 档案是<b>阿里百炼</b>
 *       （模板经 {@link ProviderRegistry#resolveFor} 解析，含 {@code bailian / qwen / dashscope / tongyi} 别名）；</li>
 *   <li>baseUrl 主机是百炼官方域名（{@code aliyuncs.com} 后缀：dashscope / maas / token-plan / coding）；</li>
 *   <li>已配置有效 API Key。</li>
 * </ol>
 *
 * <p>调用失败时抛异常，由 {@code SearchTool} / {@code WebFetchTool} 捕获后回退原有链路
 * （Bing / 百度 / Jina / 本地抓取），保证工具始终可用。</p>
 */
@Slf4j
@Component
public class BailianToolsApiClient {

    /** Provider 未配置 Key 时的占位符（与 LLMWebClientManager 保持一致） */
    private static final String MUST_CONFIGURE_PLACEHOLDER = "__MUST_CONFIGURE_API_KEY__";

    private static final Duration SEARCH_TIMEOUT = Duration.ofSeconds(90);
    private static final Duration FETCH_TIMEOUT = Duration.ofSeconds(120);

    private final LLMClientManager llmClientManager;
    private final LLMWebClientManager webClientManager;
    private final ObjectMapper objectMapper;

    public BailianToolsApiClient(LLMClientManager llmClientManager,
                                 LLMWebClientManager webClientManager,
                                 ObjectMapper objectMapper) {
        this.llmClientManager = llmClientManager;
        this.webClientManager = webClientManager;
        this.objectMapper = objectMapper;
    }

    // ==================== 可用性判断 ====================

    /**
     * 当前会话使用的 Provider 是否百炼（决定搜索/抓取是否走百炼内置工具）。
     */
    public boolean isAvailable() {
        return resolveConfig() != null;
    }

    /**
     * 解析当前工具上下文对应的百炼 Provider 配置（不满足条件返回 null）。
     */
    private ProviderConfig resolveConfig() {
        String code = ToolContext.getProviderCode();
        if (code == null || code.isBlank()) {
            return null;
        }
        ProviderConfig config = llmClientManager.getProviderConfig(code);
        if (config == null) {
            return null;
        }
        String baseUrl = (config.getBaseUrl() == null || config.getBaseUrl().isBlank())
                ? BailianClient.DEFAULT_BASE_URL : config.getBaseUrl().trim();
        String host;
        try {
            host = URI.create(baseUrl).getHost();
        } catch (Exception e) {
            log.debug("Provider [{}] baseUrl 无法解析，跳过百炼内置工具: {}", code, baseUrl);
            return null;
        }
        ProviderProfile profile = ProviderRegistry.resolveFor(config.getRequestTemplate(), code, baseUrl);
        if (profile == null || profile.getAdapterType() != AdapterType.BAILIAN) {
            return null;
        }
        // 只认百炼官方域名（dashscope / maas / token-plan / coding 都是 aliyuncs.com 后缀），
        // 第三方中转上 Responses 内置工具大概率不可用
        if (host == null || profile.getHostDetection() == null
                || !profile.getHostDetection().matchesHost(host)) {
            return null;
        }
        String apiKey = config.getApiKey();
        if (apiKey == null || apiKey.isBlank() || MUST_CONFIGURE_PLACEHOLDER.equals(apiKey)) {
            log.debug("Provider [{}] 是百炼域名但未配置 API Key，跳过内置工具", code);
            return null;
        }
        if (config.getDefaultModel() == null || config.getDefaultModel().isBlank()) {
            log.debug("Provider [{}] 未配置默认模型，无法调用百炼内置工具（Responses API 需要 model）", code);
            return null;
        }
        return config;
    }

    // ==================== 联网搜索 ====================

    /**
     * 调用百炼内置联网搜索（Responses API {@code web_search}）。
     *
     * @return 结果列表（模型整合回答 + 来源 URL）；未启用百炼 Provider 时返回 null
     * @throws RuntimeException 调用失败（由调用方回退原有搜索）
     */
    public List<SearchHit> search(String query, int count) {
        ProviderConfig config = resolveConfig();
        if (config == null) {
            return null;
        }
        ObjectNode body = objectMapper.createObjectNode();
        body.put("model", config.getDefaultModel());
        body.put("input", "请使用联网搜索工具检索下面的问题，用中文简洁总结要点，并保留你引用的来源链接：\n\n" + query);
        ArrayNode tools = body.putArray("tools");
        tools.addObject().put("type", "web_search");

        String json = post(config, body, SEARCH_TIMEOUT);
        List<SearchHit> hits = parseSearchResponse(json, count);
        log.info("百炼内置搜索完成: query=\"{}\", 结果数={}", query, hits.size());
        return hits;
    }

    /**
     * 解析 Responses API 的搜索响应（包级可见：便于单元测试覆盖）。
     *
     * <p>组装成 SearchHit 列表：第一条是「模型整合回答」（snippet 为回答正文，url 取首个来源），
     * 其后是 {@code web_search_call.action.sources} 里的来源 URL（去重、按序、受 count 截断）。</p>
     */
    List<SearchHit> parseSearchResponse(String json, int count) {
        try {
            JsonNode root = objectMapper.readTree(json);
            JsonNode output = root.path("output");
            StringBuilder answer = new StringBuilder();
            List<String> urls = new ArrayList<>();
            List<String> titles = new ArrayList<>();
            if (output.isArray()) {
                for (JsonNode item : output) {
                    String type = item.path("type").asText("");
                    if ("message".equals(type)) {
                        for (JsonNode content : item.path("content")) {
                            if ("output_text".equals(content.path("type").asText(""))) {
                                String text = content.path("text").asText("");
                                if (!text.isBlank()) {
                                    answer.append(text);
                                }
                            }
                        }
                    } else if ("web_search_call".equals(type)) {
                        JsonNode sources = item.path("action").path("sources");
                        if (sources.isArray()) {
                            for (JsonNode source : sources) {
                                String url = source.path("url").asText("");
                                if (!url.isBlank() && !urls.contains(url)) {
                                    urls.add(url);
                                    titles.add(source.path("title").asText(""));
                                }
                            }
                        }
                    }
                }
            }

            List<SearchHit> hits = new ArrayList<>();
            int limit = Math.max(1, count);
            String answerText = answer.toString().trim();
            if (!answerText.isBlank()) {
                hits.add(new SearchHit(
                        "阿里百炼联网搜索（模型整合）",
                        urls.isEmpty() ? "" : urls.get(0),
                        compact(answerText),
                        "阿里百炼",
                        ""));
            }
            for (int i = 0; i < urls.size() && hits.size() < limit; i++) {
                String url = urls.get(i);
                String title = titles.get(i);
                hits.add(new SearchHit(
                        title.isBlank() ? titleFromUrl(url) : title,
                        url,
                        "",
                        "阿里百炼",
                        ""));
            }
            return hits;
        } catch (Exception e) {
            throw new RuntimeException("解析百炼内置搜索响应失败: " + e.getMessage(), e);
        }
    }

    // ==================== 网页抓取 ====================

    /**
     * 调用百炼内置网页抓取（Responses API {@code web_extractor}）。
     *
     * <p>官方要求：启用 {@code web_extractor} 时<b>必须同时声明 {@code web_search}</b>，
     * 且必须 {@code enable_thinking: true}（否则返回
     * {@code The web_extractor tool must be executed with web_search tool.}）。</p>
     *
     * @return 抓取结果（标题 + Markdown 正文）；未启用百炼 Provider 时返回 null
     * @throws RuntimeException 调用失败（由调用方回退原有抓取）
     */
    public FetchResult fetch(String url) {
        ProviderConfig config = resolveConfig();
        if (config == null) {
            return null;
        }
        ObjectNode body = objectMapper.createObjectNode();
        body.put("model", config.getDefaultModel());
        body.put("input", "请访问并提取这个网页的正文内容（保留标题与主要信息）：" + url);
        ArrayNode tools = body.putArray("tools");
        tools.addObject().put("type", "web_search");
        tools.addObject().put("type", "web_extractor");
        // 官方：网页抓取必须开启思考模式
        body.put("enable_thinking", true);

        String json = post(config, body, FETCH_TIMEOUT);
        FetchResult result = parseFetchResponse(json);
        log.info("百炼内置抓取完成: url={}, 标题={}, 正文={} 字符",
                url, result.title().isBlank() ? "(无)" : result.title(), result.content().length());
        return result;
    }

    /**
     * 解析 Responses API 的抓取响应（包级可见：便于单元测试覆盖）。
     *
     * <p>优先取 {@code web_extractor_call.output}（抓取到的网页正文）；
     * 没有该输出项时退回 {@code message} 的 {@code output_text}。</p>
     */
    FetchResult parseFetchResponse(String json) {
        try {
            JsonNode root = objectMapper.readTree(json);
            JsonNode output = root.path("output");
            StringBuilder extracted = new StringBuilder();
            StringBuilder messageText = new StringBuilder();
            String title = "";
            if (output.isArray()) {
                for (JsonNode item : output) {
                    String type = item.path("type").asText("");
                    if ("web_extractor_call".equals(type)) {
                        String out = item.path("output").asText("");
                        if (!out.isBlank()) {
                            if (extracted.length() > 0) {
                                extracted.append("\n\n");
                            }
                            extracted.append(out);
                        }
                        if (title.isBlank()) {
                            title = item.path("goal").asText("");
                        }
                    } else if ("message".equals(type)) {
                        for (JsonNode content : item.path("content")) {
                            if ("output_text".equals(content.path("type").asText(""))) {
                                String text = content.path("text").asText("");
                                if (!text.isBlank()) {
                                    messageText.append(text);
                                }
                            }
                        }
                    }
                }
            }
            String content = extracted.length() > 0 ? extracted.toString() : messageText.toString();
            return new FetchResult(title, content.trim());
        } catch (Exception e) {
            throw new RuntimeException("解析百炼内置抓取响应失败: " + e.getMessage(), e);
        }
    }

    // ==================== 内部实现 ====================

    private String post(ProviderConfig config, ObjectNode body, Duration timeout) {
        String endpoint = BailianClient.resolveResponsesEndpoint(config.getBaseUrl());
        try {
            WebClient client = webClientManager.getOrCreate(config);
            String response = client.post()
                    .uri(endpoint)
                    .contentType(MediaType.APPLICATION_JSON)
                    .bodyValue(body.toString())
                    .retrieve()
                    .bodyToMono(String.class)
                    .block(timeout);
            if (response == null || response.isBlank()) {
                throw new RuntimeException("百炼内置工具接口返回空响应");
            }
            return response;
        } catch (Exception e) {
            throw new RuntimeException("调用百炼内置工具接口失败(" + endpoint + "): " + e.getMessage(), e);
        }
    }

    /** 模型整合回答可能很长：压成单行并截到合理长度，避免占满检索结果区 */
    private static String compact(String text) {
        String oneLine = text.replaceAll("\\s+", " ").trim();
        return oneLine.length() > 1200 ? oneLine.substring(0, 1200) + "…" : oneLine;
    }

    /** 来源 URL → 可读标题（无 title 字段时的兜底） */
    private static String titleFromUrl(String url) {
        try {
            URI uri = URI.create(url);
            String host = uri.getHost() == null ? "" : uri.getHost();
            String path = uri.getPath() == null ? "" : uri.getPath();
            String last = path;
            int slash = last.lastIndexOf('/');
            if (slash >= 0) {
                last = last.substring(slash + 1);
            }
            if (!last.isBlank()) {
                return last + " - " + host;
            }
            return host.isBlank() ? url : host;
        } catch (Exception e) {
            return url;
        }
    }

    // ==================== 数据结构 ====================

    /** 百炼内置搜索结果单条 */
    public record SearchHit(String title, String url, String snippet, String siteName, String publishedAt) {
        /** 供 SearchTool 统一格式化使用的摘要（无摘要时返回空串） */
        public String bestDescription() {
            return snippet == null ? "" : snippet;
        }
    }

    /** 百炼内置抓取结果 */
    public record FetchResult(String title, String content) {
    }
}
