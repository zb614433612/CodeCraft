package com.example.agentdeepseek.agent.service;

import com.example.agentdeepseek.agent.model.dto.DelegateProgressEvent;
import com.example.agentdeepseek.agent.service.impl.SubAgentProgressServiceImpl;
import com.example.agentdeepseek.chat.service.AgentEventBus;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * {@code delegate_progress} 唯一发射点（2026-12-17 二期 F-79 / ARCH-12）。
 *
 * <p>钉死：事件名仍是 {@code delegate_progress}；payload 字段名是前端既有契约
 * （callId / targetSessionId / targetAgent / status / elapsedSec）；**新增可选 textDelta / phase**；
 * 绝不能出现顶层 {@code sessionId}（前端 SseParser 会误认成当前会话）。</p>
 */
class SubAgentProgressServiceTest {

    private final ObjectMapper mapper = new ObjectMapper();

    @Test
    @DisplayName("emit：payload 字段与前端既有契约一致，可带 textDelta / phase")
    void emitsContractFields() throws Exception {
        AgentEventBus bus = mock(AgentEventBus.class);
        SubAgentProgressService svc = new SubAgentProgressServiceImpl(bus, mapper);

        svc.emit(100L, DelegateProgressEvent.delta("call-1", "外部助手", "RUNNING", 3, "tool", "▶ demo"));

        ArgumentCaptor<String> captor = ArgumentCaptor.forClass(String.class);
        verify(bus).emit(anyLong(), captor.capture());
        JsonNode node = mapper.readTree(captor.getValue());

        assertEquals("delegate_progress", node.path("event").asText());
        assertEquals("call-1", node.path("callId").asText());
        assertEquals("外部助手", node.path("targetAgent").asText());
        assertEquals("RUNNING", node.path("status").asText());
        assertEquals(3, node.path("elapsedSec").asInt());
        assertEquals("tool", node.path("phase").asText());
        assertEquals("▶ demo", node.path("textDelta").asText());
        assertTrue(node.has("targetSessionId"), "targetSessionId 字段必须在（外部任务为 null）");
        assertTrue(node.path("targetSessionId").isNull(), "外部 ACP 任务没有 B 会话");
        assertFalse(node.has("sessionId"), "不得出现顶层 sessionId（前端会误认成当前会话）");
    }

    @Test
    @DisplayName("emit：内部委托心跳（无增量）不带 textDelta / phase")
    void heartbeatHasNoDelta() throws Exception {
        AgentEventBus bus = mock(AgentEventBus.class);
        SubAgentProgressService svc = new SubAgentProgressServiceImpl(bus, mapper);

        svc.emit(100L, DelegateProgressEvent.heartbeat("call-2", 55L, "后端工程师", 12));

        ArgumentCaptor<String> captor = ArgumentCaptor.forClass(String.class);
        verify(bus).emit(anyLong(), captor.capture());
        JsonNode node = mapper.readTree(captor.getValue());
        assertEquals(55L, node.path("targetSessionId").asLong());
        assertEquals("后端工程师", node.path("targetAgent").asText());
        assertFalse(node.has("textDelta"));
        assertFalse(node.has("phase"));
    }

    @Test
    @DisplayName("emit：会话为 null 或事件 null → 不发（静默忽略，不抛异常）")
    void emitSkipsNullConversation() {
        AgentEventBus bus = mock(AgentEventBus.class);
        SubAgentProgressService svc = new SubAgentProgressServiceImpl(bus, mapper);
        svc.emit(null, DelegateProgressEvent.heartbeat("c", 1L, "a", 0));
        svc.emit(1L, null);
        verify(bus, never()).emit(anyLong(), anyString());
    }

    @Test
    @DisplayName("hasChannel 透传 AgentEventBus.hasSink")
    void hasChannelDelegates() {
        AgentEventBus bus = mock(AgentEventBus.class);
        when(bus.hasSink(9L)).thenReturn(true);
        SubAgentProgressService svc = new SubAgentProgressServiceImpl(bus, mapper);
        assertTrue(svc.hasChannel(9L));
        assertFalse(svc.hasChannel(null));
    }
}
