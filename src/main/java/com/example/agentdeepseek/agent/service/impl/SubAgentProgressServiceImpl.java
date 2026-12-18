package com.example.agentdeepseek.agent.service.impl;

import com.example.agentdeepseek.agent.model.dto.DelegateProgressEvent;
import com.example.agentdeepseek.agent.service.SubAgentProgressService;
import com.example.agentdeepseek.chat.service.AgentEventBus;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

/**
 * {@code delegate_progress} 的唯一发射实现（二期 T14）。
 *
 * <p>payload 字段名是前端既有契约：{@code event / callId / targetSessionId / targetAgent / status /
 * elapsedSec}，新增可选 {@code phase} 与 {@code textDelta}。<b>不要改名成 sessionId。</b></p>
 */
@Slf4j
@Service
public class SubAgentProgressServiceImpl implements SubAgentProgressService {

    public static final String EVENT_NAME = "delegate_progress";

    private final AgentEventBus agentEventBus;
    private final ObjectMapper objectMapper;

    public SubAgentProgressServiceImpl(AgentEventBus agentEventBus, ObjectMapper objectMapper) {
        this.agentEventBus = agentEventBus;
        this.objectMapper = objectMapper;
    }

    @Override
    public void emit(Long callerConversationId, DelegateProgressEvent event) {
        if (callerConversationId == null || event == null || event.callId() == null) {
            return;
        }
        try {
            ObjectNode node = objectMapper.createObjectNode();
            node.put("event", EVENT_NAME);
            node.put("callId", event.callId());
            if (event.targetSessionId() == null) {
                node.putNull("targetSessionId");
            } else {
                node.put("targetSessionId", event.targetSessionId());
            }
            node.put("targetAgent", event.targetAgent() == null ? "" : event.targetAgent());
            node.put("status", event.status() == null ? "RUNNING" : event.status());
            node.put("elapsedSec", event.elapsedSec());
            if (event.phase() != null && !event.phase().isBlank()) {
                node.put("phase", event.phase());
            }
            if (event.textDelta() != null && !event.textDelta().isEmpty()) {
                node.put("textDelta", event.textDelta());
            }
            agentEventBus.emit(callerConversationId, objectMapper.writeValueAsString(node));
        } catch (Exception e) {
            // 发不出去不影响业务（与既有 emitDelegateProgress 的语义一致：无 sink 时静默）
            log.debug("[AgentInvoke] 发送 delegate_progress 失败: callId={}, err={}",
                    event.callId(), e.getMessage());
        }
    }

    @Override
    public boolean hasChannel(Long callerConversationId) {
        return callerConversationId != null && agentEventBus.hasSink(callerConversationId);
    }
}
