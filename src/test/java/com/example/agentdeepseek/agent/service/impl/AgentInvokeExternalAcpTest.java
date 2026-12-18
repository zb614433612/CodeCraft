package com.example.agentdeepseek.agent.service.impl;

import com.example.agentdeepseek.agent.mapper.AgentConfigMapper;
import com.example.agentdeepseek.agent.mapper.AgentInvokeLogMapper;
import com.example.agentdeepseek.agent.model.dto.AgentInvokeRequest;
import com.example.agentdeepseek.agent.model.dto.AgentInvokeResult;
import com.example.agentdeepseek.agent.model.entity.AgentInvokeLog;
import com.example.agentdeepseek.agent.model.vo.AgentInvokeVO;
import com.example.agentdeepseek.agent.service.SubAgentProgressService;
import com.example.agentdeepseek.chat.service.AgentEventBus;
import com.example.agentdeepseek.chat.service.DeepSeekService;
import com.example.agentdeepseek.conversation.model.entity.Conversation;
import com.example.agentdeepseek.conversation.service.ConversationService;
import com.example.agentdeepseek.ops.acp.model.entity.AcpAgentConfig;
import com.example.agentdeepseek.ops.acp.service.AcpAgentConfigService;
import com.example.agentdeepseek.ops.acp.service.AcpAgentInvokeService;
import com.example.agentdeepseek.ops.acp.service.AcpExternalTask;
import com.example.agentdeepseek.ops.service.ConfigService;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;

import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 外部 ACP Agent 委托的 poll / cancel（2026-12-17，BUG-08）+ targetKind 回填（BUG-09）。
 *
 * <p>现场：主 Agent 用 {@code agent_invoke action=poll call_id=acp-…} 时返回「❌ 找不到调用记录」——
 * 因为 {@code invokeExternalAcp} 只写 DB 不登记注册表，且 {@code resolveRecord} 对 acp- 前缀 + sessionId=null
 * 直接 return null。本类钉住：① acp callId 能被定位；② poll 能拿到外部 Agent 的**累计文本**；
 * ③ cancel 真的走到 {@code AcpAgentInvokeService.cancelByCallId}（→ session/cancel）；④ 注册表未命中时的 DB 兜底与归属校验。</p>
 */
class AgentInvokeExternalAcpTest {

    private static final Long OWNER = 7L;
    private static final Long OTHER = 8L;
    private static final Long CALLER_CONV = 100L;
    private static final Long ACP_CONFIG_ID = 7001L;
    private static final String ACP_NAME = "Claude Agent（本机）";

    private AgentConfigMapper agentConfigMapper;
    private ConversationService conversationService;
    private AgentInvokeLogMapper agentInvokeLogMapper;
    private JdbcTemplate jdbcTemplate;
    private InvokeRecordRegistry registry;
    private AcpAgentConfigService acpAgentConfigService;
    private AcpAgentInvokeService acpAgentInvokeService;
    private SubAgentProgressService progressService;
    private AgentInvokeServiceImpl service;

    @BeforeEach
    void setUp() {
        agentConfigMapper = mock(AgentConfigMapper.class);
        conversationService = mock(ConversationService.class);
        agentInvokeLogMapper = mock(AgentInvokeLogMapper.class);
        jdbcTemplate = mock(JdbcTemplate.class);
        // resolveConversationUserId 走 jdbcTemplate（SELECT user_id FROM conversation WHERE id = ?）
        when(jdbcTemplate.queryForObject(anyString(), eq(Long.class), any(Object[].class))).thenReturn(OWNER);
        registry = new InvokeRecordRegistry();
        acpAgentConfigService = mock(AcpAgentConfigService.class);
        acpAgentInvokeService = mock(AcpAgentInvokeService.class);
        progressService = mock(SubAgentProgressService.class);

        when(agentConfigMapper.selectById(anyLong())).thenReturn(Optional.empty());
        when(agentConfigMapper.selectAllSystem()).thenReturn(List.of());

        Conversation caller = new Conversation();
        caller.setId(CALLER_CONV);
        caller.setUserId(OWNER);
        when(conversationService.getById(CALLER_CONV)).thenReturn(caller);

        AcpAgentConfig cfg = new AcpAgentConfig();
        cfg.setId(ACP_CONFIG_ID);
        cfg.setName(ACP_NAME);
        cfg.setEnabled(true);
        when(acpAgentConfigService.findDelegatable(String.valueOf(ACP_CONFIG_ID))).thenReturn(cfg);

        service = new AgentInvokeServiceImpl(agentConfigMapper, conversationService, mock(DeepSeekService.class),
                jdbcTemplate, mock(AgentEventBus.class), new ObjectMapper(), agentInvokeLogMapper,
                registry, new InvokeMessageQuery(jdbcTemplate), new InvokeResultPacker(new InvokeMessageQuery(jdbcTemplate)),
                mock(ConfigService.class), acpAgentConfigService, acpAgentInvokeService, progressService);
    }

    private AgentInvokeRequest req() {
        AgentInvokeRequest r = new AgentInvokeRequest();
        r.setTargetAgent(String.valueOf(ACP_CONFIG_ID));   // 数字 → 先查内部 agent_config（未命中）再查外部 ACP 配置
        r.setInstructions("reply PONG");
        r.setCallerConversationId(CALLER_CONV);
        r.setCallerUserId(OWNER);
        r.setCallerAgentName("主 Agent");
        return r;
    }

    private AgentInvokeResult invokeOk() {
        when(acpAgentInvokeService.invoke(anyString(), eq(ACP_CONFIG_ID), eq(CALLER_CONV), anyString(), anyString()))
                .thenReturn(null);   // null = 提交成功
        AgentInvokeResult r = service.invoke(req());
        assertEquals("INVOKED", r.getCode(), "外部委托应回 INVOKED（异步已受理）");
        assertNotNull(r.getCallId());
        assertTrue(r.getCallId().startsWith("acp-"), "外部 callId 应以 acp- 开头");
        return r;
    }

