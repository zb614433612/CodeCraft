package com.example.agentdeepseek.agent.service.subagent;

import com.example.agentdeepseek.tool.PermissionContext;
import com.example.agentdeepseek.tool.Tool;
import com.example.agentdeepseek.tool.ToolExecutor;
import com.example.agentdeepseek.tool.ToolRegistry;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 子 Agent 工具执行的安全护栏（批次 10d-2）。
 *
 * <p>这批测试守的是两条**曾经出过问题**的规则：</p>
 * <ol>
 *   <li><b>授权工具集之外的调用必须直接拒绝</b>，且不进高危授权流程 ——
 *       否则用户点一次「批准」就能让子 Agent 执行 fork 时根本没授权的工具；</li>
 *   <li><b>工具抛异常不能让整个子 Agent 崩掉</b> —— 转成错误文本回给模型，
 *       模型还能自我修正。</li>
 * </ol>
 *
 * <p>这两条都没有任何其他测试覆盖 —— 在抽类之前它们只靠人工阅读保证。</p>
 */
class SubAgentToolRunnerTest {

    private ToolRegistry toolRegistry;
    private ObjectMapper objectMapper;
    private SubAgentToolRunner runner;

    private static final String AGENT_ID = "agent-1";
    private static final Long CONV_ID = 100L;

    @BeforeEach
    void setUp() {
        toolRegistry = mock(ToolRegistry.class);
        objectMapper = new ObjectMapper();
        runner = new SubAgentToolRunner(toolRegistry, objectMapper);
    }

    @AfterEach
    void tearDown() {
        // 会话级批准是静态 Map：不清理会污染后续用例
        // （实测症状：前一个用例 setSessionApproved 后，后一个「未批准」用例里高危工具直接放行了）
        PermissionContext.removeSessionApproved(CONV_ID);
        PermissionContext.clear();
    }

    @Test
    @DisplayName("授权工具集之外的工具：直接拒绝，且不进入高危授权流程")
    void toolOutsideAllowlistIsRejected() {
        Tool shell = mockTool("command", "执行命令");
        when(toolRegistry.getTool("command")).thenReturn(shell);

        // 只授权了 file_explorer，但模型调用了 command
        List<ToolExecutor.ToolCallResult> results = runner.execute(
                toolCalls(call("c1", "command", "{\"command\":\"rm -rf /\"}")),
                List.of("file_explorer"),
                AGENT_ID, CONV_ID);

        assertEquals(1, results.size());
        ToolExecutor.ToolCallResult result = results.get(0);
        assertTrue(result.getContent().contains("不在本子Agent的授权工具列表内"),
                "必须明确告知模型该工具未授权");
        assertFalse(result.isRestricted(),
                "关键：拒绝时不能标记为 restricted——标记了就会走到「等用户批准」流程，"
                        + "用户一点批准就把未授权的工具放行了");
        verify(shell, never()).execute(any());
    }

    @Test
    @DisplayName("授权内的普通工具：正常执行并返回结果")
    void allowedToolExecutes() {
        Tool explorer = mockTool("file_explorer", "浏览文件");
        when(toolRegistry.getTool("file_explorer")).thenReturn(explorer);
        when(explorer.execute(any())).thenReturn("文件树内容");

        List<ToolExecutor.ToolCallResult> results = runner.execute(
                toolCalls(call("c1", "file_explorer", "{}")),
                List.of("file_explorer"),
                AGENT_ID, CONV_ID);

        assertEquals(1, results.size());
        assertEquals("文件树内容", results.get(0).getContent());
        assertFalse(results.get(0).isRestricted(), "普通工具不受限");
        verify(explorer).execute(any());
    }

    @Test
    @DisplayName("高危工具未获会话批准：标记 restricted 并返回待授权文案，不执行")
    void highRiskToolWithoutApprovalIsRestricted() {
        Tool writer = mockTool("file_writer", "写文件");
        when(toolRegistry.getTool("file_writer")).thenReturn(writer);

        List<ToolExecutor.ToolCallResult> results = runner.execute(
                toolCalls(call("c1", "file_writer", "{\"path\":\"a.txt\"}")),
                List.of("file_writer"),
                AGENT_ID, CONV_ID);

        assertEquals(1, results.size());
        assertTrue(results.get(0).isRestricted(), "高危工具未批准时必须标记 restricted，由上层发起授权");
        assertTrue(results.get(0).getContent().contains("需要用户授权"));
        verify(writer, never()).execute(any());
    }

    @Test
    @DisplayName("会话已批准：高危工具不再受限，直接执行（避免反复弹框）")
    void highRiskToolExecutesWhenSessionApproved() {
        PermissionContext.setSessionApproved(CONV_ID);   // 模拟本会话已批准过

        Tool writer = mockTool("file_writer", "写文件");
        when(toolRegistry.getTool("file_writer")).thenReturn(writer);
        when(writer.execute(any())).thenReturn("写入成功：/tmp/a.txt");

        List<ToolExecutor.ToolCallResult> results = runner.execute(
                toolCalls(call("c1", "file_writer", "{\"path\":\"a.txt\"}")),
                List.of("file_writer"),
                AGENT_ID, CONV_ID);

        assertEquals(1, results.size());
        assertFalse(results.get(0).isRestricted(), "会话已批准时不应再标记受限");
        assertEquals("写入成功：/tmp/a.txt", results.get(0).getContent());
        verify(writer).execute(any());
    }

