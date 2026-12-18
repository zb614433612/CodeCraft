package com.example.agentdeepseek.chat.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 工具参数生成期间的进度心跳（2026-12-18 新增，方案 A）。
 *
 * <p><b>为什么需要</b>：模型把大段内容（比如写大文件时的正文）当工具参数一帧帧吐出来的这段时间，
 * 后端只在内存里累积、一个事件都不发；界面上「上一个工具已完成」之后就是一整段沉默 ——
 * 既没有正文输出，也没有「写入工具执行中」的卡片（正式的「工具调用开始」事件要等参数收齐才发）。
 * 这里按节流节奏发一条「瞬时」进度事件（{@link AgentEventBus#emitEphemeral}）：
 * 只推当下、不落库、重连不重放、不进模型上下文，前端据此先立一张「准备中」占位卡。</p>
 *
 * <p>节流：首帧立即发一次（让占位卡很快出现），之后至少间隔 {@link #MIN_INTERVAL_MS} 才发下一条；
 * 一次心跳覆盖当前全部正在累积的调用（多工具并行时各一条）。</p>
 */
public class ToolCallProgressEmitter {

    /** 两次进度心跳的最小间隔：远大于前端渲染节流，避免把 SSE 帧数打回「每帧一发」的老路 */
    private static final long MIN_INTERVAL_MS = 700L;

    /**
     * 引号与反斜杠用字符码声明：本类要用「引号字面量」从半截 JSON 里抠字段，
     * 直接写转义字符可读性反而更差。
     */
    private static final char QUOTE = 34;
    private static final char BACKSLASH = 92;

    private final AgentEventBus agentEventBus;
    private final ObjectMapper objectMapper;
    private final AtomicLong lastEmitAt = new AtomicLong(0L);

    public ToolCallProgressEmitter(AgentEventBus agentEventBus, ObjectMapper objectMapper) {
        this.agentEventBus = agentEventBus;
        this.objectMapper = objectMapper;
    }

    /**
     * 到点就发一条进度心跳（不到点直接跳过）。
     *
     * @param conversationId       事件发往的会话（与任务事件同一通道）
     * @param accumulatedToolCalls 正在累积的调用（index → toolCall 节点）
     */
    public void emitIfDue(Long conversationId, Map<Integer, ObjectNode> accumulatedToolCalls) {
        if (conversationId == null || accumulatedToolCalls == null || accumulatedToolCalls.isEmpty()) {
            return;
        }
        long now = System.currentTimeMillis();
        long last = lastEmitAt.get();
        if (last != 0L && now - last < MIN_INTERVAL_MS) {
            return;
        }
        lastEmitAt.set(now);
        for (Map.Entry<Integer, ObjectNode> entry : accumulatedToolCalls.entrySet()) {
            ObjectNode toolCall = entry.getValue();
            String args = toolCall.path("function").path("arguments").asText("");
            ObjectNode event = objectMapper.createObjectNode();
            event.put("event", "tool_call_progress");
            event.put("index", entry.getKey());
            event.put("callId", textOf(toolCall.path("id").asText("")));
            event.put("name", textOf(toolCall.path("function").path("name").asText("")));
            event.put("chars", args.length());
            String target = firstNonEmpty(
                    extractString(args, "file_path"),
                    extractString(args, "path"),
                    extractString(args, "command"),
                    extractString(args, "url"));
            if (!target.isEmpty()) {
                event.put("target", target.length() > 120 ? target.substring(0, 120) : target);
            }
            String action = extractString(args, "action");
            if (!action.isEmpty() && action.length() <= 24) {
                event.put("action", action);
            }
            agentEventBus.emitEphemeral(conversationId, event.toString());
        }
    }

    private static String textOf(String raw) {
        return raw == null || "null".equals(raw) ? "" : raw;
    }

    private static String firstNonEmpty(String... values) {
        for (String value : values) {
            if (value != null && !value.isEmpty()) {
                return value;
            }
        }
        return "";
    }

    /**
     * 从「可能还没收完」的参数 JSON 文本里抠一个字符串字段。
     *
     * <p>参数是流式累积的，字段值可能还没收全（没有收尾引号）—— 此时把已到达的部分原样取出来即可，
     * 展示用（目标路径 / 动作）不要求严格 JSON 合法性。</p>
     */
    private static String extractString(String args, String field) {
        if (args == null || args.isEmpty()) {
            return "";
        }
        String needle = QUOTE + field + QUOTE;
        int at = args.indexOf(needle);
        if (at < 0) {
            return "";
        }
        int colon = args.indexOf(':', at + needle.length());
        if (colon < 0) {
            return "";
        }
        int open = args.indexOf(QUOTE, colon + 1);
        if (open < 0) {
            return "";
        }
        StringBuilder sb = new StringBuilder();
        for (int i = open + 1; i < args.length(); i++) {
            char c = args.charAt(i);
            if (c == BACKSLASH && i + 1 < args.length()) {
                sb.append(args.charAt(++i));
                continue;
            }
            if (c == QUOTE) {
                break;
            }
            sb.append(c);
        }
        return sb.toString().replace("\n", " ").replace("\r", " ").replace("\t", " ");
    }
}
