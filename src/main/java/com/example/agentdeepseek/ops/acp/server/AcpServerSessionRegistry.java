package com.example.agentdeepseek.ops.acp.server;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Semaphore;

/**
 * 方向 A 的会话表 + 名额（RA-7 / AD-3）。
 *
 * <p>名额上限默认 <b>3</b>（实际值以 handshake 下发为准，桥进程不读配置文件）；
 * {@code tryAcquire()} 失败 → {@code session/new} 回 {@code -32052}「当前 ACP 会话数已达上限（3）」，
 * <b>已有会话不受影响</b>。终态 / 客户端断开 / 无心跳收敛三条路径都必须调 {@link #close(String)} 释放名额。</p>
 */
public final class AcpServerSessionRegistry {

    /** 默认上限（与 codecraft.acp.max-active-sessions 一致；仅作 handshake 缺字段时的兜底） */
    public static final int DEFAULT_MAX = 3;

    private final int max;
    private final Semaphore permits;
    private final Map<String, AcpServerSession> sessions = new ConcurrentHashMap<>();

    public AcpServerSessionRegistry(int max) {
        this.max = max <= 0 ? DEFAULT_MAX : max;
        this.permits = new Semaphore(this.max);
    }

    public int max() {
        return max;
    }

    public int activeCount() {
        return sessions.size();
    }

    public AcpServerSession get(String sessionKey) {
        return sessionKey == null ? null : sessions.get(sessionKey);
    }

    /**
     * 占名额并登记会话。
     *
     * @return 新建的会话；{@code null} = 名额已满（调用方回 {@code -32052}，文案里带 {@link #max()}）
     */
    public AcpServerSession tryOpen(String sessionKey, long conversationId, String cwd) {
        if (sessionKey == null || sessionKey.isBlank() || conversationId <= 0) {
            throw new IllegalArgumentException("sessionKey / conversationId 非法");
        }
        if (!permits.tryAcquire()) {
            return null;
        }
        AcpServerSession session = new AcpServerSession(sessionKey, conversationId, cwd);
        AcpServerSession exists = sessions.putIfAbsent(sessionKey, session);
        if (exists != null) {
            permits.release();   // 同名会话已存在：把刚拿到的名额还回去
            return exists;
        }
        return session;
    }

    /**
     * 关闭会话并释放名额（幂等：重复调用不会把名额多还）。
     *
     * @return 被关闭的会话；不存在返回 null
     */
    public AcpServerSession close(String sessionKey) {
        if (sessionKey == null) {
            return null;
        }
        AcpServerSession removed = sessions.remove(sessionKey);
        if (removed == null) {
            return null;
        }
        removed.close();
        permits.release();
        return removed;
    }

    /** 当前全部会话 key 的快照（桥进程退出时逐个回写终态用，避免遍历中改 map） */
    public java.util.List<String> sessionsSnapshot() {
        return new java.util.ArrayList<>(sessions.keySet());
    }

    /** 关闭全部会话并释放名额（桥进程退出时） */
    public void closeAll() {
        for (String key : sessionsSnapshot()) {
            close(key);
        }
    }

    /** 剩余名额（测试 / 诊断用） */
    public int availablePermits() {
        return permits.availablePermits();
    }
}
