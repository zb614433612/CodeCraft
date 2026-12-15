package com.example.agentdeepseek.agent.service.impl;

import com.example.agentdeepseek.agent.model.vo.AgentActivitySnapshotVO;
import com.example.agentdeepseek.agent.model.vo.AgentActivityVO;
import com.example.agentdeepseek.agent.service.AgentInvokeService;
import com.example.agentdeepseek.conversation.service.ConversationService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;

import java.time.LocalDateTime;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 智能体活动快照服务的行为护栏（批次 10c）。
 *
 * <p>这个接口被前端按秒轮询（活动面板），所以它的错误处理策略必须钉死：</p>
 * <ol>
 *   <li><b>userId 为 null → 空快照</b>：绝不能"不过滤就返回全量"，
 *       否则任何未登录请求都能看到所有人的运行中任务；</li>
 *   <li><b>内部异常 → 空快照</b>：轮询接口把前端打崩的代价远大于少显示一次活动；</li>
 *   <li><b>心跳超时 → STALE 而不是失败</b>：任务可能只是卡住，
 *       误报失败会让用户以为任务挂了而重复发起。</li>
 * </ol>
 */
class AgentActivityServiceImplTest {

    private JdbcTemplate jdbcTemplate;
    private AgentInvokeService agentInvokeService;
    private ConversationService conversationService;
    private AgentActivityServiceImpl service;

    @BeforeEach
    void setUp() {
        jdbcTemplate = mock(JdbcTemplate.class);
        agentInvokeService = mock(AgentInvokeService.class);
        conversationService = mock(ConversationService.class);
        service = new AgentActivityServiceImpl(jdbcTemplate, agentInvokeService, conversationService);
    }

    @Test
    @DisplayName("snapshot：userId 为 null 返回空快照，且完全不查库（fail-closed）")
    void nullUserReturnsEmptySnapshotWithoutQuery() {
        AgentActivitySnapshotVO snapshot = service.snapshot(null, true);

        assertNotNull(snapshot, "必须返回对象而不是 null，前端按字段渲染");
        assertTrue(snapshot.getActivities() == null || snapshot.getActivities().isEmpty(),
                "未登录用户不能看到任何活动（绝不能返回全量）");
        assertEquals(0, snapshot.getRunningCount(), "统计应为 0");
        assertEquals(0, snapshot.getDelegationCount());

        verify(jdbcTemplate, never()).queryForList(anyString(), any(Object[].class));
        verify(agentInvokeService, never()).listActiveDelegations(anyLong(), anyBoolean(), anyLong());
    }

    @Test
    @DisplayName("snapshot：内部异常降级为空快照（轮询接口不能抛异常）")
    void internalErrorDegradesToEmptySnapshot() {
        when(jdbcTemplate.queryForList(anyString(), any(Object[].class)))
                .thenThrow(new RuntimeException("db down"));

        AgentActivitySnapshotVO snapshot = service.snapshot(7L, true);

        assertNotNull(snapshot, "异常时必须返回空快照而不是把异常抛给前端轮询");
        assertTrue(snapshot.getActivities() == null || snapshot.getActivities().isEmpty());
    }

    @Test
    @DisplayName("snapshot：运行中任务转成 SESSION 行，状态统一大写（库中小写）")
    void runningTaskBecomesSessionActivity() {
        LocalDateTime now = LocalDateTime.now();
        when(jdbcTemplate.queryForList(anyString(), any(Object[].class)))
                .thenReturn(List.of(taskRow(1L, 100L, "running", now.minusSeconds(30), now)));
        when(agentInvokeService.listActiveDelegations(anyLong(), anyBoolean(), anyLong()))
                .thenReturn(List.of());
        // 智能体名称兜底查询
        when(conversationService.getById(anyLong())).thenReturn(null);

        AgentActivitySnapshotVO snapshot = service.snapshot(7L, true);

        assertEquals(1, snapshot.getActivities().size(), "应有 1 条活动");
        AgentActivityVO vo = snapshot.getActivities().get(0);
        assertEquals("SESSION", vo.getKind());
        assertEquals("RUNNING", vo.getStatus(), "库里的 running 必须转成大写 RUNNING，否则前端判断与统计口径不一致");
        assertEquals(Long.valueOf(100L), vo.getConversationId());
        assertEquals(Long.valueOf(1L), vo.getTaskId());
        assertEquals("task:1", vo.getKey(), "key 用 task:<id>，前端据此做列表 diff");
        assertEquals(1, snapshot.getRunningCount(), "运行中计数应为 1");
    }