    @Test
    @DisplayName("工具抛异常：转成错误文本，不向上抛（否则整个子 Agent 崩掉）")
    void toolExceptionBecomesErrorMessage() {
        Tool broken = mockTool("file_explorer", "浏览文件");
        when(toolRegistry.getTool("file_explorer")).thenReturn(broken);
        when(broken.execute(any())).thenThrow(new RuntimeException("磁盘满"));

        List<ToolExecutor.ToolCallResult> results = runner.execute(
                toolCalls(call("c1", "file_explorer", "{}")),
                List.of("file_explorer"),
                AGENT_ID, CONV_ID);

        assertEquals(1, results.size(), "异常不应让整个 execute 抛出");
        assertTrue(results.get(0).getContent().contains("工具执行异常"),
                "要把异常转成文本回给模型，让它能自我修正");
        assertTrue(results.get(0).getContent().contains("磁盘满"));
    }

    @Test
    @DisplayName("未知工具：返回错误文案而不是抛异常（模型可能幻觉出不存在的工具名）")
    void unknownToolReturnsErrorText() {
        when(toolRegistry.getTool("不存在的工具")).thenReturn(null);

        List<ToolExecutor.ToolCallResult> results = runner.execute(
                toolCalls(call("c1", "不存在的工具", "{}")),
                List.of("不存在的工具"),   // 即使在授权集里，注册表也没有它
                AGENT_ID, CONV_ID);

        assertEquals(1, results.size());
        assertTrue(results.get(0).getContent().contains("未知工具"));
        assertFalse(results.get(0).isRestricted());
    }

    @Test
    @DisplayName("非法 JSON 参数：按空对象处理，仍调用工具（让工具自己报参数缺失）")
    void malformedJsonFallsBackToEmptyObject() {
        Tool explorer = mockTool("file_explorer", "浏览文件");
        when(toolRegistry.getTool("file_explorer")).thenReturn(explorer);
        when(explorer.execute(any())).thenReturn("ok");

        List<ToolExecutor.ToolCallResult> results = runner.execute(
                toolCalls(call("c1", "file_explorer", "{这不是合法JSON")),
                List.of("file_explorer"),
                AGENT_ID, CONV_ID);

        assertEquals(1, results.size());
        assertEquals("ok", results.get(0).getContent(), "非法 JSON 不应阻断执行");
        verify(explorer).execute(any());
    }

    @Test
    @DisplayName("缺少 id 或 name 的调用被跳过（防 NullNode 当成字符串 \"null\"）")
    void invalidToolCallsAreSkipped() {
        JsonNode calls = objectMapper.createArrayNode()
                .add(objectMapper.createObjectNode()
                        .put("id", "")
                        .set("function", objectMapper.createObjectNode().put("name", "file_explorer")))
                .add(objectMapper.createObjectNode()
                        .put("id", "null")
                        .set("function", objectMapper.createObjectNode().put("name", "null")));

        List<ToolExecutor.ToolCallResult> results = runner.execute(calls, List.of("file_explorer"), AGENT_ID, CONV_ID);

        assertTrue(results.isEmpty(), "无效调用应被跳过，不产生结果行");
    }

    @Test
    @DisplayName("空 toolCalls 或非数组：返回空列表，不抛异常")
    void emptyOrInvalidInputReturnsEmpty() {
        assertTrue(runner.execute(null, List.of(), AGENT_ID, CONV_ID).isEmpty());
        assertTrue(runner.execute(objectMapper.createArrayNode(), List.of(), AGENT_ID, CONV_ID).isEmpty());
        assertTrue(runner.execute(objectMapper.createObjectNode(), List.of(), AGENT_ID, CONV_ID).isEmpty(),
                "对象节点不是数组，应直接返回空");
    }

    @Test
    @DisplayName("同一轮多个工具：单个失败不影响其它，结果顺序与调用顺序一致")
    void multipleToolsFailIndependently() {
        Tool ok = mockTool("file_explorer", "浏览");
        when(toolRegistry.getTool("file_explorer")).thenReturn(ok);
        when(ok.execute(any())).thenReturn("ok-result");

        // 注意：这里不能用 command —— 它是高危工具，未批准时会被拦截、根本不会执行，
        // 也就测不到「工具自身抛异常」的路径。用非高危的 web_search。
        Tool broken = mockTool("web_search", "搜索");
        when(toolRegistry.getTool("web_search")).thenReturn(broken);
        when(broken.execute(any())).thenThrow(new RuntimeException("boom"));

        List<ToolExecutor.ToolCallResult> results = runner.execute(
                toolCalls(call("c1", "file_explorer", "{}"), call("c2", "web_search", "{}")),
                List.of("file_explorer", "web_search"),
                AGENT_ID, null);   // conversationId 为 null：会话批准检查跳过

        assertEquals(2, results.size(), "两个工具都应产生结果");
        assertEquals("ok-result", results.get(0).getContent());
        assertTrue(results.get(1).getContent().contains("工具执行异常"));
    }

    // ==================== 构造辅助 ====================

    private Tool mockTool(String name, String description) {
        Tool tool = mock(Tool.class);
        when(tool.getName()).thenReturn(name);
        when(tool.getDescription()).thenReturn(description);
        return tool;
    }

    private JsonNode toolCalls(JsonNode... calls) {
        var array = objectMapper.createArrayNode();
        for (JsonNode call : calls) {
            array.add(call);
        }
        return array;
    }

    private JsonNode call(String id, String name, String args) {
        var node = objectMapper.createObjectNode();
        node.put("id", id);
        var fn = objectMapper.createObjectNode();
        fn.put("name", name);
        fn.put("arguments", args);
        node.set("function", fn);
        return node;
    }
}