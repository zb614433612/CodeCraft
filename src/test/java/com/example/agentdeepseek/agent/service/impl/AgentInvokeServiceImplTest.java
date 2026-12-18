package com.example.agentdeepseek.agent.service.impl;

import com.example.agentdeepseek.agent.mapper.AgentConfigMapper;
import com.example.agentdeepseek.agent.mapper.AgentInvokeLogMapper;
import com.example.agentdeepseek.agent.model.dto.AgentInvokeRequest;
import com.example.agentdeepseek.agent.model.dto.AgentInvokeResult;
import com.example.agentdeepseek.agent.model.entity.AgentConfig;
import com.example.agentdeepseek.agent.model.entity.AgentInvokeLog;
import com.example.agentdeepseek.agent.model.vo.AgentInvokeVO;
import com.example.agentdeepseek.conversation.model.entity.Conversation;
import com.example.agentdeepseek.conversation.service.ConversationService;
import com.example.agentdeepseek.chat.service.DeepSeekService;
import com.example.agentdeepseek.chat.service.AgentEventBus;
import com.example.agentdeepseek.ops.acp.service.AcpServerConfigService;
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
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * 跨智能体委托服务的行为护栏（批次 10c）。
 *
 * <p><b>范围说明</b>：这个类有 75KB，<b>本批只覆盖「不进入 LLM 调用」的路径</b> ——
 * 也就是越权防护、空入参、查库降级这几类。真正的 invoke 主链路（建会话 → 调模型 →
 * 落库）留到 10d 拆分时随结构一起补，因为那条链路的正确护栏依赖拆解后的边界。</p>
 *
 * <p>当前覆盖的核心语义：</p>
 * <ol>
 *   <li><b>poll 越权 → NOT_ALLOWED</b>：callId 可被猜测，必须校验发起会话；</li>
 *   <li><b>查询越权 → 空/null 而不是报错</b>：返回空列表避免泄露「该会话存在」；</li>
 *   <li><b>删除失败 → 0</b>：委托记录清理失败不能阻断会话删除主流程。</li>
 * </ol>
 */
class AgentInvokeServiceImplTest {

    private AgentConfigMapper agentConfigMapper;
    private ConversationService conversationService;
    private DeepSeekService deepSeekService;
    private JdbcTemplate jdbcTemplate;
    private AgentEventBus agentEventBus;
    private AgentInvokeLogMapper agentInvokeLogMapper;
    private InvokeRecordRegistry registry;
    private InvokeMessageQuery messageQuery;
    private InvokeResultPacker resultPacker;
    private ConfigService configService;
    private AgentInvokeServiceImpl service;

    private static final Long OWNER = 7L;
    private static final Long OTHER = 8L;
    private static final Long CALLER_CONV = 100L;

    @BeforeEach
    void setUp() {
        agentConfigMapper = mock(AgentConfigMapper.class);
        conversationService = mock(ConversationService.class);
        deepSeekService = mock(DeepSeekService.class);
        jdbcTemplate = mock(JdbcTemplate.class);
        agentEventBus = mock(AgentEventBus.class);
        agentInvokeLogMapper = mock(AgentInvokeLogMapper.class);
        // 注册表用真实例：本类只测「不碰注册表」的路径（找不到记录、越权、降级），
        // 注册表自身的清理逻辑由 InvokeRecordRegistryTest 覆盖。
        registry = new InvokeRecordRegistry();
        messageQuery = new InvokeMessageQuery(jdbcTemplate);
        resultPacker = new InvokeResultPacker(messageQuery);
        // 2026-12-17（第 2 轮补齐）：构造函数新增 ConfigService —— 只用于「内置 ACP 智能体不得成为委托目标」(A-07)
        configService = mock(ConfigService.class);
        // 2026-12-17 二期：构造器新增「外部 ACP 目标 / 委托门面 / 进度发射点」三项；
        // 本类只测内部委托路径，三者传 null（实现里都有 null 保护，不影响既有断言）
        service = new AgentInvokeServiceImpl(agentConfigMapper, conversationService, deepSeekService,
                jdbcTemplate, agentEventBus, new ObjectMapper(), agentInvokeLogMapper, registry, messageQuery,
                resultPacker, configService, null, null, null);
    }

