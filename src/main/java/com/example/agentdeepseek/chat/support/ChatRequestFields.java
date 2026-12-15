package com.example.agentdeepseek.chat.support;

import com.example.agentdeepseek.llm.support.LLMClient;

import java.util.List;
import java.util.Map;

/**
 * 对话请求字段读取（批次 12d-2 从 DeepSeekServiceImpl 抽出）。
 *
 * <p>这一组方法都在读「apiRequest 这个 Map 里的内部字段」（下划线开头的那些），
 * 比如 {@code _estimatedPromptTokens} / {@code _llmClient} / {@code _imageBlocks}。
 * 它们只做「读 + 默认值」，不碰任何状态，因此集中在这里、全部 static。</p>
 *
 * <p>从 6421 行的中枢搬出来后，行为由 {@code ChatRequestFieldsTest} 锁住 ——
 * 移动的是代码位置，不是行为。</p>
 */
public final class ChatRequestFields {

    private ChatRequestFields() {
        // 工具类，禁止实例化
    }

    /**
     * 读取「发送前估算值」（由工具循环/主链路写入 {@code _estimatedPromptTokens}）。
     *
     * <p>缺失时返回 0，表示本次不做校准（例如没有埋点的旧路径）。</p>
     */
    public static int readEstimatedPromptTokens(Map<String, Object> apiRequest) {
        if (apiRequest == null) {
            return 0;
        }
        Object value = apiRequest.get("_estimatedPromptTokens");
        return value instanceof Number number ? number.intValue() : 0;
    }

    /**
     * 读取「tools 定义的 raw token 估算」（由 prepareConversationContext 写入 {@code _toolsRawTokens}）。
     *
     * <p>异步预压缩用它把统计口径补齐为「messages raw + tools raw」，与请求前守卫、
     * 工具循环守卫保持一致；缺失时返回 0（退化为仅 messages 口径）。</p>
     */
    public static int readToolsRawTokens(Map<String, Object> apiRequest) {
        if (apiRequest == null) {
            return 0;
        }
        Object value = apiRequest.get("_toolsRawTokens");
        return value instanceof Number number ? number.intValue() : 0;
    }

    /**
     * 读取「本次请求体字符数」（由 handleStreamingPhase 写入 {@code _requestChars}）。
     *
     * <p>用于 usage 帧丢失时的兜底校准：{@code TokenEstimator.estimateFromRequestChars(int)}
     * 把它换算成真实 token 的经验值。缺失时返回 0，表示本条观测不可用。</p>
     */
    public static int readRequestChars(Map<String, Object> apiRequest) {
        if (apiRequest == null) {
            return 0;
        }
        Object value = apiRequest.get("_requestChars");
        return value instanceof Number number ? number.intValue() : 0;
    }

    /**
     * 从 API 请求体中解析本次调用实际使用的 Provider 编码。
     *
     * <p>请求体里的 {@code _llmClient} 是内部字段（发送前会被剔除）。选择它的理由：
     * 它代表「本次真正要请求的平台」，比读全局默认 Provider 更准确——用户可以为
     * 不同会话/Agent 绑定不同 Provider，只有从这里取到才能正确套用各自的上下文上限
     * （见 {@code DeepSeekConfig.resolveMaxContextTokens(String)}）。</p>
     *
     * @param apiRequest API 请求体（可为 null）
     * @return Provider 编码；取不到时返回 {@code null}，此时各处回退全局上限
     */
    public static String resolveProviderCode(Map<String, Object> apiRequest) {
        if (apiRequest == null) {
            return null;
        }
        Object client = apiRequest.get("_llmClient");
        if (client instanceof LLMClient llmClient) {
            return llmClient.getProviderCode();
        }
        return null;
    }

    /**
     * M3：从 API 请求中提取图像块（供工具循环重建消息时复用；不存在/为空返回空列表）。
     */
    @SuppressWarnings("unchecked")
    public static List<Map<String, Object>> extractImageBlocks(Map<String, Object> apiRequest) {
        Object obj = apiRequest.get("_imageBlocks");
        if (obj instanceof List<?> list && !list.isEmpty()) {
            return (List<Map<String, Object>>) list;
        }
        return List.of();
    }

    /**
     * 缓存保护：取本次请求下发的工具定义 JSON（顺序参与指纹，顺序变化即视为变化）。
     */
    public static String extractToolsJsonForFingerprint(Map<String, Object> requestBody) {
        Object tools = requestBody.get("tools");
        return tools == null ? "" : tools.toString();
    }
}
