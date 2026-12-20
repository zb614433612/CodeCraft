package com.example.agentdeepseek.chat.service;

import com.example.agentdeepseek.chat.model.dto.PendingApprovalView;
import com.example.agentdeepseek.chat.model.dto.PendingQuestion;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Field;
import java.util.List;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@code PendingQuestionStore} 增量（侧表 / listPending / 四处清理）单测。
 *
 * <p>对应 05 §10.1 的第 1 个新测试类与 V5-04。</p>
 */
class PendingQuestionStoreListTest {

    private static PendingQuestion age(PendingQuestion pq, long agoMs) {
        try {
            Field f = PendingQuestion.class.getDeclaredField("createdAt");
            f.setAccessible(true);
            f.setLong(pq, System.currentTimeMillis() - agoMs);
            return pq;
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    @Test
    @DisplayName("① annotate 后 listPending 能拿到 askType / toolName / summary")
    void annotateThenList() {
        PendingQuestionStore store = new PendingQuestionStore();
        store.open("u1", "【自动模式 - 高危操作】写入 a.txt", 1284L);
        store.annotate("u1", "permission", "write_file", "写入 pet-walk.ts");

        List<PendingApprovalView> list = store.listPending();
        assertEquals(1, list.size());
        PendingApprovalView v = list.get(0);
        assertEquals("u1", v.getUuid());
        assertEquals(1284L, v.getConversationId());
        assertEquals("permission", v.getAskType());
        assertEquals("write_file", v.getToolName());
        assertEquals("写入 pet-walk.ts", v.getSummary());
    }

    @Test
    @DisplayName("② meta 缺失 → askType=unknown、summary 回落到 question 首行")
    void missingMetaFallsBackToUnknown() {
        PendingQuestionStore store = new PendingQuestionStore();
        store.open("u2", "  # 需要确认\n详情…", 1285L);

        PendingApprovalView v = store.listPending().get(0);
        assertEquals("unknown", v.getAskType());
        assertEquals(null, v.getToolName());
        assertTrue(v.getSummary().startsWith("需要确认"), "回落摘要应去掉 # 前缀并取首行: " + v.getSummary());
    }

    @Test
    @DisplayName("②-b acp_* 的 askType 必须原样保留（不得变成 permission）")
    void acpAskTypeKeptAsIs() {
        PendingQuestionStore store = new PendingQuestionStore();
        store.open("u-acp", "【外部 ACP Agent】写文件", 2002L);
        store.annotate("u-acp", "acp_permission", null, "title detail");

        assertEquals("acp_permission", store.listPending().get(0).getAskType());
    }

    @Test
    @DisplayName("③ TTL 过期项不出现（与 get() 同口径）")
    void expiredNotListed() {
        PendingQuestionStore store = new PendingQuestionStore();
        store.open("fresh", "新的", 1L);
        store.open("stale", "旧的", 2L);
        age(store.get("stale"), 6 * 60 * 1000L);   // 6 分钟前 → 超过 5 分钟 TTL

        List<PendingApprovalView> list = store.listPending();
        assertEquals(1, list.size());
        assertEquals("fresh", list.get(0).getUuid());
    }

    @Test
    @DisplayName("④ remove / removeByConversation / cleanup 都清掉了 meta（长度断言防泄漏）")
    void metaClearedEverywhere() throws Exception {
        PendingQuestionStore store = new PendingQuestionStore();
        store.open("a", "q", 10L);
        store.annotate("a", "permission", "write_file", "s1");
        store.remove("a");
        assertEquals(0, metaSize(store), "remove 未清 meta");

        store.open("b", "q", 11L);
        store.annotate("b", "permission", "write_file", "s2");
        store.removeByConversation(11L);
        assertEquals(0, metaSize(store), "removeByConversation 未清 meta");

        store.open("c", "q", 12L);
        store.annotate("c", "permission", "write_file", "s3");
        age(store.get("c"), 6 * 60 * 1000L);
        store.cleanup();
        assertEquals(0, metaSize(store), "cleanup 未清 meta");
    }

    @Test
    @DisplayName("⑤ listPending 返回的视图不含 future（类型层保证，只查类型签名）")
    void viewHasNoFuture() throws Exception {
        // 读模型里不得出现 CompletableFuture 字段 —— 拿不到 future 就不可能被误用去 complete
        for (Field f : PendingApprovalView.class.getDeclaredFields()) {
            assertFalse(f.getType().getName().contains("CompletableFuture"),
                    "读模型不应带 future: " + f.getName());
        }
        PendingApprovalView v = new PendingQuestionStore() {{
            open("x", "q", 1L);
        }}.listPending().get(0);
        assertNotNull(v);
    }

    @Test
    @DisplayName("⑥ annotate 未知 uuid 不抛异常")
    void annotateUnknownUuidIsSafe() {
        PendingQuestionStore store = new PendingQuestionStore();
        store.annotate("not-exists", "permission", "write_file", "s");
        assertTrue(store.listPending().isEmpty());
    }

    @Test
    @DisplayName("⑦ 摘要归一：去 • / - / ** 标记、折叠多行、截 120 字")
    void summaryNormalized() {
        String longTail = "字".repeat(200);
        PendingQuestionStore store = new PendingQuestionStore();
        store.open("u3", "q", 1L);
        store.annotate("u3", "permission", null, "• **写入 a.txt**\n- 第二行\n" + longTail);

        String summary = store.listPending().get(0).getSummary();
        assertFalse(summary.contains("•"));
        assertFalse(summary.contains("**"));
        assertFalse(summary.contains("\n"));
        assertTrue(summary.length() <= 121, "摘要长度应 ≤121（120 + 省略号）: " + summary.length());
        assertTrue(summary.endsWith("…"));
    }

    @Test
    @DisplayName("⑧ answer 仍能正常完成等待（侧表不改既有答复语义）")
    void answerStillWorks() throws Exception {
        PendingQuestionStore store = new PendingQuestionStore();
        store.open("u4", "q", 1L);
        store.annotate("u4", "permission", "write_file", "s");
        Thread t = new Thread(() -> store.answer("u4", "__ACTION__:approve:"));
        t.start();
        t.join(TimeUnit.SECONDS.toMillis(2));
        assertEquals("__ACTION__:approve:", store.awaitAnswer("u4", 1, TimeUnit.SECONDS));
    }

    private static int metaSize(PendingQuestionStore store) throws Exception {
        Field f = PendingQuestionStore.class.getDeclaredField("meta");
        f.setAccessible(true);
        return ((java.util.Map<?, ?>) f.get(store)).size();
    }
}
