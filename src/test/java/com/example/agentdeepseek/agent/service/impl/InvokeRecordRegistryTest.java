package com.example.agentdeepseek.agent.service.impl;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;

/**
 * 调用记录注册表的护栏（批次 10d-3a）。
 *
 * <p><b>这批测试为什么现在才写得出来</b>：注册表原本是 service 的私有字段 +
 * 私有方法，想构造「注册表里有别人的记录」「记录已过期」这些场景，
 * 必须起 1400 行 service 的 7 个依赖，而字段还是私有的、注入不进去。
 * 抽成组件并开放包级构造器（可注入 TTL 与容量）后，清理逻辑终于能直接验证。</p>
 *
 * <p>守的核心是那条「错了会变孤儿任务」的不变式：<b>容量超限时绝不能清活跃委托</b>。</p>
 */
class InvokeRecordRegistryTest {

    @Test
    @DisplayName("register + get：按 callId 取回同一条记录")
    void registerAndGet() {
        var registry = new InvokeRecordRegistry();
        InvokeRecord rec = record("call-1", 100L);

        registry.register(rec);

        assertSame(rec, registry.get("call-1"));
        assertEquals(1, registry.size());
    }

    @Test
    @DisplayName("get：null 与不存在的 callId 都返回 null，不抛异常")
    void getHandlesMissing() {
        var registry = new InvokeRecordRegistry();
        assertNull(registry.get(null));
        assertNull(registry.get("not-exist"));
    }

    @Test
    @DisplayName("findBySessionId：同会话多条时返回最近创建的一条（continue_session 复用场景）")
    void findBySessionIdReturnsLatest() {
        var registry = new InvokeRecordRegistry();
        InvokeRecord older = record("call-old", 100L);
        // 直接改 createdAt 不现实（final），用 sleep 保证时间差
        sleep(5);
        InvokeRecord newer = record("call-new", 100L);
        registry.register(older);
        registry.register(newer);

        InvokeRecord found = registry.findBySessionId(100L);

        assertNotNull(found);
        assertEquals("call-new", found.callId,
                "同一会话被 continue_session 复用时，最新的那条才是当前活跃的调用");
    }

    @Test
    @DisplayName("findBySessionId：无匹配或 null 入参返回 null")
    void findBySessionIdHandlesMissing() {
        var registry = new InvokeRecordRegistry();
        registry.register(record("call-1", 100L));

        assertNull(registry.findBySessionId(999L));
        assertNull(registry.findBySessionId(null));
    }

    @Test
    @DisplayName("snapshot：返回全部记录（活动快照与级联取消遍历依赖它）")
    void snapshotReturnsAll() {
        var registry = new InvokeRecordRegistry();
        registry.register(record("call-1", 100L));
        registry.register(record("call-2", 200L));

        assertEquals(2, registry.snapshot().size());
    }

    // ==================== 清理策略（最关键的部分） ====================

    @Test
    @DisplayName("容量超限：优先淘汰「终态且过期」的记录")
    void evictsTerminalExpiredFirst() {
        // TTL=0 → 任何记录都算过期；容量=2
        var registry = new InvokeRecordRegistry(0L, 2);
        InvokeRecord terminal = record("call-terminal", 100L);
        terminal.status = "COMPLETED";
        registry.register(terminal);
        sleep(5);   // 让 createdAt 早于当前时间，确保「已过期」

        InvokeRecord active = record("call-active", 200L);
        registry.register(active);
        sleep(5);

        // 触发淘汰：容量已满，插第三条
        registry.register(record("call-new", 300L));

        assertNull(registry.get("call-terminal"), "终态过期的应被淘汰");
        assertNotNull(registry.get("call-active"), "活跃记录绝不能被清（级联取消依赖它）");
    }

    @Test
    @DisplayName("容量超限且全是活跃：移除最旧一条，绝不因为容量清掉多条活跃委托")
    void evictsOldestWhenAllActive() {
        var registry = new InvokeRecordRegistry(0L, 2);
        InvokeRecord oldest = record("call-oldest", 100L);
        registry.register(oldest);
        sleep(5);
        registry.register(record("call-second", 200L));
        sleep(5);

        registry.register(record("call-third", 300L));

        assertEquals(2, registry.size(), "容量上限必须守住");
        assertNull(registry.get("call-oldest"), "全是活跃时只能牺牲最旧的一条");
        assertNotNull(registry.get("call-third"), "新登记的必须保留");
    }

    @Test
    @DisplayName("惰性清理：超过阈值时清掉终态过期记录，但保留活跃记录（即使它也已过期）")
    void lazyCleanupOnlyRemovesTerminal() {
        // TTL=0、容量给大值，只触发惰性清理（阈值 500）
        var registry = new InvokeRecordRegistry(0L, 10_000);

        InvokeRecord expiredTerminal = record("call-expired", 100L);
        expiredTerminal.status = "FAILED";
        registry.register(expiredTerminal);

        InvokeRecord longRunningActive = record("call-active", 200L);   // 默认 INVOKED
        registry.register(longRunningActive);

        sleep(5);
        // 灌到超过阈值以触发惰性清理
        for (int i = 0; i < 600; i++) {
            registry.register(record("call-fill-" + i, 300L + i));
        }

        assertNull(registry.get("call-expired"), "终态过期的应被清掉");
        assertNotNull(registry.get("call-active"),
                "活跃记录不受 TTL 影响：跑了很久还没结束的任务必须仍可取消");
    }

    @Test
    @DisplayName("status 为 null 也按终态处理（异常路径没写状态时不应长期占位）")
    void nullStatusTreatedAsTerminal() {
        var registry = new InvokeRecordRegistry(0L, 2);
        InvokeRecord noStatus = record("call-null-status", 100L);
        noStatus.status = null;
        registry.register(noStatus);
        sleep(5);
        registry.register(record("call-active", 200L));
        sleep(5);

        registry.register(record("call-new", 300L));

        assertNull(registry.get("call-null-status"), "没写状态的记录应按终态清理");
    }

    // ==================== 构造辅助 ====================

    private InvokeRecord record(String callId, Long sessionId) {
        return new InvokeRecord(callId, 10L, 1L, null, null,
                20L, "目标智能体", sessionId, "create_session", List.of(), "调用方", 7L);
    }

    private void sleep(long ms) {
        try {
            Thread.sleep(ms);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}