    // ==================== resolveAgent：内置 ACP 智能体不是委托目标（A-07） ====================

    @Test
    @DisplayName("resolveAgent：名称与数字 id 都不得解析到内置 ACP 智能体（A-07 的委托入口收口）")
    void resolveAgentExcludesAcpBuiltinAgent() {
        AgentConfig acp = new AgentConfig();
        acp.setId(900L);
        acp.setName(AcpServerConfigService.ACP_AGENT_NAME);
        acp.setEnabled(1);
        when(agentConfigMapper.selectAllSystem()).thenReturn(List.of(acp));
        when(agentConfigMapper.selectById(900L)).thenReturn(Optional.of(acp));
        when(configService.getValue(AcpServerConfigService.KEY_AGENT_CONFIG_ID)).thenReturn("900");

        AgentInvokeRequest byName = new AgentInvokeRequest();
        byName.setTargetAgent(AcpServerConfigService.ACP_AGENT_NAME);
        byName.setInstructions("做点什么");
        assertEquals("AGENT_NOT_FOUND", service.invoke(byName).getCode(),
                "按名称不得命中内置 ACP 智能体（否则模型能绕过「外部 ACP 不进 agent 体系」）");

        AgentInvokeRequest byId = new AgentInvokeRequest();
        byId.setTargetAgent("900");
        byId.setInstructions("做点什么");
        assertEquals("AGENT_NOT_FOUND", service.invoke(byId).getCode(),
                "按数字 id 也不得命中内置 ACP 智能体");

        verifyNoInteractions(deepSeekService);
    }

    // ==================== poll ====================

    @Test
    @DisplayName("poll：callId 无法定位记录 → code=ERROR，不进入任何 LLM 调用")
    void pollUnknownCallReturnsError() {
        when(agentInvokeLogMapper.selectByCallId("ghost")).thenReturn(Optional.empty());

        AgentInvokeResult result = service.poll("ghost", null, "summary", 0, null);

        assertNotNull(result, "必须返回结构化结果而不是抛异常");
        assertEquals("ERROR", result.getCode(), "找不到记录时 code 应为 ERROR");
        verifyNoInteractions(deepSeekService);
    }

    /*
      poll 的越权路径（notOwnedBy → NOT_ALLOWED）只在「内存注册表里有这条记录」时才会走到：
      resolveRecord 只查内存 ConcurrentHashMap（不查 agent_invoke_log），而 records 是私有字段、
      测试无法注入。所以该路径留到 10d 拆分时一并补——拆出注册表后可单独测。
      当前用「找不到记录 → ERROR」守住「不能因为查不到就当成成功」。
     */

    // ==================== listByConversation ====================

    @Test
    @DisplayName("listByConversation：null 入参返回空列表，不查库")
    void listRejectsNullInputs() {
        assertTrue(service.listByConversation(null, null, OWNER).isEmpty());
        assertTrue(service.listByConversation(CALLER_CONV, null, null).isEmpty(), "userId 为 null 必须拒绝");

        verify(agentInvokeLogMapper, never()).selectByConversation(anyLong(), any());
    }

    @Test
    @DisplayName("listByConversation：会话属于别人 → 空列表（不泄露该会话存在）")
    void listRejectsForeignConversation() {
        // 归属解析走 JdbcTemplate（不是 ConversationService）
        when(jdbcTemplate.queryForObject(anyString(), eq(Long.class), eq(CALLER_CONV))).thenReturn(OTHER);

        assertTrue(service.listByConversation(CALLER_CONV, null, OWNER).isEmpty());
        verify(agentInvokeLogMapper, never()).selectByConversation(anyLong(), any());
    }

    @Test
    @DisplayName("listByConversation：查库异常降级为空列表（详情页空态可接受）")
    void listDegradesOnQueryFailure() {
        when(jdbcTemplate.queryForObject(anyString(), eq(Long.class), eq(CALLER_CONV))).thenReturn(OWNER);
        when(agentInvokeLogMapper.selectByConversation(CALLER_CONV, null))
                .thenThrow(new RuntimeException("db down"));

        assertTrue(service.listByConversation(CALLER_CONV, null, OWNER).isEmpty());
    }

