package com.example.agentdeepseek.agent.service.impl;

import com.example.agentdeepseek.agent.model.dto.AgentInvokeResult;
import com.example.agentdeepseek.agent.model.entity.AgentConfig;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * 结果打包的护栏（批次 10d-3c）。
 *
 * <p>这个类只把状态翻译成文字。它的风险不在于算错，而在于<b>措辞把 A 带偏</b>：
 * 达到迭代上限被写成「已完成」，A 就会以为任务做完了；
 * scope=final 时还塞一大段轨迹，就会挤占调用方的上下文预算。</p>
 */
class InvokeResultPackerTest {

    private InvokeMessageQuery messageQuery;
    private InvokeResultPacker packer;

    @BeforeEach
    void setUp() {
        messageQuery = mock(InvokeMessageQuery.class);
        packer = new InvokeResultPacker(messageQuery);
        // 默认：无最终答复、无轨迹
        when(messageQuery.queryFinalReply(any(), any())).thenReturn(null);
        when(messageQuery.queryToolTraceSummary(any(), any())).thenReturn(List.of());
        when(messageQuery.queryToolTraceFull(any(), any())).thenReturn(List.of());
        when(messageQuery.str(any())).thenReturn(null);
        when(messageQuery.num(any())).thenReturn(null);
        when(messageQuery.truncate(any(), anyInt())).thenAnswer(inv -> inv.getArgument(0));
    }

    private InvokeRecord record() {
        InvokeRecord rec = new InvokeRecord("call-1", 10L, 1L, null, null,
                20L, "后端智能体", 100L, "create_session", List.of(), "调用方", 7L);
        rec.status = "COMPLETED";
        return rec;
    }

    // ==================== 结果对象构造 ====================

    @Test
    @DisplayName("ok：code 传 null 时置 OK，并回填 callId / sessionId / 目标名")
    void okFillsFields() {
        InvokeRecord rec = record();
        AgentConfig target = new AgentConfig();
        target.setName("后端智能体");

        AgentInvokeResult r = packer.ok(rec, target, 55L, null, System.currentTimeMillis(), "说明");

        assertEquals("OK", r.getCode());
        assertEquals("call-1", r.getCallId());
        assertEquals(100L, r.getSessionId());
        assertEquals(55L, r.getTaskId());
        assertEquals("后端智能体", r.getTargetAgentName());
        assertEquals("说明", r.getMessage());
    }

    @Test
    @DisplayName("ok：record 与 target 都为空时不抛异常（批量汇总走这条路径）")
    void okHandlesNulls() {
        AgentInvokeResult r = packer.ok(null, null, null, null, System.currentTimeMillis(), "批量汇总");

        assertNull(r.getCallId());
        assertNull(r.getTargetAgentName());
        assertEquals("OK", r.getCode());
    }

    @Test
    @DisplayName("fail：只填 code / callId / sessionId / message")
    void failFillsMinimalFields() {
        AgentInvokeResult r = packer.fail("ERROR", "call-9", 99L, "找不到记录", System.currentTimeMillis());

        assertEquals("ERROR", r.getCode());
        assertEquals("call-9", r.getCallId());
        assertEquals(99L, r.getSessionId());
        assertEquals("找不到记录", r.getMessage());
    }

    // ==================== packResult 的措辞 ====================

    @Test
    @DisplayName("packResult：完成态给 ✅ 与状态行")
    void packCompleted() {
        when(messageQuery.queryFinalReply(any(), any())).thenReturn("已改完 3 个文件");

        AgentInvokeResult r = packer.packResult(record(), null, 0L, 55L, null, System.currentTimeMillis(), "summary");

        assertEquals("OK", r.getCode());
        assertTrue(r.getMessage().contains("✅ 智能体 B「后端智能体」任务已完成"));
        assertTrue(r.getMessage().contains("【状态】COMPLETED"));
        assertTrue(r.getMessage().contains("【最终答复】"));
        assertTrue(r.getMessage().contains("已改完 3 个文件"));
    }

    @Test
    @DisplayName("packResult：达到迭代上限必须是独立文案，绝不能说成已完成")
    void packIterationLimitIsNotCompleted() {
        InvokeRecord rec = record();

        AgentInvokeResult r = packer.packResult(rec, null, 0L, 55L,
                "ITERATION_LIMIT|已迭代 80 次", System.currentTimeMillis(), "summary");

        String text = r.getMessage();
        assertEquals("ITERATION_LIMIT", r.getCode());
        assertTrue(text.contains("⏹️"), "必须用独立图标，不能复用完成态的 ✅");
        assertTrue(text.contains("达到工具循环迭代上限"));
        assertTrue(text.contains("【停止原因】已迭代 80 次"));
        assertTrue(text.contains("【下一步二选一】"), "必须告诉 A 怎么办：续跑还是拆小重派");
        assertFalse(text.contains("任务已完成"), "措辞不能出现「已完成」，否则 A 会以为任务做完了");
    }

    @Test
    @DisplayName("packResult：失败态给 ❌ 与失败原因，code 置 FAILED")
    void packFailed() {
        InvokeRecord rec = record();
        rec.status = "FAILED";

        AgentInvokeResult r = packer.packResult(rec, null, 0L, 55L, "数据库连不上", System.currentTimeMillis(), "summary");

        assertEquals("FAILED", r.getCode());
        assertTrue(r.getMessage().contains("❌"));
        assertTrue(r.getMessage().contains("【失败原因】数据库连不上"));
    }

