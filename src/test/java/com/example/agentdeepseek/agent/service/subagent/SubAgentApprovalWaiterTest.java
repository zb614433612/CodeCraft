package com.example.agentdeepseek.agent.service.subagent;

import com.example.agentdeepseek.chat.service.PendingQuestionStore;
import com.example.agentdeepseek.chat.service.AgentEventBus;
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

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 高危工具授权等待的护栏（批次 10d-2c）。
 *
 * <p>这段是全循环里唯一阻塞 120 秒的地方，四条返回路径对调用方含义完全不同。
 * 其中两条最容易写错、且错了不会报错：</p>
 * <ol>
 *   <li><b>InterruptedException 后必须复位中断标志</b> ——
 *       JVM 抛异常时已清除标志，不复位则下一轮 isInterrupted() 不再命中，
 *       取消形同虚设、孤儿线程继续烧 token（2026-12-07 修过这个 bug）；</li>
 *   <li><b>批准后要按原始参数重执行并替换消息</b>，不能追加 ——
 *       追加会出现同一 tool_call_id 两条 tool 消息。</li>
 * </ol>
 */
class SubAgentApprovalWaiterTest {

    private AgentEventBus agentEventBus;
    private PendingQuestionStore pendingQuestionStore;
    private ToolRegistry toolRegistry;
    private ObjectMapper objectMapper;
    private SubAgentFileChangeExtractor fileChangeExtractor;
    private SubAgentApprovalWaiter waiter;

    private static final String AGENT_ID = "agent-1";
    private static final Long CONV_ID = 100L;

    @BeforeEach
    void setUp() {
        agentEventBus = mock(AgentEventBus.class);
        pendingQuestionStore = mock(PendingQuestionStore.class);
        toolRegistry = mock(ToolRegistry.class);
        objectMapper = new ObjectMapper();
        fileChangeExtractor = mock(SubAgentFileChangeExtractor.class);
        waiter = new SubAgentApprovalWaiter(agentEventBus, pendingQuestionStore, toolRegistry,
                objectMapper, fileChangeExtractor);
    }

    @AfterEach
    void tearDown() {
        PermissionContext.removeSessionApproved(CONV_ID);
        PermissionContext.clear();
        // 防御：若某用例故意设了中断标志又没清，后续用例会被波及
        Thread.interrupted();
    }

    // ==================== 不进授权流程的路径 ====================

    @Test
    @DisplayName("本轮没有被拦截的工具 → NO_RESTRICTED，不发任何事件")
    void noRestrictedToolsReturnsImmediately() {
        var outcome = waiter.await(
                List.of(new ToolExecutor.ToolCallResult("c1", "file_explorer", "ok", false, "")),
                context(CONV_ID), null, new ArrayList<>(), new ArrayList<>(), new ArrayList<>());

        assertEquals(SubAgentApprovalWaiter.Outcome.Status.NO_RESTRICTED, outcome.status());
        verify(agentEventBus, never()).emitAskUser(any(), anyString(), anyString(), anyString());
        verify(pendingQuestionStore, never()).open(anyString(), anyString(), any());
    }

    @Test
    @DisplayName("无会话 ID → SKIPPED（定时任务等无交互场景本来就没有会话）")
    void nullConversationSkips() {
        var outcome = waiter.await(restrictedResults(), context(null), null,
                new ArrayList<>(), new ArrayList<>(), new ArrayList<>());

        assertEquals(SubAgentApprovalWaiter.Outcome.Status.SKIPPED, outcome.status());
        verify(agentEventBus, never()).emitAskUser(any(), anyString(), anyString(), anyString());
    }

    @Test
    @DisplayName("会话没有 SSE 通道 → SKIPPED，不建 PendingQuestion（否则会泄漏一条永不完成的 future）")
    void noSseChannelSkips() {
        when(agentEventBus.hasSink(CONV_ID)).thenReturn(false);

        var outcome = waiter.await(restrictedResults(), context(CONV_ID), null,
                new ArrayList<>(), new ArrayList<>(), new ArrayList<>());

        assertEquals(SubAgentApprovalWaiter.Outcome.Status.SKIPPED, outcome.status());
        verify(pendingQuestionStore, never()).open(anyString(), anyString(), any());
    }

