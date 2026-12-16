package com.example.agentdeepseek.llm.support;

import com.example.agentdeepseek.asset.support.FileVisionService;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 阿里百炼（原通义千问）+ OpenAI / Anthropic「公共契约」适配器纯逻辑测试（main 方法，不依赖 JUnit / 网络）。
 *
 * <p>2026-12-15：通义千问适配器彻底重写为阿里百炼适配器（{@code BailianClient}），
 * 本类由旧 {@code QwenAdapterTest} 改写而来，覆盖：</p>
 * <ol>
 *   <li>端点解析：百炼 {@code /compatible-mode/v1}（按量付费 / Token Plan / Coding Plan）与 Responses 端点；</li>
 *   <li>百炼扩展参数：{@code enable_thinking} / {@code thinking_budget}（流式按档位下发；非流式强制 {@code enable_thinking=false}）、{@code enable_search}（仅按量付费 + 流式）；</li>
 *   <li>多轮 reasoning_content 回传策略（原样保留已有值、缺失时补空串占位）；</li>
 *   <li>OpenAI 公共契约：官方才下发 max_tokens / reasoning_effort，第三方兼容服务不下发；</li>
 *   <li>Anthropic 公共契约：{@code image_url → image/source} 协议转换、thinking 仅开启时下发、max_tokens &gt; budget；</li>
 *   <li>阿里云 RPC 签名与 percentEncode；百炼视觉能力判定；Responses 内置搜索/抓取响应解析。</li>
 * </ol>
 *
 * <h3>运行方式</h3>
 * <pre>
 * mvn -q -DskipTests -DskipFrontend=true test-compile
 * mvn -q org.codehaus.mojo:exec-maven-plugin:3.1.0:java \
 *     -Dexec.mainClass=com.example.agentdeepseek.llm.support.BailianAdapterTest \
 *     -Dexec.classpathScope=test -DskipFrontend=true
 * </pre>
 */
