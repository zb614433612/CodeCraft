package com.example.agentdeepseek.util;

import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;

/**
 * 会话任务终态唤醒信号（2026-12-17）。
 *
 * <p><b>用途</b>：给「等待某个会话的任务跑完」的调用方（agent_invoke 的 wait / invoke(await=true)）
 * 提供<b>事件驱动</b>的唤醒，替代「每秒查一次数据库 + Thread.sleep」的轮询 ——
 * 任务一进终态（完成 / 失败 / 取消）立刻唤醒等待方，不再白白多等一个轮询周期。</p>
 *
 * <p><b>为什么放 util</b>：通知点在 chat 域（后台任务 complete / error / cancel 三条出口），
 * 等待点在 agent 域；按模块边界约定，跨域只能调对方 service 接口，不能引对方 support 类，
 * 而 util 是两域都可用的公共包（与 ToolContext / TaskContextRegistry 同级）。
 * 它不持久化、重启即空 —— 等待方本来就带数据库兜底轮询，丢了通知最多多等一个兜底周期。</p>
 *
 * <p><b>使用约定</b>：先查库，没到终态再 {@link #awaitAny} / {@link #awaitQuietly}；
 * 被唤醒后 future 已完成，需要重新 {@link #register} 一个再继续等（否则下一轮立即返回造成空转）。</p>
 */
public final class TaskDoneSignals {

    /** 会话 id → 当前等待者的信号 */
    private static final ConcurrentHashMap<Long, CompletableFuture<Void>> WAITERS = new ConcurrentHashMap<>();

    private TaskDoneSignals() {
    }

    /**
     * 登记等待：返回的 future 会在该会话任务进入终态（完成/失败/取消）时完成。
     *
     * <p>同一会话已有旧等待者时，先把旧的完成掉（对方会立刻回查数据库，不会悬挂）。</p>
     */
    public static CompletableFuture<Void> register(Long conversationId) {
        if (conversationId == null) {
            return new CompletableFuture<>();   // 无会话 id：只走兜底超时，不参与通知
        }
        CompletableFuture<Void> fresh = new CompletableFuture<>();
        CompletableFuture<Void> prev = WAITERS.put(conversationId, fresh);
        if (prev != null && !prev.isDone()) {
            prev.complete(null);
        }
        return fresh;
    }

    /** 注销（等待方收尾时调用，防 map 泄漏） */
    public static void unregister(Long conversationId, CompletableFuture<Void> future) {
        if (conversationId == null || future == null) {
            return;
        }
        WAITERS.remove(conversationId, future);
    }

    /** 通知：该会话的任务已进入终态 */
    public static void notifyDone(Long conversationId) {
        if (conversationId == null) {
            return;
        }
        CompletableFuture<Void> waiter = WAITERS.remove(conversationId);
        if (waiter != null && !waiter.isDone()) {
            waiter.complete(null);
        }
    }

    /**
     * 等一个信号，最多 {@code ms} 毫秒。
     *
     * <p>被唤醒立即返回；超时也正常返回（由调用方查库兜底）。</p>
     */
    public static void awaitQuietly(CompletableFuture<Void> signal, long ms) {
        long waitMs = Math.max(1L, ms);
        if (signal == null) {
            sleepQuietly(waitMs);
            return;
        }
        try {
            signal.get(waitMs, TimeUnit.MILLISECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } catch (Exception ignored) {
            // TimeoutException（兜底周期到点）/ ExecutionException（不会发生，只 complete(null)）
        }
    }

    /**
     * 等一组信号里的任意一个，最多 {@code ms} 毫秒（批量等待用：任一委托完成即唤醒）。
     */
    public static void awaitAny(List<CompletableFuture<Void>> signals, long ms) {
        long waitMs = Math.max(1L, ms);
        if (signals == null || signals.isEmpty()) {
            sleepQuietly(waitMs);
            return;
        }
        try {
            CompletableFuture.anyOf(signals.toArray(new CompletableFuture[0]))
                    .get(waitMs, TimeUnit.MILLISECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } catch (Exception ignored) {
            // TimeoutException / ExecutionException：兜底周期到点，由调用方查库
        }
    }

    private static void sleepQuietly(long ms) {
        try {
            Thread.sleep(ms);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
