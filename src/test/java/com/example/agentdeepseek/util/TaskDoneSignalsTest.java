package com.example.agentdeepseek.util;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 委托等待的终态唤醒信号（2026-12-17）。
 *
 * <p>覆盖「等待委托」从 sleep 轮询改成事件驱动后的四条不变式：
 * ① 任务进终态能立刻唤醒等待方；② 没有通知时按兜底周期返回、不提前、不越界；
 * ③ 同一会话重复登记会把旧等待者唤醒（不能悬挂）；④ 注销后通知不再影响任何等待者。</p>
 */
class TaskDoneSignalsTest {

    /** ① 通知 → 等待方立即返回（不等满兜底周期） */
    @Test
    void notifyWakesWaiterImmediately() throws Exception {
        long sessionId = 910001L;
        CompletableFuture<Void> signal = TaskDoneSignals.register(sessionId);

        CountDownLatch started = new CountDownLatch(1);
        AtomicLong elapsedMs = new AtomicLong(-1);
        Thread waiter = new Thread(() -> {
            started.countDown();
            long t0 = System.currentTimeMillis();
            TaskDoneSignals.awaitQuietly(signal, 5000);
            elapsedMs.set(System.currentTimeMillis() - t0);
        });
        waiter.start();
        assertTrue(started.await(2, TimeUnit.SECONDS));
        Thread.sleep(100); // 让等待方先进入 get()

        TaskDoneSignals.notifyDone(sessionId);
        waiter.join(2000);

        assertTrue(signal.isDone(), "通知后信号应完成");
        assertTrue(elapsedMs.get() < 2000, "应被立即唤醒，而不是等满 5 秒兜底周期，实测 " + elapsedMs.get() + "ms");
    }

    /** ② 没有通知时按兜底周期返回（不悬挂、也不提前返回） */
    @Test
    void awaitReturnsAfterTimeoutWhenNoSignal() {
        CompletableFuture<Void> signal = TaskDoneSignals.register(910002L);
        long t0 = System.currentTimeMillis();
        TaskDoneSignals.awaitQuietly(signal, 150);
        long elapsed = System.currentTimeMillis() - t0;
        assertTrue(elapsed >= 120, "至少等满兜底周期（测到 " + elapsed + "ms）");
        assertTrue(elapsed < 2000, "不能悬挂（测到 " + elapsed + "ms）");
        TaskDoneSignals.unregister(910002L, signal);
    }

    /** ③ 同一会话重复登记：旧等待者会被唤醒（避免遗留悬挂的等待方） */
    @Test
    void reRegisterWakesPreviousWaiter() {
        long sessionId = 910003L;
        CompletableFuture<Void> first = TaskDoneSignals.register(sessionId);
        CompletableFuture<Void> second = TaskDoneSignals.register(sessionId);
        assertTrue(first.isDone(), "旧等待者应被唤醒（回查数据库），不能悬挂");
        assertFalse(second.isDone(), "新等待者保持未完成");
        TaskDoneSignals.unregister(sessionId, second);
    }

    /** ④ 注销之后的通知不再影响任何等待者 */
    @Test
    void unregisterDetachesWaiter() {
        long sessionId = 910004L;
        CompletableFuture<Void> signal = TaskDoneSignals.register(sessionId);
        TaskDoneSignals.unregister(sessionId, signal);
        TaskDoneSignals.notifyDone(sessionId);
        assertFalse(signal.isDone(), "已注销的等待者不应被通知");
    }

    /** 批量等待：任一信号完成即唤醒（anyOf 语义） */
    @Test
    void awaitAnyWakesOnFirstSignal() throws Exception {
        long a = 910005L;
        long b = 910006L;
        CompletableFuture<Void> sa = TaskDoneSignals.register(a);
        CompletableFuture<Void> sb = TaskDoneSignals.register(b);

        AtomicLong elapsedMs = new AtomicLong(-1);
        Thread waiter = new Thread(() -> {
            long t0 = System.currentTimeMillis();
            TaskDoneSignals.awaitAny(List.of(sa, sb), 5000);
            elapsedMs.set(System.currentTimeMillis() - t0);
        });
        waiter.start();
        Thread.sleep(100);

        TaskDoneSignals.notifyDone(b);
        waiter.join(2000);

        assertTrue(elapsedMs.get() >= 0, "等待方应已返回");
        assertTrue(elapsedMs.get() < 2000, "任一完成即唤醒，实测 " + elapsedMs.get() + "ms");
        TaskDoneSignals.unregister(a, sa);
    }
}