    @Test
    @DisplayName("listByConversation：正常返回并转成 VO")
    void listReturnsMappedVos() {
        when(jdbcTemplate.queryForObject(anyString(), eq(Long.class), eq(CALLER_CONV))).thenReturn(OWNER);
        AgentInvokeLog row = new AgentInvokeLog();
        row.setCallId("call-1");
        row.setCallerConversationId(CALLER_CONV);
        row.setTargetAgentName("后端工程师");
        row.setStatus("success");
        when(agentInvokeLogMapper.selectByConversation(CALLER_CONV, "turn-a")).thenReturn(List.of(row));

        List<AgentInvokeVO> result = service.listByConversation(CALLER_CONV, "turn-a", OWNER);

        assertEquals(1, result.size());
        assertEquals("call-1", result.get(0).getCallId());
    }

    // ==================== getByCallId ====================

    @Test
    @DisplayName("getByCallId：null / 空白入参直接返回 null，不查库")
    void detailRejectsBlankInputs() {
        assertNull(service.getByCallId(null, OWNER));
        assertNull(service.getByCallId("", OWNER));
        assertNull(service.getByCallId("   ", OWNER));
        assertNull(service.getByCallId("call-1", null), "userId 为 null 必须拒绝");

        verify(agentInvokeLogMapper, never()).selectByCallId(anyString());
    }

    @Test
    @DisplayName("getByCallId：记录不存在 → null")
    void detailReturnsNullWhenMissing() {
        when(agentInvokeLogMapper.selectByCallId("ghost")).thenReturn(Optional.empty());
        assertNull(service.getByCallId("ghost", OWNER));
    }

    @Test
    @DisplayName("getByCallId：会话属于别人 → null（越权不返回内容）")
    void detailRejectsForeignConversation() {
        AgentInvokeLog row = new AgentInvokeLog();
        row.setCallId("call-1");
        row.setCallerConversationId(CALLER_CONV);
        when(agentInvokeLogMapper.selectByCallId("call-1")).thenReturn(Optional.of(row));
        when(jdbcTemplate.queryForObject(anyString(), eq(Long.class), eq(CALLER_CONV))).thenReturn(OTHER);

        assertNull(service.getByCallId("call-1", OWNER));
    }

    // ==================== 删除 ====================

    @Test
    @DisplayName("deleteByCallerTurnId：空白入参返回 0，不误删全表")
    void deleteByTurnRejectsBlank() {
        assertEquals(0, service.deleteByCallerTurnId(null));
        assertEquals(0, service.deleteByCallerTurnId("  "));
        verify(agentInvokeLogMapper, never()).deleteByCallerTurnId(anyString());
    }

    @Test
    @DisplayName("deleteByCallerTurnId：删除失败返回 0（不能阻断会话删除主流程）")
    void deleteByTurnSwallowsFailure() {
        when(agentInvokeLogMapper.deleteByCallerTurnId("turn-a"))
                .thenThrow(new RuntimeException("db down"));

        assertEquals(0, service.deleteByCallerTurnId("turn-a"),
                "委托记录清理失败不应把删会话的操作一起带崩");
    }

    @Test
    @DisplayName("deleteByCallerConversationId：null 入参返回 0；失败同样返回 0")
    void deleteByConversationHandlesEdgeCases() {
        assertEquals(0, service.deleteByCallerConversationId(null));
        verify(agentInvokeLogMapper, never()).deleteByCallerConversationId(anyLong());

        when(agentInvokeLogMapper.deleteByCallerConversationId(CALLER_CONV))
                .thenThrow(new RuntimeException("db down"));
        assertEquals(0, service.deleteByCallerConversationId(CALLER_CONV));
    }

    // ==================== 构造辅助 ====================

    private Conversation conversation(Long id, Long userId) {
        Conversation c = new Conversation();
        c.setId(id);
        c.setUserId(userId);
        return c;
    }
}