    @Test
    @DisplayName("packResult：失败原因超 500 字要截断（防止把上下文撑爆）")
    void packTruncatesLongError() {
        InvokeRecord rec = record();
        rec.status = "FAILED";
        String longError = "e".repeat(800);

        AgentInvokeResult r = packer.packResult(rec, null, 0L, null, longError, System.currentTimeMillis(), "summary");

        assertTrue(r.getMessage().contains("【失败原因】" + "e".repeat(500)));
        assertFalse(r.getMessage().contains("e".repeat(501)), "超过 500 字的部分应被截掉");
    }

    @Test
    @DisplayName("packResult：scope=final 时省略分隔线与工具轨迹（调用方只要答复）")
    void packFinalOnlyOmitsTrace() {
        when(messageQuery.queryFinalReply(any(), any())).thenReturn("结论就够了");
        when(messageQuery.queryToolTraceSummary(any(), any())).thenReturn(List.of("工具A", "工具B"));

        AgentInvokeResult r = packer.packResult(record(), null, 0L, 55L, null, System.currentTimeMillis(), "final");

        assertTrue(r.getMessage().contains("结论就够了"));
        assertFalse(r.getMessage().contains("【工具轨迹摘要】"), "final 模式不应带轨迹");
        assertFalse(r.getMessage().contains("【B 会话 ID】".substring(0, 0) + "──────────"), "final 模式不应带分隔线");
    }

    @Test
    @DisplayName("packResult：无最终答复且非 final 时写明「无文本回复」")
    void packNoReplyNote() {
        AgentInvokeResult r = packer.packResult(record(), null, 0L, 55L, null, System.currentTimeMillis(), "summary");

        assertTrue(r.getMessage().contains("【最终答复】（无文本回复）"));
    }

    @Test
    @DisplayName("packResult：降级记录要附近似查询提示")
    void packDegradedNote() {
        InvokeRecord rec = record();
        rec.degraded = true;

        AgentInvokeResult r = packer.packResult(rec, null, 0L, 55L, null, System.currentTimeMillis(), "summary");

        assertTrue(r.getMessage().contains("内存调用记录缺失"));
    }

    @Test
    @DisplayName("packResult：errorMessage 非空时写回记录（供后续落库）")
    void packWritesBackErrorMessage() {
        InvokeRecord rec = record();
        rec.status = "FAILED";

        packer.packResult(rec, null, 0L, 55L, "写回的错误", System.currentTimeMillis(), "summary");

        assertEquals("写回的错误", rec.errorMessage);
    }

    // ==================== 批量单条 ====================

    @Test
    @DisplayName("describeBatchEntry：任务行缺失时提示「尚未开始」，且不算终态")
    void batchEntryNotStarted() {
        var entry = packer.describeBatchEntry(1, record(), null, "summary");

        assertTrue(entry.text().contains("任务尚未开始"));
        assertFalse(entry.terminal(), "任务还没开始，不能计入终态数");
        assertNull(entry.upperStatus());
    }

    @Test
    @DisplayName("describeBatchEntry：running 时必须说「仍在执行中」并给最近动作，不算终态")
    void batchEntryRunning() {
        when(messageQuery.str(any())).thenReturn("running");
        when(messageQuery.num(any())).thenReturn(55L);
        when(messageQuery.formatElapsed(anyLong())).thenReturn("1 分 30 秒");
        when(messageQuery.queryLatestToolAction(any(), any())).thenReturn("正在跑测试");
        InvokeRecord rec = record();

        var entry = packer.describeBatchEntry(1, rec, Map.of("status", "running"), "summary");

        assertTrue(entry.text().contains("仍在执行中"));
        assertTrue(entry.text().contains("1 分 30 秒"));
        assertTrue(entry.text().contains("正在跑测试"));
        assertFalse(entry.terminal());
        assertEquals("RUNNING", rec.status);
    }

    @Test
    @DisplayName("describeBatchEntry：终态要给 terminal 标记与状态名，打点交给调用方")
    void batchEntryTerminal() {
        when(messageQuery.str(any())).thenReturn("completed");
        when(messageQuery.queryFinalReply(any(), any())).thenReturn("做完了");
        InvokeRecord rec = record();

        var entry = packer.describeBatchEntry(1, rec, Map.of("status", "completed"), "summary");

        assertTrue(entry.terminal());
        assertEquals("COMPLETED", entry.upperStatus());
        assertTrue(entry.text().contains("✅"));
        assertTrue(entry.text().contains("做完了"));
        assertEquals("COMPLETED", rec.status, "记录状态要同步成大写终态");
    }

    @Test
    @DisplayName("describeBatchEntry：失败态要带失败原因")
    void batchEntryFailed() {
        when(messageQuery.str(any())).thenReturn(null);
        when(messageQuery.str(any())).thenReturn("failed");
        when(messageQuery.queryFinalReply(any(), any())).thenReturn("boom");
        InvokeRecord rec = record();

        var entry = packer.describeBatchEntry(1, rec, Map.of("status", "failed"), "summary");

        assertTrue(entry.text().contains("❌"));
        assertTrue(entry.text().contains("FAILED"));
    }
}