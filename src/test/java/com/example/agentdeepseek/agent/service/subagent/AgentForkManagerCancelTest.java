package com.example.agentdeepseek.agent.service.subagent;

import com.example.agentdeepseek.agent.mapper.SubAgentLogMapper;
import com.example.agentdeepseek.agent.model.dto.SubAgentResult;
import com.example.agentdeepseek.agent.model.entity.SubAgentLog;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Field;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * 子Agent 主动取消（2026-12-17，agent action=cancel）。
 *
 * <p>主 Agent 必须能自己判断「这个分身是不是卡住了/不再需要」并主动收场（取消后重新 fork），
 * 所以守这几条：</p>
 * <ul>
 *   <li>运行中的子Agent：取消信号发出 + future 取消 + 注册表清理（否则一直 wait 且占着并发槽位）；</li>
 *   <li>跨会话取消必须拒绝（不能误杀别的会话的子Agent）；</li>
 *   <li>已结束/不存在的 agentId：不报错，给明确说明（让 A 改走 collect/inspect）；</li>
 *   <li>inspect 运行中给实时进度头（轮次/消息数/最近活动）——A 据此对比判断有无进展。</li>
 * </ul>
 */
class AgentForkManagerCancelTest {

    private SubAgentLogMapper subAgentLogMapper;
    private SubAgentStreamHub streamHub;
    private AgentForkManager manager;

    @BeforeEach
    void setUp() {
        subAgentLogMapper = mock(SubAgentLogMapper.class);
        streamHub = mock(SubAgentStreamHub.class);
        // 其余依赖本次只测 cancelAgent / inspectAgent，传 null 即可
        manager = new AgentForkManager(
                new ObjectMapper(), null, null, subAgentLogMapper, null, null, null, null, null,
                null, null, null, null, streamHub, null, null, null, null);
    }

    @AfterEach
    void tearDown() {
        manager.shutdown();
    }

    @SuppressWarnings("unchecked")
    private <T> T field(String name) throws Exception {
        Field f = AgentForkManager.class.getDeclaredField(name);
        f.setAccessible(true);
        return (T) f.get(manager);
    }

    @Test
    @DisplayName("cancelAgent：运行中的子Agent → 取消信号发出、future 取消、注册表清理")
    void cancelsRunningSubAgent() throws Exception {
        Map<String, SubAgentContext> running = field("runningAgents");
        Map<String, CompletableFuture<SubAgentResult>> futures = field("agentFutures");
        SubAgentContext ctx = new SubAgentContext();
        ctx.setAgentId("sub-1");
        ctx.setConversationId(100L);
        ctx.setStatus("running");
        running.put("sub-1", ctx);
        CompletableFuture<SubAgentResult> future = new CompletableFuture<>();
        futures.put("sub-1", future);

        AgentForkManager.CancelOutcome outcome = manager.cancelAgent("sub-1", 100L);

        assertTrue(outcome.cancelled(), "运行中的子Agent 应该被取消");
        assertTrue(outcome.message().contains("已取消"), outcome.message());
        assertTrue(future.isCancelled(), "future 必须被取消，避免调用方继续等待");
        assertFalse(running.containsKey("sub-1"), "注册表必须清理，释放并发槽位");
        assertFalse(futures.containsKey("sub-1"));
    }

    @Test
    @DisplayName("cancelAgent：不属于当前会话 → 拒绝（防跨会话误杀）")
    void refusesCrossConversationCancel() throws Exception {
        Map<String, SubAgentContext> running = field("runningAgents");
        Map<String, CompletableFuture<SubAgentResult>> futures = field("agentFutures");
        SubAgentContext ctx = new SubAgentContext();
        ctx.setAgentId("sub-other");
        ctx.setConversationId(200L);
        ctx.setStatus("running");
        running.put("sub-other", ctx);
        CompletableFuture<SubAgentResult> future = new CompletableFuture<>();
        futures.put("sub-other", future);

        AgentForkManager.CancelOutcome outcome = manager.cancelAgent("sub-other", 100L);

        assertFalse(outcome.cancelled(), "跨会话的取消必须拒绝");
        assertTrue(outcome.message().contains("无权取消"), outcome.message());
        assertTrue(futures.containsKey("sub-other"), "拒绝后不能动子Agent 状态");
        assertFalse(future.isCancelled());
    }

    @Test
    @DisplayName("cancelAgent：已结束的子Agent → 不报错，提示无需取消并引导 collect")
    void alreadyFinishedIsNoop() {
        SubAgentLog log = new SubAgentLog();
        log.setAgentId("sub-done");
        log.setParentConversationId(100L);
        log.setStatus("completed");
        when(subAgentLogMapper.selectByAgentId("sub-done")).thenReturn(Optional.of(log));

        AgentForkManager.CancelOutcome outcome = manager.cancelAgent("sub-done", 100L);

        assertFalse(outcome.cancelled());
        assertTrue(outcome.message().contains("已结束"), outcome.message());
        assertTrue(outcome.message().contains("collect"), outcome.message());
    }

