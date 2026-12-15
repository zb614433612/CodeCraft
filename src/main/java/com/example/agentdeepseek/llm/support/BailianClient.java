package com.example.agentdeepseek.llm.support;

import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.extern.slf4j.Slf4j;
import org.springframework.web.reactive.function.client.WebClient;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * 阿里云百炼（Model Studio / Bailian）LLMClient 实现 —— 通义千问适配器的<b>彻底重写版</b>。
 *
 * <h3>适用范围（选型指引）</h3>
 * <ul>
 *   <li><b>适用</b>：阿里云百炼的三种计费形态 + 千问AI平台等百炼同源端点，且<b>不限模型厂商</b>
 *       （Qwen 系列 + 百炼托管的第三方模型 DeepSeek V4/V4.1、GLM、Kimi、MiniMax、智谱等）：
 *     <ul>
 *       <li><b>Token Plan</b>：{@code https://token-plan.cn-beijing.maas.aliyuncs.com/compatible-mode/v1}
 *           （新加坡 {@code https://token-plan.ap-southeast-1.maas.aliyuncs.com/compatible-mode/v1}），
 *           API Key 形如 {@code sk-sp-...}</li>
 *       <li><b>按量付费</b>：{@code https://dashscope.aliyuncs.com/compatible-mode/v1}（旧域名）或
 *           {@code https://{WorkspaceId}.{region}.maas.aliyuncs.com/compatible-mode/v1}
 *           （北京/新加坡/弗吉尼亚/东京/法兰克福/香港），API Key 形如 {@code sk-...}</li>
 *       <li><b>Coding Plan</b>：{@code https://coding.dashscope.aliyuncs.com/v1}</li>
 *       <li><b>千问AI平台</b>：{@code https://maas.qianwenaiapi.com/compatible-mode/v1}</li>
 *     </ul></li>
 *   <li><b>不适用</b>：DeepSeek 官方 API（用 {@code deepseek}）、火山方舟上的 DeepSeek（用 {@code volcengine}）、
 *       任意第三方 OpenAI 兼容中转（用 {@code openai}）</li>
 * </ul>
 *
 * <h3>Token Plan 与按量付费的关键差异（2026-12 官方文档）</h3>
 * <ul>
 *   <li><b>凭证与 Base URL 严格配套、不可混用</b>：{@code sk-sp-} + token-plan 域名；
 *       通用 {@code sk-} + dashscope / workspace 域名。混用直接 401 / 403（官方 FAQ「鉴权与配置」）。</li>
 *   <li><b>联网搜索 / 网页抓取</b>：Token Plan 只有「模型内置工具」——必须走 <b>Responses API</b>
 *       （{@code {baseUrl}/responses}）的 {@code web_search} / {@code web_extractor} 工具，按 Credits 抵扣；
 *       Chat Completions 的 {@code enable_search} 在 Token Plan 上<b>不会触发搜索</b>（官方「模型内置工具」：
 *       「若所用客户端仅支持 OpenAI Chat Completions 协议，模型不会自动调用这些内置工具」）。
 *       按量付费两种都支持：Chat Completions 的 {@code enable_search} / {@code search_options}，或 Responses。
 *       结构化的搜索 / 抓取入口见 {@link BailianToolsApiClient}。</li>
 *   <li><b>思考参数</b>（百炼扩展参数，直接放请求体顶层）：{@code enable_thinking}（bool）/
 *       {@code thinking_budget}（1–262144）/ {@code reasoning_effort}。混合思考模型（含 deepseek-v4-pro /
 *       deepseek-v4.1-flash）用 {@code enable_thinking=false} 关闭思考；仅思考模型（如 glm-5.3）
 *       传 false 会失败。{@code qwen4-max} 不能同时设置 {@code reasoning_effort} 与 {@code thinking_budget}。</li>
 *   <li><b>reasoning_content 回传</b>：官方「多轮对话」明确——默认<b>不要</b>把 assistant 的
 *       {@code reasoning_content} 放回 messages（可能导致请求报错）；例外是 {@code preserve_thinking}
 *       默认开启的模型（qwen4-max / qwen3.8-max / qwen3.8-flash / qwen3.7-max / qwen3.7-plus /
 *       qwen3.6-plus / qwen3.7-flash / qwen3.6-flash / kimi-k2.6 / kimi-k2.7-code …），
 *       要求<b>完整</b>回传历史 reasoning_content。本适配器：非上述模型在请求出口移除该字段
 *       （不补空串——百炼没有 DeepSeek 官方那种「字段缺失即 400」的强校验）。</li>
 *   <li><b>非流式请求</b>：官方错误码明确「非流式输出调用了思考模式模型」的解法是：把
 *       {@code enable_thinking} 设为 false（或改用流式）；而深度思考模型（deepseek-v4.1-flash /
 *       deepseek-v4-pro / qwen3.6+ 等）默认开启思考。本适配器对<b>所有非流式请求</b>强制
 *       {@code enable_thinking=false} 并剥掉 thinking_budget / reasoning_effort / enable_search
 *       —— 否则非流式压缩要么 400（parameter.enable_thinking must be set to false for
 *       non-streaming calls），要么默认思考几万 token 导致 45 秒超时。</li>
 * </ul>
 *
 * <h3>协议要点（官方：OpenAI 兼容 Chat 接口）</h3>
 * <ul>
 *   <li>端点：{@code {baseUrl}/chat/completions}；Base URL 形如
 *       {@code https://dashscope.aliyuncs.com/compatible-mode/v1}、{@code https://{WorkspaceId}.cn-beijing.maas.aliyuncs.com/compatible-mode/v1}、
 *       {@code https://token-plan.cn-beijing.maas.aliyuncs.com/compatible-mode/v1}</li>
 *   <li>认证：{@code Authorization: Bearer <API Key>}（API Key 按地域创建，跨地域会 401）</li>
 *   <li>流式用量：官方要求显式 {@code stream_options={"include_usage": true}}，
 *       用量出现在 {@code data: [DONE]} 之前那个 {@code choices} 为空的收尾帧里。</li>
 *   <li>SSE：与 OpenAI Chat Completions 兼容，思考内容位于 {@code delta.reasoning_content}。</li>
 *   <li>图片：OpenAI 风格 {@code image_url} 内容块（data URI 必须带 {@code base64} 前缀，如
 *       {@code data:image/png;base64,...}，单文件 ≤10MB）；{@code image_url.detail} 百炼未声明，剔除。</li>
 * </ul>
 *
 * <h3>thinkingMode 映射</h3>
 * <table>
 *   <tr><td>non-thinking</td><td>→ enable_thinking=false</td></tr>
 *   <tr><td>thinking / thinking_low / thinking_high</td><td>→ enable_thinking=true（+ thinking_budget，如配置）</td></tr>
 *   <tr><td>thinking_max</td><td>→ enable_thinking=true + thinking_budget（取配置或默认 8192）</td></tr>
 *   <tr><td>空 / auto</td><td>→ 不下发（交给模型默认策略）</td></tr>
 * </table>
 * <p>以上参数用于流式请求；<b>非流式请求强制 {@code enable_thinking=false}</b> 并剥离 budget 等
 * （非流式调思考模型会被官方 400，且思考默认开启会造成阻塞超时，见上文「非流式请求」）。</p>
 */
@Slf4j
public class BailianClient extends AbstractLLMClient {

    /** 百炼默认 Base URL（北京地域，旧域名仍可用） */
    public static final String DEFAULT_BASE_URL = "https://dashscope.aliyuncs.com/compatible-mode/v1";

    /** 请求模板标识（主名） */
    public static final String TEMPLATE = "bailian";

    private static final String CHAT_SUFFIX = "/chat/completions";
    private static final String RESPONSES_SUFFIX = "/responses";

    /** thinking_max 且未配置 budget 时使用的思考上限 */
    private static final int DEFAULT_MAX_THINKING_BUDGET = 8192;

    /**
     * {@code preserve_thinking} 默认开启、要求完整回传历史 {@code reasoning_content} 的模型前缀
     * （官方「深度思考 / OpenAI 兼容 Chat」文档：qwen4-max / qwen3.8-max / qwen3.8-flash 默认 true）。
     */
    private static final List<String> PRESERVE_THINKING_PREFIXES = List.of(
            "qwen4-max",
            "qwen3.8-max",
            "qwen3.8-flash",
            "qwen3.7-max",
            "qwen3.7-plus",
            "qwen3.6-plus",
            "qwen3.7-flash",
            "qwen3.6-flash",
            "kimi-k2.6",
            "kimi-k2.7-code"
    );

    private final String chatEndpoint;

    /** 是否 Token Plan 专属端点（决定 Chat Completions 的 enable_search 是否下发） */
    private final boolean tokenPlanEndpoint;

    /** 是否开启对话级联网搜索（enable_search，按量付费 Chat Completions 才支持） */
    private final boolean enableSearch;

    /** 思考预算（可空；为空时不主动限制） */
    private final Integer thinkingBudget;

    public BailianClient(WebClient webClient, ObjectMapper objectMapper, String providerCode, String baseUrl,
                         boolean enableSearch, Integer thinkingBudget) {
        super(webClient, objectMapper, providerCode);
        this.chatEndpoint = resolveChatEndpoint(baseUrl);
        this.tokenPlanEndpoint = isTokenPlanEndpoint(baseUrl);
        this.enableSearch = enableSearch;
        this.thinkingBudget = thinkingBudget;
        log.info("阿里百炼客户端初始化: provider={}, endpoint={}, tokenPlan={}, enableSearch={}, thinkingBudget={}",
                providerCode, chatEndpoint, tokenPlanEndpoint, enableSearch, thinkingBudget);
    }

    @Override
    public String getChatEndpoint() {
        return chatEndpoint;
    }

    // ==================== 端点解析 ====================

    /** 归一化 Base URL：空则默认，去尾部斜杠 */
    private static String normalizeBase(String baseUrl) {
        String base = (baseUrl == null || baseUrl.isBlank()) ? DEFAULT_BASE_URL : baseUrl.trim();
        return base.replaceAll("/+$", "");
    }

    /**
     * 解析百炼 Chat Completions 完整端点（绝对 URL）。
     *
     * <ul>
     *   <li>{@code https://dashscope.aliyuncs.com/compatible-mode/v1} → {@code .../compatible-mode/v1/chat/completions}</li>
     *   <li>{@code https://dashscope.aliyuncs.com} → 自动补 {@code /compatible-mode/v1}</li>
     *   <li>{@code https://coding.dashscope.aliyuncs.com/v1} → {@code .../v1/chat/completions}</li>
     *   <li>已含 {@code /chat/completions} → 原样使用（代理网关 / 中转站）</li>
     * </ul>
     *
     * <p>包级可见：便于单元测试覆盖。</p>
     */
    static String resolveChatEndpoint(String baseUrl) {
        String base = normalizeBase(baseUrl);
        if (base.endsWith(CHAT_SUFFIX)) {
            return base;
        }
        if (base.contains("/compatible-mode/v1") || base.matches(".*/v\\d+$")) {
            return base + CHAT_SUFFIX;
        }
        return base + "/compatible-mode/v1" + CHAT_SUFFIX;
    }

    /**
     * 解析百炼 Responses API 端点（模型内置工具 web_search / web_extractor 的入口）：
     * {@code {compatible-mode base}/responses}。
     *
     * <p>包级可见：{@link BailianToolsApiClient} 与单元测试共用。</p>
     */
    static String resolveResponsesEndpoint(String baseUrl) {
        String base = normalizeBase(baseUrl);
        if (base.endsWith(RESPONSES_SUFFIX)) {
            return base;
        }
        if (base.endsWith(CHAT_SUFFIX)) {
            base = base.substring(0, base.length() - CHAT_SUFFIX.length());
        }
        if (base.contains("/compatible-mode/v1") || base.matches(".*/v\\d+$")) {
            return base + RESPONSES_SUFFIX;
        }
        return base + "/compatible-mode/v1" + RESPONSES_SUFFIX;
    }

    /** 是否 Token Plan 专属端点（域名/路径含 token-plan） */
    static boolean isTokenPlanEndpoint(String baseUrl) {
        if (baseUrl == null || baseUrl.isBlank()) {
            return false;
        }
        return baseUrl.toLowerCase(Locale.ROOT).contains("token-plan");
    }

    // ==================== 请求体构建 ====================

    @Override
    protected Map<String, Object> buildThinkingParams(String thinkingMode) {
        Map<String, Object> params = new HashMap<>();
        // 统一档位归一化：none / low / medium / high / max / ""(auto)
        String canonical = AbstractLLMClient.normalizeThinkingMode(thinkingMode);

        if (EFFORT_AUTO.equals(canonical)) {
            // 不下发：由模型默认策略决定（混合思考模型默认可能思考/不思考）
            return params;
        }
        if (EFFORT_NONE.equals(canonical)) {
            params.put("enable_thinking", false);
            return params;
        }

        // low / medium / high / max 一律开启思考
        params.put("enable_thinking", true);
        if (thinkingBudget != null && thinkingBudget > 0) {
            // 显式配置的预算优先（便于精细控制）
            params.put("thinking_budget", thinkingBudget);
        } else if (EFFORT_MAX.equals(canonical)) {
            // 仅最深档主动给预算；其余档沿用服务端默认，避免对不支持该字段的模型下发未知参数
            params.put("thinking_budget", DEFAULT_MAX_THINKING_BUDGET);
        }
        return params;
    }

    /**
     * 阿里云百炼的 OpenAI 兼容模式<b>默认不返回</b>流式用量，
     * 官方文档要求显式设置 {@code stream_options={"include_usage": true}}，
     * 用量随后出现在 {@code data: [DONE]} 之前那个 {@code choices} 为空的收尾帧里。
     * 不开启则成本看板对百炼模型完全没有数据。
     */
    @Override
    protected boolean requiresStreamUsageOption() {
        return true;
    }

    @Override
    protected void customizeRequest(Map<String, Object> request,
                                    List<Map<String, Object>> messages,
                                    String model,
                                    Double temperature,
                                    String thinkingMode,
                                    boolean stream,
                                    List<Map<String, Object>> tools) {
        // ===== 1. 非流式请求：强制关闭思考（只留 enable_thinking=false） =====
        //  官方错误码（400）：
        //    「parameter.enable_thinking must be set to false for non-streaming calls /
        //      parameter.enable_thinking only support stream call」
        //    原因：使用非流式输出方式调用了思考模式模型。
        //    官方解法：把 enable_thinking 设为 false，或改用流式调用。
        //  而百炼的混合思考模型（deepseek-v4.1-flash / deepseek-v4-pro / qwen3.6+ 等）**默认开启思考**：
        //  非流式下若不显式关思考，要么直接 400，要么模型先吐几万 token 思考链、等全生成完才返回
        //  —— 上下文压缩（blocking 调用，45s 超时）就是这样超时失败的。
        //  因此非流式请求：强行 enable_thinking=false，并剥掉其余百炼扩展参数（budget / effort / search）。
        if (!stream) {
            request.remove("thinking_budget");
            request.remove("reasoning_effort");
            request.remove("enable_search");
            request.remove("search_options");
            request.put("enable_thinking", false);
        }

        // ===== 2. 对话级联网搜索（仅按量付费 Chat Completions 支持） =====
        //  Token Plan 的内置工具只在 Responses API 触发（BailianToolsApiClient 提供），
        //  Chat Completions 的 enable_search 在 Token Plan 上不生效，不下发以免未知参数被拒。
        if (stream && enableSearch && !tokenPlanEndpoint) {
            request.put("enable_search", true);
            Map<String, Object> searchOptions = new HashMap<>();
            searchOptions.put("forced_search", false);
            request.put("search_options", searchOptions);
        }

        // ===== 3. 图片块 detail 字段百炼未声明，剔除避免严格校验 =====
        stripImageDetail(messages);

        // ===== 4. reasoning_content 回传策略 =====
        //  官方「多轮对话」：默认不要包含 reasoning_content（可能导致请求报错）；
        //  preserve_thinking 默认开启的模型例外，需完整回传 → 这类模型保持原样。
        List<Map<String, Object>> cleaned = stripReasoningPassback(messages, model);
        if (cleaned != messages) {
            request.put("messages", cleaned);
        }

        // ===== 5. 清理其他 Provider 的残留参数（百炼用 max_tokens） =====
        request.remove("max_completion_tokens");
    }

    /**
     * 判断该模型是否要求完整回传历史 {@code reasoning_content}（preserve_thinking 默认开启）。
     * 包级可见：便于单元测试覆盖。
     */
    static boolean requiresReasoningPassback(String model) {
        if (model == null || model.isBlank()) {
            return false;
        }
        String m = model.trim().toLowerCase(Locale.ROOT);
        for (String prefix : PRESERVE_THINKING_PREFIXES) {
            if (m.startsWith(prefix)) {
                return true;
            }
        }
        return false;
    }

    /**
     * 移除 assistant 消息中的 {@code reasoning_content} 字段（copy-on-write，不修改调用方消息）。
     *
     * <p>对 {@link #requiresReasoningPassback(String)} 返回 true 的模型原样返回；
     * 没有该字段时也原样返回（不产生无意义拷贝）。</p>
     */
    @SuppressWarnings("unchecked")
    static List<Map<String, Object>> stripReasoningPassback(List<Map<String, Object>> messages, String model) {
        if (messages == null || messages.isEmpty() || requiresReasoningPassback(model)) {
            return messages;
        }
        boolean any = false;
        for (Map<String, Object> message : messages) {
            if (message != null && "assistant".equals(message.get("role"))
                    && message.containsKey("reasoning_content")) {
                any = true;
                break;
            }
        }
        if (!any) {
            return messages;
        }
        List<Map<String, Object>> copy = new ArrayList<>(messages.size());
        for (Map<String, Object> message : messages) {
            if (message != null && "assistant".equals(message.get("role"))
                    && message.containsKey("reasoning_content")) {
                Map<String, Object> item = new HashMap<>(message);
                item.remove("reasoning_content");
                copy.add(item);
            } else {
                copy.add(message);
            }
        }
        return copy;
    }

    /**
     * 请求发送前的最后一道处理：与 DeepSeekClient 恰好相反 —— 移除 assistant 的
     * {@code reasoning_content}（preserve_thinking 模型除外），而不是补空串。
     *
     * <p>为什么必须覆写：主对话链路与工具循环续跑直接 {@code webClient.bodyValue(requestBody)}
     * 发送（不经过 {@link #buildRequestBody}），但两处都会调用 {@code ensureReasoningContent}。
     * 工具循环里新建的 assistant 消息（ReasoningPassback.putCurrentTurn）会带 reasoning_content，
     * 若不在这个钩子里同步移除，百炼会按「默认不应回传 reasoning_content」的规则报 400。</p>
     */
    @Override
    @SuppressWarnings("unchecked")
    public Map<String, Object> ensureReasoningContent(Map<String, Object> requestBody) {
        if (requestBody == null) {
            return null;
        }
        Object rawMessages = requestBody.get("messages");
        if (!(rawMessages instanceof List<?> list)) {
            return requestBody;
        }
        Object model = requestBody.get("model");
        List<Map<String, Object>> stripped = stripReasoningPassback(
                (List<Map<String, Object>>) list, model == null ? null : String.valueOf(model));
        if (stripped == list) {
            return requestBody;
        }
        Map<String, Object> copy = new HashMap<>(requestBody);
        copy.put("messages", stripped);
        return copy;
    }

    /*
      ⚠️ 这里刻意【不覆写】requiresReasoningPadding()（保持基类默认 false）。

      百炼官方「多轮对话」明确：默认不要把 assistant 的 reasoning_content 放回 messages，
      可能导致请求报错 —— 与 DeepSeek 官方「字段缺失即 400」的强校验完全相反。
      因此本适配器在请求出口主动【移除】该字段（见 customizeRequest 第 4 步），
      而不是像 DeepSeekClient 那样补空串占位。
     */
}
