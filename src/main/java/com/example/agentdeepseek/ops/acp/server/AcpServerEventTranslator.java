package com.example.agentdeepseek.ops.acp.server;

import com.example.agentdeepseek.ops.acp.protocol.AcpCodec;
import com.example.agentdeepseek.ops.acp.protocol.AcpMethods;
import com.example.agentdeepseek.ops.acp.protocol.JsonRpcMessage;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.util.ArrayList;
import java.util.List;

/**
 * 后端 SSE 事件 → ACP 报文（方向 A 的「翻译层」）。
 *
 * <p>⚠️ 假设（待抓帧确认，05 §3.4）：后端 SSE 的 {@code data:} 是 JSON 对象，事件名在 {@code event}
 * 字段（缺省读 {@code type}），文本增量在 {@code content} / {@code delta} / {@code text}。字段名若与
 * 实际不符，只需改本类的 {@link #text(JsonNode, String...)} 与字段名常量，不动协议层与端点。</p>
 */
public final class AcpServerEventTranslator {

    /** 工具调用事件里可能出现的 id 字段（按优先级试） */
    private static final String[] TOOL_ID_FIELDS = {"tool_call_id", "toolCallId", "id"};
    private static final String[] TEXT_FIELDS = {"content", "delta", "text"};

    /** 从后端事件里抽出的「权限请求」信息 */
    public record PermissionAsk(String uuid, String toolName, String filePath, String question) {
    }

    /**
     * 把一条后端事件翻译成 0..n 条 {@code session/update} 通知。
     *
     * @param session 会话（用于计数：工具调用 +1）
     */
    public List<JsonRpcMessage> toUpdates(String sessionKey, JsonNode ev,
                                                                   AcpServerSession session) {
        List<JsonRpcMessage> out = new ArrayList<>();
        if (ev == null || !ev.isObject()) {
            return out;
        }
        String event = str(ev, "event", "type");
        if (event.isEmpty() || "ask_user".equals(event) || "done".equals(event)) {
            return out;   // ask_user 走 {@link #extractPermission}，done 由流结束处理
        }

        if (event.contains("tool_result") || event.contains("tool_call_result")) {
            String toolId = str(ev, TOOL_ID_FIELDS);
            String statusRaw = str(ev, "structured_status", "status");
            boolean failed = statusRaw.toLowerCase().contains("error")
                    || statusRaw.toLowerCase().contains("fail")
                    || statusRaw.toLowerCase().contains("cancel");
            ObjectNode update = updateBase(sessionKey, AcpMethods.UPDATE_TOOL_CALL_UPDATE);
            update.put("toolCallId", toolId.isEmpty() ? "tool-" + session.toolCallCount() : toolId);
            update.put("status", failed ? AcpMethods.STATUS_FAILED : AcpMethods.STATUS_COMPLETED);
            String text = text(ev, TEXT_FIELDS);
            if (!text.isEmpty()) {
                ArrayNode content = AcpCodec.mapper().createArrayNode();
                ObjectNode c = AcpCodec.mapper().createObjectNode();
                c.put("type", "text");
                c.put("text", text);
                content.add(c);
                update.set("content", content);
            }
            out.add(notification(sessionKey, update));
            return out;
        }

        if (event.contains("tool_call_start") || event.contains("tool_call")) {
            session.addToolCall();
            String toolId = str(ev, TOOL_ID_FIELDS);
            ObjectNode update = updateBase(sessionKey, AcpMethods.UPDATE_TOOL_CALL);
            update.put("toolCallId", toolId.isEmpty() ? "tool-" + session.toolCallCount() : toolId);
            update.put("title", str(ev, "tool_name", "toolName", "name"));
            update.put("kind", "tool");
            update.put("status", AcpMethods.STATUS_IN_PROGRESS);
            out.add(notification(sessionKey, update));
            return out;
        }

        if (event.contains("thinking") || event.contains("reasoning")) {
            String text = text(ev, TEXT_FIELDS);
            if (text.isEmpty()) {
                return out;
            }
            ObjectNode update = updateBase(sessionKey, AcpMethods.UPDATE_AGENT_THOUGHT_CHUNK);
            ObjectNode content = AcpCodec.mapper().createObjectNode();
            content.put("type", "text");
            content.put("text", text);
            update.set("content", content);
            out.add(notification(sessionKey, update));
            return out;
        }

        // 其余带文本的事件一律当正文增量
        String text = text(ev, TEXT_FIELDS);
        if (!text.isEmpty()) {
            ObjectNode update = updateBase(sessionKey, AcpMethods.UPDATE_AGENT_MESSAGE_CHUNK);
            ObjectNode content = AcpCodec.mapper().createObjectNode();
            content.put("type", "text");
            content.put("text", text);
            update.set("content", content);
            out.add(notification(sessionKey, update));
        }
        return out;
    }

