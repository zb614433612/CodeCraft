package com.example.agentdeepseek.agent.service.impl;

import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.util.Collection;
import java.util.Comparator;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 委托调用记录的内存注册表（批次 10d-3 从 {@code AgentInvokeServiceImpl} 抽出）。
 *
 * <h3>为什么单独成类</h3>
 * <p>它原本是 service 里的一个私有 {@code ConcurrentHashMap} 字段 + 一个私有方法。
 * 结果是 <b>poll 的越权路径测不了</b> —— 想构造「注册表里有别人的记录」这个场景，
 * 必须起 1400 行 service 的 7 个依赖，而字段还是私有的、注入不进去。
 * 抽成组件后，容量淘汰、TTL 清理、按会话查找都能直接断言。</p>
 *
 * <h3>两条清理规则（改动前必读）</h3>
 * <ol>
 *   <li><b>容量超限时只淘汰「终态且过期」的记录</b>，<b>绝不清活跃委托</b> ——
 *       级联取消依赖注册表，误清会让运行中的委托失去 poll/cancel/级联能力，
 *       变成孤儿 B 任务（用户看不到、也取消不掉，还会继续烧 token）；</li>
 *   <li><b>全是活跃记录时才移除最旧一条并打 warn</b> ——
 *       注册表不是正确性来源（会话 ID 持久化，可走降级路径），
 *       宁可牺牲最旧的一条，也不让 map 无限增长。</li>
 * </ol>
 *
 * <h3>为什么 TTL 只清终态</h3>
 * <p>活跃记录不受 TTL 影响：一个跑了 40 分钟还没结束的任务，30 分钟 TTL 到期就把记录删掉，
 * 用户就再也取消不了它了。</p>
 */
@Slf4j
@Component
public class InvokeRecordRegistry {

    /** 终态记录的存活时间：超过且总量超限时优先淘汰它们（可注入，仅为让清理逻辑可测） */
    private final long recordTtlMs;

    /** 注册表容量上限（活跃 + 终态合计） */
    private final int recordMaxSize;

    /** 惰性清理的触发阈值：超过这个量才走一次全表扫描 */
    private static final int LAZY_CLEANUP_THRESHOLD = 500;

    private static final String[] TERMINAL_STATUSES = {"COMPLETED", "FAILED", "CANCELLED", "TIMEOUT"};

    private final Map<String, InvokeRecord> records = new ConcurrentHashMap<>();

    /** Spring 用：默认 TTL 30 分钟、容量 5000 */
    public InvokeRecordRegistry() {
        this(30 * 60 * 1000L, 5000);
    }

    /**
     * 包级构造器：只为让容量淘汰与 TTL 清理可测。
     *
     * <p>这两个参数原本是写死的常量，导致清理逻辑完全无法构造出「已过期」的记录来验证 ——
     * 而它们恰恰是一条「错了会变孤儿任务」的不变式。</p>
     */
    InvokeRecordRegistry(long recordTtlMs, int recordMaxSize) {
        this.recordTtlMs = recordTtlMs;
        this.recordMaxSize = recordMaxSize;
    }

    /**
     * 登记一条调用记录（带容量保护与过期清理）。
     */
    public void register(InvokeRecord record) {
        evictIfFull();
        lazyCleanupExpired();
        records.put(record.callId, record);
    }

    /** 按 callId 取记录（内存优先；未命中返回 null，由调用方决定是否走降级路径） */
    public InvokeRecord get(String callId) {
        return callId == null ? null : records.get(callId);
    }

    /**
     * 按 B 会话 ID 查找记录（进程重启后 callId 可能已丢失，但会话 ID 持久化）。
     *
     * <p>取最近创建的一条：同一会话被 continue_session 复用时会积累多条，
     * 最新的那条才是当前活跃的调用。</p>
     */
    public InvokeRecord findBySessionId(Long sessionId) {
        if (sessionId == null) {
            return null;
        }
        InvokeRecord latest = null;
        for (InvokeRecord rec : records.values()) {
            if (!sessionId.equals(rec.sessionId)) {
                continue;
            }
            if (latest == null || rec.createdAt > latest.createdAt) {
                latest = rec;
            }
        }
        return latest;
    }

    /** 全部记录的只读视图（活动快照、级联取消遍历用） */
    public Collection<InvokeRecord> snapshot() {
        return records.values();
    }

    /** 当前记录数（监控与测试用） */
    public int size() {
        return records.size();
    }

    // ==================== 内部：清理策略 ====================

    private void evictIfFull() {
        if (records.size() < recordMaxSize) {
            return;
        }
        long now = System.currentTimeMillis();
        // 只淘汰终态且过期的：活跃委托绝不能被清（级联取消依赖它）
        boolean removed = records.entrySet().removeIf(e ->
                isTerminal(e.getValue().status) && now - e.getValue().createdAt > recordTtlMs);
        if (removed) {
            return;
        }
        // 全是活跃记录：移除最旧一条（注册表非正确性来源，会话 ID 持久化兜底）
        records.entrySet().stream()
                .min(Comparator.comparingLong(e -> e.getValue().createdAt))
                .ifPresent(e -> records.remove(e.getKey(), e.getValue()));
        log.warn("[AgentInvoke] 注册表超容量且无终态可淘汰（{}），已移除最旧记录", recordMaxSize);
    }

    private void lazyCleanupExpired() {
        if (records.size() <= LAZY_CLEANUP_THRESHOLD) {
            return;
        }
        long now = System.currentTimeMillis();
        // 活跃记录不受 TTL 影响：30 分钟未跑完的任务仍需可取消
        records.entrySet().removeIf(e ->
                isTerminal(e.getValue().status) && now - e.getValue().createdAt > recordTtlMs);
    }

    /** status 为 null 也按终态处理（异常路径可能没写状态，不应长期占位） */
    private boolean isTerminal(String status) {
        if (status == null) {
            return true;
        }
        for (String terminal : TERMINAL_STATUSES) {
            if (terminal.equals(status)) {
                return true;
            }
        }
        return false;
    }
}