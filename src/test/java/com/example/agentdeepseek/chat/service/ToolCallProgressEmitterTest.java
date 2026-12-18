package com.example.agentdeepseek.chat.service;

import com.example.agentdeepseek.chat.support.TaskEventEnvelope;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import reactor.core.publisher.Sinks;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link ToolCallProgressEmitter} 行为约定（2026-12-18 方案 A）。
 *
 * <p>参数生成进度心跳必须是「瞬时事件」（不重放、不落库、不进上下文），
 * 首帧立即发、随后按间隔节流，并能从还没收完的参数 JSON 里尽量抠出目标路径。</p>
 */
class ToolCallProgressEmitterTest {

    private final ObjectMapper mapper = new ObjectMapper();

    @Test
    @DisplayName("首帧立即发瞬时进度；间隔不足时不再发；能抠出未收完的目标路径")
    void emitsThrottledEphemeralProgress() throws Exception {
        AgentEventBus bus = new AgentEventBus(mapper);
        Sinks.Many<TaskEventEnvelope> sink = Sinks.many().replay().limit(16);
        bus.register(5L, sink);
        List<TaskEventEnvelope> got = new ArrayList<>();
        sink.asFlux().subscribe(got::add);

        ToolCallProgressEmitter emitter = new ToolCallProgressEmitter(bus, mapper);
        Map<Integer, ObjectNode> accumulated = new ConcurrentHashMap<>();
        ObjectNode toolCall = mapper.createObjectNode();
        toolCall.put("id", "call_1");
        ObjectNode function = toolCall.putObject("function");
        function.put("name", "file_writer");
        // 故意给一个没收完的参数片段（content 没有收尾引号），模拟生成中途的形态
        function.put("arguments", "{\"file_path\":\"docs/report.md\",\"content\":\"开始写正文……");
        accumulated.put(0, toolCall);

        emitter.emitIfDue(5L, accumulated);

        assertEquals(1, got.size(), "首帧应立即发一条进度心跳");
        assertTrue(got.get(0).isEphemeral(), "进度心跳必须是瞬时事件（不重放、不落库）");
        JsonNode event = mapper.readTree(got.get(0).getPayload());
        assertEquals("tool_call_progress", event.path("event").asText());
        assertEquals("file_writer", event.path("name").asText());
        assertEquals("call_1", event.path("callId").asText());
        assertEquals("docs/report.md", event.path("target").asText());
        assertTrue(event.path("chars").asInt() > 0, "应带上已生成的参数字符数");

        // 立刻再调一次：未到最小间隔 → 被节流
        emitter.emitIfDue(5L, accumulated);
        assertEquals(1, got.size(), "间隔不足时不应再发");
    }
}
