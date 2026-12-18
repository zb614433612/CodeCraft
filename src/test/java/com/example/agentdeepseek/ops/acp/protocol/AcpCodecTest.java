package com.example.agentdeepseek.ops.acp.protocol;

import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * ACP 协议编解码（换行分帧 + JSON-RPC 2.0 三态 + 非法报文的结构化错误）。
 */
class AcpCodecTest {

    @Test
    @DisplayName("三态判别：request / notification / response")
    void decodesThreeKinds() {
        AcpCodec.DecodeResult req = AcpCodec.decodeLine(
                "{\"jsonrpc\":\"2.0\",\"id\":7,\"method\":\"session/prompt\",\"params\":{\"sessionId\":\"s1\"}}");
        assertTrue(req.ok());
        assertEquals(JsonRpcMessage.Kind.REQUEST, req.message().kind());
        assertEquals("session/prompt", req.message().method());
        assertEquals("7", req.message().idText());

        AcpCodec.DecodeResult noti = AcpCodec.decodeLine(
                "{\"jsonrpc\":\"2.0\",\"method\":\"session/cancel\",\"params\":{\"sessionId\":\"s1\"}}");
        assertTrue(noti.ok());
        assertEquals(JsonRpcMessage.Kind.NOTIFICATION, noti.message().kind());

        AcpCodec.DecodeResult resp = AcpCodec.decodeLine(
                "{\"jsonrpc\":\"2.0\",\"id\":7,\"result\":{\"stopReason\":\"end_turn\"}}");
        assertTrue(resp.ok());
        assertEquals(JsonRpcMessage.Kind.RESPONSE, resp.message().kind());
        assertNull(resp.message().error());
        assertNotNull(resp.message().result());
    }

    @Test
    @DisplayName("空行忽略（blank=true）")
    void blankLineIgnored() {
        AcpCodec.DecodeResult r = AcpCodec.decodeLine("   ");
        assertTrue(r.blank());
        assertNull(r.message());
        assertNull(r.error());
    }

    @Test
    @DisplayName("非法 JSON → -32700")
    void parseErrorOnBadJson() {
        AcpCodec.DecodeResult r = AcpCodec.decodeLine("{not json");
        assertNull(r.message());
        assertNotNull(r.error());
        assertEquals(AcpErrorCodes.PARSE_ERROR, r.error().code());
    }

    @Test
    @DisplayName("根不是对象 / 缺 jsonrpc / method 非字符串 / id 类型错 → -32600")
    void invalidRequestVariants() {
        assertEquals(AcpErrorCodes.INVALID_REQUEST, AcpCodec.decodeLine("[1,2,3]").error().code());
        assertEquals(AcpErrorCodes.INVALID_REQUEST, AcpCodec.decodeLine("{\"id\":1,\"method\":\"initialize\",\"params\":{}}").error().code());
        assertEquals(AcpErrorCodes.INVALID_REQUEST,
                AcpCodec.decodeLine("{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":123,\"params\":{}}").error().code());
        assertEquals(AcpErrorCodes.INVALID_REQUEST,
                AcpCodec.decodeLine("{\"jsonrpc\":\"2.0\",\"id\":{},\"method\":\"initialize\",\"params\":{}}").error().code());
    }

    @Test
    @DisplayName("请求缺 params → -32602（不静默按空对象处理）")
    void invalidParamsWhenRequestMissesParams() {
        AcpCodec.DecodeResult r = AcpCodec.decodeLine("{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"initialize\"}");
        assertNotNull(r.error());
        assertEquals(AcpErrorCodes.INVALID_PARAMS, r.error().code());
    }

    @Test
    @DisplayName("response 的 result 与 error 必须二选一")
    void resultAndErrorAreMutuallyExclusive() {
        AcpCodec.DecodeResult both = AcpCodec.decodeLine(
                "{\"jsonrpc\":\"2.0\",\"id\":1,\"result\":{},\"error\":{\"code\":-32603,\"message\":\"x\"}}");
        assertEquals(AcpErrorCodes.INVALID_REQUEST, both.error().code());

        AcpCodec.DecodeResult neither = AcpCodec.decodeLine("{\"jsonrpc\":\"2.0\",\"id\":1}");
        assertEquals(AcpErrorCodes.INVALID_REQUEST, neither.error().code());

        AcpCodec.DecodeResult err = AcpCodec.decodeLine(
                "{\"jsonrpc\":\"2.0\",\"id\":1,\"error\":{\"code\":-32601,\"message\":\"Method not found\"}}");
        assertTrue(err.ok());
        assertTrue(err.message().isError());
        assertEquals(-32601, err.message().error().code());
    }