    /**
     * 是否是「权限类 ask_user」事件；是则返回抽取出的信息，否则 null。
     */
    public PermissionAsk extractPermission(JsonNode ev) {
        if (ev == null || !ev.isObject()) {
            return null;
        }
        String event = str(ev, "event", "type");
        if (!"ask_user".equals(event)) {
            return null;
        }
        String askType = str(ev, "askType", "ask_type", "askUserType", "kind");
        if (!"permission".equalsIgnoreCase(askType)) {
            return null;   // clarification 类不是权限请求：按正文处理（不发权限请求）
        }
        String uuid = str(ev, "uuid", "questionId", "id");
        if (uuid.isEmpty()) {
            return null;
        }
        return new PermissionAsk(uuid,
                str(ev, "toolName", "tool_name", "name"),
                str(ev, "filePath", "file_path", "path"),
                str(ev, "question", "message"));
    }

    /**
     * 组装 {@code session/request_permission} 请求。
     *
     * <p><b>options 恰为两项</b>（A-02 方案①）：{@code allow_once} / {@code reject_once}；
     * 不提供 {@code allow_always}（那等于会话级免检）。</p>
     */
    public JsonRpcMessage buildPermissionRequest(JsonNode id, String sessionKey, PermissionAsk ask, String toolCallId) {
        ObjectNode params = AcpCodec.mapper().createObjectNode();
        params.put("sessionId", sessionKey);
        ObjectNode toolCall = AcpCodec.mapper().createObjectNode();
        toolCall.put("toolCallId", toolCallId);
        toolCall.put("title", firstNonEmpty(ask.toolName(), "工具调用"));
        toolCall.put("kind", "tool");
        toolCall.put("status", AcpMethods.STATUS_PENDING);
        ObjectNode rawInput = AcpCodec.mapper().createObjectNode();
        rawInput.put("path", ask.filePath() == null ? "" : ask.filePath());
        rawInput.put("question", ask.question() == null ? "" : ask.question());
        toolCall.set("rawInput", rawInput);
        params.set("toolCall", toolCall);

        ArrayNode options = AcpCodec.mapper().createArrayNode();
        ObjectNode allow = AcpCodec.mapper().createObjectNode();
        allow.put("optionId", AcpMethods.OPTION_ALLOW_ONCE);
        allow.put("name", "允许一次");
        allow.put("kind", AcpMethods.OPTION_ALLOW_ONCE);
        options.add(allow);
        ObjectNode reject = AcpCodec.mapper().createObjectNode();
        reject.put("optionId", AcpMethods.OPTION_REJECT_ONCE);
        reject.put("name", "拒绝");
        reject.put("kind", AcpMethods.OPTION_REJECT_ONCE);
        options.add(reject);
        params.set("options", options);

        return AcpCodec.request(id, AcpMethods.SESSION_REQUEST_PERMISSION, params);
    }

    private static JsonRpcMessage notification(String sessionKey, ObjectNode update) {
        ObjectNode params = AcpCodec.mapper().createObjectNode();
        params.put("sessionId", sessionKey);
        params.set("update", update);
        return AcpCodec.notification(AcpMethods.SESSION_UPDATE, params);
    }

    private static ObjectNode updateBase(String sessionKey, String sessionUpdate) {
        ObjectNode update = AcpCodec.mapper().createObjectNode();
        update.put("sessionUpdate", sessionUpdate);
        if (sessionKey == null) {
            return update;
        }
        return update;
    }

    private static String str(JsonNode ev, String... fields) {
        for (String f : fields) {
            JsonNode v = ev.get(f);
            if (v != null && !v.isNull() && v.isTextual()) {
                String s = v.asText();
                if (!s.isBlank()) {
                    return s;
                }
            }
        }
        return "";
    }

    private static String text(JsonNode ev, String... fields) {
        return str(ev, fields);
    }

    private static String firstNonEmpty(String a, String fallback) {
        return (a == null || a.isBlank()) ? fallback : a;
    }
}
