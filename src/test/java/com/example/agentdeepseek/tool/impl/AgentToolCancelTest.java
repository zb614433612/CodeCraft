package com.example.agentdeepseek.tool.impl;

import com.example.agentdeepseek.agent.model.dto.SubAgentResult;
import com.example.agentdeepseek.agent.service.subagent.AgentForkManager;
import com.example.agentdeepseek.conversation.service.ConversationService;
import com.example.agentdeepseek.util.ToolContext;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * agent 工具的 action=cancel（2026-12-17 新增）：主 Agent 可以主动结束一个运行中的子Agent。
 */
class AgentToolCancelTest {

    private AgentForkManager forkManager;
    private AgentTool tool;
    private final ObjectMapper mapper = new ObjectMapper();

    @BeforeEach
    void setUp() {
        forkManager = mock(AgentForkManager.class);
        tool = new AgentTool(mapper, forkManager, mock(ConversationService.class));
    }

    @AfterEach
    void tearDown() {
        ToolContext.clear();
    }

    @Test
    @DisplayName("schema：action 枚举包含 cancel，工具描述写明可主动取消")
    void schemaContainsCancel() {
        JsonNode params = tool.getParameters();
        JsonNode enumNode = params.path("properties").path("action").path("enum");
        boolean hasCancel = false;
        for (JsonNode n : enumNode) {
            if ("cancel".equals(n.asText())) {
                hasCancel = true;
                break;
            }
        }
        assertTrue(hasCancel, "action 枚举必须包含 cancel: " + enumNode);
        assertTrue(tool.getDescription().contains("cancel"), "工具描述必须说明 cancel");
    }

    @Test
    @DisplayName("batch_collect：超时未结束的子Agent 显示为「仍在运行」，并给续等/看进度/取消指引")
    void batchCollectShowsStillRunning() throws Exception {
        ToolContext.set("auto", 100L);
        when(forkManager.batchCollectAgents(List.of("sub-1"), 300))
                .thenReturn(List.of(SubAgentResult.stillRunning("sub-1", 300)));

        String out = tool.execute(mapper.readTree("{\"action\":\"batch_collect\",\"agent_ids\":[\"sub-1\"]}"));

        assertTrue(out.contains("仍在运行"), out);
        assertTrue(out.contains("action=cancel"), "应给可主动取消的指引: " + out);
    }

    @Test
    @DisplayName("action=cancel：带 agent_id + 会话上下文 → 调用 cancelAgent 并把结果返回给模型")
    void cancelDelegatesToManager() throws Exception {
        ToolContext.set("auto", 100L);
        when(forkManager.cancelAgent("sub-1", 100L))
                .thenReturn(new AgentForkManager.CancelOutcome(true, "✅ 已取消子Agent sub-1"));

        String out = tool.execute(mapper.readTree("{\"action\":\"cancel\",\"agent_id\":\"sub-1\"}"));

        verify(forkManager).cancelAgent("sub-1", 100L);
        assertTrue(out.contains("已取消"), out);
    }

    @Test
    @DisplayName("action=cancel：缺 agent_id / 无会话上下文 → 明确参数错误，不调用 manager")
    void cancelValidatesArgs() throws Exception {
        ToolContext.set("auto", 100L);
        String missing = tool.execute(mapper.readTree("{\"action\":\"cancel\"}"));
        assertTrue(missing.contains("agent_id"), missing);
        verifyNoInteractions(forkManager);

        ToolContext.clear();
        String noCtx = tool.execute(mapper.readTree("{\"action\":\"cancel\",\"agent_id\":\"sub-1\"}"));
        assertTrue(noCtx.contains("会话ID"), noCtx);
        verifyNoInteractions(forkManager);
    }
}