    @Test
    @DisplayName("超长行（>4MB）→ 拒绝（-32700），不尝试解析")
    void tooLongLineRejected() {
        String huge = "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"" + "x".repeat(AcpCodec.MAX_LINE_CHARS) + "\"}";
        AcpCodec.DecodeResult r = AcpCodec.decodeLine(huge);
        assertNull(r.message());
        assertEquals(AcpErrorCodes.PARSE_ERROR, r.error().code());
    }

    @Test
    @DisplayName("\\r\\n 分帧不残留 \\r：编码输出永不含 \\r")
    void encodeNeverEmitsCarriageReturn() {
        JsonRpcMessage msg = AcpCodec.notification(AcpMethods.SESSION_UPDATE,
                AcpCodec.mapper().createObjectNode().put("sessionId", "s1"));
        String line = AcpCodec.encode(msg);
        assertFalse(line.contains("\r"));
        assertFalse(line.contains("\n"), "encode 不负责换行，由写入方补 \\n");
        // 回环：自己编的报文能被自己解回来
        AcpCodec.DecodeResult back = AcpCodec.decodeLine(line);
        assertTrue(back.ok());
        assertEquals(JsonRpcMessage.Kind.NOTIFICATION, back.message().kind());
    }

    @Test
    @DisplayName("response 缺少 id → -32600")
    void responseWithoutId() {
        AcpCodec.DecodeResult r = AcpCodec.decodeLine("{\"jsonrpc\":\"2.0\",\"result\":{}}");
        assertEquals(AcpErrorCodes.INVALID_REQUEST, r.error().code());
    }

    @Test
    @DisplayName("错误报文能正确序列化 error 成员（且不带 result）")
    void errorResponseSerialization() throws Exception {
        JsonNode id = AcpCodec.mapper().getNodeFactory().numberNode(42);
        String line = AcpCodec.encode(AcpCodec.errorResponse(id,
                AcpErrorCodes.err(AcpErrorCodes.SESSION_LIMIT, AcpErrorCodes.sessionLimitText(3))));
        JsonNode node = AcpCodec.mapper().readTree(line);
        // Q-1 校对（2026-12-17）：产品自定义码改到专用段 -32050..-32059（官方 -32002 = Resource not found，不再占用）
        assertEquals(-32052, node.path("error").path("code").asInt());

        // Q-1 校对：JSON-RPC 标准码 + ACP 官方码逐个钉死（取自官方 SDK RequestError 工厂）
        assertEquals(-32700, AcpErrorCodes.PARSE_ERROR);
        assertEquals(-32600, AcpErrorCodes.INVALID_REQUEST);
        assertEquals(-32601, AcpErrorCodes.METHOD_NOT_FOUND);
        assertEquals(-32602, AcpErrorCodes.INVALID_PARAMS);
        assertEquals(-32603, AcpErrorCodes.INTERNAL_ERROR);
        assertEquals(-32800, AcpErrorCodes.REQUEST_CANCELLED);
        assertEquals(-32000, AcpErrorCodes.AUTH_REQUIRED);
        assertEquals(-32002, AcpErrorCodes.RESOURCE_NOT_FOUND);
        assertEquals(-32022, AcpErrorCodes.UNSUPPORTED_PROTOCOL_VERSION);
        // Q-1 校对：官方码与产品自定义码**不得重叠**（旧值 -32000/-32002 撞车已改）
        java.util.Set<Integer> official = java.util.Set.of(-32700, -32600, -32601, -32602, -32603,
                -32800, -32000, -32002, -32022);
        java.util.Set<Integer> product = java.util.Set.of(AcpErrorCodes.ENTRY_DISABLED, AcpErrorCodes.SESSION_BUSY,
                AcpErrorCodes.SESSION_LIMIT, AcpErrorCodes.SESSION_NOT_FOUND,
                AcpErrorCodes.PERMISSION_DENIED, AcpErrorCodes.TOOL_NOT_EXPOSED);
        assertEquals(0, (java.util.Collections.disjoint(official, product) ? 0 : 1),
                "官方码与产品自定义码不得重叠");
        // Q-1 校对：官方 stopReason / 权限选项词汇表（始终允许仅登记、不下发）
        assertEquals("max_turn_requests", AcpMethods.STOP_MAX_TURN_REQUESTS);
        assertEquals("allow_always", AcpMethods.OPTION_ALLOW_ALWAYS);
        assertEquals("reject_always", AcpMethods.OPTION_REJECT_ALWAYS);
        assertTrue(node.path("error").path("message").asText().contains("3"));
        assertFalse(node.has("result"));
    }
}