    @Test
    @DisplayName("emitAskUser 发送失败 → SKIPPED 并移除待答项（不能留一条没人能回答的 future）")
    void emitFailureCleansPendingQuestion() {
        when(agentEventBus.hasSink(CONV_ID)).thenReturn(true);
        when(agentEventBus.emitAskUser(eq(CONV_ID), anyString(), anyString(), anyString())).thenReturn(false);

        var outcome = waiter.await(restrictedResults(), context(CONV_ID), null,
                new ArrayList<>(), new ArrayList<>(), new ArrayList<>());

        assertEquals(SubAgentApprovalWaiter.Outcome.Status.SKIPPED, outcome.status());
        verify(pendingQuestionStore).remove(anyString());
    }

    // ==================== 用户回答的三条路径 ====================

    @Test
    @DisplayName("用户拒绝 → REJECTED（调用方据此终止循环并置疑似未完成）")
    void rejectedAnswerReturnsRejected() throws Exception {
        stubApprovalAnswer("__ACTION__:reject:不要");

        var outcome = waiter.await(restrictedResults(), context(CONV_ID), toolCalls(),
                new ArrayList<>(), new ArrayList<>(), new ArrayList<>());

        assertEquals(SubAgentApprovalWaiter.Outcome.Status.REJECTED, outcome.status());
        verify(toolRegistry, never()).getTool(anyString());
    }

    @Test
    @DisplayName("用户批准 → APPROVED，并设置会话级批准（后续高危工具不再弹框）")
    void approvedAnswerSetsSessionApproval() throws Exception {
        stubApprovalAnswer("__ACTION__:approve:好");
        Tool tool = mockTool("file_writer");
        when(toolRegistry.getTool("file_writer")).thenReturn(tool);
        when(tool.execute(any())).thenReturn("写入成功：/tmp/a.txt");

        var outcome = waiter.await(restrictedResults(), context(CONV_ID), toolCalls(),
                messages(), new ArrayList<>(), new ArrayList<>());

        assertEquals(SubAgentApprovalWaiter.Outcome.Status.APPROVED, outcome.status());
        assertTrue(PermissionContext.isSessionApproved(CONV_ID),
                "批准后必须设置会话级批准，否则同一会话里下一个高危工具还会再弹一次");
    }

    @Test
    @DisplayName("批准后按原始参数重执行被拒工具，并替换（不是追加）消息历史里的 tool 回复")
    void approvedReExecutesAndReplacesMessage() throws Exception {
        stubApprovalAnswer("__ACTION__:approve:好");
        Tool tool = mockTool("file_writer");
        when(toolRegistry.getTool("file_writer")).thenReturn(tool);
        when(tool.execute(any())).thenReturn("写入成功：/tmp/a.txt");

        List<Map<String, Object>> messages = messages();
        waiter.await(restrictedResults(), context(CONV_ID), toolCalls(),
                messages, new ArrayList<>(), new ArrayList<>());

        // 原来那条 tool 消息被替换
        Map<String, Object> toolMsg = messages.stream()
                .filter(m -> "tool".equals(m.get("role")))
                .findFirst().orElseThrow();
        assertEquals("写入成功：/tmp/a.txt", toolMsg.get("content"),
                "必须替换内容，让模型看到真实执行结果");
        assertEquals(1, messages.stream().filter(m -> "tool".equals(m.get("role"))).count(),
                "替换而不是追加：同一 tool_call_id 出现两条 tool 消息会让模型困惑");
    }

    @Test
    @DisplayName("兼容旧格式：用户直接回纯文本即视为批准")
    void legacyPlainTextAnswerCountsAsApproval() throws Exception {
        stubApprovalAnswer("好，批准");

        var outcome = waiter.await(restrictedResults(), context(CONV_ID), toolCalls(),
                messages(), new ArrayList<>(), new ArrayList<>());

        assertEquals(SubAgentApprovalWaiter.Outcome.Status.APPROVED, outcome.status(),
                "旧客户端回纯文本没有 __ACTION__ 前缀，必须按批准处理（兼容）");
    }

