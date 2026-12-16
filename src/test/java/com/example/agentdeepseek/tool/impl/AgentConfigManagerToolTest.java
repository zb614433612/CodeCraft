package com.example.agentdeepseek.tool.impl;

import com.example.agentdeepseek.agent.model.entity.AgentConfig;
import com.example.agentdeepseek.agent.service.AgentConfigService;
import com.example.agentdeepseek.config.DeepSeekConfig;
import com.example.agentdeepseek.tool.ToolRegistry;
import com.example.agentdeepseek.util.ToolContext;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * AgentConfigManagerTool 护栏测试。
 *
 * <p><b>为什么这些点必须锁住</b>：这是第一个能改「智能体配置」的工具，写错的代价是
 * 把用户的智能体工具清单清空（工具全丢）或改到别人的配置。因此这些事必须守住：</p>
 * <ol>
 *   <li>未注册的工具名必须被拦下（否则写进去静默不生效）；</li>
 *   <li>tools 数组必须归一为「空 → 用全部工具」而不是「一个工具都没有」；</li>
 *   <li>别人的配置必须拒绝；</li>
 *   <li>update_prompt 传空串必须走「用默认提示词」而不报错；</li>
 *   <li><b>写入的顺序必须与现有顺序稳定合并</b>——否则下一轮从数据库重建工具清单时
 *       顺序与上一轮下发的不一致，同一次改动会把提示词缓存前缀打断两次。</li>
 * </ol>
 */
class AgentConfigManagerToolTest {

    private final ObjectMapper mapper = new ObjectMapper();

    @AfterEach
    void cleanup() {
        ToolContext.clear();
    }

    // ==================== update_tools ====================

    @Test
    @DisplayName("U1 未注册的工具名被拒绝，且不会写库")
    void rejectsUnknownToolName() {
        AgentConfigService service = mock(AgentConfigService.class);
        ToolRegistry registry = mock(ToolRegistry.class);
        AgentConfig existing = ownConfig(1L);
        existing.setToolNames("[\"file_explorer\"]");
        when(service.getById(1L)).thenReturn(existing);
        when(registry.containsTool("file_explorer")).thenReturn(true);
        when(registry.containsTool("nope_tool")).thenReturn(false);
        AgentConfigManagerTool tool = newTool(service, registry);

        ToolContext.set("auto", 100L, "code_assistant", 7L);
        String result = tool.execute(args("{\"action\":\"update_tools\",\"agent_config_id\":1," +
                "\"tools\":[\"file_explorer\",\"nope_tool\"]}"));

        assertTrue(result.startsWith("【工具不存在】"), result);
        assertTrue(result.contains("nope_tool"), result);
        verify(service, never()).update(any(), any());
    }

    @Test
    @DisplayName("U2 update_tools 写入的是「完整清单」的 JSON，且去重保序")
    void writesDedupedJson() {
        AgentConfigService service = mock(AgentConfigService.class);
        ToolRegistry registry = mock(ToolRegistry.class);
        AgentConfig existing = ownConfig(1L);
        existing.setToolNames("[\"file_explorer\"]");
        when(service.getById(1L)).thenReturn(existing);
        when(registry.containsTool("file_explorer")).thenReturn(true);
        when(registry.containsTool("command")).thenReturn(true);
        when(service.update(eq(1L), any())).thenAnswer(inv -> inv.getArgument(1));
        AgentConfigManagerTool tool = newTool(service, registry);

        ToolContext.set("auto", 100L, "code_assistant", 7L);
        String result = tool.execute(args("{\"action\":\"update_tools\",\"agent_config_id\":1," +
                "\"tools\":[\"file_explorer\",\"command\",\"file_explorer\"]}"));

        assertTrue(result.startsWith("✅"), result);
        assertTrue(result.contains("file_explorer, command"), result);
    }

    @Test
    @DisplayName("U3 空 tools 数组 → 归一为空串（= 使用全部工具），不是「一个工具都没有」")
    void emptyToolsMeansAllTools() {
        AgentConfigService service = mock(AgentConfigService.class);
        ToolRegistry registry = mock(ToolRegistry.class);
        AgentConfig existing = ownConfig(1L);
        existing.setToolNames("[\"file_explorer\"]");
        when(service.getById(1L)).thenReturn(existing);
        AgentConfig updated = ownConfig(1L);
        updated.setToolNames(null); // 服务层把空串归一为 NULL
        when(service.update(eq(1L), any())).thenReturn(updated);
        AgentConfigManagerTool tool = newTool(service, registry);

        ToolContext.set("auto", 100L, "code_assistant", 7L);
        String result = tool.execute(args("{\"action\":\"update_tools\",\"agent_config_id\":1,\"tools\":[]}"));

        assertTrue(result.contains("使用全部工具"), result);
        ArgumentCaptor<AgentConfig> captor = ArgumentCaptor.forClass(AgentConfig.class);
        verify(service).update(eq(1L), captor.capture());
        assertEquals("", captor.getValue().getToolNames(), "空清单必须写空串，交由服务层归一为 NULL");
    }