    // ==================== BUG-08 ====================

    @Test
    @DisplayName("BUG-08：acp callId 能被 poll 定位，并返回外部 Agent 的累计文本")
    void pollLocatesExternalCallAndReturnsText() {
        String callId = invokeOk().getCallId();
        when(acpAgentInvokeService.taskOf(callId)).thenReturn(
                new AcpExternalTask(callId, ACP_CONFIG_ID, ACP_NAME, "COMPLETED", "PONG", null, 5));

        AgentInvokeResult polled = service.poll(callId, null, "summary", 0, CALLER_CONV);

        assertEquals("COMPLETED", polled.getCode(), "poll 不得再回「找不到调用记录」");
        assertTrue(polled.getMessage().contains("【外部 Agent 输出】"), "应带文本区块，实际：" + polled.getMessage());
        assertTrue(polled.getMessage().contains("PONG"), "应返回外部 Agent 的累计文本");
        assertTrue(polled.getMessage().contains(ACP_NAME), "应带目标名称");
    }

    @Test
    @DisplayName("BUG-08：任务还在跑 → poll 回 RUNNING + 已有文本 + 继续查提示")
    void pollRunningShowsPartialText() {
        String callId = invokeOk().getCallId();
        when(acpAgentInvokeService.taskOf(callId)).thenReturn(
                new AcpExternalTask(callId, ACP_CONFIG_ID, ACP_NAME, "RUNNING", "PO", null, 2));

        AgentInvokeResult polled = service.poll(callId, null, "summary", 0, CALLER_CONV);

        assertEquals("RUNNING", polled.getCode());
        assertTrue(polled.getMessage().contains("PO"), "运行中也要能读到已有文本");
        assertTrue(polled.getMessage().contains("action=poll"), "应提示继续查");
    }

    @Test
    @DisplayName("BUG-08：cancel 真的走到 AcpAgentInvokeService.cancelByCallId（→ session/cancel），不是只改状态")
    void cancelReachesAcpManager() {
        String callId = invokeOk().getCallId();
        when(acpAgentInvokeService.cancelByCallId(callId)).thenReturn(true);

        AgentInvokeResult r = service.cancel(callId, null, CALLER_CONV);

        assertEquals("CANCELLED", r.getCode());
        verify(acpAgentInvokeService).cancelByCallId(callId);
        assertTrue(r.getMessage().contains("session/cancel"), "文案应说明已发 session/cancel 通知");
    }

    @Test
    @DisplayName("BUG-08：外部任务已不在运行时 cancel → 明确失败（ERROR），不谎报已取消")
    void cancelWhenTaskNotRunningFails() {
        String callId = invokeOk().getCallId();
        when(acpAgentInvokeService.cancelByCallId(callId)).thenReturn(false);

        AgentInvokeResult r = service.cancel(callId, null, CALLER_CONV);

        assertEquals("ERROR", r.getCode());
        assertTrue(r.getMessage().contains("取消失败"));
    }

    @Test
    @DisplayName("BUG-08：注册表未命中时按 callId 直查 DB 兜底（进程重启后仍可 poll）；非发起会话 → NOT_ALLOWED")
    void pollFallsBackToDbAndEnforcesOwnership() {
        String callId = "acp-0123456789abcdef";
        AgentInvokeLog row = new AgentInvokeLog();
        row.setCallId(callId);
        row.setCallerConversationId(CALLER_CONV);
        row.setTargetKind("ACP_AGENT");
        row.setTargetAgentName(ACP_NAME);
        row.setStatus("INVOKED");
        row.setMode("create_session");
        when(agentInvokeLogMapper.selectByCallId(callId)).thenReturn(Optional.of(row));
        when(acpAgentInvokeService.taskOf(callId)).thenReturn(
                new AcpExternalTask(callId, ACP_CONFIG_ID, ACP_NAME, "COMPLETED", "兜底文本", null, 3));

        // 发起会话本人 → 可查（走 DB 兜底，注册表里没有这条）
        AgentInvokeResult ok = service.poll(callId, null, "summary", 0, CALLER_CONV);
        assertEquals("COMPLETED", ok.getCode());
        assertTrue(ok.getMessage().contains("兜底文本"));

        // 非发起会话 → NOT_ALLOWED（归属校验不能因兜底而放松）
        AgentInvokeResult denied = service.poll(callId, null, "summary", 0, OTHER);
        assertEquals("NOT_ALLOWED", denied.getCode());
    }

    // ==================== BUG-09 ====================

    @Test
    @DisplayName("BUG-09：listByConversation 的 VO 必须回 targetKind（前端据此渲染「外部」标签）")
    void toVoCarriesTargetKind() {
        AgentInvokeLog row = new AgentInvokeLog();
        row.setId(1L);
        row.setCallId("acp-abcdef0123456789");
        row.setCallerConversationId(CALLER_CONV);
        row.setTargetKind("ACP_AGENT");
        row.setTargetAgentName(ACP_NAME);
        row.setStatus("COMPLETED");
        when(agentInvokeLogMapper.selectByConversation(CALLER_CONV, null)).thenReturn(List.of(row));

        List<AgentInvokeVO> vos = service.listByConversation(CALLER_CONV, null, OWNER);

        assertEquals(1, vos.size());
        assertEquals("ACP_AGENT", vos.get(0).getTargetKind(), "BUG-09：targetKind 不得为 null");
        assertEquals(ACP_NAME, vos.get(0).getTargetAgentName());
    }
}
