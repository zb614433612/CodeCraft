package com.example.agentdeepseek.agent.service.subagent;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.SynchronousQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

/**
 * 子 Agent 线程池拒绝策略 — 自检程序
 *
 * <p>核心约定：池满时必须**明确拒绝**（AbortPolicy），绝不能让提交任务的线程
 * （主对话的流式线程）亲自执行子 Agent 循环。</p>
 *
 * <p>运行方式（mvn test-compile 后）：
 * {@code java -cp target/classes;target/test-classes com.example.agentdeepseek.service.impl.AgentExecutorPolicyTest}</p>
 */
public class AgentExecutorPolicyTest {

    static int passed = 0;
    static int failed = 0;

    public static void main(String[] args) throws Exception {
        System.out.println("═══════════════════════════════════════════");
        System.out.println("  子 Agent 线程池拒绝策略 — 自检");
        System.out.println("═══════════════════════════════════════════\n");

        test("T1 拒绝策略为 AbortPolicy（不是 CallerRunsPolicy）", () -> {
            ThreadPoolExecutor pool = AgentForkManager.createAgentExecutor();
            try {
                assertTrue(pool.getRejectedExecutionHandler() instanceof ThreadPoolExecutor.AbortPolicy,
                        "实际策略: " + pool.getRejectedExecutionHandler().getClass().getSimpleName());
            } finally {
                pool.shutdownNow();
            }
        });

        test("T2 核心线程数 = 最大线程数 = 20", () -> {
            ThreadPoolExecutor pool = AgentForkManager.createAgentExecutor();
            try {
                assertEquals(20, pool.getCorePoolSize());
                assertEquals(20, pool.getMaximumPoolSize());
            } finally {
                pool.shutdownNow();
            }
        });

        test("T3 队列为 SynchronousQueue（不排队）", () -> {
            ThreadPoolExecutor pool = AgentForkManager.createAgentExecutor();
            try {
                assertTrue(pool.getQueue() instanceof SynchronousQueue,
                        "实际队列: " + pool.getQueue().getClass().getSimpleName());
            } finally {
                pool.shutdownNow();
            }
        });

        test("T4 前 20 个任务可并行启动", () -> {
            ThreadPoolExecutor pool = AgentForkManager.createAgentExecutor();
            CountDownLatch started = new CountDownLatch(20);
            CountDownLatch release = new CountDownLatch(1);
            try {
                for (int i = 0; i < 20; i++) {
                    pool.execute(() -> {
                        started.countDown();
                        try {
                            release.await();
                        } catch (InterruptedException ignored) {
                        }
                    });
                }
                assertTrue(started.await(10, TimeUnit.SECONDS), "20 个任务应全部启动并阻塞");
            } finally {
                release.countDown();
                pool.shutdownNow();
            }
        });

        test("T5 第 21 个任务立即被拒，调用者线程不被征用", () -> {
            ThreadPoolExecutor pool = AgentForkManager.createAgentExecutor();
            CountDownLatch started = new CountDownLatch(20);
            CountDownLatch release = new CountDownLatch(1);
            try {
                for (int i = 0; i < 20; i++) {
                    pool.execute(() -> {
                        started.countDown();
                        try {
                            release.await();
                        } catch (InterruptedException ignored) {
                        }
                    });
                }
                assertTrue(started.await(10, TimeUnit.SECONDS), "20 个任务应全部启动并阻塞");

                long begin = System.currentTimeMillis();
                try {
                    pool.execute(() -> {
                    });
                    throw new AssertionError("第 21 个任务应抛 RejectedExecutionException");
                } catch (RejectedExecutionException expected) {
                    // 预期：AbortPolicy 直接拒绝
                }
                long elapsed = System.currentTimeMillis() - begin;
                assertTrue(elapsed < 1000,
                        "拒绝必须立即返回（实测 " + elapsed + "ms）；若由调用者线程执行会阻塞");
            } finally {
                release.countDown();
                pool.shutdownNow();
            }
        });

        System.out.println("\n═══════════════════════════════════════════");
        System.out.println("  通过 " + passed + " / " + (passed + failed) + "，失败 " + failed);
        System.out.println("═══════════════════════════════════════════");
        if (failed > 0) {
            System.exit(1);
        }
    }

    // ==================== 迷你断言 ====================

    static void assertEquals(int expected, int actual) {
        if (expected != actual) {
            throw new AssertionError("期望 " + expected + "，实际 " + actual);
        }
    }

    static void assertTrue(boolean condition, String message) {
        if (!condition) {
            throw new AssertionError(message);
        }
    }

    static void test(String name, ThrowingRunnable body) {
        try {
            body.run();
            passed++;
            System.out.println("  [OK] " + name);
        } catch (AssertionError e) {
            failed++;
            System.out.println("  [FAIL] " + name + " — " + e.getMessage());
        } catch (Exception e) {
            failed++;
            System.out.println("  [FAIL] " + name + " — 异常: " + e);
        }
    }

    interface ThrowingRunnable {
        void run() throws Exception;
    }
}
