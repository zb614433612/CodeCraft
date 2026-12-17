package com.example.agentdeepseek.agent.service.impl;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;

import java.sql.Timestamp;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * 委托进度与结果查询的护栏（批次 10d-3b）。
 *
 * <p>这些方法全是 {@code JdbcTemplate} + 结果整形，抽出来之后终于能脱离
 * 1340 行 service 的 8 个依赖单独验证。守的几条：</p>
 * <ul>
 *   <li><b>查询失败一律降级</b>（null / 0 / 空列表），不抛异常——进度查不到不该让委托失败；</li>
 *   <li><b>最终答复 content 优先、reasoning 兜底</b>——工具循环跑到最后可能只有 reasoning 落库；</li>
 *   <li><b>轨迹摘要超 20 条要显式说明省略了多少</b>——否则 A 会以为工具只调了 20 次。</li>
 * </ul>
 */
class InvokeMessageQueryTest {

    private JdbcTemplate jdbcTemplate;
    private InvokeMessageQuery query;

    @BeforeEach
    void setUp() {
        jdbcTemplate = mock(JdbcTemplate.class);
        query = new InvokeMessageQuery(jdbcTemplate);
    }

    // ==================== 纯整形（无 DB） ====================

    @Test
    @DisplayName("formatElapsed：秒 / 分 / 小时三档格式")
    void formatElapsed() {
        assertEquals("45 秒", query.formatElapsed(45));
        assertEquals("1 分 30 秒", query.formatElapsed(90));
        assertEquals("2 小时 5 分", query.formatElapsed(7500));
    }

    @Test
    @DisplayName("truncate：压缩空白后截断，null 返回空串")
    void truncate() {
        assertEquals("", query.truncate(null, 10));
        assertEquals("a b c", query.truncate("a\n\n b\t c", 10), "换行与制表应被压成单空格");
        assertEquals("abcdefg…", query.truncate("abcdefghij", 7), "超长要加省略号");
    }

    @Test
    @DisplayName("elapsedSinceRow：Timestamp 与 LocalDateTime 都支持，无法解析时回退到内存记录时间")
    void elapsedSinceRow() {
        long now = System.currentTimeMillis();
        long fromTimestamp = query.elapsedSinceRow(new Timestamp(now - 10_000), now);
        assertTrue(fromTimestamp >= 9 && fromTimestamp <= 11, "应算出约 10 秒");

        long fallback = query.elapsedSinceRow("不是时间类型", now - 5_000);
        assertTrue(fallback >= 4 && fallback <= 6, "无法解析时回退到 fallbackStartMs");
    }

    @Test
    @DisplayName("num：null 返回 null，Number 转 long")
    void numHandlesNull() {
        assertNull(query.num(null));
        assertEquals(42L, query.num(42));
    }

    // ==================== 查询降级 ====================

    @Test
    @DisplayName("queryTaskRowAfter：DB 异常时返回 null，不抛")
    void queryTaskRowAfterDegradesOnError() {
        when(jdbcTemplate.queryForList(anyString(), any(Object[].class)))
                .thenThrow(new RuntimeException("db down"));

        assertNull(query.queryTaskRowAfter(1L, 0L));
    }

    @Test
    @DisplayName("maxTaskId / maxMessageId：DB 异常时返回 0（基线仍可用）")
    void maxIdsDegradeToZero() {
        when(jdbcTemplate.queryForObject(anyString(), eq(Long.class), any(Object[].class)))
                .thenThrow(new RuntimeException("db down"));

        assertEquals(0L, query.maxTaskId(1L));
        assertEquals(0L, query.maxMessageId(1L));
        assertEquals(0L, query.maxUserMessageId(1L));
    }

    @Test
    @DisplayName("queryToolTraceSummary：无工具调用时返回空列表")
    void traceSummaryEmptyWhenNoTools() {
        when(jdbcTemplate.queryForList(anyString(), eq(String.class), any(Object[].class)))
                .thenReturn(List.of());

        assertTrue(query.queryToolTraceSummary(1L, 0L).isEmpty());
    }

    // ==================== 最终答复的取值顺序 ====================

    @Test
    @DisplayName("queryFinalReply：content 有值就用 content")
    void finalReplyPrefersContent() {
        Map<String, Object> row = new HashMap<>();
        row.put("content", "做完了");
        row.put("reasoning", "思考过程");
        when(jdbcTemplate.queryForList(anyString(), any(Object[].class))).thenReturn(List.of(row));

        assertEquals("做完了", query.queryFinalReply(1L, 0L));
    }

    @Test
    @DisplayName("queryFinalReply：content 为空时用 reasoning 兜底（工具循环最后常只有 reasoning 落库）")
    void finalReplyFallsBackToReasoning() {
        Map<String, Object> row = new HashMap<>();
        row.put("content", "");
        row.put("reasoning", "最终结论写在这里");
        when(jdbcTemplate.queryForList(anyString(), any(Object[].class))).thenReturn(List.of(row));

        assertEquals("最终结论写在这里", query.queryFinalReply(1L, 0L));
    }

