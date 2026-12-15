package com.example.agentdeepseek.agent.service.impl;

import com.example.agentdeepseek.agent.mapper.SubAgentLogMapper;
import com.example.agentdeepseek.agent.model.entity.SubAgentLog;
import com.example.agentdeepseek.agent.model.vo.SubAgentVO;
import com.example.agentdeepseek.agent.service.subagent.AgentForkManager;
import com.example.agentdeepseek.agent.service.subagent.SubAgentContext;
import com.example.agentdeepseek.conversation.model.entity.Conversation;
import com.example.agentdeepseek.conversation.service.ConversationService;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 子 Agent 查询服务的行为护栏（批次 10c）。
 *
 * <p><b>这批测试守的是什么</b>：三个接口（列表 / 详情 / 消息）都是「按 agentId 直接读」，
 * 一旦归属校验写漏，任何人都能凭一个 agentId 读到别人的任务内容与消息历史。
 * 所以重点不在正常路径，而在四种拒绝路径：</p>
 * <ol>
 *   <li>{@code userId} 为 null → 一律拒绝（fail-closed，不是 fail-open）；</li>
 *   <li>会话属于别人 → 拒绝；</li>
 *   <li>无权访问列表时返回<b>空列表而不是 403</b> —— 避免泄露「该会话存在」；</li>
 *   <li>查库异常时降级为空列表/空结果 —— 面板空态可以接受，把整页聊天带崩不行。</li>
 * </ol>
 */
class SubAgentQueryServiceImplTest {

    private SubAgentLogMapper mapper;
    private AgentForkManager forkManager;
    private ConversationService conversationService;
    private SubAgentQueryServiceImpl service;

    private static final Long OWNER = 7L;
    private static final Long OTHER = 8L;
    private static final Long CONV = 100L;

    @BeforeEach
    void setUp() {
        mapper = mock(SubAgentLogMapper.class);
        forkManager = mock(AgentForkManager.class);
        conversationService = mock(ConversationService.class);
        service = new SubAgentQueryServiceImpl(mapper, new ObjectMapper(), forkManager, conversationService);
    }

    // ==================== canAccess：fail-closed ====================

    @Test
    @DisplayName("canAccess：agentId 为空或 userId 为 null 时直接拒绝，且不查库")
    void canAccessRejectsMissingIdentity() {
        assertFalse(service.canAccess(null, OWNER), "null agentId 必须拒绝");
        assertFalse(service.canAccess("", OWNER), "空 agentId 必须拒绝");
        assertFalse(service.canAccess("   ", OWNER), "空白 agentId 必须拒绝");
        assertFalse(service.canAccess("agent-1", null), "userId 为 null 必须拒绝（fail-closed）");

        verify(mapper, never()).selectMetaByAgentId(anyString());
        verify(forkManager, never()).getLiveContext(anyString());
    }

    @Test
    @DisplayName("canAccess：记录与内存快照都不存在 → 拒绝")
    void canAccessRejectsUnknownAgent() {
        when(mapper.selectMetaByAgentId("ghost")).thenReturn(Optional.empty());
        when(forkManager.getLiveContext("ghost")).thenReturn(null);

        assertFalse(service.canAccess("ghost", OWNER));
    }

    @Test
    @DisplayName("canAccess：会话属于当前用户 → 通过")
    void canAccessAllowsOwner() {
        when(mapper.selectMetaByAgentId("agent-1")).thenReturn(Optional.of(log("agent-1", CONV)));
        when(forkManager.getLiveContext("agent-1")).thenReturn(null);
        when(conversationService.getById(CONV)).thenReturn(conversation(CONV, OWNER));

        assertTrue(service.canAccess("agent-1", OWNER));
    }

