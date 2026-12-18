package com.example.agentdeepseek.ops.acp.protocol;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;

/**
 * ACP 换行分帧编解码（一行一帧，UTF-8，{@code \n} 结尾）。
 *
 * <p>纯静态、无状态、不依赖容器 —— 桥进程（独立 JVM）与后端共用同一实现。
 * 非法报文一律转结构化错误（{@code -32700} / {@code -32600} / {@code -32602}），<b>不静默丢弃</b>。</p>
 */
public final class AcpCodec {

    /** 单行上限（字符）：超过即按 Parse error 拒绝，避免恶意外部 agent 打爆内存 */
    public static final int MAX_LINE_CHARS = 4 * 1024 * 1024;

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private AcpCodec() {
    }

    /** 共享 ObjectMapper（只读用法，不要在外部修改其配置） */
    public static ObjectMapper mapper() {
        return MAPPER;
    }

    /**
     * 解码一行。
     *
     * @param line 一行原文（不含换行符；{@code readLine()} 已剥掉 {@code \r\n}）
     * @return 解码结果：{@code blank=true} 表示空行忽略；{@code error!=null} 表示报文非法
     */
    public static DecodeResult decodeLine(String line) {
        if (line == null || line.trim().isEmpty()) {
            return new DecodeResult(null, null, true);
        }
        if (line.length() > MAX_LINE_CHARS) {
            return new DecodeResult(null,
                    AcpErrorCodes.err(AcpErrorCodes.PARSE_ERROR, "报文超长（单行上限 4MB）"), false);
        }
        JsonNode root;
        try {
            root = MAPPER.readTree(line);
        } catch (Exception e) {
            return new DecodeResult(null,
                    AcpErrorCodes.err(AcpErrorCodes.PARSE_ERROR, "Parse error: 不是合法 JSON"), false);
        }
        if (root == null || !root.isObject()) {
            return new DecodeResult(null,
                    AcpErrorCodes.err(AcpErrorCodes.INVALID_REQUEST, "Invalid Request: 根节点必须是对象"), false);
        }
        JsonNode jsonrpc = root.get(AcpMethods.FIELD_JSONRPC);
        if (jsonrpc == null || !jsonrpc.isTextual()
                || !AcpMethods.JSONRPC_VERSION.equals(jsonrpc.asText())) {
            return new DecodeResult(null,
                    AcpErrorCodes.err(AcpErrorCodes.INVALID_REQUEST, "Invalid Request: 缺少 jsonrpc=2.0"), false);
        }
        JsonNode id = root.get(AcpMethods.FIELD_ID);
        boolean hasId = id != null && !id.isNull();
        if (hasId && !id.isNumber() && !id.isTextual()) {
            return new DecodeResult(null,
                    AcpErrorCodes.err(AcpErrorCodes.INVALID_REQUEST, "Invalid Request: id 只能是数字或字符串"), false);
        }
        JsonNode method = root.get(AcpMethods.FIELD_METHOD);
        boolean hasMethod = method != null && !method.isNull() && !method.isMissingNode();

        if (hasMethod) {
            if (!method.isTextual()) {
                return new DecodeResult(null,
                        AcpErrorCodes.err(AcpErrorCodes.INVALID_REQUEST, "Invalid Request: method 必须是字符串"), false);
            }
            JsonNode params = root.get(AcpMethods.FIELD_PARAMS);
            if (hasId && (params == null || params.isNull())) {
                // 请求缺 params：不静默按空对象处理（规范要求显式传）
                return new DecodeResult(null,
                        AcpErrorCodes.err(AcpErrorCodes.INVALID_PARAMS, "Invalid params: 请求缺少 params"), false);
            }
            return new DecodeResult(new JsonRpcMessage(AcpMethods.JSONRPC_VERSION,
                    hasId ? id : null, method.asText(), params, null, null), null, false);
        }

        // response 分支：必须有 id，且 result / error 二选一
        if (!hasId) {
            return new DecodeResult(null,
                    AcpErrorCodes.err(AcpErrorCodes.INVALID_REQUEST,
                            "Invalid Request: 既没有 method 也没有 id"), false);
        }
        JsonNode result = root.get(AcpMethods.FIELD_RESULT);
        JsonNode error = root.get(AcpMethods.FIELD_ERROR);
        boolean hasResult = result != null && !result.isNull();
        boolean hasError = error != null && !error.isNull();
        if (hasResult == hasError) {
            return new DecodeResult(null,
                    AcpErrorCodes.err(AcpErrorCodes.INVALID_REQUEST,
                            "Invalid Request: result 与 error 必须二选一"), false);
        }
        return new DecodeResult(new JsonRpcMessage(AcpMethods.JSONRPC_VERSION, id, null, null,
                hasResult ? result : null, hasError ? JsonRpcError.from(error) : null), null, false);
    }

    /** 编码为单行 JSON（<b>不含</b>结尾换行；写入方自己补 {@code \n} 并 flush） */
    public static String encode(JsonRpcMessage msg) {
        ObjectNode node = MAPPER.createObjectNode();
        node.put(AcpMethods.FIELD_JSONRPC, AcpMethods.JSONRPC_VERSION);
        if (msg.id() != null && !msg.id().isNull()) {
            node.set(AcpMethods.FIELD_ID, msg.id());
        }
        if (msg.method() != null) {
            node.put(AcpMethods.FIELD_METHOD, msg.method());
            if (msg.params() != null && !msg.params().isNull()) {
                node.set(AcpMethods.FIELD_PARAMS, msg.params());
            }
        } else if (msg.error() != null) {
            node.set(AcpMethods.FIELD_ERROR, msg.error().toNode());
        } else {
            node.set(AcpMethods.FIELD_RESULT,
                    msg.result() == null ? MAPPER.nullNode() : msg.result());
        }
        try {
            return MAPPER.writeValueAsString(node);
        } catch (Exception e) {
            throw new IllegalStateException("ACP 报文编码失败: " + e.getMessage(), e);
        }
    }

    // ==================== 工厂方法 ====================

    public static JsonRpcMessage request(JsonNode id, String method, JsonNode params) {
        return new JsonRpcMessage(AcpMethods.JSONRPC_VERSION, id, method, params, null, null);
    }

    public static JsonRpcMessage notification(String method, JsonNode params) {
        return new JsonRpcMessage(AcpMethods.JSONRPC_VERSION, null, method, params, null, null);
    }

    public static JsonRpcMessage response(JsonNode id, JsonNode result) {
        return new JsonRpcMessage(AcpMethods.JSONRPC_VERSION, id, null, null, result, null);
    }

    public static JsonRpcMessage errorResponse(JsonNode id, JsonRpcError error) {
        return new JsonRpcMessage(AcpMethods.JSONRPC_VERSION, id, null, null, null, error);
    }

    /**
     * 解码结果。
     *
     * @param message 合法报文（非法时为 null）
     * @param error   非法原因（合法时为 null）
     * @param blank   是否空行
     */
    public record DecodeResult(JsonRpcMessage message, JsonRpcError error, boolean blank) {

        public boolean ok() {
            return message != null && error == null;
        }
    }
}
