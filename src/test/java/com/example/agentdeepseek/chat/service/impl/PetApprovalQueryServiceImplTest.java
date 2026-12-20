package com.example.agentdeepseek.chat.service.impl;

import com.example.agentdeepseek.agent.model.vo.AgentActivitySnapshotVO;
import com.example.agentdeepseek.agent.model.vo.AgentActivityVO;
import com.example.agentdeepseek.agent.service.AgentActivityService;
import com.example.agentdeepseek.chat.model.vo.PetPendingApprovalListVO;
import com.example.agentdeepseek.chat.model.vo.PetPendingApprovalVO;
import com.example.agentdeepseek.chat.model.vo.PetWatchScopeVO;
import com.example.agentdeepseek.chat.service.PendingQuestionStore;
import com.example.agentdeepseek.conversation.model.entity.Conversation;
import com.example.agentdeepseek.conversation.service.ConversationService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * {@code PetApprovalQueryServiceImpl} 单测 —— **BLK-1（跨用户越权）的核心断言**（05 §10.1 第 5 个新类 / V5-05 / V5-39）。
 *
 * <p>不变式：uuid 只对本人可见。这里用**真 store + 假门面**，验证「两用户混合时只见自己」。 </p>
 */
class PetApprovalQueryServiceImplTest {

    private static final long USER_A = 7L;
    private static final long USER_B = 8L;
    private static final long CONV_A = 1001L;
    private static final long CONV_B = 2002L;

    private PendingQuestionStore store;
    private ConversationService conversationService;
    private AgentActivityService agentActivityService;
    private PetApprovalQueryServiceImpl service;

    @BeforeEach
    void setUp() {
        store = new PendingQuestionStore();
        conversationService = mock(ConversationService.class);
        agentActivityService = mock(AgentActivityService.class);
        service = new PetApprovalQueryServiceImpl(store, conversationService, agentActivityService);

        // A 的会话 1001 归 A；B 的会话 2002 归 B（对另一个用户一律返回 null —— 「不存在」与「不属本人」合并判）
        when(conversationService.getOwnedConversation(CONV_A, USER_A)).thenReturn(new Conversation("会话 A：重构桌宠模块"));
        when(conversationService.getOwnedConversation(CONV_B, USER_B)).thenReturn(new Conversation("会话 B：整理发布说明"));
        when(conversationService.getOwnedConversation(CONV_B, USER_A)).thenReturn(null);
        when(conversationService.getOwnedConversation(CONV_A, USER_B)).thenReturn(null);
    }

    private void seedTwoUsers() {
        store.open("uuid-a", "【自动模式 - 高危操作】写入 a.txt", CONV_A);
        store.annotate("uuid-a", "permission", "write_file", "写入 a.txt");
        store.open("uuid-b", "【自动模式 - 高危操作】写入 b.txt", CONV_B);
        store.annotate("uuid-b", "permission", "write_file", "写入 b.txt");
    }

    @Test
    @DisplayName("① A 只看到自己会话那条；B 的 uuid 根本不在响应体里（不是标灰）")
    void userASeesOnlyOwn() {
        seedTwoUsers();

        PetPendingApprovalListVO list = service.pending(USER_A);

        assertEquals(1, list.getCount());
        assertEquals("uuid-a", list.getPending().get(0).getUuid());
        assertEquals("会话 A：重构桌宠模块", list.getPending().get(0).getConversationTitle());
        assertFalse(list.getPending().stream().anyMatch(p -> "uuid-b".equals(p.getUuid())),
                "B 的 uuid 不得出现在 A 的响应里");
        assertTrue(list.getPending().get(0).isAnswerable());
    }

    @Test
    @DisplayName("② 对称：B 只看到自己那条")
    void userBSeesOnlyOwn() {
        seedTwoUsers();

        PetPendingApprovalListVO list = service.pending(USER_B);

        assertEquals(1, list.getCount());
        assertEquals("uuid-b", list.getPending().get(0).getUuid());
        assertFalse(list.getPending().stream().anyMatch(p -> "uuid-a".equals(p.getUuid())));
    }

    @Test
    @DisplayName("③ userId == null → 空列表（fail-closed）")
    void nullUserEmpty() {
        seedTwoUsers();
        assertEquals(0, service.pending(null).getCount());
    }

    @Test
    @DisplayName("④ conversationId == null 的条目一律丢弃")
    void nullConversationDropped() {
        store.open("uuid-no-conv", "q", null);
        store.annotate("uuid-no-conv", "permission", "write_file", "s");

        assertEquals(0, service.pending(USER_A).getCount());
    }

    @Test
    @DisplayName("⑤ getOwnedConversation 返回 null（不存在/非本人）→ 丢弃，且不泄露 uuid")
    void ownedNullDropped() {
        store.open("uuid-x", "q", 9999L);
        store.annotate("uuid-x", "permission", "write_file", "s");
        when(conversationService.getOwnedConversation(9999L, USER_A)).thenReturn(null);

        PetPendingApprovalListVO list = service.pending(USER_A);
        assertEquals(0, list.getCount());
        assertTrue(list.getPending().isEmpty());
    }