    @Test
    @DisplayName("U4 改别人的智能体必须拒绝，且不会写库")
    void rejectsSomeoneElsesConfig() {
        AgentConfigService service = mock(AgentConfigService.class);
        ToolRegistry registry = mock(ToolRegistry.class);
        AgentConfig other = ownConfig(2L);
        other.setUserId(999L); // 属于别人
        when(service.getById(2L)).thenReturn(other);
        AgentConfigManagerTool tool = newTool(service, registry);

        ToolContext.set("auto", 100L, "code_assistant", 7L);
        String result = tool.execute(args("{\"action\":\"update_tools\",\"agent_config_id\":2," +
                "\"tools\":[\"file_explorer\"]}"));

        assertTrue(result.startsWith("【权限拒绝】"), result);
        verify(service, never()).update(any(), any());
    }

    @Test
    @DisplayName("U5 未传 agent_config_id 时默认改「当前会话的智能体」")
    void defaultsToCurrentAgent() {
        AgentConfigService service = mock(AgentConfigService.class);
        ToolRegistry registry = mock(ToolRegistry.class);
        AgentConfig existing = ownConfig(5L);
        existing.setToolNames("[\"file_explorer\"]");
        when(service.getById(5L)).thenReturn(existing);
        when(registry.containsTool("command")).thenReturn(true);
        when(service.update(eq(5L), any())).thenAnswer(inv -> inv.getArgument(1));
        AgentConfigManagerTool tool = newTool(service, registry);

        ToolContext.set("auto", 100L, "code_assistant", 7L);
        ToolContext.setAgentConfigId(5L);
        String result = tool.execute(args("{\"action\":\"update_tools\",\"tools\":[\"command\"]}"));

        assertTrue(result.startsWith("✅"), result);
        verify(service).update(eq(5L), any());
    }

    // ==================== 顺序归一（缓存前缀保护） ====================

    @Test
    @DisplayName("U11 新工具追加在末尾，旧工具的相对顺序不变（缓存前缀保护）")
    void newToolsAreAppendedAfterExistingOrder() {
        AgentConfigService service = mock(AgentConfigService.class);
        ToolRegistry registry = mock(ToolRegistry.class);
        // 库里现有顺序：a → b → c
        AgentConfig existing = ownConfig(1L);
        existing.setToolNames("[\"a\",\"b\",\"c\"]");
        when(service.getById(1L)).thenReturn(existing);
        for (String name : List.of("a", "b", "c", "x")) {
            when(registry.containsTool(name)).thenReturn(true);
        }
        when(service.update(eq(1L), any())).thenReturn(existing);
        AgentConfigManagerTool tool = newTool(service, registry);

        ToolContext.set("auto", 100L, "code_assistant", 7L);
        // 模型给的是乱序：x 在前面、a/c 倒过来
        tool.execute(args("{\"action\":\"update_tools\",\"agent_config_id\":1," +
                "\"tools\":[\"x\",\"c\",\"b\",\"a\"]}"));

        ArgumentCaptor<AgentConfig> captor = ArgumentCaptor.forClass(AgentConfig.class);
        verify(service).update(eq(1L), captor.capture());
        assertEquals("[\"a\",\"b\",\"c\",\"x\"]", captor.getValue().getToolNames(),
                "落库顺序必须是「旧顺序保留 + 新工具追加末尾」，否则下一轮重建会打断缓存前缀");
    }

    @Test
    @DisplayName("U12 只是重排（集合未变）时不写库，也不动缓存前缀")
    void pureReorderDoesNotWrite() {
        AgentConfigService service = mock(AgentConfigService.class);
        ToolRegistry registry = mock(ToolRegistry.class);
        AgentConfig existing = ownConfig(1L);
        existing.setToolNames("[\"a\",\"b\",\"c\"]");
        when(service.getById(1L)).thenReturn(existing);
        for (String name : List.of("a", "b", "c")) {
            when(registry.containsTool(name)).thenReturn(true);
        }
        AgentConfigManagerTool tool = newTool(service, registry);

        ToolContext.set("auto", 100L, "code_assistant", 7L);
        String result = tool.execute(args("{\"action\":\"update_tools\",\"agent_config_id\":1," +
                "\"tools\":[\"c\",\"b\",\"a\"]}"));

        assertTrue(result.contains("无变化"), result);
        verify(service, never()).update(any(), any());
    }

