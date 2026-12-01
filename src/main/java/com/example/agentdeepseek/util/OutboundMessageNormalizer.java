package com.example.agentdeepseek.util;

import com.example.agentdeepseek.common.enums.ContextMode;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 出站消息形态的唯一构造 / 规范化入口（内存态与跨轮重建态共用）。
 *
 * <p><b>为什么必须有这个类</b>：DeepSeek 上下文缓存按「请求前缀」命中。同一条消息在
 * ①「当轮工具循环写入内存」与 ②「下一轮从 DB 重建」两条链路上，只要有一个字段的
 * 存在性、顺序或值不同，<b>从该条起后面全部按未命中重新 prefill</b>。历史实测：
 * 跨轮首枪 miss 量恰好等于上一整轮工具循环产生的内容量（13~16 万 token）。</p>
 *
 * <p>本类把「形态」收敛为三条硬约束：</p>
 * <ol>
 *   <li><b>字段顺序固定</b>：统一用 {@link LinkedHashMap}，顺序见各方法注释；</li>
 *   <li><b>字段存在性固定</b>：assistant 的 content 空则省略（两链路一致），
 *       tool 的 content / tool_call_id 永远存在且 null 归一为 ""；</li>
 *   <li><b>非协议字段过滤</b>：{@code tool_name} 等内部展示字段一律不进入请求体
 *       （重建态本来就没有，保留会让每一条 tool 消息都产生差异）。</li>
 * </ol>
 */
public final class OutboundMessageNormalizer {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private OutboundMessageNormalizer() {
    }

    /**
     * 构造 assistant(tool_calls) 消息。
     *
     * <p>字段顺序：{@code role → content? → tool_calls → reasoning_content}。
     * content 为空时省略字段（与历史重建的判定完全一致）。</p>
     *
     * @param content   本轮模型返回的正文（可为 null / 空）
     * @param reasoning 本轮模型返回的思考内容（可为 null；字段一定存在）
     * @param toolCalls 工具调用 JSON 树（会做规范化，消除当轮累积态与 DB 反序列化态的格式差异）
     * @param mode      本次请求实际生效的上下文模式（务必传请求生效值）
     */
    public static Map<String, Object> assistantWithToolCalls(String content,
                                                             String reasoning,
                                                             JsonNode toolCalls,
                                                             ContextMode mode) {
        Map<String, Object> message = new LinkedHashMap<>();
        message.put("role", "assistant");
        if (content != null && !content.isEmpty()) {
            message.put("content", content);
        }
        if (toolCalls != null && !toolCalls.isNull() && !toolCalls.isMissingNode()) {
            message.put("tool_calls", canonicalToolCalls(toolCalls));
        }
        // 统一走 ReasoningPassback：字段一定存在，值由 mode 决定
        ReasoningPassback.putHistory(message, reasoning, mode);
        return message;
    }

    /**
     * 构造 tool 消息。
     *
     * <p>字段顺序：{@code role → tool_call_id → content}。tool_call_id / content 永远存在
     * （null 归一为 ""），与跨轮重建（strip 后为空串）逐字节一致。</p>
     *
     * <p><b>绝不携带 {@code tool_name}</b>：它是落库展示用的内部字段，一旦进入请求体，
     * 重建态就会缺这个字段，导致该条之后的所有前缀失效。</p>
     */
    public static Map<String, Object> toolResult(String toolCallId, String content) {
        Map<String, Object> message = new LinkedHashMap<>();
        message.put("role", "tool");
        message.put("tool_call_id", toolCallId != null ? toolCallId : "");
        message.put("content", content != null ? content : "");
        return message;
    }

    /**
     * tool_calls 规范化：JSON 树 → 紧凑文本 → JSON 树。
     *
     * <p>保证「当轮 SSE 累积出来的 ObjectNode」与「DB 反序列化出来的 JsonNode」在
     * 字段顺序、空白、转义上完全一致；异常时原样返回，绝不阻断主链路。</p>
     */
    public static JsonNode canonicalToolCalls(JsonNode toolCalls) {
        if (toolCalls == null || toolCalls.isNull() || toolCalls.isMissingNode()) {
            return toolCalls;
        }
        try {
            return MAPPER.readTree(MAPPER.writeValueAsString(toolCalls));
        } catch (Exception e) {
            return toolCalls;
        }
    }

    /**
     * 出站前的最后一道形态收敛（幂等）：把任意来源的消息重排为固定字段顺序，
     * 并丢弃非协议字段（{@code tool_name}、{@code _xxx} 等）。
     *
     * <p><b>为什么放在发送口而不是构造点</b>：工具循环内消息由 5 条不同路径追加，
     * 逐处改造容易漏；发送口是唯一必经之路，在这里收敛可以保证「无论内存态长什么样，
     * 出站形态都等于重建态的形态」。</p>
     *
     * <p>字段顺序：</p>
     * <ul>
     *   <li>assistant：role → content? → tool_calls? → reasoning_content</li>
     *   <li>tool：role → tool_call_id → content</li>
     *   <li>其它（system / user / latest_reminder）：role → content?</li>
     * </ul>
     */
    public static Map<String, Object> reorder(Map<?, ?> raw) {
        if (raw == null) {
            return null;
        }
        Object roleObj = raw.get("role");
        String role = roleObj != null ? roleObj.toString() : "";
        Map<String, Object> out = new LinkedHashMap<>();

        if ("assistant".equals(role)) {
            out.put("role", role);

            Object content = raw.get("content");
            if (content != null && !isJsonNull(content) && !String.valueOf(content).isEmpty()) {
                out.put("content", content);
            }

            Object toolCalls = raw.get("tool_calls");
            if (toolCalls instanceof JsonNode tcNode) {
                if (!tcNode.isNull() && !tcNode.isMissingNode()) {
                    // 与重建态同一份规范化：消除当轮累积态与 DB 反序列化态的格式差异
                    out.put("tool_calls", canonicalToolCalls(tcNode));
                }
            } else if (toolCalls != null) {
                out.put("tool_calls", toolCalls);
            }

            // 字段必须存在（DeepSeek thinking 模式强校验）；非字符串（null/NullNode）一律归一空串
            Object reasoning = raw.get(ReasoningPassback.FIELD);
            out.put(ReasoningPassback.FIELD, reasoning instanceof String s ? s : "");
            return out;
        }

        if ("tool".equals(role)) {
            out.put("role", role);
            Object toolCallId = raw.get("tool_call_id");
            out.put("tool_call_id", toolCallId != null && !isJsonNull(toolCallId) ? toolCallId : "");
            Object content = raw.get("content");
            out.put("content", content != null && !isJsonNull(content) ? content : "");
            return out;
        }

        // system / user / latest_reminder 等：只保留协议字段 role + content。
        // 其余字段（latest_reminder、name、_messageType 等内部/扩展字段）一律不进入请求体，
        // 与跨轮重建态（只重建 role/content）保持逐字节一致。
        out.put("role", role);
        Object content = raw.get("content");
        if (content != null && !isJsonNull(content)) {
            out.put("content", content);
        }
        return out;
    }

    /** JSON NullNode 与 Java null 语义等价，统一按「无值」处理 */
    private static boolean isJsonNull(Object value) {
        return value instanceof JsonNode node && node.isNull();
    }
}
