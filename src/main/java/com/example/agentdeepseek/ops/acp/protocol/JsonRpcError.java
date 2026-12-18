package com.example.agentdeepseek.ops.acp.protocol;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;

/**
 * JSON-RPC 2.0 结构化错误体（{@code error: {code, message, data?}}）。
 *
 * @param code    错误码（见 {@link AcpErrorCodes}）
 * @param message 可读原因（拒绝类必须是人话，不是裸码）
 * @param data    可选附加数据（可为 null）
 */
public record JsonRpcError(int code, String message, JsonNode data) {

    public static JsonRpcError of(int code, String message) {
        return new JsonRpcError(code, message, null);
    }

    /** 写入 JSON 树（供 response 的 error 成员使用） */
    public ObjectNode toNode() {
        ObjectNode node = AcpCodec.mapper().createObjectNode();
        node.put("code", code);
        node.put("message", message == null ? "" : message);
        if (data != null && !data.isNull()) {
            node.set("data", data);
        }
        return node;
    }

    /** 从 JSON 树反序列化（缺 code 时按内部错误兜底，不静默） */
    public static JsonRpcError from(JsonNode node) {
        if (node == null || !node.isObject()) {
            return JsonRpcError.of(AcpErrorCodes.INTERNAL_ERROR, "error 成员不是对象");
        }
        int code = node.path("code").isNumber() ? node.path("code").asInt() : AcpErrorCodes.INTERNAL_ERROR;
        String message = node.path("message").asText("");
        JsonNode data = node.get("data");
        return new JsonRpcError(code, message, data);
    }
}