    @Test
    @DisplayName("U13 「全部工具」状态下按默认工具组作合并基准")
    void allToolsStateUsesDefaultToolGroupAsBaseline() {
        AgentConfigService service = mock(AgentConfigService.class);
        ToolRegistry registry = mock(ToolRegistry.class);
        AgentConfig existing = ownConfig(1L);
        existing.setToolNames(null); // NULL = 使用全部工具
        when(service.getById(1L)).thenReturn(existing);
        for (String name : List.of("b", "c", "new_tool")) {
            when(registry.containsTool(name)).thenReturn(true);
        }
        when(service.update(eq(1L), any())).thenAnswer(inv -> inv.getArgument(1));

        DeepSeekConfig cfg = new DeepSeekConfig();
        cfg.setToolGroups(Map.of("code_agent_prompt.txt", List.of("a", "b", "c")));
        AgentConfigManagerTool tool = new AgentConfigManagerTool(mapper, service, registry, cfg);

        ToolContext.set("auto", 100L, "code_assistant", 7L);
        tool.execute(args("{\"action\":\"update_tools\",\"agent_config_id\":1," +
                "\"tools\":[\"new_tool\",\"c\",\"b\"]}"));

        ArgumentCaptor<AgentConfig> captor = ArgumentCaptor.forClass(AgentConfig.class);
        verify(service).update(eq(1L), captor.capture());
        assertEquals("[\"b\",\"c\",\"new_tool\"]", captor.getValue().getToolNames(),
                "基准应是默认工具组的顺序（b → c），新工具追加末尾");
    }

    // ==================== update_prompt ====================

    @Test
    @DisplayName("U6 update_prompt 传空串表示「用默认提示词」，不报错")
    void emptyPromptMeansDefault() {
        AgentConfigService service = mock(AgentConfigService.class);
        ToolRegistry registry = mock(ToolRegistry.class);
        when(service.getById(1L)).thenReturn(ownConfig(1L));
        AgentConfig updated = ownConfig(1L);
        updated.setSystemPrompt(null);
        when(service.update(eq(1L), any())).thenReturn(updated);
        AgentConfigManagerTool tool = newTool(service, registry);

        ToolContext.set("auto", 100L, "code_assistant", 7L);
        String result = tool.execute(args("{\"action\":\"update_prompt\",\"agent_config_id\":1," +
                "\"system_prompt\":\"\"}"));

        assertTrue(result.startsWith("✅"), result);
        assertTrue(result.contains("内置默认提示词"), result);
    }

    @Test
    @DisplayName("U7 缺 system_prompt 参数时报参数缺失（不静默清空提示词）")
    void missingPromptIsRejected() {
        AgentConfigService service = mock(AgentConfigService.class);
        ToolRegistry registry = mock(ToolRegistry.class);
        when(service.getById(1L)).thenReturn(ownConfig(1L));
        AgentConfigManagerTool tool = newTool(service, registry);

        ToolContext.set("auto", 100L, "code_assistant", 7L);
        String result = tool.execute(args("{\"action\":\"update_prompt\",\"agent_config_id\":1}"));

        assertTrue(result.startsWith("【缺少参数】"), result);
        verify(service, never()).update(any(), any());
    }

    // ==================== 参数与元信息 ====================

    @Test
    @DisplayName("U8 非法 action 给出可选值清单")
    void invalidActionListsOptions() {
        AgentConfigManagerTool tool = new AgentConfigManagerTool(mapper, mock(AgentConfigService.class),
                mock(ToolRegistry.class), null);
        ToolContext.set("auto", 100L, "code_assistant", 7L);

        String result = tool.execute(args("{\"action\":\"bogus\"}"));

        assertTrue(result.startsWith("【无效操作】"), result);
        assertTrue(result.contains("update_tools"), result);
    }

    @Test
    @DisplayName("U9 无会话上下文时报丢失（不抛异常）")
    void missingUserContextIsReported() {
        ToolContext.clear();
        AgentConfigManagerTool tool = new AgentConfigManagerTool(mapper, mock(AgentConfigService.class),
                mock(ToolRegistry.class), null);

        String result = tool.execute(args("{\"action\":\"list\"}"));

        assertTrue(result.startsWith("【会话上下文丢失】"), result);
    }

    @Test
    @DisplayName("U10 工具名与 action 枚举与说明一致")
    void metadataIsConsistent() {
        AgentConfigManagerTool tool = new AgentConfigManagerTool(mapper, mock(AgentConfigService.class),
                mock(ToolRegistry.class), null);

        assertTrue("agent_config_manager".equals(tool.getName()));
        JsonNode params = tool.getParameters();
        JsonNode actionEnum = params.path("properties").path("action").path("enum");
        assertTrue(actionEnum.isArray() && actionEnum.size() == 4, actionEnum.toString());
        // 名字里不能带空格/大写，否则工具调用解析会出问题
        assertFalse(actionEnum.toString().contains(" "));
    }

    // ==================== 辅助 ====================

    private AgentConfigManagerTool newTool(AgentConfigService service, ToolRegistry registry) {
        return new AgentConfigManagerTool(mapper, service, registry, null);
    }

    private AgentConfig ownConfig(Long id) {
        AgentConfig c = new AgentConfig();
        c.setId(id);
        c.setName("测试智能体");
        c.setUserId(7L);
        c.setEnabled(1);
        c.setIsDefault(0);
        c.setIsBuiltin(0);
        return c;
    }

    private JsonNode args(String json) {
        try {
            return mapper.readTree(json);
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }
}