public class BailianAdapterTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static int passed = 0;
    private static int failed = 0;

    public static void main(String[] args) {
        // ==================== 阿里百炼 ====================
        bailianEndpoint();
        bailianResponsesEndpoint();
        bailianThinkingParams();
        bailianThinkingBudgetOverride();
        bailianNonStreamMinimal();
        bailianEnableSearch();
        bailianStripImageDetail();
        bailianReasoningPassback();
        bailianToolsParsing();
        defaultModelFallback();

        // ==================== OpenAI 公共契约 ====================
        openAIEndpoint();
        openAIModelKeyNormalize();
        openAIVsGptBoundary();
        openAIReasoningModel();

        // ==================== Anthropic 公共契约 ====================
        anthropicEndpoint();
        anthropicImageBlockConvert();
        anthropicThinkingAndMaxTokens();

        // ==================== 阿里云签名 ====================
        aliyunPercentEncode();
        aliyunSignedUrl();

        // ==================== 视觉能力判定 ====================
        bailianVisionCapability();

        System.out.println("\n========== 结果: " + passed + " passed, " + failed + " failed ==========");
        if (failed > 0) {
            System.exit(1);
        }
    }

    // ==================== 阿里百炼 ====================

    private static void bailianEndpoint() {
        check("百炼端点：已含 compatible-mode/v1",
                "https://dashscope.aliyuncs.com/compatible-mode/v1/chat/completions",
                BailianClient.resolveChatEndpoint("https://dashscope.aliyuncs.com/compatible-mode/v1"));
        check("百炼端点：裸域名自动补 compatible-mode",
                "https://dashscope.aliyuncs.com/compatible-mode/v1/chat/completions",
                BailianClient.resolveChatEndpoint("https://dashscope.aliyuncs.com"));
        check("百炼端点：工作空间域名 + 尾斜杠",
                "https://ws1.cn-beijing.maas.aliyuncs.com/compatible-mode/v1/chat/completions",
                BailianClient.resolveChatEndpoint("https://ws1.cn-beijing.maas.aliyuncs.com/compatible-mode/v1/"));
        check("百炼端点：Token Plan 端点",
                "https://token-plan.cn-beijing.maas.aliyuncs.com/compatible-mode/v1/chat/completions",
                BailianClient.resolveChatEndpoint("https://token-plan.cn-beijing.maas.aliyuncs.com/compatible-mode/v1"));
        check("百炼端点：Coding Plan /v1 端点",
                "https://coding.dashscope.aliyuncs.com/v1/chat/completions",
                BailianClient.resolveChatEndpoint("https://coding.dashscope.aliyuncs.com/v1"));
        check("百炼端点：已是完整地址原样使用",
                "https://my-proxy.com/qwen/chat/completions",
                BailianClient.resolveChatEndpoint("https://my-proxy.com/qwen/chat/completions"));
        check("百炼端点：Token Plan 识别", "true",
                String.valueOf(BailianClient.isTokenPlanEndpoint(
                        "https://token-plan.cn-beijing.maas.aliyuncs.com/compatible-mode/v1")));
        check("百炼端点：按量付费不是 Token Plan", "false",
                String.valueOf(BailianClient.isTokenPlanEndpoint(
                        "https://dashscope.aliyuncs.com/compatible-mode/v1")));
    }

    private static void bailianResponsesEndpoint() {
        check("百炼 Responses 端点：compatible-mode/v1",
                "https://dashscope.aliyuncs.com/compatible-mode/v1/responses",
                BailianClient.resolveResponsesEndpoint("https://dashscope.aliyuncs.com/compatible-mode/v1"));
        check("百炼 Responses 端点：Token Plan",
                "https://token-plan.cn-beijing.maas.aliyuncs.com/compatible-mode/v1/responses",
                BailianClient.resolveResponsesEndpoint("https://token-plan.cn-beijing.maas.aliyuncs.com/compatible-mode/v1"));
        check("百炼 Responses 端点：裸域名自动补",
                "https://dashscope.aliyuncs.com/compatible-mode/v1/responses",
                BailianClient.resolveResponsesEndpoint("https://dashscope.aliyuncs.com"));
        check("百炼 Responses 端点：从 chat 端点推导",
                "https://dashscope.aliyuncs.com/compatible-mode/v1/responses",
                BailianClient.resolveResponsesEndpoint("https://dashscope.aliyuncs.com/compatible-mode/v1/chat/completions"));
    }

    private static void bailianThinkingParams() {
        BailianClient client = new BailianClient(null, MAPPER, "bailian",
                "https://dashscope.aliyuncs.com/compatible-mode/v1", false, null);

        check("百炼 thinking：non-thinking → enable_thinking=false", "false",
                String.valueOf(bailianBody(client, "non-thinking").get("enable_thinking")));
        check("百炼 thinking：thinking → enable_thinking=true", "true",
                String.valueOf(bailianBody(client, "thinking").get("enable_thinking")));
        check("百炼 thinking：thinking_max → thinking_budget=8192", "8192",
                String.valueOf(bailianBody(client, "thinking_max").get("thinking_budget")));
        check("百炼 thinking：空模式不下发 enable_thinking", "false",
                String.valueOf(bailianBody(client, null).containsKey("enable_thinking")));
    }

    private static void bailianThinkingBudgetOverride() {
        BailianClient client = new BailianClient(null, MAPPER, "bailian", null, false, 4096);
        check("百炼 thinking：扩展配置 thinkingBudget 优先", "4096",
                String.valueOf(bailianBody(client, "thinking_max").get("thinking_budget")));
    }

    /**
     * 非流式（压缩 / 摘要等 blocking 调用）必须强制关闭思考：
     * 官方错误码：非流式输出调用思考模型 → 400「parameter.enable_thinking must be set to false for
     * non-streaming calls / only support stream call」；且思考模型默认开启思考，不关就会长时间思考导致超时。
     */
    private static void bailianNonStreamMinimal() {
        BailianClient client = new BailianClient(null, MAPPER, "bailian",
                "https://dashscope.aliyuncs.com/compatible-mode/v1", true, 4096);
        Map<String, Object> body = client.buildRequestBody(
                plainMessages(), "deepseek-v4.1-flash", 0.3, "non-thinking", false, null);
        check("百炼非流式：强制 enable_thinking=false（官方：非流式必须关思考）", "false",
                String.valueOf(body.get("enable_thinking")));
        check("百炼非流式：不下发 thinking_budget", "false",
                String.valueOf(body.containsKey("thinking_budget")));
        check("百炼非流式：不下发 enable_search", "false",
                String.valueOf(body.containsKey("enable_search")));
        check("百炼非流式：stream=false 保留", "false", String.valueOf(body.get("stream")));

        // 即使调用方要求 thinking，非流式也只能落成 false（思考模型非流式会被官方拒绝）
        Map<String, Object> thinkingBody = client.buildRequestBody(
                plainMessages(), "deepseek-v4.1-flash", 0.3, "thinking", false, null);
        check("百炼非流式：thinking 模式也被压成 enable_thinking=false", "false",
                String.valueOf(thinkingBody.get("enable_thinking")));
        check("百炼非流式：thinking 模式不下发 thinking_budget", "false",
                String.valueOf(thinkingBody.containsKey("thinking_budget")));
    }

    private static void bailianEnableSearch() {
        // 按量付费 + 流式 + 配置开启 → 下发 enable_search + search_options
        BailianClient client = new BailianClient(null, MAPPER, "bailian",
                "https://dashscope.aliyuncs.com/compatible-mode/v1", true, null);
        Map<String, Object> body = bailianBody(client, "non-thinking");
        check("百炼搜索：enable_search=true", "true", String.valueOf(body.get("enable_search")));
        check("百炼搜索：携带 search_options", "true",
                String.valueOf(body.get("search_options") instanceof Map));

        // Token Plan：Chat Completions 不触发内置搜索，不下发（走 Responses API 内置工具）
        BailianClient tokenPlan = new BailianClient(null, MAPPER, "bailian",
                "https://token-plan.cn-beijing.maas.aliyuncs.com/compatible-mode/v1", true, null);
        check("百炼搜索：Token Plan 不下发 enable_search（走 Responses 内置工具）", "false",
                String.valueOf(bailianBody(tokenPlan, "non-thinking").containsKey("enable_search")));

        BailianClient disabled = new BailianClient(null, MAPPER, "bailian", null, false, null);
        check("百炼搜索：未开启时不下发", "false",
                String.valueOf(bailianBody(disabled, "non-thinking").containsKey("enable_search")));
    }

    private static void bailianStripImageDetail() {
        BailianClient client = new BailianClient(null, MAPPER, "bailian", null, false, null);
        List<Map<String, Object>> messages = messagesWithImage("auto");
        Map<String, Object> body = client.buildRequestBody(messages, "qwen-vl-max", 0.3, "non-thinking", true, null);

        @SuppressWarnings("unchecked")
        List<Map<String, Object>> sent = (List<Map<String, Object>>) body.get("messages");
        @SuppressWarnings("unchecked")
        List<Object> parts = (List<Object>) sent.get(sent.size() - 1).get("content");
        @SuppressWarnings("unchecked")
        Map<String, Object> image = (Map<String, Object>) ((Map<?, ?>) parts.get(1)).get("image_url");
        check("百炼图片块：detail 字段被剔除", "false", String.valueOf(image.containsKey("detail")));
    }

    /**
     * 百炼多轮 reasoning_content 策略（官方《深度思考 → 传递思考过程》原文）：
     * 思考链属于会话上下文的一部分（{@code preserve_thinking} 控制模型读不读，默认值按型号），
     * 故历史 assistant 的 reasoning_content <b>原样回传</b>，缺失时补空串占位。
     * ⚠️ 5.0.0 曾按「默认不许回传、否则 400」把它整段删掉 —— 那是查无原文的错误理解。
     */
    private static void bailianReasoningPassback() {
        BailianClient client = new BailianClient(null, MAPPER, "bailian", null, false, null);

        // 1) 百炼托管的 deepseek 系：已有思考链必须原样保留（不得删除、不得改写成空串）
        Map<String, Object> body = client.buildRequestBody(
                messagesWithReasoning(), "deepseek-v4.1-flash", 0.3, "thinking", true, null);
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> sent = (List<Map<String, Object>>) body.get("messages");
        check("百炼 reasoning：deepseek 系保留已有 reasoning_content", "思考中",
                String.valueOf(sent.get(1).get("reasoning_content")));

        // 2) qwen4-max（preserve_thinking 型号）同样保留
        Map<String, Object> qwenBody = client.buildRequestBody(
                messagesWithReasoning(), "qwen4-max", 0.3, "thinking", true, null);
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> qwenSent = (List<Map<String, Object>>) qwenBody.get("messages");
        check("百炼 reasoning：qwen4-max 保留 reasoning_content", "思考中",
                String.valueOf(qwenSent.get(1).get("reasoning_content")));

        // 3) 字段缺失时补空串占位（与 DeepSeek 同一套兜底），且不修改调用方消息
        List<Map<String, Object>> bare = messagesWithoutReasoning();
        Map<String, Object> paddedBody = client.buildRequestBody(
                bare, "deepseek-v4.1-flash", 0.3, "thinking", true, null);
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> padded = (List<Map<String, Object>>) paddedBody.get("messages");
        check("百炼 reasoning：缺失时补空串占位", "",
                String.valueOf(padded.get(1).get("reasoning_content")));
        check("百炼 reasoning：copy-on-write 不修改调用方消息", "false",
                String.valueOf(bare.get(1).containsKey("reasoning_content")));

        // 4) 直发路径的兜底钩子（ensureReasoningContent）：已有值不改写，直接返回入参
        Map<String, Object> rawBody = new HashMap<>();
        rawBody.put("model", "deepseek-v4.1-flash");
        rawBody.put("messages", messagesWithReasoning());
        Map<String, Object> ensured = client.ensureReasoningContent(rawBody);
        check("百炼 reasoning：钩子不改写已有 reasoning（返回入参本身）", "true",
                String.valueOf(ensured == rawBody));
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> ensuredMessages = (List<Map<String, Object>>) ensured.get("messages");
        check("百炼 reasoning：钩子保留思考链原文", "思考中",
                String.valueOf(ensuredMessages.get(1).get("reasoning_content")));

        // 5) 直发路径遇到缺字段消息：补空串（不再删字段，只补缺）
        Map<String, Object> bareRaw = new HashMap<>();
        bareRaw.put("model", "deepseek-v4.1-flash");
        bareRaw.put("messages", messagesWithoutReasoning());
        Map<String, Object> bareEnsured = client.ensureReasoningContent(bareRaw);
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> bareEnsuredMessages =
                (List<Map<String, Object>>) bareEnsured.get("messages");
        check("百炼 reasoning：钩子对缺字段消息补空串", "",
                String.valueOf(bareEnsuredMessages.get(1).get("reasoning_content")));
    }

    /** user → assistant 两消息，assistant 不带 reasoning_content */
    private static List<Map<String, Object>> messagesWithoutReasoning() {
        List<Map<String, Object>> messages = new ArrayList<>();
        Map<String, Object> user = new LinkedHashMap<>();
        user.put("role", "user");
        user.put("content", "你好");
        messages.add(user);
        Map<String, Object> assistant = new LinkedHashMap<>();
        assistant.put("role", "assistant");
        assistant.put("content", "你好呀");
        messages.add(assistant);
        return messages;
    }

    /** Responses API 内置搜索 / 抓取的响应解析（与百炼官方输出结构对齐） */
    private static void bailianToolsParsing() {
        BailianToolsApiClient tools = new BailianToolsApiClient(null, null, MAPPER);

        String searchJson = "{\"output\":["
                + "{\"type\":\"web_search_call\",\"id\":\"ws_1\",\"status\":\"completed\","
                + "\"action\":{\"type\":\"search\",\"queries\":[\"test\"],"
                + "\"sources\":[{\"type\":\"url\",\"url\":\"https://example.com/a\"},"
                + "{\"type\":\"url\",\"url\":\"https://example.com/b\"}]}},"
                + "{\"type\":\"message\",\"role\":\"assistant\",\"content\":["
                + "{\"type\":\"output_text\",\"text\":\"这是模型整合的搜索结论\"}]}"
                + "]}";
        List<BailianToolsApiClient.SearchHit> hits = tools.parseSearchResponse(searchJson, 5);
        check("百炼搜索解析：结果条数（1 整合 + 2 来源）", "3", String.valueOf(hits.size()));
        check("百炼搜索解析：首条为模型整合", "true",
                String.valueOf(hits.get(0).title().contains("阿里百炼")));
        check("百炼搜索解析：含回答摘要", "true",
                String.valueOf(hits.get(0).bestDescription().contains("搜索结论")));
        check("百炼搜索解析：来源 URL 1", "https://example.com/a", hits.get(1).url());
        check("百炼搜索解析：来源 URL 2", "https://example.com/b", hits.get(2).url());

        String fetchJson = "{\"output\":["
                + "{\"type\":\"web_extractor_call\",\"goal\":\"抓取目标\",\"output\":\"# 标题\\n\\n网页正文内容\"},"
                + "{\"type\":\"message\",\"role\":\"assistant\",\"content\":["
                + "{\"type\":\"output_text\",\"text\":\"总结\"}]}"
                + "]}";
        BailianToolsApiClient.FetchResult fetched = tools.parseFetchResponse(fetchJson);
        check("百炼抓取解析：取 web_extractor_call.output 正文", "true",
                String.valueOf(fetched.content().contains("网页正文内容")));
        check("百炼抓取解析：标题取 goal", "抓取目标", fetched.title());

        String fallbackJson = "{\"output\":[{\"type\":\"message\",\"role\":\"assistant\",\"content\":["
                + "{\"type\":\"output_text\",\"text\":\"退回到消息正文\"}]}]}";
        BailianToolsApiClient.FetchResult fallback = tools.parseFetchResponse(fallbackJson);
        check("百炼抓取解析：无 extractor 输出时退回 message 文本", "退回到消息正文", fallback.content());
    }

    /** 百炼「阿里百炼」Provider 可能只填了模型列表、没选默认模型；getDefaultModel 需回退到列表第一个 */
    private static void defaultModelFallback() {
        check("默认模型兜底：modelList 第一个", "deepseek-v4.1-flash-1214",
                String.valueOf(LLMClientManager.firstModelInList(
                        "[\"deepseek-v4.1-flash-1214\",\"qwen4-max\"]")));
        check("默认模型兜底：非法 JSON 返回 null", "null",
                String.valueOf(LLMClientManager.firstModelInList("not-json")));
        check("默认模型兜底：空白返回 null", "null",
                String.valueOf(LLMClientManager.firstModelInList("   ")));
    }

    // ==================== OpenAI 公共契约 ====================

    private static void openAIEndpoint() {
        check("OpenAI 端点：裸域名 → /v1/chat/completions",
                "https://api.openai.com/v1/chat/completions",
                OpenAIClient.resolveChatEndpoint("https://api.openai.com"));
        check("OpenAI 端点：已含 /v1 不重复拼接",
                "https://api.openai.com/v1/chat/completions",
                OpenAIClient.resolveChatEndpoint("https://api.openai.com/v1"));
        check("OpenAI 端点：中转站自定义路径原样使用",
                "https://proxy.example.com/openai/chat/completions",
                OpenAIClient.resolveChatEndpoint("https://proxy.example.com/openai/chat/completions"));
        check("OpenAI 端点：本地网关（无 /v1 后缀）自动补齐",
                "http://127.0.0.1:8000/v1/chat/completions",
                OpenAIClient.resolveChatEndpoint("http://127.0.0.1:8000"));
    }

    private static void openAIModelKeyNormalize() {
        check("OpenAI 模型名归一：openai/gpt-4o → gpt-4o", "gpt-4o",
                OpenAIClient.normalizeModelKey("openai/gpt-4o"));
        check("OpenAI 模型名归一：azure/o3-mini → o3-mini", "o3-mini",
                OpenAIClient.normalizeModelKey("azure/o3-mini"));
    }

    /**
     * OpenAI 公共契约与 gpt 官方专精的职责分界：
     * openai 模板即使 baseUrl 指向官方，也不下发厂商专有参数（交由 gpt 模板负责）。
     */
    private static void openAIVsGptBoundary() {
        OpenAIClient openai = new OpenAIClient(null, MAPPER, "openai", "https://api.openai.com/v1");
        Map<String, Object> body = openai.buildRequestBody(
                plainMessages(), "gpt-4o", 0.3, "thinking", true, null);

        check("openai 公共契约：不下发 max_tokens", "false",
                String.valueOf(body.containsKey("max_tokens")));
        check("openai 公共契约：普通模型不下发 max_completion_tokens", "false",
                String.valueOf(body.containsKey("max_completion_tokens")));
        check("openai 公共契约：不下发 reasoning_effort", "false",
                String.valueOf(body.containsKey("reasoning_effort")));
        check("openai 公共契约：不下发 stream_options", "false",
                String.valueOf(body.containsKey("stream_options")));
    }

    private static void openAIReasoningModel() {
        check("OpenAI 推理模型判定：o3-mini", "true",
                String.valueOf(OpenAIClient.isReasoningModel("o3-mini")));
        check("OpenAI 推理模型判定：gpt-4o", "false",
                String.valueOf(OpenAIClient.isReasoningModel("gpt-4o")));

        OpenAIClient proxy = new OpenAIClient(null, MAPPER, "openai", "https://proxy.example.com/v1");
        Map<String, Object> body = proxy.buildRequestBody(
                plainMessages(), "azure/o3-mini", 0.3, "non-thinking", true, null);
        check("OpenAI 推理模型：中转站前缀写法仍识别为推理模型（max_completion_tokens）", "16384",
                String.valueOf(body.get("max_completion_tokens")));
        check("OpenAI 推理模型：移除 temperature", "false", String.valueOf(body.containsKey("temperature")));
    }

    // ==================== Anthropic 公共契约 ====================

    private static void anthropicEndpoint() {
        check("Anthropic 端点：官方裸域名",
                "https://api.anthropic.com/v1/messages",
                AnthropicClient.resolveChatEndpoint("https://api.anthropic.com"));
        check("Anthropic 端点：已含 /v1",
                "https://api.anthropic.com/v1/messages",
                AnthropicClient.resolveChatEndpoint("https://api.anthropic.com/v1"));
        check("Anthropic 端点：兼容层 /anthropic 前缀",
                "https://api.minimaxi.com/anthropic/v1/messages",
                AnthropicClient.resolveChatEndpoint("https://api.minimaxi.com/anthropic"));
        check("Anthropic 端点：已是完整地址原样使用",
                "https://proxy.example.com/v1/messages",
                AnthropicClient.resolveChatEndpoint("https://proxy.example.com/v1/messages"));
    }

    private static void anthropicImageBlockConvert() {
        List<Map<String, Object>> messages = messagesWithImage("auto");
        AnthropicClient.convertImageBlocks(messages);

        @SuppressWarnings("unchecked")
        List<Object> parts = (List<Object>) messages.get(messages.size() - 1).get("content");
        @SuppressWarnings("unchecked")
        Map<String, Object> imageBlock = (Map<String, Object>) parts.get(1);
        check("Anthropic 图片转换：块类型 image", "image", String.valueOf(imageBlock.get("type")));

        @SuppressWarnings("unchecked")
        Map<String, Object> source = (Map<String, Object>) imageBlock.get("source");
        check("Anthropic 图片转换：data URL → base64", "base64", String.valueOf(source.get("type")));
        check("Anthropic 图片转换：media_type", "image/png", String.valueOf(source.get("media_type")));
        check("Anthropic 图片转换：data 载荷", "AAAA", String.valueOf(source.get("data")));

        // http(s) URL → url 类型
        List<Map<String, Object>> httpMessages = new ArrayList<>();
        Map<String, Object> user = new LinkedHashMap<>();
        user.put("role", "user");
        List<Object> httpParts = new ArrayList<>();
        Map<String, Object> text = new LinkedHashMap<>();
        text.put("type", "text");
        text.put("text", "看看这张图");
        httpParts.add(text);
        Map<String, Object> imageBlockOpenAI = new LinkedHashMap<>();
        imageBlockOpenAI.put("type", "image_url");
        Map<String, Object> iu = new LinkedHashMap<>();
        iu.put("url", "https://example.com/a.jpg");
        imageBlockOpenAI.put("image_url", iu);
        httpParts.add(imageBlockOpenAI);
        user.put("content", httpParts);
        httpMessages.add(user);
        AnthropicClient.convertImageBlocks(httpMessages);

        @SuppressWarnings("unchecked")
        Map<String, Object> httpSource = (Map<String, Object>) ((Map<String, Object>)
                ((List<Object>) httpMessages.get(0).get("content")).get(1)).get("source");
        check("Anthropic 图片转换：公网 URL → url 类型", "url", String.valueOf(httpSource.get("type")));
        check("Anthropic 图片转换：url 值", "https://example.com/a.jpg", String.valueOf(httpSource.get("url")));
    }

    private static void anthropicThinkingAndMaxTokens() {
        AnthropicClient client = new AnthropicClient(null, MAPPER, "anthropic",
                "https://api.anthropic.com", null);

        List<Map<String, Object>> messages = plainMessages();
        Map<String, Object> nonThinking = client.buildRequestBody(
                messages, "claude-sonnet-4", 0.3, "non-thinking", true, null);
        check("Anthropic：non-thinking 不下发 thinking 字段", "false",
                String.valueOf(nonThinking.containsKey("thinking")));
        check("Anthropic：普通模式 max_tokens=8192", "8192", String.valueOf(nonThinking.get("max_tokens")));
        check("Anthropic：system 提升到顶层", "你是助手", String.valueOf(nonThinking.get("system")));

        Map<String, Object> thinking = client.buildRequestBody(
                plainMessages(), "claude-sonnet-4", 0.3, "thinking", true, null);
        check("Anthropic：thinking 模式下发 thinking", "true",
                String.valueOf(thinking.containsKey("thinking")));
        check("Anthropic：thinking 模式 max_tokens 大于 budget（16192）", "16192",
                String.valueOf(thinking.get("max_tokens")));
        check("Anthropic：thinking 模式移除 temperature", "false",
                String.valueOf(thinking.containsKey("temperature")));

        AnthropicClient custom = new AnthropicClient(null, MAPPER, "anthropic",
                "https://proxy.example.com/anthropic", 4096);
        Map<String, Object> customBody = custom.buildRequestBody(
                plainMessages(), "claude-sonnet-4", 0.3, "non-thinking", true, null);
        check("Anthropic：扩展配置 maxTokens 生效", "4096", String.valueOf(customBody.get("max_tokens")));
    }

    // ==================== 阿里云签名 ====================

    private static void aliyunPercentEncode() {
        check("阿里云编码：空格 → %20", "a%20b", AliyunBillingClient.percentEncode("a b"));
        check("阿里云编码：星号 → %2A", "%2A", AliyunBillingClient.percentEncode("*"));
        check("阿里云编码：波浪号保持", "~", AliyunBillingClient.percentEncode("~"));
        check("阿里云编码：斜杠", "%2F", AliyunBillingClient.percentEncode("/"));
    }

    private static void aliyunSignedUrl() {
        AliyunBillingClient client = new AliyunBillingClient(MAPPER);
        String url = client.buildSignedUrl("LTAI-test", "secret", "2026-10-18T00:00:00Z", "nonce-1");
        check("阿里云签名：包含 Action", "true", String.valueOf(url.contains("Action=QueryAccountBalance")));
        check("阿里云签名：包含 Version", "true", String.valueOf(url.contains("Version=2017-12-14")));
        check("阿里云签名：包含 Signature", "true", String.valueOf(url.contains("&Signature=")));
        check("阿里云签名：无未编码空格", "false", String.valueOf(url.contains(" ")));

        String url2 = client.buildSignedUrl("LTAI-test", "secret", "2026-10-18T00:00:00Z", "nonce-1");
        check("阿里云签名：同参数同签名（确定性）", "true", String.valueOf(url.equals(url2)));

        String url3 = client.buildSignedUrl("LTAI-test", "other-secret", "2026-10-18T00:00:00Z", "nonce-1");
        check("阿里云签名：不同 SK 不同签名", "false", String.valueOf(url.equals(url3)));
    }

    // ==================== 视觉能力判定 ====================

    private static void bailianVisionCapability() {
        check("vision：qwen-vl-max 支持", "true",
                String.valueOf(FileVisionService.supportsVisionModel("bailian", "qwen-vl-max")));
        check("vision：qwen3-vl-plus 支持", "true",
                String.valueOf(FileVisionService.supportsVisionModel("bailian", "qwen3-vl-plus")));
        check("vision：qwen-omni-turbo 支持", "true",
                String.valueOf(FileVisionService.supportsVisionModel("bailian", "qwen-omni-turbo")));
        check("vision：qwen-plus 支持（3.6+ 官方声明）", "true",
                String.valueOf(FileVisionService.supportsVisionModel("bailian", "qwen-plus")));
        check("vision：qwen-max 不支持（各代差异大，保守拦截）", "false",
                String.valueOf(FileVisionService.supportsVisionModel("bailian", "qwen-max")));
        // 2026-12-15：百炼托管第三方视觉模型 deepseek-v4.1-flash（Token Plan 常用模型）必须放行
        check("vision：deepseek-v4.1-flash 支持（百炼视觉）", "true",
                String.valueOf(FileVisionService.supportsVisionModel("bailian", "deepseek-v4.1-flash")));
        check("vision：deepseek-v4.1-flash-1017 支持（快照同族）", "true",
                String.valueOf(FileVisionService.supportsVisionModel("bailian", "deepseek-v4.1-flash-1017")));
        check("vision：deepseek-v4-pro 不支持（纯文本）", "false",
                String.valueOf(FileVisionService.supportsVisionModel("bailian", "deepseek-v4-pro")));
        check("vision：deepseek-v4-flash 不支持（纯文本）", "false",
                String.valueOf(FileVisionService.supportsVisionModel("bailian", "deepseek-v4-flash")));
    }

    // ==================== 工具方法 ====================

    private static Map<String, Object> bailianBody(BailianClient client, String thinkingMode) {
        return client.buildRequestBody(plainMessages(), "qwen-plus", 0.3, thinkingMode, true, null);
    }

    private static List<Map<String, Object>> plainMessages() {
        List<Map<String, Object>> messages = new ArrayList<>();
        Map<String, Object> system = new LinkedHashMap<>();
        system.put("role", "system");
        system.put("content", "你是助手");
        messages.add(system);
        Map<String, Object> user = new LinkedHashMap<>();
        user.put("role", "user");
        user.put("content", "你好");
        messages.add(user);
        return messages;
    }

    private static List<Map<String, Object>> messagesWithReasoning() {
        List<Map<String, Object>> messages = new ArrayList<>();
        Map<String, Object> user = new LinkedHashMap<>();
        user.put("role", "user");
        user.put("content", "你好");
        messages.add(user);
        Map<String, Object> assistant = new LinkedHashMap<>();
        assistant.put("role", "assistant");
        assistant.put("content", "你好呀");
        assistant.put("reasoning_content", "思考中");
        messages.add(assistant);
        return messages;
    }

    private static List<Map<String, Object>> messagesWithImage(String detail) {
        List<Map<String, Object>> messages = new ArrayList<>();
        Map<String, Object> user = new LinkedHashMap<>();
        user.put("role", "user");
        List<Object> parts = new ArrayList<>();
        Map<String, Object> text = new LinkedHashMap<>();
        text.put("type", "text");
        text.put("text", "这张图里是什么？");
        parts.add(text);
        Map<String, Object> imageBlock = new LinkedHashMap<>();
        imageBlock.put("type", "image_url");
        Map<String, Object> imageUrl = new LinkedHashMap<>();
        imageUrl.put("url", "data:image/png;base64,AAAA");
        imageUrl.put("detail", detail);
        imageBlock.put("image_url", imageUrl);
        parts.add(imageBlock);
        user.put("content", parts);
        messages.add(user);
        return messages;
    }

    private static void check(String name, String expected, String actual) {
        if (expected.equals(actual)) {
            passed++;
            System.out.println("  ✅ " + name);
        } else {
            failed++;
            System.out.println("  ❌ " + name + "：期望 [" + expected + "]，实际 [" + actual + "]");
        }
    }
}