    @Test
    @DisplayName("cancelAgent：未知 agent_id → 明确提示未找到")
    void unknownAgentId() {
        when(subAgentLogMapper.selectByAgentId("sub-nope")).thenReturn(Optional.empty());

        AgentForkManager.CancelOutcome outcome = manager.cancelAgent("sub-nope", 100L);

        assertFalse(outcome.cancelled());
        assertTrue(outcome.message().contains("未找到"), outcome.message());
    }

    @Test
    @DisplayName("inspectAgent：运行中前置进度头（轮次/消息数/最近活动），长时间无活动提示可 cancel")
    void inspectRunningShowsProgressHeader() throws Exception {
        SubAgentLog log = new SubAgentLog();
        log.setAgentId("sub-live");
        log.setStatus("running");
        when(subAgentLogMapper.selectByAgentId("sub-live")).thenReturn(Optional.of(log));

        Map<String, SubAgentContext> running = field("runningAgents");
        SubAgentContext ctx = new SubAgentContext();
        ctx.setAgentId("sub-live");
        ctx.setConversationId(100L);
        ctx.setStatus("running");
        ctx.setLiveIteration(2);
        ctx.setLastActivityAt(System.currentTimeMillis() - 180_000);
        running.put("sub-live", ctx);

        String text = manager.inspectAgent("sub-live", "diff");

        assertTrue(text.contains("【运行中】"), text);
        assertTrue(text.contains("第 3 轮"), text);
        assertTrue(text.contains("最近活动"), text);
        assertTrue(text.contains("超过 2 分钟"), "长时间无活动应给出提示: " + text);
        assertTrue(text.contains("action=cancel"), text);
    }

    @Test
    @DisplayName("collect 超时：不再中断子Agent，返回「仍在运行」且注册表/future 保留")
    void collectTimeoutKeepsSubAgentRunning() throws Exception {
        Map<String, SubAgentContext> running = field("runningAgents");
        Map<String, CompletableFuture<SubAgentResult>> futures = field("agentFutures");
        Map<Long, Set<String>> pending = field("pendingAgentsByConversation");
        SubAgentContext ctx = new SubAgentContext();
        ctx.setAgentId("sub-run");
        ctx.setConversationId(100L);
        ctx.setStatus("running");
        running.put("sub-run", ctx);
        CompletableFuture<SubAgentResult> future = new CompletableFuture<>();
        futures.put("sub-run", future);
        pending.computeIfAbsent(100L, k -> ConcurrentHashMap.newKeySet()).add("sub-run");

        // 0 秒：立刻超时（模拟 collect/batch_collect 等待超时）
        SubAgentResult result = manager.collectAgent("sub-run", 0);

        assertEquals("running", result.getStatus(), "等待超时应返回「仍在运行」，不能是 timeout/failed");
        String text = result.toResultString();
        assertTrue(text.contains("仍在运行"), text);
        assertTrue(text.contains("action=cancel"), "应引导主Agent 自行判断是否取消: " + text);
        assertFalse(future.isCancelled(), "不能再 future.cancel（否则子Agent被提断、进度全废）");
        assertTrue(running.containsKey("sub-run"), "注册表要保留：任务仍在跑、仍占并发槽位");
        assertTrue(futures.containsKey("sub-run"), "future 要保留，后续 collect 还能拿到结果");
        assertEquals(0, manager.getPendingAgentCount(100L),
                "已报告过「仍在运行」→ 移出待收集清单（否则下轮自动收集又白等 300s）");

        // 会话级联取消仍要能覆盖「已移出待收集清单」的子Agent（否则主任务取消后它成为孤儿线程）
        assertEquals(1, manager.cancelByConversation(100L), "cancelByConversation 必须扫 runningAgents");
        assertTrue(future.isCancelled(), "级联取消应取消 future");
        assertFalse(running.containsKey("sub-run"));
        assertFalse(futures.containsKey("sub-run"));
    }

    @Test
    @DisplayName("inspectAgent：非运行中子Agent 不加进度头（不改原有输出格式）")
    void inspectFinishedHasNoHeader() {
        SubAgentLog log = new SubAgentLog();
        log.setAgentId("sub-finished");
        log.setStatus("completed");
        when(subAgentLogMapper.selectByAgentId("sub-finished")).thenReturn(Optional.of(log));

        String text = manager.inspectAgent("sub-finished", "diff");

        assertFalse(text.contains("【运行中】"), text);
    }
}
