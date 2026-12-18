package com.example.agentdeepseek.ops.acp.protocol;

import com.fasterxml.jackson.databind.JsonNode;

/**
 * JSON-RPC 2.0 报文（三态判别，见 {@link Kind}）。
 *
 * <p>判别规则（唯一写法）：
 * <ul>
 *   <li>有 {@code method} 且有 {@code id} → {@link Kind#REQUEST}（必须回复）</li>
 *   <li>有 {@code method} 且无 {@code id} → {@link Kind#NOTIFICATION}（<b>不得回复</b>）</li>
 *   <li>无 {@code method} 且有 {@code id} → {@link Kind#RESPONSE}（{@code result} / {@code error} 二选一）</li>
 * </ul>
 */
public record JsonRpcMessage(String jsonrpc, JsonNode id, String method,
                             JsonNode params, JsonNode result, JsonRpcError error) {

    public enum Kind {
        REQUEST, NOTIFICATION, RESPONSE
    }

    public Kind kind() {
        if (method != null) {
            return (id == null || id.isNull()) ? Kind.NOTIFICATION : Kind.REQUEST;
        }
        return Kind.RESPONSE;
    }

    public boolean isError() {
        return error != null;
    }

    /** id 的文本形态（用于日志 / 映射表；缺 id 返回 ""） */
    public String idText() {
        if (id == null || id.isNull()) {
            return "";
        }
        return id.isNumber() ? String.valueOf(id.asLong()) : id.asText();
    }
}
