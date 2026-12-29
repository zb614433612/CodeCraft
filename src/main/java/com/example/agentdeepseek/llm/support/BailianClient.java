package com.example.agentdeepseek.llm.support;

import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.extern.slf4j.Slf4j;
import org.springframework.web.reactive.function.client.WebClient;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;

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
 *   <li><b>reasoning_content 回传</b>：百炼把历史 {@code reasoning_content} 当作<b>多轮上下文的一部分</b>，
 *       由 {@code preserve_thinking} 控制模型「是否读取」（官方「深度思考 → 传递思考过程」原文：
 *       「多轮对话中，preserve_thinking 控制模型是否读取历史 assistant 消息中的 reasoning_content。
 *       设为 true 后，这些思考内容会拼接到下一轮输入。客户端需在请求的 messages 中提供历史
 *       assistant 消息及其 reasoning_content。各型号的默认值以 Chat Completions 参数说明为准。」）。
 *       因此本适配器<b>一律原样回传</b>（不删、不改写），缺失时由基类补空串占位
 *       （见 {@link #requiresReasoningPadding()}）。<b>不要</b>再按「默认不许回传、否则 400」删字段
 *       —— 那是 5.0.0 的错误理解（查无官方原文），曾导致模型每轮看不到自己的思考链。</li>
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
 * <h3>auto 模型（Token Plan 的自动路由档位）</h3>
 * <p>实测 2026-12-21（{@code token-plan.cn-beijing.maas.aliyuncs.com} 与
 * {@code token-plan.maas.qianwenaiapi.com} 两端点行为一致，同一把 {@code sk-sp-} Key 通用）：</p>
 * <ul>
 *   <li><b>不支持（下发即 400）</b>：{@code temperature} / {@code top_p} / {@code stop} /
 *       {@code presence_penalty} / {@code thinking_budget} —— 报错原文
 *       「auto does not support parameter(s): …; please remove them from your request」；</li>
 *   <li><b>可用</b>：{@code tools} / {@code tool_choice}（{@code none} 真实生效）/ {@code parallel_tool_calls} /
 *       {@code enable_thinking}（非流式也放行）/ {@code reasoning_effort} / {@code frequency_penalty} /
 *       {@code seed} / {@code max_tokens} / {@code response_format} / 图片（{@code image_url}，边长需 &gt; 10px）/
 *       流式 {@code stream_options.include_usage}；</li>
 *   <li>响应 {@code model} 恒回显 {@code auto}，不告知实际档位；</li>
 *   <li><b>裁剪点</b>：{@link #customizeRequest}（构建期）与 {@link #ensureReasoningContent}
 *       （发送前兜底 —— 主链路 / 工具循环 / 压缩都走它）—— 只在模型名是 auto 时动手。</li>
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
     * 百炼「自动路由」模型名（Token Plan 的 {@code auto}，智能模式自动档位）：
     * 平台按任务复杂度在 经济 / 均衡 / 性能 之间自动选档。
     */
    private static final Set<String> AUTO_MODELS = Set.of("auto");

    /**
     * {@code auto} 模型<b>不支持</b>、下发即 400 的请求参数（2026-12-21 实测，两个 Token Plan 端点一致）。
     *
     * <p>报错原文：{@code auto does not support parameter(s): stop, top_p, temperature,
     * presence_penalty; please remove them from your request}。</p>
     *
     * <p>⚠️ 不要把 {@code tool_choice} 加进来：官方文档写「不支持」，但实测<b>可用且生效</b>
     * （设为 {@code none} 真的不发工具调用）；{@code tools} / {@code enable_thinking} /
     * {@code reasoning_effort} 同样可用。</p>
     */
    private static final List<String> AUTO_UNSUPPORTED_PARAMS =
            List.of("temperature", "top_p", "stop", "presence_penalty", "thinking_budget");

    /** auto 参数裁剪只在首次记 info（之后 debug），避免每个请求刷屏 */
    private final AtomicBoolean autoStripLogged = new AtomicBoolean(false);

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

    // ==================== auto 模型参数裁剪 ====================

    /** 是否百炼 auto（自动路由）模型：去空白 + 大小写不敏感比较 */
    static boolean isAutoModel(String model) {
        return model != null && AUTO_MODELS.contains(model.trim().toLowerCase(Locale.ROOT));
    }

    /**
     * 把 auto 模型不支持的参数从请求体里剔除（copy-on-write：有剔除才返回副本，不改入参）。
     *
     * @param request 请求体（{@code model} 字段已在其中）
     * @return 剔除后的请求体；非 auto 或无需剔除时返回入参本身
     */
    private Map<String, Object> stripAutoUnsupportedParams(Map<String, Object> request) {
        if (request == null) {
            return null;
        }
        Object model = request.get("model");
        if (!isAutoModel(model == null ? null : String.valueOf(model))) {
            return request;
        }
        List<String> removed = new ArrayList<>();
        for (String key : AUTO_UNSUPPORTED_PARAMS) {
            if (request.containsKey(key)) {
                removed.add(key);
            }
        }
        if (removed.isEmpty()) {
            return request;
        }
        Map<String, Object> copy = new HashMap<>(request);
        removed.forEach(copy::remove);
        if (autoStripLogged.compareAndSet(false, true)) {
            log.info("[{}] auto 模型不支持 {}，已从请求体剔除（下发即 400）", getProviderCode(), removed);
        } else {
            log.debug("[{}] auto 模型已剔除不支持参数：{}", getProviderCode(), removed);
        }
        return copy;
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

        // ===== 4. 清理其他 Provider 的残留参数（百炼用 max_tokens） =====
        request.remove("max_completion_tokens");

        // ===== 5. auto 模型：剔除它明确不支持的参数（下发即 400） =====
        //  实测 2026-12-21（Token Plan 两端点一致）：temperature / top_p / stop / presence_penalty /
        //  thinking_budget 会被 400 拒绝；tools / tool_choice / enable_thinking / reasoning_effort 可用，保持下发。
        //  注意：customizeRequest 只看得到构建期的参数，发送前才被写回的那些参数由
        //  ensureReasoningContent（发送前最后一道兜底）再裁一次。
        if (isAutoModel(model)) {
            AUTO_UNSUPPORTED_PARAMS.forEach(request::remove);
        }

        // ★ 这里【不要】改动 assistant 消息的 reasoning_content：
        //   百炼把历史思考链当作多轮上下文的一部分（preserve_thinking 只决定模型读不读，默认值看型号），
        //   删掉它模型就看不到自己上一轮的推理。缺失时的兜底由 requiresReasoningPadding() 负责。
    }

    /**
     * 请求出口处理 assistant 的 {@code reasoning_content}：<b>已有值原样保留（不删、不改写）</b>，
     * <b>缺失时补空串占位</b> —— 与 {@code DeepSeekClient} 同一套兜底（基类
     * {@code padReasoningContent}：copy-on-write、只补空串；与 v4.8.7 千问适配器行为一致）。
     *
     * <p><b>依据（阿里云百炼《深度思考 → 传递思考过程》，页面更新 2026-12-15）原文</b>：
     * 「多轮对话中，{@code preserve_thinking} 控制模型是否读取历史 assistant 消息中的
     * {@code reasoning_content}。设为 true 后，这些思考内容会拼接到下一轮输入。客户端需在请求的
     * messages 中提供历史 assistant 消息及其 {@code reasoning_content}。各型号的默认值以 Chat
     * Completions 参数说明为准。」「对于支持此参数的 Qwen3.8 Max、Qwen3.7、Qwen3.6 和 Kimi 型号，
     * 若历史消息中不包含 reasoning_content，开启此参数不会报错。」
     * 即：思考链是<b>多轮上下文的一部分</b>，是否被读取由开关与型号默认值决定（GLM 侧同义开关
     * {@code clear_thinking} 更写明「默认 false = 保留历史 reasoning_content 并随上下文提供给模型」）。
     * 百炼托管的 deepseek 系（deepseek-v4.1-flash / deepseek-v4-pro）参数表里没有该开关，
     * 按 DeepSeek 原厂协议走 —— 思考链就是模型的工作记忆。</p>
     *
     * <p><b>⚠️ 不要再把该字段删掉</b>：5.0.0 曾按「默认不许回传、否则 400」的错误理解，在请求出口
     * 剥离所有非白名单模型的 reasoning_content —— 那句结论查无官方原文（只是旧注释的转述）。
     * deepseek-v4.1-flash 的 assistant 正文极短（平均约 18 字符），查过什么、排除了什么全写在
     * 思考链里；剥离后模型每轮看不到自己的推理，只能反复重读同一批文件（见模块记录 llm-bailian）。</p>
     */
    @Override
    protected boolean requiresReasoningPadding() {
        return true;
    }

    /**
     * 发送前最后一道兜底：在基类的 reasoning_content 补齐之上，追加 <b>auto 模型参数裁剪</b>。
     *
     * <p>为什么不能只在 {@link #customizeRequest} 裁：主对话首轮、工具循环续跑、上下文压缩都是
     * 「自己改完请求体再直接 {@code bodyValue} 发送」，<b>不走</b> {@code buildRequestBody}，
     * 只有这个钩子能覆盖到发送前才写回去的参数（工具集刷新写的 {@code tool_choice}、压缩写的参数等）。</p>
     *
     * @param requestBody 原始请求体
     * @return 裁剪后的副本；无需改动时返回入参本身（copy-on-write，不改调用方持有的请求体）
     */
    @Override
    public Map<String, Object> ensureReasoningContent(Map<String, Object> requestBody) {
        return stripAutoUnsupportedParams(super.ensureReasoningContent(requestBody));
    }
}