    @Test
    @DisplayName("custom 动作不算批准（只有 approve / approve_all 放行）")
    void customActionIsNotApproval() throws Exception {
        stubApprovalAnswer("__ACTION__:custom:我先看看");

        var outcome = waiter.await(restrictedResults(), context(CONV_ID), toolCalls(),
                messages(), new ArrayList<>(), new ArrayList<>());

        assertEquals(SubAgentApprovalWaiter.Outcome.Status.REJECTED, outcome.status());
    }

    // ==================== 中断（最关键） ====================

    @Test
    @DisplayName("等待中被中断 → INTERRUPTED，且中断标志必须被复位")
    void interruptedRestoresInterruptFlag() throws Exception {
        when(agentEventBus.hasSink(CONV_ID)).thenReturn(true);
        when(agentEventBus.emitAskUser(eq(CONV_ID), anyString(), anyString(), anyString())).thenReturn(true);
        // 等待回答时抛 InterruptedException：模拟取消/收集超时中断等待线程
        when(pendingQuestionStore.awaitAnswer(anyString(), anyLong(), any())).thenThrow(new InterruptedException());

        // 先设置中断标志 —— 等待抛 InterruptedException 时 JVM 会清掉标志，被测代码必须复位
        Thread.currentThread().interrupt();

        var outcome = waiter.await(restrictedResults(), context(CONV_ID), toolCalls(),
                messages(), new ArrayList<>(), new ArrayList<>());

        assertEquals(SubAgentApprovalWaiter.Outcome.Status.INTERRUPTED, outcome.status());
        assertTrue(Thread.currentThread().isInterrupted(),
                "关键：JVM 抛 InterruptedException 时已清除标志，这里必须复位——"
                        + "否则下一轮 isInterrupted() 不再命中，取消形同虚设、孤儿线程继续烧 token");
        verify(pendingQuestionStore).remove(anyString());

        Thread.interrupted();   // 清理，避免污染后续用例
    }

    // ==================== 构造辅助 ====================

    /** 让 store 在等待回答时直接返回用户回答（mock 不阻塞） */
    private void stubApprovalAnswer(String answer) throws Exception {
        when(agentEventBus.hasSink(CONV_ID)).thenReturn(true);
        when(agentEventBus.emitAskUser(eq(CONV_ID), anyString(), anyString(), anyString())).thenReturn(true);
        when(pendingQuestionStore.awaitAnswer(anyString(), anyLong(), any())).thenReturn(answer);
    }

    private List<ToolExecutor.ToolCallResult> restrictedResults() {
        return List.of(new ToolExecutor.ToolCallResult("c1", "file_writer",
                "高危操作未获批准，已取消。", true, "file_writer({})"));
    }

    private SubAgentContext context(Long conversationId) {
        SubAgentContext ctx = new SubAgentContext();
        ctx.setAgentId(AGENT_ID);
        ctx.setName("子任务");
        ctx.setConversationId(conversationId);
        return ctx;
    }

    private JsonNode toolCalls() {
        var array = objectMapper.createArrayNode();
        var node = objectMapper.createObjectNode();
        node.put("id", "c1");
        var fn = objectMapper.createObjectNode();
        fn.put("name", "file_writer");
        fn.put("arguments", "{\"path\":\"a.txt\"}");
        node.set("function", fn);
        array.add(node);
        return array;
    }

    private List<Map<String, Object>> messages() {
        List<Map<String, Object>> messages = new ArrayList<>();
        Map<String, Object> toolMsg = new HashMap<>();
        toolMsg.put("role", "tool");
        toolMsg.put("tool_call_id", "c1");
        toolMsg.put("content", "高危操作未获批准，已取消。");
        messages.add(toolMsg);
        return messages;
    }

    private Tool mockTool(String name) {
        Tool tool = mock(Tool.class);
        when(tool.getName()).thenReturn(name);
        return tool;
    }
}