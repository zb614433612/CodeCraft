package com.example.agentdeepseek.ops.acp.server;

import java.util.concurrent.atomic.AtomicInteger;

/**
 * 方向 A 的单个 ACP 会话状态机（IDLE / RUNNING / CLOSED）+ 计数。
 *
 * <p><b>busy 语义（RA-4）</b>：同一会话同时只允许一轮 prompt；已有轮在跑时再来 prompt →
 * 拒绝（{@code -32051} 会话忙），<b>不排队</b>。</p>
 */
public final class AcpServerSession {

    public enum State {
        IDLE, RUNNING, CLOSED
    }

    private final String sessionKey;
    private final long conversationId;
    private final String cwd;
    private final AtomicInteger messageCount = new AtomicInteger();
    private final AtomicInteger toolCallCount = new AtomicInteger();

    private volatile State state = State.IDLE;

    public AcpServerSession(String sessionKey, long conversationId, String cwd) {
        this.sessionKey = sessionKey;
        this.conversationId = conversationId;
        this.cwd = cwd;
    }

    public String sessionKey() {
        return sessionKey;
    }

    public long conversationId() {
        return conversationId;
    }

    public String cwd() {
        return cwd;
    }

    public State state() {
        return state;
    }

    public boolean isClosed() {
        return state == State.CLOSED;
    }

    /**
     * 开始一轮。只有 IDLE 能进到 RUNNING（CAS 语义，用 synchronized 保证单会话串行）。
     *
     * @return false = 会话忙（或已关闭）—— 调用方回 {@code -32051} / {@code -32053}
     */
    public synchronized boolean tryStartTurn() {
        if (state != State.IDLE) {
            return false;
        }
        state = State.RUNNING;
        return true;
    }

    /** 结束一轮（回到 IDLE；已 CLOSED 的不变） */
    public synchronized void finishTurn() {
        if (state == State.RUNNING) {
            state = State.IDLE;
        }
    }

    /** 关闭会话（终态，不可再开轮） */
    public synchronized void close() {
        state = State.CLOSED;
    }

    public int messageCount() {
        return messageCount.get();
    }

    public int toolCallCount() {
        return toolCallCount.get();
    }

    public void addMessage() {
        messageCount.incrementAndGet();
    }

    public void addToolCall() {
        toolCallCount.incrementAndGet();
    }
}