    @Test
    @DisplayName("⑥ 不得调用 getById 绕过归属（mock 验证零调用）")
    void neverUsesGetById() {
        seedTwoUsers();
        service.pending(USER_A);
        service.pending(USER_B);
        verify(conversationService, never()).getById(any());
        verify(conversationService, never()).getById(anyLong());
    }

    @Test
    @DisplayName("⑦ watchScopes(userB) 不含 A 的会话（AgentActivityService 天然用户隔离）")
    void watchScopesIsolated() {
        AgentActivitySnapshotVO snap = new AgentActivitySnapshotVO();
        List<AgentActivityVO> acts = new ArrayList<>();
        acts.add(session(1001L, "会话 A：重构桌宠模块", "2026-12-19 21:00:00"));
        acts.add(session(2002L, "会话 B：整理发布说明", "2026-12-19 21:05:00"));
        snap.setActivities(acts);
        when(agentActivityService.snapshot(eq(USER_B), anyBoolean())).thenReturn(snapForB());

        List<PetWatchScopeVO> scopes = service.watchScopes(USER_B);

        assertEquals(1, scopes.size());
        assertEquals(2002L, scopes.get(0).getConversationId());
    }

    @Test
    @DisplayName("⑧ watchScopes 按最近活跃降序，且排除非 RUNNING / 非 SESSION")
    void watchScopesFilterAndSort() {
        AgentActivitySnapshotVO snap = new AgentActivitySnapshotVO();
        List<AgentActivityVO> acts = new ArrayList<>();
        acts.add(session(1L, "旧", "2026-12-19 20:00:00"));
        acts.add(session(2L, "新", "2026-12-19 21:30:00"));
        AgentActivityVO done = session(3L, "已完成", "2026-12-19 22:00:00");
        done.setStatus("COMPLETED");
        acts.add(done);
        AgentActivityVO delegation = session(4L, "委托", "2026-12-19 22:10:00");
        delegation.setKind("DELEGATION");
        acts.add(delegation);
        snap.setActivities(acts);
        when(agentActivityService.snapshot(eq(USER_A), anyBoolean())).thenReturn(snap);

        List<PetWatchScopeVO> scopes = service.watchScopes(USER_A);

        assertEquals(2, scopes.size());
        assertEquals(2L, scopes.get(0).getConversationId(), "最近活跃应排第 1");
        assertEquals(1L, scopes.get(1).getConversationId());
    }

    @Test
    @DisplayName("⑨ V5-39：acp_permission / acp_file / acp_terminal 一律 answerable=false（不代答）")
    void acpNeverAnswerable() {
        String[] kinds = {"acp_permission", "acp_file", "acp_terminal"};
        for (int i = 0; i < kinds.length; i++) {
            store.open("uuid-acp-" + i, "【外部 ACP Agent】t", CONV_A);
            store.annotate("uuid-acp-" + i, kinds[i], null, "title detail");
        }
        store.open("uuid-perm", "【自动模式 - 高危操作】t", CONV_A);
        store.annotate("uuid-perm", "permission", "write_file", "s");

        List<PetPendingApprovalVO> list = service.pending(USER_A).getPending();

        assertEquals(4, list.size());
        for (PetPendingApprovalVO vo : list) {
            if ("permission".equals(vo.getAskType())) {
                assertTrue(vo.isAnswerable());
            } else {
                assertFalse(vo.isAnswerable(), vo.getAskType() + " 不得 answerable");
            }
        }
    }

    @Test
    @DisplayName("⑩ clarification / unknown 同样 answerable=false，缺 meta 条目不崩")
    void unknownTypeNotAnswerable() {
        store.open("uuid-c", "需要澄清", CONV_A);
        store.annotate("uuid-c", "clarification", null, "澄清");
        store.open("uuid-u", "没有 meta 的老数据", CONV_A);

        List<PetPendingApprovalVO> list = service.pending(USER_A).getPending();

        assertEquals(2, list.size());
        list.forEach(vo -> assertFalse(vo.isAnswerable()));
        assertTrue(list.stream().anyMatch(vo -> "unknown".equals(vo.getAskType())));
    }

    @Test
    @DisplayName("⑪ 列表按 createdAt 升序 + waitedSeconds 由服务端算")
    void sortedAscending() {
        store.open("first", "q1", CONV_A);
        store.open("second", "q2", CONV_A);

        List<PetPendingApprovalVO> list = service.pending(USER_A).getPending();

        assertEquals("first", list.get(0).getUuid());
        assertTrue(list.get(0).getWaitedSeconds() >= 0);
    }

    private static AgentActivityVO session(long convId, String title, String updatedAt) {
        AgentActivityVO a = new AgentActivityVO();
        a.setKind("SESSION");
        a.setStatus("RUNNING");
        a.setConversationId(convId);
        a.setConversationName(title);
        a.setUpdatedAt(updatedAt);
        a.setElapsedSec(600L);
        return a;
    }

    private static AgentActivitySnapshotVO snapForB() {
        AgentActivitySnapshotVO snap = new AgentActivitySnapshotVO();
        List<AgentActivityVO> acts = new ArrayList<>();
        acts.add(session(2002L, "会话 B：整理发布说明", "2026-12-19 21:05:00"));
        snap.setActivities(acts);
        return snap;
    }
}
