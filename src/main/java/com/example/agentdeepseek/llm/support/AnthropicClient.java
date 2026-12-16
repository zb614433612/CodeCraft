package com.example.agentdeepseek.llm.support;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.MediaType;
import org.springframework.web.reactive.function.client.WebClient;
import reactor.core.publisher.Flux;

import java.net.URI;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Anthropic Messages 协议的「公共契约」适配器。
 *
 * <p><b>设计目标</b>：任何符合 Anthropic Messages 规范的服务（Anthropic 官方、GLM / DeepSeek / MiniMax
 * 等提供的 {@code /anthropic} 兼容端点、各类 Claude 中转站）都能直接用本适配器接入，
 * 只需配置 baseUrl + apiKey + 模型名。</p>
 *
 * <h3>适用范围（选型指引）</h3>
 * <ul>
 *   <li><b>适用</b>：任意 Anthropic Messages 兼容服务——Anthropic 官方、Claude 中转站、
 *       GLM / DeepSeek / MiniMax 的 {@code /anthropic} 兼容层</li>
 *   <li><b>不适用</b>：OpenAI Chat Completions 协议的服务（用 {@code openai} 公共契约或 {@code gpt} 官方专精）</li>
 *   <li><b>专属能力</b>：OpenAI→Anthropic 的<b>工具与图片块协议转换</b>（{@code image_url → image/source}）、
 *       system 顶层提取、{@code thinking} 仅在开启时下发、{@code max_tokens} 支持 {@code extraConfig.maxTokens} 覆盖</li>
 * </ul>
 *
 * <h3>与 OpenAI 协议的关键差异</h3>
 * <table>
 *   <tr><th>特性</th><th>OpenAI</th><th>Anthropic</th></tr>
 *   <tr><td>端点</td><td>/v1/chat/completions</td><td>/v1/messages</td></tr>
 *   <tr><td>认证头</td><td>Authorization: Bearer</td><td>x-api-key + anthropic-version</td></tr>
 *   <tr><td>system 消息</td><td>messages[0].role=system</td><td>顶层 system 字段</td></tr>
 *   <tr><td>图片块</td><td>{"type":"image_url","image_url":{"url"}}</td><td>{"type":"image","source":{"type":"base64|url"}}</td></tr>
 *   <tr><td>工具格式</td><td>{type,function:{name,description,parameters}}</td><td>{name,description,input_schema}</td></tr>
 *   <tr><td>SSE</td><td>choices[].delta</td><td>content_block_delta / thinking_delta</td></tr>
 * </table>
 *
 * <h3>通用化处理</h3>
 * <ul>
 *   <li><b>端点自适应</b>：{@code https://host} → {@code /v1/messages}；
 *       {@code https://host/anthropic}（GLM / MiniMax / DeepSeek 兼容层）→ {@code /anthropic/v1/messages}；
 *       已写全 {@code /messages} → 原样使用（绝对 URL）</li>
 *   <li><b>图片块协议转换</b>：把内部统一使用的 OpenAI 风格 {@code image_url} 块转换为 Anthropic 的
 *       {@code image/source} 块（data URL → base64，http(s) → url），使 Anthropic 兼容服务同样具备识图能力</li>
 *   <li><b>thinking 只在开启时下发</b>：{@code non-thinking} 时不发送 thinking 字段（很多兼容层不认识该字段会 400）</li>
 *   <li><b>max_tokens 可配置</b>：默认 8192，可用扩展配置 {@code maxTokens} 覆盖（各兼容服务上限不一）；
 *       思考模式自动放宽到「预算 + 8192」，满足 {@code max_tokens > budget_tokens} 的硬性要求</li>
 * </ul>
 */
@Slf4j
public class AnthropicClient extends AbstractLLMClient {

    private static final String MESSAGES_SUFFIX = "/messages";
    /**
     * Anthropic 协议版本头。
     *
     * <p>可见性从 {@code private} 提升为 {@code public}（2026-12-10）：模型列表拉取
     * （{@code ModelListService}）走的是 {@code GET /v1/models}，同样必须带这个头。
     * 再写一份常量会让「协议版本」出现两个真相源，升级时必然漏改一处。</p>
     */
    public static final String API_VERSION = "2023-06-01";
    private static final String DEFAULT_BASE_URL = "https://api.anthropic.com";

    /** 默认输出上限（普通模式） */
    private static final int DEFAULT_MAX_TOKENS = 8192;

    /** 思考预算（extended thinking budget_tokens）—— high 档（等价历史默认值） */
    private static final int THINKING_BUDGET_TOKENS = 8000;

    /** 思考预算：low 档（浅思考，适合读文件/改文案/跑命令） */
    private static final int THINKING_BUDGET_LOW = 2048;

    /** 思考预算：max 档（疑难根因/协议设计/多方案权衡） */
    private static final int THINKING_BUDGET_MAX = 16384;

    /** 思考模式下在预算之外额外预留的回复空间 */
    private static final int THINKING_EXTRA_TOKENS = 8192;

    private final String chatEndpoint;

    /** 普通模式输出上限（可由扩展配置 maxTokens 覆盖） */
    private final int maxTokens;

    public AnthropicClient(WebClient webClient, ObjectMapper objectMapper, String providerCode,
                           String baseUrl, Integer configuredMaxTokens) {
        super(webClient, objectMapper, providerCode);
        this.chatEndpoint = resolveChatEndpoint(baseUrl);
        this.maxTokens = (configuredMaxTokens != null && configuredMaxTokens > 0)
                ? configuredMaxTokens : DEFAULT_MAX_TOKENS;
        log.info("Anthropic 兼容客户端初始化: provider={}, endpoint={}, maxTokens={}",
                providerCode, chatEndpoint, maxTokens);
    }

    @Override
    public String getChatEndpoint() {
        return chatEndpoint;
    }

    /**
     * Anthropic 的用量不在单个 {@code usage} 对象里，而是<b>拆成两处</b>：
     * <ul>
     *   <li>{@code message_start} 事件：{@code message.usage} 给出
     *       {@code input_tokens} / {@code cache_read_input_tokens} / {@code cache_creation_input_tokens}
     *       （只在这里出现，收尾帧拿不到）</li>
     *   <li>{@code message_delta} 事件：{@code usage.output_tokens} 的最终累计值</li>
     * </ul>
     * 因此解析必须跨帧合并，不能只看最后一帧。
     */
    @Override
    public String getUsageProtocol() {
        return "anthropic";
    }

    /**
     * Anthropic Messages 协议<b>要求</b>必须携带 {@code anthropic-version}，缺失直接 400。
     * <p>主对话链路与工具循环用 {@code webClient.post()} 直连发送、不经过
     * {@link #streamChat}，因此该头必须由适配器声明、发送点统一挂载。</p>
     */
    @Override
    public Map<String, String> getRequestHeaders() {
        return Map.of("anthropic-version", API_VERSION);
    }

    // ==================== 端点解析（公共契约核心） ====================

    /**
     * 解析 Messages 完整端点（绝对 URL）。
     *
     * <ul>
     *   <li>{@code https://api.anthropic.com} → {@code .../v1/messages}</li>
     *   <li>{@code https://api.anthropic.com/v1} → {@code .../v1/messages}</li>
     *   <li>{@code https://api.deepseek.com/anthropic} → {@code .../anthropic/v1/messages}</li>
     *   <li>已含 {@code /messages} → 原样使用</li>
     * </ul>
     *
     * <p>包级可见：便于单元测试覆盖各类兼容层写法。</p>
     */
    static String resolveChatEndpoint(String baseUrl) {
        String base = (baseUrl == null || baseUrl.isBlank()) ? DEFAULT_BASE_URL : baseUrl.trim();
        base = base.replaceAll("/+$", "");
        if (base.endsWith(MESSAGES_SUFFIX)) {
            return base;
        }
        // 已带版本段（/v1）→ 直接拼端点
        if (base.matches(".*/v\\d+$")) {
            return base + MESSAGES_SUFFIX;
        }
        // 兼容层前缀（/anthropic 等）或裸域名 → 统一补 /v1/messages
        return base + "/v1" + MESSAGES_SUFFIX;
    }

    /** baseUrl 是否指向 Anthropic 官方域名 */
    static boolean isOfficialHost(String baseUrl) {
        if (baseUrl == null || baseUrl.isBlank()) {
            return true;
        }
        try {
            String host = URI.create(baseUrl.trim()).getHost();
            return host != null && "api.anthropic.com".equalsIgnoreCase(host);
        } catch (Exception e) {
            return false;
        }
    }

    // ==================== 请求体构建 ====================

    @Override
    protected Map<String, Object> buildThinkingParams(String thinkingMode) {
        // Anthropic 的 thinking 放在顶层，由 customizeRequest 统一处理
        return Collections.emptyMap();
    }

    @Override
    protected void customizeRequest(Map<String, Object> request,
                                     List<Map<String, Object>> messages,
                                     String model,
                                     Double temperature,
                                     String thinkingMode,
                                     boolean stream,
                                     List<Map<String, Object>> tools) {
        // 统一档位归一化：none / low / medium / high / max / ""(auto)
        String canonical = AbstractLLMClient.normalizeThinkingMode(thinkingMode);
        // Anthropic 历史行为：未指定时默认关闭思考（避免兼容层不认 thinking 字段而 400）
        if (EFFORT_AUTO.equals(canonical)) {
            canonical = EFFORT_NONE;
        }
        boolean thinkingEnabled = !EFFORT_NONE.equals(canonical);
        // Anthropic 没有"档位"概念，用 budget_tokens 表达思考深度
        //   low  → 2048（浅思考）
        //   medium / high → 8000（历史默认值，保持既有行为不变）
        //   max  → 16384（最深）
        int thinkingBudget = switch (canonical) {
            case EFFORT_LOW -> THINKING_BUDGET_LOW;
            case EFFORT_MAX -> THINKING_BUDGET_MAX;
            default -> THINKING_BUDGET_TOKENS;
        };

        // ===== 1. max_tokens 必填；思考模式下必须严格大于 budget_tokens =====
        if (thinkingEnabled) {
            int thinkingMaxTokens = Math.max(maxTokens, thinkingBudget + THINKING_EXTRA_TOKENS);
            request.put("max_tokens", thinkingMaxTokens);
        } else {
            request.put("max_tokens", maxTokens);
        }

        // ===== 2. 提取 system 消息到顶层（Anthropic 不允许 messages 里出现 system 角色）=====
        List<Map<String, Object>> conversationMessages = new ArrayList<>();
        List<String> systemContents = new ArrayList<>();

        for (Map<String, Object> msg : messages) {
            String role = (String) msg.get("role");
            if ("system".equals(role)) {
                Object content = msg.get("content");
                if (content instanceof String s) {
                    systemContents.add(s);
                } else if (content instanceof List<?> list) {
                    for (Object item : list) {
                        if (item instanceof Map<?, ?> itemMap) {
                            Object text = itemMap.get("text");
                            if (text instanceof String s) {
                                systemContents.add(s);
                            }
                        }
                    }
                }
            } else {
                conversationMessages.add(msg);
            }
        }

        // ===== 3. 图片块协议转换（OpenAI image_url → Anthropic image/source）=====
        convertImageBlocks(conversationMessages);

        // ===== 3.5 工具调用历史转换（OpenAI tool_calls/tool → Anthropic tool_use/tool_result）=====
        convertToolMessages(conversationMessages);

        if (!systemContents.isEmpty()) {
            request.put("system", systemContents.size() == 1
                    ? systemContents.get(0) : systemContents);
        }
        request.put("messages", conversationMessages);

        // ===== 4. thinking 参数：仅在开启时下发（兼容层不认识该字段会 400）=====
        if (thinkingEnabled) {
            Map<String, Object> thinking = new HashMap<>();
            thinking.put("type", "enabled");
            thinking.put("budget_tokens", thinkingBudget);
            request.put("thinking", thinking);
            // Anthropic 规定：开启 extended thinking 时 temperature 必须为 1
            request.remove("temperature");
        } else {
            request.remove("thinking");
        }

        // ===== 5. 工具格式转换：OpenAI → Anthropic =====
        if (tools != null && !tools.isEmpty()) {
            request.put("tools", prepareTools(tools));
            // tool_choice 在部分兼容层不被支持，交由服务端默认（auto）
            request.remove("tool_choice");
        }
    }

    /**
     * 把 OpenAI 风格的工具定义转成 Anthropic 的 {@code {name, description, input_schema}} 形态。
     *
     * <p><b>为何单独提成公开方法</b>：工具循环中途刷新工具集时，请求体里的 {@code tools}
     * 已经不再经过 {@code buildRequestBody}（那里已经跑完一轮），只替换那一字段就需要
     * 同一份转换。两处各写一份必然漂移，所以统一调这里——{@code customizeRequest} 也改成了调它。</p>
     *
     * <p>不是 Anthropic 协议的 Provider 不需要这个方法（基类默认原样返回）。</p>
     */
    @Override
    public List<Map<String, Object>> prepareTools(List<Map<String, Object>> tools) {
        if (tools == null || tools.isEmpty()) {
            return tools;
        }
        List<Map<String, Object>> anthropicTools = new ArrayList<>();
        for (Map<String, Object> openaiTool : tools) {
            Object fnObj = openaiTool.get("function");
            if (fnObj instanceof Map<?, ?> fnMap) {
                Map<String, Object> anthropicTool = new LinkedHashMap<>();
                anthropicTool.put("name", fnMap.get("name"));
                Object description = fnMap.get("description");
                anthropicTool.put("description", description == null ? "" : description);
                Object parameters = fnMap.get("parameters");
                anthropicTool.put("input_schema", parameters != null ? parameters
                        : Map.of("type", "object", "properties", Map.of()));
                anthropicTools.add(anthropicTool);
            }
        }
        return anthropicTools;
    }

    /**
     * 把 OpenAI 风格的工具调用历史转成 Anthropic 消息块（2026-12-08）。
     *
     * <p><b>为什么必须转</b>：Anthropic 的 assistant 工具调用是 content 数组里的
     * {@code tool_use} 块，工具结果是「紧接着的一条 user 消息」里的 {@code tool_result} 块，
     * 且必须放在文本之前。不转换时表现为「第一轮能聊天，一调工具就断」——
     * 因为 {@code choices[].message.tool_calls} 这个路径在 Anthropic 响应里根本不存在。</p>
     *
     * <p><b>为什么不回传 thinking 块</b>：Anthropic 的 thinking 块需要 signature，
     * 而本项目历史里只有 reasoning_content 文本、拿不到签名；凭空造一个无签名的 thinking
     * 块风险更高（可能直接被拒）。DeepSeek 文档说可依 tool_use id 恢复遗漏的思考内容，
     * 恢复不了会返回 400——那种情况由上层降级重试（关闭思考）处理。</p>
     */
    @SuppressWarnings("unchecked")
    private void convertToolMessages(List<Map<String, Object>> messages) {
        if (messages == null || messages.isEmpty()) {
            return;
        }
        List<Map<String, Object>> converted = new ArrayList<>(messages.size());
        List<Map<String, Object>> pendingToolResults = new ArrayList<>();

        for (Map<String, Object> msg : messages) {
            String role = String.valueOf(msg.get("role"));

            if ("tool".equals(role)) {
                Map<String, Object> block = new LinkedHashMap<>();
                block.put("type", "tool_result");
                block.put("tool_use_id", msg.get("tool_call_id"));
                Object content = msg.get("content");
                block.put("content", content == null ? "" : String.valueOf(content));
                pendingToolResults.add(block);
                continue;
            }

            // 遇到非 tool 消息前，先把挂起的 tool_result 落成一条 user 消息
            flushToolResults(converted, pendingToolResults);

            if ("assistant".equals(role) && msg.get("tool_calls") != null) {
                converted.add(convertAssistantToolCalls(msg));
                continue;
            }
            converted.add(msg);
        }
        flushToolResults(converted, pendingToolResults);

        messages.clear();
        messages.addAll(converted);
    }

    /** assistant(tool_calls) → assistant(content: [text?, tool_use...]) */
    @SuppressWarnings("unchecked")
    private Map<String, Object> convertAssistantToolCalls(Map<String, Object> msg) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("role", "assistant");
        List<Map<String, Object>> blocks = new ArrayList<>();

        Object content = msg.get("content");
        if (content instanceof String s && !s.isBlank()) {
            Map<String, Object> textBlock = new LinkedHashMap<>();
            textBlock.put("type", "text");
            textBlock.put("text", s);
            blocks.add(textBlock);
        }

        Object toolCalls = msg.get("tool_calls");
        if (toolCalls instanceof List<?> list) {
            for (Object item : list) {
                if (!(item instanceof Map<?, ?> call)) continue;
                Object fnObj = call.get("function");
                Map<?, ?> fn = fnObj instanceof Map<?, ?> f ? f : Map.of();
                Map<String, Object> use = new LinkedHashMap<>();
                use.put("type", "tool_use");
                use.put("id", call.get("id"));
                use.put("name", fn.get("name") == null ? "" : String.valueOf(fn.get("name")));
                use.put("input", parseToolArguments(fn.get("arguments")));
                blocks.add(use);
            }
        }

        out.put("content", blocks);
        return out;
    }

    /** arguments 字符串 → Anthropic 要求的对象（解析失败给空对象，不让整轮请求 400） */
    private Object parseToolArguments(Object arguments) {
        if (arguments instanceof Map<?, ?> map) {
            return map;
        }
        if (arguments instanceof String text && !text.isBlank()) {
            try {
                return objectMapper.readTree(text);
            } catch (Exception e) {
                log.warn("Anthropic 工具参数解析失败，按空对象发送: {}", e.getMessage());
            }
        }
        return Map.of();
    }

    /** 连续 tool 消息合并成一条 user（Anthropic 要求所有 tool_result 在同一条消息且排在文本前） */
    private static void flushToolResults(List<Map<String, Object>> out, List<Map<String, Object>> pending) {
        if (pending.isEmpty()) {
            return;
        }
        Map<String, Object> userMsg = new LinkedHashMap<>();
        userMsg.put("role", "user");
        userMsg.put("content", new ArrayList<>(pending));
        out.add(userMsg);
        pending.clear();
    }

    /**
     * 把 OpenAI 风格图片块转换为 Anthropic 图片块（就地修改消息）。
     *
     * <ul>
     *   <li>{@code {"type":"image_url","image_url":{"url":"data:image/png;base64,AAA"}}}
     *       → {@code {"type":"image","source":{"type":"base64","media_type":"image/png","data":"AAA"}}}</li>
     *   <li>{@code {"type":"image_url","image_url":{"url":"https://..."}}}
     *       → {@code {"type":"image","source":{"type":"url","url":"https://..."}}}</li>
     * </ul>
     * 已符合 Anthropic 规范的 {@code image} 块与 Files API 的 {@code file} 块保持原样。
     *
     * <p>包级可见：便于单元测试覆盖。</p>
     */
    @SuppressWarnings("unchecked")
    static void convertImageBlocks(List<Map<String, Object>> messages) {
        if (messages == null || messages.isEmpty()) {
            return;
        }
        for (Map<String, Object> msg : messages) {
            Object content = msg.get("content");
            if (!(content instanceof List<?> parts)) {
                continue;
            }
            List<Object> converted = new ArrayList<>(parts.size());
            for (Object part : parts) {
                if (!(part instanceof Map<?, ?> block) || !"image_url".equals(block.get("type"))) {
                    converted.add(part);
                    continue;
                }
                Object imageUrl = block.get("image_url");
                String url = null;
                if (imageUrl instanceof Map<?, ?> iu && iu.get("url") != null) {
                    url = String.valueOf(iu.get("url"));
                } else if (imageUrl instanceof String s) {
                    url = s;
                }
                if (url == null || url.isBlank()) {
                    converted.add(part);
                    continue;
                }
                Map<String, Object> source = new LinkedHashMap<>();
                if (url.startsWith("data:")) {
                    // data:image/png;base64,AAAA
                    int comma = url.indexOf(',');
                    String meta = comma > 5 ? url.substring(5, comma) : "";
                    String data = comma > 0 ? url.substring(comma + 1) : "";
                    String mediaType = meta.contains(";") ? meta.substring(0, meta.indexOf(';')) : meta;
                    if (mediaType.isBlank()) {
                        mediaType = "image/jpeg";
                    }
                    source.put("type", "base64");
                    source.put("media_type", mediaType);
                    source.put("data", data);
                } else {
                    source.put("type", "url");
                    source.put("url", url);
                }
                Map<String, Object> imageBlock = new LinkedHashMap<>();
                imageBlock.put("type", "image");
                imageBlock.put("source", source);
                converted.add(imageBlock);
            }
            msg.put("content", converted);
        }
    }

    // ==================== 响应解析（Anthropic 特有格式） ====================

    @Override
    public String extractContentFromStreamChunk(String sseChunk) {
        if (sseChunk == null || sseChunk.isEmpty()) {
            return null;
        }
        try {
            JsonNode node = objectMapper.readTree(sseChunk);
            String type = node.path("type").asText("");
            if ("content_block_delta".equals(type)) {
                JsonNode delta = node.path("delta");
                if ("text_delta".equals(delta.path("type").asText(""))) {
                    String text = delta.path("text").asText("");
                    return text.isEmpty() ? null : text;
                }
            }
            if ("content_block_start".equals(type)) {
                JsonNode block = node.path("content_block");
                if ("text".equals(block.path("type").asText(""))) {
                    String text = block.path("text").asText("");
                    return text.isEmpty() ? null : text;
                }
            }
            if ("ping".equals(type)) {
                return null;
            }
        } catch (Exception e) {
            log.trace("Anthropic SSE 块解析失败: {}", e.getMessage());
        }
        return null;
    }

    @Override
    public String extractReasoningFromStreamChunk(String sseChunk) {
        if (sseChunk == null || sseChunk.isEmpty()) {
            return null;
        }
        try {
            JsonNode node = objectMapper.readTree(sseChunk);
            if ("content_block_delta".equals(node.path("type").asText(""))) {
                JsonNode delta = node.path("delta");
                if ("thinking_delta".equals(delta.path("type").asText(""))) {
                    return delta.path("thinking").asText(null);
                }
            }
        } catch (Exception e) {
            log.trace("Anthropic reasoning 解析失败: {}", e.getMessage());
        }
        return null;
    }

    @Override
    public String extractContentFromBlockingResponse(String responseBody) {
        if (responseBody == null || responseBody.isEmpty()) {
            return null;
        }
        try {
            JsonNode root = objectMapper.readTree(responseBody);
            JsonNode content = root.path("content");
            if (content.isArray()) {
                StringBuilder sb = new StringBuilder();
                for (JsonNode block : content) {
                    if ("text".equals(block.path("type").asText(""))) {
                        String text = block.path("text").asText("");
                        if (!text.isEmpty()) {
                            sb.append(text);
                        }
                    }
                }
                String result = sb.toString();
                return result.isEmpty() ? null : result.trim();
            }
        } catch (Exception e) {
            log.warn("Anthropic 阻塞响应解析失败: {}", e.getMessage());
        }
        return null;
    }

    // ==================== 工具调用 / 停因（2026-12-08，协议差异钩子） ====================

    @Override
    public JsonNode extractToolCallsFromBlockingResponse(String responseBody) {
        if (responseBody == null || responseBody.isEmpty()) return null;
        try {
            JsonNode root = objectMapper.readTree(responseBody);
            JsonNode content = root.path("content");
            if (!content.isArray()) return null;
            ArrayNode calls = objectMapper.createArrayNode();
            int index = 0;
            for (JsonNode block : content) {
                if (!"tool_use".equals(block.path("type").asText(""))) continue;
                ObjectNode call = calls.addObject();
                call.put("index", index++);
                call.put("id", block.path("id").asText(""));
                call.put("type", "function");
                ObjectNode fn = call.putObject("function");
                fn.put("name", block.path("name").asText(""));
                JsonNode input = block.path("input");
                fn.put("arguments", input.isMissingNode() || input.isNull() ? "{}" : input.toString());
            }
            return calls.isEmpty() ? null : calls;
        } catch (Exception e) {
            log.warn("Anthropic 工具调用解析失败: {}", e.getMessage());
            return null;
        }
    }

    /**
     * 流式工具调用增量：翻译成 OpenAI 的 {@code delta.tool_calls} 结构。
     *
     * <p>Anthropic 是「content_block_start 给 tool_use 元信息 / content_block_delta 给
     * input_json_delta 参数片段」，两帧都带 {@code index}。所以本方法可以<b>无状态</b>：
     * 聚合器按 index 合并、arguments 字符串追加，与 OpenAI 增量完全同构。
     * 这一点很关键——LLMClient 是单例，用实例字段存「当前工具块」会在并发会话间串味。</p>
     */
    @Override
    public JsonNode extractToolCallsFromStreamChunk(String sseChunk) {
        if (sseChunk == null || sseChunk.isEmpty()) return null;
        try {
            JsonNode node = objectMapper.readTree(sseChunk);
            String type = node.path("type").asText("");

            if ("content_block_start".equals(type)) {
                JsonNode block = node.path("content_block");
                if (!"tool_use".equals(block.path("type").asText(""))) return null;
                ArrayNode calls = objectMapper.createArrayNode();
                ObjectNode call = calls.addObject();
                call.put("index", node.path("index").asInt(0));
                call.put("id", block.path("id").asText(""));
                call.put("type", "function");
                ObjectNode fn = call.putObject("function");
                fn.put("name", block.path("name").asText(""));
                fn.put("arguments", "");
                return calls;
            }

            if ("content_block_delta".equals(type)) {
                JsonNode delta = node.path("delta");
                if (!"input_json_delta".equals(delta.path("type").asText(""))) return null;
                ArrayNode calls = objectMapper.createArrayNode();
                ObjectNode call = calls.addObject();
                call.put("index", node.path("index").asInt(0));
                ObjectNode fn = call.putObject("function");
                fn.put("arguments", delta.path("partial_json").asText(""));
                return calls;
            }
            return null;
        } catch (Exception e) {
            log.trace("Anthropic 工具增量解析失败: {}", e.getMessage());
            return null;
        }
    }

    @Override
    public String extractFinishReasonFromStreamChunk(String sseChunk) {
        if (sseChunk == null || sseChunk.isEmpty()) return null;
        try {
            JsonNode node = objectMapper.readTree(sseChunk);
            if (!"message_delta".equals(node.path("type").asText(""))) return null;
            return mapStopReason(node.path("delta").path("stop_reason").asText(""));
        } catch (Exception e) {
            return null;
        }
    }

    /** Anthropic stop_reason → OpenAI finish_reason 口径 */
    private static String mapStopReason(String stopReason) {
        if (stopReason == null || stopReason.isBlank()) return null;
        return switch (stopReason) {
            case "end_turn", "stop_sequence" -> "stop";
            case "tool_use" -> "tool_calls";
            case "max_tokens" -> "length";
            case "refusal" -> "content_filter";
            default -> "stop";
        };
    }

    // ==================== 流式 / 阻塞请求（Anthropic 特有 Headers） ====================

    @Override
    public Flux<String> streamChat(Map<String, Object> requestBody) {
        // ★ 请求出口统一净化（见 ToolCallSequenceSanitizer）：安全副本，不改调用方对象
        Map<String, Object> safeBody = ToolCallSequenceSanitizer.sanitizeRequestBodyCopy(requestBody);
        return webClient.post()
                .uri(chatEndpoint)
                .contentType(MediaType.APPLICATION_JSON)
                .header("anthropic-version", API_VERSION)
                .bodyValue(safeBody)
                .accept(MediaType.TEXT_EVENT_STREAM)
                .retrieve()
                .bodyToFlux(String.class)
                .timeout(DEFAULT_STREAM_TIMEOUT)
                .doOnError(org.springframework.web.reactive.function.client.WebClientResponseException.class, e -> {
                    String body = e.getResponseBodyAsString();
                    log.error("Anthropic 流式调用失败 [{}] status={}: {}",
                            getProviderCode(), e.getStatusCode().value(),
                            body != null && body.length() > 500 ? body.substring(0, 500) + "..." : body);
                });
    }

    @Override
    public String blockingChat(Map<String, Object> requestBody, Duration timeout) {
        // ★ 非流式出口同样净化（幂等）
        Map<String, Object> safeBody = ToolCallSequenceSanitizer.sanitizeRequestBodyCopy(requestBody);
        try {
            Duration effectiveTimeout = timeout != null ? timeout : DEFAULT_BLOCKING_TIMEOUT;
            return webClient.post()
                    .uri(chatEndpoint)
                    .contentType(MediaType.APPLICATION_JSON)
                    .header("anthropic-version", API_VERSION)
                    .bodyValue(safeBody)
                    .retrieve()
                    .bodyToMono(String.class)
                    .block(effectiveTimeout);
        } catch (org.springframework.web.reactive.function.client.WebClientResponseException e) {
            String body = e.getResponseBodyAsString();
            log.error("Anthropic 阻塞调用失败 [{}] status={}: {}",
                    getProviderCode(), e.getStatusCode().value(),
                    body != null && body.length() > 500 ? body.substring(0, 500) + "..." : body);
            throw new RuntimeException("Anthropic API调用失败 [" + getProviderCode() + "]: " + e.getStatusCode() + " - "
                    + (body != null && body.length() > 200 ? body.substring(0, 200) : body), e);
        } catch (Exception e) {
            log.error("Anthropic 阻塞调用异常 [{}]: {}", getProviderCode(), e.getMessage());
            throw new RuntimeException("Anthropic API调用失败 [" + getProviderCode() + "]: " + e.getMessage(), e);
        }
    }
}
