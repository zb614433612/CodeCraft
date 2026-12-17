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

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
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
        assertTrue(actionEnum.isArray() && actionEnum.size() == 6, actionEnum.toString());
        assertTrue(actionEnum.toString().contains("create") && actionEnum.toString().contains("delete"),
                actionEnum.toString());
        // 名字里不能带空格/大写，否则工具调用解析会出问题
        assertFalse(actionEnum.toString().contains(" "));
    }

    // ==================== create ====================

    @Test
    @DisplayName("C1 create 成功：归属/内置/默认被强制，名称归一，可选字段落库")
    void createSucceedsAndCapturesEntity() {
        AgentConfigService service = mock(AgentConfigService.class);
        ToolRegistry registry = mock(ToolRegistry.class);
        when(registry.containsTool("file_explorer")).thenReturn(true);
        when(registry.containsTool("file_writer")).thenReturn(true);
        stubCreate(service, 42L);
        AgentConfigManagerTool tool = newTool(service, registry);
        ToolContext.set("auto", 100L, "code_assistant", 7L);

        String result = tool.execute(args("{\"action\":\"create\",\"name\":\"  代码  评审助手 \","
                + "\"description\":\"  做代码评审  \",\"avatar\":\"🧑‍💻\","
                + "\"tools\":[\"file_explorer\",\"file_writer\"],"
                + "\"system_prompt\":\"你是资深代码评审员\"}"));

        assertEquals("✅ 已创建智能体 [42]「代码 评审助手」", result.split("\n")[0], result);
        ArgumentCaptor<AgentConfig> captor = ArgumentCaptor.forClass(AgentConfig.class);
        verify(service, times(1)).create(captor.capture());
        AgentConfig saved = captor.getValue();
        assertEquals(Long.valueOf(7L), saved.getUserId(), "归属必须是当前用户");
        assertEquals(Integer.valueOf(0), saved.getIsBuiltin(), "不允许建内置");
        assertEquals(Integer.valueOf(0), saved.getIsDefault(), "不允许建默认");
        assertEquals("代码 评审助手", saved.getName(), "名称必须 trim + 折叠内部空白");
        assertEquals("做代码评审", saved.getDescription());
        assertEquals("🧑‍💻", saved.getAvatar());
        assertEquals("[\"file_explorer\",\"file_writer\"]", saved.getToolNames());
        assertEquals("你是资深代码评审员", saved.getSystemPrompt());
    }

    @Test
    @DisplayName("C2 create 不传 tools / 传空数组 → toolNames 为 null（不是 \"[]\" 也不是 \"\"）")
    void emptyOrMissingToolsKeepsToolNamesNull() {
        AgentConfigService service = mock(AgentConfigService.class);
        ToolRegistry registry = mock(ToolRegistry.class);
        stubCreate(service, 42L);
        AgentConfigManagerTool tool = newTool(service, registry);
        ToolContext.set("auto", 100L, "code_assistant", 7L);

        String r1 = tool.execute(args("{\"action\":\"create\",\"name\":\"A\"}"));
        String r2 = tool.execute(args("{\"action\":\"create\",\"name\":\"A\",\"tools\":[]}"));

        ArgumentCaptor<AgentConfig> captor = ArgumentCaptor.forClass(AgentConfig.class);
        verify(service, times(2)).create(captor.capture());
        for (AgentConfig saved : captor.getAllValues()) {
            assertNull(saved.getToolNames(), "不传/空数组必须保持 NULL（= 全部工具），不能写 \"[]\"");
            assertNull(saved.getSystemPrompt(), "未传提示词不写空串");
            assertNull(saved.getAvatar(), "未传头像不写，交服务层兜底");
        }
        assertTrue(r1.contains("不限定（使用全部工具）"), r1);
        assertTrue(r2.contains("不限定（使用全部工具）"), r2);
    }

    @Test
    @DisplayName("C13 create 的 tools 去重保序")
    void createDedupesToolsKeepingOrder() {
        AgentConfigService service = mock(AgentConfigService.class);
        ToolRegistry registry = mock(ToolRegistry.class);
        when(registry.containsTool("file_writer")).thenReturn(true);
        when(registry.containsTool("file_explorer")).thenReturn(true);
        stubCreate(service, 42L);
        AgentConfigManagerTool tool = newTool(service, registry);
        ToolContext.set("auto", 100L, "code_assistant", 7L);

        tool.execute(args("{\"action\":\"create\",\"name\":\"A\","
                + "\"tools\":[\"file_writer\",\"file_explorer\",\"file_writer\"]}"));

        ArgumentCaptor<AgentConfig> captor = ArgumentCaptor.forClass(AgentConfig.class);
        verify(service).create(captor.capture());
        assertEquals("[\"file_writer\",\"file_explorer\"]", captor.getValue().getToolNames(),
                "create 与 update_tools 共用 collectToolNames：去重 + 保序");
    }

    @Test
    @DisplayName("C16 create 的同名预查失败不阻塞创建")
    void createSurvivesSameNameLookupFailure() {
        AgentConfigService service = mock(AgentConfigService.class);
        ToolRegistry registry = mock(ToolRegistry.class);
        when(service.listByUser(7L)).thenThrow(new RuntimeException("db down"));
        stubCreate(service, 42L);
        AgentConfigManagerTool tool = newTool(service, registry);
        ToolContext.set("auto", 100L, "code_assistant", 7L);

        String result = assertDoesNotThrow(() -> tool.execute(args("{\"action\":\"create\",\"name\":\"A\"}")));

        assertTrue(result.split("\n")[0].startsWith("✅"), result);
        assertFalse(result.contains("已存在同名"), result);
    }

    // ==================== create：拒绝分支 ====================

    @Test
    @DisplayName("C3 create 缺 name / name 全空白 / name 非字符串 → 【缺少参数】，不写库")
    void createWithoutNameIsRejected() {
        AgentConfigService service = mock(AgentConfigService.class);
        ToolRegistry registry = mock(ToolRegistry.class);
        AgentConfigManagerTool tool = newTool(service, registry);
        ToolContext.set("auto", 100L, "code_assistant", 7L);

        String r1 = tool.execute(args("{\"action\":\"create\"}"));
        String r2 = tool.execute(args("{\"action\":\"create\",\"name\":\"   \"}"));
        String r3 = tool.execute(args("{\"action\":\"create\",\"name\":123}"));

        for (String r : List.of(r1, r2, r3)) {
            assertTrue(r.startsWith("【缺少参数】"), r);
            assertTrue(r.contains("\"action\":\"create\""), r);
        }
        verify(service, never()).create(any());
    }

    @Test
    @DisplayName("C4 create 的 name 折叠后超 100 字符 → 【参数非法】，不截断也不写库")
    void createWithTooLongNameIsRejectedNotTruncated() {
        AgentConfigService service = mock(AgentConfigService.class);
        ToolRegistry registry = mock(ToolRegistry.class);
        AgentConfigManagerTool tool = newTool(service, registry);
        ToolContext.set("auto", 100L, "code_assistant", 7L);
        String longName = "a".repeat(101);

        String result = tool.execute(args("{\"action\":\"create\",\"name\":\"" + longName + "\"}"));

        assertTrue(result.startsWith("【参数非法】"), result);
        assertTrue(result.contains("101"), result);
        assertTrue(result.contains("未创建"), result);
        verify(service, never()).create(any());
    }

    @Test
    @DisplayName("C5 create 的 description 超 500 字符 → 【参数非法】，不写库")
    void createWithTooLongDescriptionIsRejected() {
        AgentConfigService service = mock(AgentConfigService.class);
        ToolRegistry registry = mock(ToolRegistry.class);
        AgentConfigManagerTool tool = newTool(service, registry);
        ToolContext.set("auto", 100L, "code_assistant", 7L);
        String longDesc = "d".repeat(501);

        String result = tool.execute(args("{\"action\":\"create\",\"name\":\"A\",\"description\":\""
                + longDesc + "\"}"));

        assertTrue(result.startsWith("【参数非法】"), result);
        assertTrue(result.contains("501"), result);
        verify(service, never()).create(any());
    }

    @Test
    @DisplayName("C6 create 的 tools 非数组 → 【参数非法】，不写库")
    void createWithNonArrayToolsIsRejected() {
        AgentConfigService service = mock(AgentConfigService.class);
        ToolRegistry registry = mock(ToolRegistry.class);
        AgentConfigManagerTool tool = newTool(service, registry);
        ToolContext.set("auto", 100L, "code_assistant", 7L);

        String r1 = tool.execute(args("{\"action\":\"create\",\"name\":\"A\",\"tools\":\"file_explorer\"}"));
        String r2 = tool.execute(args("{\"action\":\"create\",\"name\":\"A\",\"tools\":{}}"));

        for (String r : List.of(r1, r2)) {
            assertTrue(r.startsWith("【参数非法】"), r);
            assertTrue(r.contains("必须是字符串数组"), r);
        }
        verify(service, never()).create(any());
    }

    @Test
    @DisplayName("C7 create 的 tools 含未注册名 → 【工具不存在】并列出非法名，不写库")
    void createWithUnregisteredToolIsRejected() {
        AgentConfigService service = mock(AgentConfigService.class);
        ToolRegistry registry = mock(ToolRegistry.class);
        when(registry.containsTool("file_explorer")).thenReturn(true);
        when(registry.containsTool("nope_tool")).thenReturn(false);
        AgentConfigManagerTool tool = newTool(service, registry);
        ToolContext.set("auto", 100L, "code_assistant", 7L);

        String result = tool.execute(args("{\"action\":\"create\",\"name\":\"A\","
                + "\"tools\":[\"file_explorer\",\"nope_tool\"]}"));

        assertTrue(result.startsWith("【工具不存在】"), result);
        assertTrue(result.contains("nope_tool"), result);
        verify(service, never()).create(any());
    }

    @Test
    @DisplayName("C12 create 服务层抛 IllegalArgumentException → 【创建失败】，异常不抛给模型")
    void createFailureIsReported() {
        AgentConfigService service = mock(AgentConfigService.class);
        ToolRegistry registry = mock(ToolRegistry.class);
        when(service.create(any())).thenThrow(new IllegalArgumentException("name 不能为空"));
        AgentConfigManagerTool tool = newTool(service, registry);
        ToolContext.set("auto", 100L, "code_assistant", 7L);

        String result = assertDoesNotThrow(() -> tool.execute(args("{\"action\":\"create\",\"name\":\"A\"}")));

        assertTrue(result.startsWith("【创建失败】"), result);
        assertTrue(result.contains("name 不能为空"), result);
        assertTrue(result.contains("未创建任何智能体"), result);
    }

    // ==================== create：文案与降级 ====================

    @Test
    @DisplayName("C8 create 成功文案：首行含新 id + 下一步动作 + 不切换本会话")
    void createSuccessMessageHasIdAndNextSteps() {
        AgentConfigService service = mock(AgentConfigService.class);
        ToolRegistry registry = mock(ToolRegistry.class);
        stubCreate(service, 42L);
        AgentConfigManagerTool tool = newTool(service, registry);
        ToolContext.set("auto", 100L, "code_assistant", 7L);

        String result = tool.execute(args("{\"action\":\"create\",\"name\":\"代码评审助手\"}"));

        assertEquals("✅ 已创建智能体 [42]「代码评审助手」", result.split("\n")[0], result);
        assertTrue(result.contains("update_tools"), result);
        assertTrue(result.contains("update_prompt"), result);
        assertTrue(result.contains("action=get"), result);
        assertTrue(result.contains("action=list"), result);
        assertTrue(result.contains("agent_config_id=42"), result);
        assertTrue(result.contains("不会自动切换本会话"), result);
        assertTrue(result.contains("非默认"), result);
    }

    @Test
    @DisplayName("C9 create 同名提醒只算「自己的」，系统级同名不算")
    void createWarnsSameNameOnlyForOwnConfigs() {
        AgentConfigService service = mock(AgentConfigService.class);
        ToolRegistry registry = mock(ToolRegistry.class);
        AgentConfig mine = ownConfig(12L);
        mine.setName("代码评审助手");
        AgentConfig sys = systemConfig(99L);
        sys.setName("代码评审助手");
        when(service.listByUser(7L)).thenReturn(List.of(mine, sys));
        stubCreate(service, 42L);
        AgentConfigManagerTool tool = newTool(service, registry);
        ToolContext.set("auto", 100L, "code_assistant", 7L);

        String result = tool.execute(args("{\"action\":\"create\",\"name\":\"代码评审助手\"}"));

        assertTrue(result.startsWith("✅"), result);
        assertTrue(result.contains("已存在同名智能体 [12]"), result);
        assertFalse(result.contains("[99]"), "系统级同名不算「你自己的同名」");
    }

    @Test
    @DisplayName("C10 create 传不可写字段：忽略并点名，不落库")
    void createIgnoresUnknownFields() {
        AgentConfigService service = mock(AgentConfigService.class);
        ToolRegistry registry = mock(ToolRegistry.class);
        stubCreate(service, 42L);
        AgentConfigManagerTool tool = newTool(service, registry);
        ToolContext.set("auto", 100L, "code_assistant", 7L);

        String result = tool.execute(args("{\"action\":\"create\",\"name\":\"A\","
                + "\"model_name\":\"deepseek-chat\",\"work_dir\":\"D:/x\"}"));

        assertTrue(result.startsWith("✅"), result);
        assertTrue(result.contains("已忽略"), result);
        assertTrue(result.contains("model_name"), result);
        assertTrue(result.contains("work_dir"), result);
        ArgumentCaptor<AgentConfig> captor = ArgumentCaptor.forClass(AgentConfig.class);
        verify(service).create(captor.capture());
        assertNull(captor.getValue().getModelName(), "调度参数不得由工具设置");
        assertNull(captor.getValue().getWorkDir(), "调度参数不得由工具设置");
    }

    @Test
    @DisplayName("C11 create 的 avatar 非法（URL / 超长 / 空串）→ 降级为默认，仍创建成功")
    void createDowngradesInvalidAvatar() {
        AgentConfigService service = mock(AgentConfigService.class);
        ToolRegistry registry = mock(ToolRegistry.class);
        stubCreate(service, 42L);
        AgentConfigManagerTool tool = newTool(service, registry);
        ToolContext.set("auto", 100L, "code_assistant", 7L);

        String r1 = tool.execute(args("{\"action\":\"create\",\"name\":\"A\",\"avatar\":\"https://x/y.png\"}"));
        String r2 = tool.execute(args("{\"action\":\"create\",\"name\":\"A\",\"avatar\":\"🧑‍💻🧑‍💻🧑‍💻\"}"));
        String r3 = tool.execute(args("{\"action\":\"create\",\"name\":\"A\",\"avatar\":\"\"}"));

        for (String r : List.of(r1, r2, r3)) {
            assertTrue(r.startsWith("✅"), r);
            assertTrue(r.contains("avatar 未采用"), r);
        }
        ArgumentCaptor<AgentConfig> captor = ArgumentCaptor.forClass(AgentConfig.class);
        verify(service, times(3)).create(captor.capture());
        for (AgentConfig saved : captor.getAllValues()) {
            assertNull(saved.getAvatar(), "非法 avatar 不写入，交服务层兜底 🤖");
        }
    }

    @Test
    @DisplayName("C14 create 传 confirm / agent_config_id 也被忽略（白名单恰好 6 键）")
    void createIgnoresConfirmAndConfigId() {
        AgentConfigService service = mock(AgentConfigService.class);
        ToolRegistry registry = mock(ToolRegistry.class);
        stubCreate(service, 42L);
        AgentConfigManagerTool tool = newTool(service, registry);
        ToolContext.set("auto", 100L, "code_assistant", 7L);

        String result = tool.execute(args("{\"action\":\"create\",\"name\":\"A\","
                + "\"confirm\":true,\"agent_config_id\":57}"));

        assertTrue(result.startsWith("✅"), result);
        assertTrue(result.contains("已忽略"), result);
        assertTrue(result.contains("confirm"), result);
        assertTrue(result.contains("agent_config_id"), result);
        verify(service, never()).delete(any());
        verify(service, never()).getById(any());
    }

    @Test
    @DisplayName("C15 create 不能伪造归属 / 内置 / 默认 / id")
    void createCannotForgeOwnershipOrBuiltinOrDefault() {
        AgentConfigService service = mock(AgentConfigService.class);
        ToolRegistry registry = mock(ToolRegistry.class);
        stubCreate(service, 42L);
        AgentConfigManagerTool tool = newTool(service, registry);
        ToolContext.set("auto", 100L, "code_assistant", 7L);

        String result = tool.execute(args("{\"action\":\"create\",\"name\":\"A\","
                + "\"user_id\":8,\"is_builtin\":1,\"is_default\":1,\"id\":999}"));

        assertTrue(result.startsWith("✅"), result);
        ArgumentCaptor<AgentConfig> captor = ArgumentCaptor.forClass(AgentConfig.class);
        verify(service).create(captor.capture());
        AgentConfig saved = captor.getValue();
        assertEquals(Long.valueOf(7L), saved.getUserId(), "归属只能是当前用户，绝不能被 user_id 参数改写");
        assertEquals(Integer.valueOf(0), saved.getIsBuiltin(), "不允许建内置");
        assertEquals(Integer.valueOf(0), saved.getIsDefault(), "不允许建默认");
        assertNotEquals(Long.valueOf(999L), saved.getId(), "id 必须由库生成，不能由参数指定");
        assertTrue(result.contains("已忽略"), result);
        assertTrue(result.contains("user_id"), result);
        assertTrue(result.contains("is_builtin"), result);
        assertTrue(result.contains("is_default"), result);
    }

    // ==================== delete：七道闸门 ====================

    @Test
    @DisplayName("D1 delete 内置优先于系统级（种子 id=1 同时命中），且不报未确认")
    void deleteRejectsBuiltinBeforeSystemLevel() {
        AgentConfigService service = mock(AgentConfigService.class);
        ToolRegistry registry = mock(ToolRegistry.class);
        when(service.getById(1L)).thenReturn(builtinConfig(1L));
        AgentConfigManagerTool tool = newTool(service, registry);
        ToolContext.set("auto", 100L, "code_assistant", 7L);

        String result = tool.execute(args("{\"action\":\"delete\",\"agent_config_id\":1,\"confirm\":true}"));

        assertTrue(result.startsWith("【拒绝删除】"), result);
        assertTrue(result.contains("内置"), result);
        assertFalse(result.contains("系统级"), result);
        assertFalse(result.contains("未确认"), result);
        assertTrue(result.contains("（内置）"), result);
        assertTrue(result.contains("action=list"), result);
        verify(service, never()).delete(any());
    }

    @Test
    @DisplayName("D2 delete 系统级配置被拒（即使带 confirm）")
    void deleteRejectsSystemConfig() {
        AgentConfigService service = mock(AgentConfigService.class);
        ToolRegistry registry = mock(ToolRegistry.class);
        when(service.getById(3L)).thenReturn(systemConfig(3L));
        AgentConfigManagerTool tool = newTool(service, registry);
        ToolContext.set("auto", 100L, "code_assistant", 7L);

        String result = tool.execute(args("{\"action\":\"delete\",\"agent_config_id\":3,\"confirm\":true}"));

        assertTrue(result.startsWith("【权限拒绝】"), result);
        assertTrue(result.contains("系统级"), result);
        assertTrue(result.contains("管理员"), result);
        verify(service, never()).delete(any());
    }

    @Test
    @DisplayName("D3 delete 别人的配置被拒")
    void deleteRejectsOthersConfig() {
        AgentConfigService service = mock(AgentConfigService.class);
        ToolRegistry registry = mock(ToolRegistry.class);
        when(service.getById(4L)).thenReturn(othersConfig(4L));
        AgentConfigManagerTool tool = newTool(service, registry);
        ToolContext.set("auto", 100L, "code_assistant", 7L);

        String result = tool.execute(args("{\"action\":\"delete\",\"agent_config_id\":4,\"confirm\":true}"));

        assertTrue(result.startsWith("【权限拒绝】"), result);
        assertTrue(result.contains("不属于当前用户"), result);
        assertTrue(result.contains("自己创建"), result);
        verify(service, never()).delete(any());
    }

    @Test
    @DisplayName("D4 delete 当前会话在用的智能体被拒（硬拒绝先于 confirm）")
    void deleteRejectsCurrentSessionAgent() {
        AgentConfigService service = mock(AgentConfigService.class);
        ToolRegistry registry = mock(ToolRegistry.class);
        when(service.getById(57L)).thenReturn(ownConfig(57L));
        AgentConfigManagerTool tool = newTool(service, registry);
        ToolContext.set("auto", 100L, "code_assistant", 7L);
        ToolContext.setAgentConfigId(57L);

        String result = tool.execute(args("{\"action\":\"delete\",\"agent_config_id\":57,\"confirm\":true}"));

        assertTrue(result.startsWith("【拒绝删除】"), result);
        assertTrue(result.contains("当前会话"), result);
        assertFalse(result.contains("未确认"), result);
        assertTrue(result.contains("新建会话"), result);
        verify(service, never()).delete(any());
    }

    @Test
    @DisplayName("D5 delete 缺 id / 0 / 负数 / 非数字 → 【缺少参数】，且绝不回退当前会话智能体")
    void deleteNeedsExplicitConfigId() {
        AgentConfigService service = mock(AgentConfigService.class);
        ToolRegistry registry = mock(ToolRegistry.class);
        AgentConfigManagerTool tool = newTool(service, registry);
        ToolContext.set("auto", 100L, "code_assistant", 7L);
        ToolContext.setAgentConfigId(57L);

        String r1 = tool.execute(args("{\"action\":\"delete\"}"));
        String r2 = tool.execute(args("{\"action\":\"delete\",\"agent_config_id\":0}"));
        String r3 = tool.execute(args("{\"action\":\"delete\",\"agent_config_id\":-1}"));
        String r4 = tool.execute(args("{\"action\":\"delete\",\"agent_config_id\":\"abc\"}"));

        for (String r : List.of(r1, r2, r3, r4)) {
            assertTrue(r.startsWith("【缺少参数】"), r);
            assertTrue(r.contains("agent_config_id"), r);
            assertTrue(r.contains("action=list"), r);
        }
        verify(service, never()).delete(any());
        verify(service, never()).getById(any());
    }

    @Test
    @DisplayName("D6 delete 目标不存在 → 【配置不存在】并提示 action=list")
    void deleteReportsMissingConfig() {
        AgentConfigService service = mock(AgentConfigService.class);
        ToolRegistry registry = mock(ToolRegistry.class);
        when(service.getById(57L)).thenReturn(null);
        AgentConfigManagerTool tool = newTool(service, registry);
        ToolContext.set("auto", 100L, "code_assistant", 7L);

        String result = tool.execute(args("{\"action\":\"delete\",\"agent_config_id\":57,\"confirm\":true}"));

        assertTrue(result.startsWith("【配置不存在】"), result);
        assertTrue(result.contains("action=list"), result);
        verify(service, never()).delete(any());
    }

    @Test
    @DisplayName("D13 delete 无用户上下文时停在前置 P2（先于闸门 1）")
    void deleteWithoutUserContextStopsBeforeGate1() {
        AgentConfigService service = mock(AgentConfigService.class);
        ToolRegistry registry = mock(ToolRegistry.class);
        AgentConfigManagerTool tool = newTool(service, registry);
        ToolContext.clear();

        String result = tool.execute(args("{\"action\":\"delete\"}"));

        assertTrue(result.startsWith("【会话上下文丢失】"), result);
        assertFalse(result.contains("【缺少参数】"), result);
        verify(service, never()).getById(any());
        verify(service, never()).delete(any());
    }

    // ==================== delete：两段式确认与成功 ====================

    @Test
    @DisplayName("D7 delete 不带 confirm → 返回预览（含 5 类级联与 confirm 示例），不删库")
    void deleteWithoutConfirmReturnsPreview() {
        AgentConfigService service = mock(AgentConfigService.class);
        ToolRegistry registry = mock(ToolRegistry.class);
        when(service.getById(57L)).thenReturn(ownConfig(57L));
        AgentConfigManagerTool tool = newTool(service, registry);
        ToolContext.set("auto", 100L, "code_assistant", 7L);

        String result = tool.execute(args("{\"action\":\"delete\",\"agent_config_id\":57}"));

        assertTrue(result.contains("未执行删除"), result);
        assertTrue(result.contains("[57]"), result);
        assertTrue(result.contains("测试智能体"), result);
        assertTrue(result.contains("一并删除"), result);
        assertTrue(result.contains("不可恢复"), result);
        assertTrue(result.contains("会话"), result);
        assertTrue(result.contains("消息"), result);
        assertTrue(result.contains("子智能体日志"), result);
        assertTrue(result.contains("技能"), result);
        assertTrue(result.contains("定时任务"), result);
        assertTrue(result.contains("\"confirm\":true"), result);
        verify(service, never()).delete(any());
    }

    @Test
    @DisplayName("D8 delete 预览：目标是默认智能体时追加警示（不构成拒绝）")
    void deletePreviewWarnsWhenDefault() {
        AgentConfigService service = mock(AgentConfigService.class);
        ToolRegistry registry = mock(ToolRegistry.class);
        AgentConfig def = ownConfig(57L);
        def.setIsDefault(1);
        when(service.getById(57L)).thenReturn(def);
        AgentConfigManagerTool tool = newTool(service, registry);
        ToolContext.set("auto", 100L, "code_assistant", 7L);

        String result = tool.execute(args("{\"action\":\"delete\",\"agent_config_id\":57}"));

        assertFalse(result.startsWith("【拒绝删除】"), result);
        assertTrue(result.contains("默认智能体"), result);
        verify(service, never()).delete(any());
    }

    @Test
    @DisplayName("D9 delete 的 confirm 只认布尔 true（字符串 / 数字均视为未确认）")
    void deleteConfirmOnlyAcceptsBooleanTrue() {
        AgentConfigService service = mock(AgentConfigService.class);
        ToolRegistry registry = mock(ToolRegistry.class);
        when(service.getById(57L)).thenReturn(ownConfig(57L));
        AgentConfigManagerTool tool = newTool(service, registry);
        ToolContext.set("auto", 100L, "code_assistant", 7L);

        String r1 = tool.execute(args("{\"action\":\"delete\",\"agent_config_id\":57,\"confirm\":\"true\"}"));
        String r2 = tool.execute(args("{\"action\":\"delete\",\"agent_config_id\":57,\"confirm\":1}"));

        assertTrue(r1.contains("未执行删除"), r1);
        assertTrue(r2.contains("未执行删除"), r2);
        verify(service, never()).delete(any());
    }

    @Test
    @DisplayName("D10 delete 带 confirm 且满足全部闸门 → 真删 + 级联与不可恢复提示")
    void deleteSucceedsWithConfirm() {
        AgentConfigService service = mock(AgentConfigService.class);
        ToolRegistry registry = mock(ToolRegistry.class);
        when(service.getById(57L)).thenReturn(ownConfig(57L));
        // 必须打桩：不打桩时 Mockito 默认返回空 list → remaining==0 → 文案走「已无可用智能体」分支
        when(service.listByUser(7L)).thenReturn(List.of(ownConfig(58L)));
        AgentConfigManagerTool tool = newTool(service, registry);
        ToolContext.set("auto", 100L, "code_assistant", 7L);

        String result = tool.execute(args("{\"action\":\"delete\",\"agent_config_id\":57,\"confirm\":true}"));

        verify(service, times(1)).delete(57L);
        assertTrue(result.split("\n")[0].startsWith("✅ 已删除智能体 [57]"), result);
        assertTrue(result.contains("测试智能体"), result);
        assertTrue(result.contains("一并删除"), result);
        assertTrue(result.contains("不可恢复"), result);
        assertTrue(result.contains("action=list"), result);
        assertTrue(result.contains("还有 1 个"), result);
    }

    @Test
    @DisplayName("D11 delete 默认智能体成功 → 提示名下已无默认智能体")
    void deleteDefaultAgentWarnsNoDefaultLeft() {
        AgentConfigService service = mock(AgentConfigService.class);
        ToolRegistry registry = mock(ToolRegistry.class);
        AgentConfig def = ownConfig(57L);
        def.setIsDefault(1);
        when(service.getById(57L)).thenReturn(def);
        when(service.listByUser(7L)).thenReturn(List.of(ownConfig(58L)));
        AgentConfigManagerTool tool = newTool(service, registry);
        ToolContext.set("auto", 100L, "code_assistant", 7L);

        String result = tool.execute(args("{\"action\":\"delete\",\"agent_config_id\":57,\"confirm\":true}"));

        assertTrue(result.startsWith("✅"), result);
        assertTrue(result.contains("已无默认智能体"), result);
        verify(service).delete(57L);
    }

    @Test
    @DisplayName("D12 delete 服务层抛 IllegalArgumentException → 【删除失败】，异常不抛给模型")
    void deleteFailureIsReported() {
        AgentConfigService service = mock(AgentConfigService.class);
        ToolRegistry registry = mock(ToolRegistry.class);
        when(service.getById(57L)).thenReturn(ownConfig(57L));
        doThrow(new IllegalArgumentException("Agent配置不存在: 57")).when(service).delete(57L);
        AgentConfigManagerTool tool = newTool(service, registry);
        ToolContext.set("auto", 100L, "code_assistant", 7L);

        String result = assertDoesNotThrow(
                () -> tool.execute(args("{\"action\":\"delete\",\"agent_config_id\":57,\"confirm\":true}")));

        assertTrue(result.startsWith("【删除失败】"), result);
        assertTrue(result.contains("Agent配置不存在: 57"), result);
        assertTrue(result.contains("未删除任何数据"), result);
    }

    @Test
    @DisplayName("D14 delete 的剩余数量只数「自己的」，不把系统级算进去")
    void deleteRemainingCountOnlyCountsOwnConfigs() {
        AgentConfigService service = mock(AgentConfigService.class);
        ToolRegistry registry = mock(ToolRegistry.class);
        when(service.getById(57L)).thenReturn(ownConfig(57L));
        when(service.listByUser(7L)).thenReturn(List.of(ownConfig(58L), systemConfig(99L)));
        AgentConfigManagerTool tool = newTool(service, registry);
        ToolContext.set("auto", 100L, "code_assistant", 7L);

        String result = tool.execute(args("{\"action\":\"delete\",\"agent_config_id\":57,\"confirm\":true}"));

        assertTrue(result.contains("还有 1 个"), result);
        assertFalse(result.contains("还有 2 个"), result);
    }

    @Test
    @DisplayName("D15 delete 非默认智能体：不出现默认警示")
    void deleteNonDefaultHasNoDefaultWarning() {
        AgentConfigService service = mock(AgentConfigService.class);
        ToolRegistry registry = mock(ToolRegistry.class);
        when(service.getById(57L)).thenReturn(ownConfig(57L));
        when(service.listByUser(7L)).thenReturn(List.of(ownConfig(58L)));
        AgentConfigManagerTool tool = newTool(service, registry);
        ToolContext.set("auto", 100L, "code_assistant", 7L);

        String result = tool.execute(args("{\"action\":\"delete\",\"agent_config_id\":57,\"confirm\":true}"));

        assertTrue(result.contains("不可恢复"), result);
        assertFalse(result.contains("已无默认智能体"), result);
        assertFalse(result.contains("原是你的默认智能体"), result);
    }

    // ==================== 元数据 / 参数 / 回归护栏 ====================

    @Test
    @DisplayName("X1 缺 action / 非法 action 的可选值清单含 create 与 delete")
    void actionOptionsListIncludesCreateAndDelete() {
        AgentConfigManagerTool tool = new AgentConfigManagerTool(mapper, mock(AgentConfigService.class),
                mock(ToolRegistry.class), null);
        ToolContext.set("auto", 100L, "code_assistant", 7L);

        String r1 = tool.execute(args("{}"));
        String r2 = tool.execute(args("{\"action\":\"bogus\"}"));

        assertTrue(r1.startsWith("【参数缺失】"), r1);
        assertTrue(r1.contains("create") && r1.contains("delete"), r1);
        assertTrue(r2.startsWith("【无效操作】"), r2);
        assertTrue(r2.contains("create") && r2.contains("delete"), r2);
    }

    @Test
    @DisplayName("X2 getParameters 暴露 4 个新属性，required 仍只有 action")
    void parametersExposeFourNewPropertiesAndKeepRequiredActionOnly() {
        AgentConfigManagerTool tool = new AgentConfigManagerTool(mapper, mock(AgentConfigService.class),
                mock(ToolRegistry.class), null);

        JsonNode params = tool.getParameters();
        JsonNode props = params.path("properties");
        assertEquals("string", props.path("name").path("type").asText(), props.toString());
        assertEquals("string", props.path("description").path("type").asText(), props.toString());
        assertEquals("string", props.path("avatar").path("type").asText(), props.toString());
        assertEquals("boolean", props.path("confirm").path("type").asText(), props.toString());

        JsonNode required = params.path("required");
        assertTrue(required.isArray() && required.size() == 1, required.toString());
        assertEquals("action", required.get(0).asText(), required.toString());
        assertFalse(required.toString().contains("confirm"), "confirm 永不入必填表");

        String actionDesc = props.path("action").path("description").asText();
        assertTrue(actionDesc.contains("create=") && actionDesc.contains("delete="), actionDesc);
        String confirmDesc = props.path("confirm").path("description").asText();
        assertTrue(confirmDesc.contains("false") && confirmDesc.contains("预览"), confirmDesc);
        String idDesc = props.path("agent_config_id").path("description").asText();
        assertTrue(idDesc.contains("delete"), idDesc);
    }

    @Test
    @DisplayName("X3 getDescription 教得会 create / delete 的安全要点")
    void descriptionTeachesCreateAndDeleteSafety() {
        AgentConfigManagerTool tool = new AgentConfigManagerTool(mapper, mock(AgentConfigService.class),
                mock(ToolRegistry.class), null);

        String desc = tool.getDescription();

        assertTrue(desc.contains("create="), desc);
        assertTrue(desc.contains("delete="), desc);
        assertTrue(desc.contains("confirm=true"), desc);
        assertTrue(desc.contains("未经用户明确同意"), desc);
        assertTrue(desc.contains("调度参数"), desc);
        assertTrue(desc.contains("不可恢复"), desc);
    }

    @Test
    @DisplayName("X4 系统级配置仍可 get（checkAccess 语义未被改严）")
    void systemConfigStillReadableByGet() {
        AgentConfigService service = mock(AgentConfigService.class);
        ToolRegistry registry = mock(ToolRegistry.class);
        when(service.getById(3L)).thenReturn(systemConfig(3L));
        when(registry.size()).thenReturn(0);
        AgentConfigManagerTool tool = newTool(service, registry);
        ToolContext.set("auto", 100L, "code_assistant", 7L);

        String result = tool.execute(args("{\"action\":\"get\",\"agent_config_id\":3}"));

        assertFalse(result.startsWith("【权限拒绝】"), result);
        assertTrue(result.contains("智能体配置 [3]"), result);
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

    /** 内置 + 系统级（种子 id=1 的真实形态：is_builtin=1 且 user_id 为 NULL） */
    private AgentConfig builtinConfig(Long id) {
        AgentConfig c = ownConfig(id);
        c.setName("AI 助手");
        c.setUserId(null);
        c.setIsBuiltin(1);
        return c;
    }

    /** 系统级（user_id 为 NULL、非内置） */
    private AgentConfig systemConfig(Long id) {
        AgentConfig c = ownConfig(id);
        c.setName("系统智能体");
        c.setUserId(null);
        return c;
    }

    /** 别人的（user_id=8） */
    private AgentConfig othersConfig(Long id) {
        AgentConfig c = ownConfig(id);
        c.setName("别人的智能体");
        c.setUserId(8L);
        return c;
    }

    /** 打桩 create：把新 id 回填到传入实体并返回（模拟服务层 insert 后回填 id） */
    private void stubCreate(AgentConfigService service, Long newId) {
        when(service.create(any())).thenAnswer(inv -> {
            AgentConfig c = inv.getArgument(0);
            c.setId(newId);
            return c;
        });
    }
}
