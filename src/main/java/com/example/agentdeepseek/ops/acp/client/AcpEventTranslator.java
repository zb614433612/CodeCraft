package com.example.agentdeepseek.ops.acp.client;

import com.example.agentdeepseek.ops.acp.protocol.AcpMethods;
import com.fasterxml.jackson.databind.JsonNode;

/**
 * 方向 B 的 {@code session/update} → {@code delegate_progress} 增量（T14）。
 *
 * <p>只做「把外部 agent 的一条通知翻成一行可展示文本」，**不直接发 SSE**：
 * 发送统一由 {@code SubAgentProgressService}（`delegate_progress` 的唯一发射点）负责；</p>
 */
public final class AcpEventTranslator {

    /** 一行增量：phase 可为 null（正文增量）/ "tool"（工具事件）；text 为空表示本条不推 */
    public record Chunk(String phase, String text) {
        public boolean isEmpty() {
            return text == null || text.isEmpty();
        }
    }

    private AcpEventTranslator() {
    }

    /** 翻译一条 {@code session/update} 通知的 params；不是可展示事件返回 null */
    public static Chunk translate(JsonNode params) {
        if (params == null) {
            return null;
        }
        JsonNode update = params.path("update");
        String kind = update.path("sessionUpdate").asText("");
        switch (kind) {
            case AcpMethods.UPDATE_AGENT_MESSAGE_CHUNK:
            case AcpMethods.UPDATE_AGENT_THOUGHT_CHUNK: {
                String text = update.path("content").path("text").asText("");
                return text.isEmpty() ? null : new Chunk(null, text);
            }
            case AcpMethods.UPDATE_TOOL_CALL: {
                String title = update.path("title").asText("工具");
                String status = update.path("status").asText(AcpMethods.STATUS_IN_PROGRESS);
                return new Chunk("tool", "▶ " + title + "（" + status + "）");
            }
            case AcpMethods.UPDATE_TOOL_CALL_UPDATE: {
                String id = update.path("toolCallId").asText("");
                String status = update.path("status").asText(AcpMethods.STATUS_COMPLETED);
                return new Chunk("tool", "■ " + (id.isEmpty() ? "工具" : id) + " → " + status);
            }
            default:
                return null;
        }
    }

    /** 该 update 是否是终态信号（例如 plan / 结束标记）；当前协议无单独终态事件，返回 false */
    public static boolean isTerminal(JsonNode params) {
        return false;
    }
}