    @Test
    @DisplayName("snapshot：心跳超时转 STALE（不误报失败，只提示可能卡住）")
    void staleHeartbeatBecomesStaleStatus() {
        LocalDateTime now = LocalDateTime.now();
        // updated_at 是很久以前 → 心跳超时
        when(jdbcTemplate.queryForList(anyString(), any(Object[].class)))
                .thenReturn(List.of(taskRow(2L, 200L, "running", now.minusHours(2), now.minusHours(1))));
        when(agentInvokeService.listActiveDelegations(anyLong(), anyBoolean(), anyLong()))
                .thenReturn(List.of());

        AgentActivitySnapshotVO snapshot = service.snapshot(7L, true);

        assertEquals(1, snapshot.getActivities().size());
        assertEquals("STALE", snapshot.getActivities().get(0).getStatus(),
                "心跳超时应是 STALE（可能卡住），不能标成 FAILED 误导用户重发");
        assertEquals(0, snapshot.getRunningCount(), "STALE 不计入 runningCount");
    }

    @Test
    @DisplayName("snapshot：conversation_id 为空的行被丢弃（无法归属用户）")
    void rowsWithoutConversationAreDropped() {
        LocalDateTime now = LocalDateTime.now();
        Map<String, Object> orphan = new HashMap<>();
        orphan.put("id", 3L);
        orphan.put("conversation_id", null);   // 无法归属
        orphan.put("status", "running");
        orphan.put("created_at", now);
        orphan.put("updated_at", now);

        when(jdbcTemplate.queryForList(anyString(), any(Object[].class)))
                .thenReturn(List.of(orphan));
        when(agentInvokeService.listActiveDelegations(anyLong(), anyBoolean(), anyLong()))
                .thenReturn(List.of());

        AgentActivitySnapshotVO snapshot = service.snapshot(7L, true);

        assertTrue(snapshot.getActivities() == null || snapshot.getActivities().isEmpty(),
                "conversation_id 为空时无法校验归属，必须丢弃");
    }

    @Test
    @DisplayName("snapshot：agentConfigId 缺失时用会话的 agent_config_id 兜底")
    void agentIdFallsBackToConversation() {
        LocalDateTime now = LocalDateTime.now();
        Map<String, Object> row = taskRow(4L, 400L, "running", now.minusSeconds(10), now);
        row.put("agent_config_id", null);      // 任务行没记智能体
        row.put("conv_agent_id", 88L);         // 会话上有
        when(jdbcTemplate.queryForList(anyString(), any(Object[].class)))
                .thenReturn(List.of(row));
        when(agentInvokeService.listActiveDelegations(anyLong(), anyBoolean(), anyLong()))
                .thenReturn(List.of());

        AgentActivitySnapshotVO snapshot = service.snapshot(7L, true);

        assertEquals(1, snapshot.getActivities().size());
        assertEquals(Long.valueOf(88L), snapshot.getActivities().get(0).getAgentId(),
                "任务行没记智能体时要回落到会话的配置，否则活动面板显示不出是谁在跑");
    }

    @Test
    @DisplayName("snapshot：统计字段齐全（generatedAt / ts 供前端做时钟偏移校正）")
    void snapshotCarriesTimestamps() {
        when(jdbcTemplate.queryForList(anyString(), any(Object[].class))).thenReturn(List.of());
        when(agentInvokeService.listActiveDelegations(anyLong(), anyBoolean(), anyLong()))
                .thenReturn(List.of());

        AgentActivitySnapshotVO snapshot = service.snapshot(7L, false);

        assertNotNull(snapshot.getGeneratedAt(), "生成时间必填");
        assertTrue(snapshot.getTs() > 0, "毫秒时间戳必填（前端用它算时钟偏移）");
        assertNull(snapshot.getActivities() == null ? null : snapshot.getActivities().stream()
                .findFirst().orElse(null), "无数据时列表应为空或 null");
    }

    // ==================== 构造辅助 ====================

    private Map<String, Object> taskRow(Long taskId, Long conversationId, String status,
                                        LocalDateTime createdAt, LocalDateTime updatedAt) {
        Map<String, Object> row = new HashMap<>();
        row.put("id", taskId);
        row.put("conversation_id", conversationId);
        row.put("agent_config_id", 10L);
        row.put("status", status);
        row.put("event_count", 5);
        row.put("created_at", createdAt);
        row.put("updated_at", updatedAt);
        row.put("conv_title", "某个会话");
        row.put("conv_agent_id", 10L);
        row.put("user_id", 7L);
        return row;
    }
}