    @Test
    @DisplayName("queryFinalReply：两者都空返回 null")
    void finalReplyNullWhenBothBlank() {
        Map<String, Object> row = new HashMap<>();
        row.put("content", "  ");
        row.put("reasoning", null);
        when(jdbcTemplate.queryForList(anyString(), any(Object[].class))).thenReturn(List.of(row));

        assertNull(query.queryFinalReply(1L, 0L));
    }

    // ==================== 进度快照 ====================

    @Test
    @DisplayName("buildRunningProgress：含调用ID、会话ID、已运行时长与等待建议")
    void runningProgressContainsEssentials() {
        InvokeRecord record = new InvokeRecord("call-1", 10L, 1L, null, null,
                20L, "后端智能体", 100L, "create_session", List.of(), "调用方", 7L);
        Map<String, Object> row = new HashMap<>();
        row.put("id", 55L);
        row.put("created_at", new Timestamp(System.currentTimeMillis() - 30_000));
        row.put("event_count", 12);
        when(jdbcTemplate.queryForList(anyString(), eq(String.class), any(Object[].class)))
                .thenReturn(List.of());

        String text = query.buildRunningProgress(record, row, 0L);

        assertTrue(text.contains("后端智能体"));
        assertTrue(text.contains("call-1"));
        assertTrue(text.contains("100"));
        assertTrue(text.contains("事件数 12"));
        assertTrue(text.contains("稍后再 poll"), "必须给等待建议，否则 A 会空转轮询");
    }

    @Test
    @DisplayName("buildRunningProgress：降级记录要附近似查询提示（避免多任务历史时误判）")
    void runningProgressWarnsOnDegraded() {
        InvokeRecord record = new InvokeRecord("degraded-100", 10L, 1L, null, null,
                20L, "后端智能体", 100L, "unknown", List.of(), null, 7L);
        record.degraded = true;
        Map<String, Object> row = new HashMap<>();
        row.put("id", 55L);
        row.put("created_at", new Timestamp(System.currentTimeMillis()));
        when(jdbcTemplate.queryForList(anyString(), eq(String.class), any(Object[].class)))
                .thenReturn(List.of());

        String text = query.buildRunningProgress(record, row, 0L);

        assertTrue(text.contains("内存调用记录缺失"), "降级记录必须提示近似，否则用户会把近似结果当精确结果");
        assertFalse(text.contains("【最近动作】"), "无工具调用时不应出现最近动作行");
    }

    @Test
    @DisplayName("queryLatestToolAction：返回最近一条 TOOL 的 reasoning")
    void latestToolAction() {
        when(jdbcTemplate.queryForList(contains("role = 'TOOL'"), eq(String.class), any(Object[].class)))
                .thenReturn(List.of("正在改文件"));

        assertEquals("正在改文件", query.queryLatestToolAction(1L, 0L));
    }

    // ==================== 连续无进展判定（2026-12-17） ====================

    @Test
    @DisplayName("buildRunningProgress：两次 poll 进度不变 → 提示无新进展；连续两次后给出 cancel + 重新委托建议")
    void runningProgressDetectsNoProgress() {
        InvokeRecord record = new InvokeRecord("call-np", 10L, 1L, null, null,
                20L, "后端智能体", 100L, "create_session", List.of(), "调用方", 7L);
        Map<String, Object> row = new HashMap<>();
        row.put("id", 55L);
        row.put("created_at", new Timestamp(System.currentTimeMillis() - 30_000));
        row.put("event_count", 12);
        when(jdbcTemplate.queryForList(anyString(), eq(String.class), any(Object[].class)))
                .thenReturn(List.of("正在改文件"));

        String first = query.buildRunningProgress(record, row, 0L);
        assertFalse(first.contains("无任何新进展"), "首次查询只记录基准，不应判无进展: " + first);

        String second = query.buildRunningProgress(record, row, 0L);
        assertTrue(second.contains("与上次查询相比无任何新进展"), second);
        assertFalse(second.contains("action=cancel"), "连续 1 次无进展先提示，不急着催取消: " + second);

        String third = query.buildRunningProgress(record, row, 0L);
        assertTrue(third.contains("连续 2 次"), third);
        assertTrue(third.contains("action=cancel"), "连续 2 次无进展必须给出取消并重新委托的建议: " + third);
    }

    @Test
    @DisplayName("buildRunningProgress：进度变化 → 计数归零并提示有新进展")
    void runningProgressResetsWhenProgressMoves() {
        InvokeRecord record = new InvokeRecord("call-mv", 10L, 1L, null, null,
                20L, "后端智能体", 100L, "create_session", List.of(), "调用方", 7L);
        Map<String, Object> row = new HashMap<>();
        row.put("id", 55L);
        row.put("created_at", new Timestamp(System.currentTimeMillis() - 30_000));
        row.put("event_count", 12);
        when(jdbcTemplate.queryForList(anyString(), eq(String.class), any(Object[].class)))
                .thenReturn(List.of("正在改文件"));

        query.buildRunningProgress(record, row, 0L);
        query.buildRunningProgress(record, row, 0L); // 连续 1 次无进展
        row.put("event_count", 150);                  // 进度前进
        String moved = query.buildRunningProgress(record, row, 0L);
        assertTrue(moved.contains("有新进展"), moved);
        assertEquals(0, record.noProgressPolls, "进度变化后连续无进展计数必须归零");
    }
}