    @Test
    @DisplayName("canAccess：会话属于别人 → 拒绝（不能凭 agentId 越权）")
    void canAccessRejectsOtherUser() {
        when(mapper.selectMetaByAgentId("agent-1")).thenReturn(Optional.of(log("agent-1", CONV)));
        when(forkManager.getLiveContext("agent-1")).thenReturn(null);
        when(conversationService.getById(CONV)).thenReturn(conversation(CONV, OTHER));

        assertFalse(service.canAccess("agent-1", OWNER), "别人的子 Agent 不能读");
    }

    @Test
    @DisplayName("canAccess：会话查询抛异常 → 拒绝（不因为异常而放行）")
    void canAccessRejectsOnServiceError() {
        when(mapper.selectMetaByAgentId("agent-1")).thenReturn(Optional.of(log("agent-1", CONV)));
        when(forkManager.getLiveContext("agent-1")).thenReturn(null);
        when(conversationService.getById(CONV)).thenThrow(new RuntimeException("db down"));

        assertFalse(service.canAccess("agent-1", OWNER), "校验链路出错时必须是拒绝，不能是放行");
    }

    // ==================== listByConversation ====================

    @Test
    @DisplayName("listByConversation：无权访问返回空列表（不是 403，避免泄露会话存在）")
    void listReturnsEmptyWhenNotOwner() {
        when(conversationService.getById(CONV)).thenReturn(conversation(CONV, OTHER));

        List<SubAgentVO> result = service.listByConversation(CONV, null, OWNER);

        assertTrue(result.isEmpty(), "无权时应返回空列表");
        verify(mapper, never()).selectMetaByConversationId(anyLong());
    }

    @Test
    @DisplayName("listByConversation：非法会话 ID 直接返回空列表，不查库")
    void listReturnsEmptyOnInvalidConversation() {
        assertTrue(service.listByConversation(null, null, OWNER).isEmpty());
        assertTrue(service.listByConversation(0L, null, OWNER).isEmpty());
        assertTrue(service.listByConversation(-1L, null, OWNER).isEmpty());
        verify(mapper, never()).selectMetaByConversationId(anyLong());
    }

    @Test
    @DisplayName("listByConversation：查库异常降级为空列表（面板空态可接受，不能带崩聊天）")
    void listDegradesOnQueryFailure() {
        when(conversationService.getById(CONV)).thenReturn(conversation(CONV, OWNER));
        when(mapper.selectMetaByConversationId(CONV)).thenThrow(new RuntimeException("db down"));

        List<SubAgentVO> result = service.listByConversation(CONV, null, OWNER);

        assertTrue(result.isEmpty(), "查询失败应降级为空列表而不是抛出去");
    }

    @Test
    @DisplayName("listByConversation：按 turnId 过滤（消息行入口只列本轮）")
    void listFiltersByTurn() {
        when(conversationService.getById(CONV)).thenReturn(conversation(CONV, OWNER));
        SubAgentLog thisTurn = log("agent-1", CONV);
        thisTurn.setParentTurnId("turn-a");
        SubAgentLog otherTurn = log("agent-2", CONV);
        otherTurn.setParentTurnId("turn-b");
        when(mapper.selectMetaByConversationId(CONV)).thenReturn(List.of(thisTurn, otherTurn));

        assertEquals(2, service.listByConversation(CONV, null, OWNER).size(), "不传 turnId 时返回全部");
        List<SubAgentVO> filtered = service.listByConversation(CONV, "turn-a", OWNER);
        assertEquals(1, filtered.size(), "传 turnId 时只返回本轮");
        assertEquals("agent-1", filtered.get(0).getAgentId());
    }

    // ==================== detail ====================

    @Test
    @DisplayName("detail：记录与内存快照都没有 → null")
    void detailReturnsNullWhenUnknown() {
        when(mapper.selectMetaByAgentId("ghost")).thenReturn(Optional.empty());
        when(forkManager.getLiveContext("ghost")).thenReturn(null);

        assertNull(service.detail("ghost", OWNER));
        assertNull(service.detail(null, OWNER), "null agentId 直接返回 null");
    }

    @Test
    @DisplayName("detail：运行中以内存状态为准（库里仍是 fork 时写的 running/0）")
    void detailPrefersLiveStateWhenRunning() {
        SubAgentLog row = log("agent-1", CONV);
        row.setStatus("running");
        row.setIterationsUsed(0);
        when(mapper.selectMetaByAgentId("agent-1")).thenReturn(Optional.of(row));
        when(conversationService.getById(CONV)).thenReturn(conversation(CONV, OWNER));

        SubAgentContext live = new SubAgentContext();
        live.setConversationId(CONV);
        live.setStatus("completed");
        live.setLiveIteration(7);
        when(forkManager.getLiveContext("agent-1")).thenReturn(live);

        SubAgentVO vo = service.detail("agent-1", OWNER);

        assertNotNull(vo);
        assertEquals("completed", vo.getStatus(), "状态应以内存为准，不能读库里的旧 running");
        assertEquals(7, vo.getIterationsUsed(), "迭代数应以内存的实时值为准");
    }

    @Test
    @DisplayName("detail：会话属于别人 → null（不返回内容）")
    void detailRejectsOtherUser() {
        when(mapper.selectMetaByAgentId("agent-1")).thenReturn(Optional.of(log("agent-1", CONV)));
        when(forkManager.getLiveContext("agent-1")).thenReturn(null);
        when(conversationService.getById(CONV)).thenReturn(conversation(CONV, OTHER));

        assertNull(service.detail("agent-1", OWNER));
    }

    // ==================== messages ====================

    @Test
    @DisplayName("messages：运行中读内存快照（不查 full_messages）")
    void messagesReadsLiveSnapshotWhenRunning() {
        SubAgentContext live = new SubAgentContext();
        live.setConversationId(CONV);
        live.setStatus("running");
        live.setLiveIteration(3);
        live.setLiveMessages(List.of(
                Map.of("role", "user", "content", "查一下项目结构"),
                Map.of("role", "assistant", "content", "好的")
        ));
        when(forkManager.getLiveContext("agent-1")).thenReturn(live);
        when(conversationService.getById(CONV)).thenReturn(conversation(CONV, OWNER));

        var messages = service.messages("agent-1", OWNER);

        assertNotNull(messages, "运行中应能拿到消息");
        assertEquals(2, messages.getMessages().size(), "应返回内存快照里的两条");
        assertEquals("running", messages.getStatus());
        verify(mapper, never()).selectByAgentId(anyString());
    }

    @Test
    @DisplayName("messages：运行中但无权 → null")
    void messagesRejectsOtherUserWhenRunning() {
        SubAgentContext live = new SubAgentContext();
        live.setConversationId(CONV);
        live.setLiveMessages(List.of(Map.of("role", "user", "content", "x")));
        when(forkManager.getLiveContext("agent-1")).thenReturn(live);
        when(conversationService.getById(CONV)).thenReturn(conversation(CONV, OTHER));

        assertNull(service.messages("agent-1", OWNER), "运行中的快照同样要做归属校验");
    }

    // ==================== 删除 ====================

    @Test
    @DisplayName("删除：空入参返回 0（不误删全表）")
    void deleteWithBlankInputReturnsZero() {
        assertEquals(0, service.deleteByParentTurnId(null));
        assertEquals(0, service.deleteByParentTurnId("  "));
        assertEquals(0, service.deleteByConversationId(null));

        verify(mapper, never()).deleteByParentTurnId(anyString());
        verify(mapper, never()).deleteByConversationId(anyLong());
    }

    // ==================== 构造辅助 ====================

    private SubAgentLog log(String agentId, Long conversationId) {
        SubAgentLog log = new SubAgentLog();
        log.setAgentId(agentId);
        log.setParentConversationId(conversationId);
        log.setParentTurnId("turn-a");
        log.setName("子任务");
        log.setStatus("completed");
        log.setIterationsUsed(1);
        return log;
    }

    private Conversation conversation(Long id, Long userId) {
        Conversation c = new Conversation();
        c.setId(id);
        c.setUserId(userId);
        return c;
    }
}