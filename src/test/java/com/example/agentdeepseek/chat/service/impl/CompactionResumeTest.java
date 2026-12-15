package com.example.agentdeepseek.chat.service.impl;

/**
 * 压缩断点续跑与失败分类 — 自检程序
 *
 * <p>覆盖 2026-12-05 三个改动的纯逻辑部分：</p>
 * <ol>
 *   <li><b>断点有效性</b>：水位线/旧摘要/时间三条校验，任何一条不满足都必须丢弃进度
 *       —— 把过期摘要续到新历史上，比「重做」危险得多；</li>
 *   <li><b>失败分类</b>：超时/认证/余额/限流/服务端/其他，用于面板展示可读原因；</li>
 *   <li><b>可重试判定</b>：认证与余额不可重试（重试也没用），其余可重试。</li>
 * </ol>
 *
 * <p>运行方式（mvn test-compile 后）：
 * {@code java -cp target/classes;target/test-classes com.example.agentdeepseek.service.impl.CompactionResumeTest}</p>
 */
public class CompactionResumeTest {

    static int passed = 0;
    static int failed = 0;

    /** 与 CompactionService.PROGRESS_TTL_MILLIS 一致（30 分钟） */
    static final long THIRTY_MIN = 30 * 60 * 1000L;

    public static void main(String[] args) {
        System.out.println("═══════════════════════════════════════════");
        System.out.println("  压缩断点续跑与失败分类 — 自检");
        System.out.println("═══════════════════════════════════════════\n");

        long now = 1_800_000_000_000L;

        // ===== 断点有效性 =====
        test("T1 水位线、旧摘要、时间都一致 → 进度有效", () -> {
            assertTrue(CompactionService.isProgressValid(100L, "旧摘要", now - 60_000L,
                    100L, "旧摘要", now), "应判定有效");
        });
        test("T2 水位线被别的压缩推进 → 进度失效", () -> {
            assertTrue(!CompactionService.isProgressValid(100L, "旧摘要", now - 60_000L,
                    200L, "旧摘要", now), "水位线变化必须丢弃进度");
        });
        test("T3 旧摘要内容变了 → 进度失效", () -> {
            assertTrue(!CompactionService.isProgressValid(100L, "旧摘要", now - 60_000L,
                    100L, "被改写的摘要", now), "摘要变化必须丢弃进度");
        });
        test("T4 超过 30 分钟 → 进度失效", () -> {
            assertTrue(!CompactionService.isProgressValid(100L, "旧摘要", now - THIRTY_MIN - 1,
                    100L, "旧摘要", now), "超时必须丢弃进度");
        });
        test("T5 刚好 30 分钟 → 仍有效（边界含等号）", () -> {
            assertTrue(CompactionService.isProgressValid(100L, "旧摘要", now - THIRTY_MIN,
                    100L, "旧摘要", now), "恰好 30 分钟应仍有效");
        });
        test("T6 首次压缩（无旧摘要，两边都为 null）→ 有效", () -> {
            assertTrue(CompactionService.isProgressValid(0L, null, now - 1_000L,
                    0L, null, now), "null 摘要相等应视为一致");
        });

        // ===== 失败分类 =====
        test("T7 超时类异常 → 分类「超时」且可重试", () -> {
            Exception e = new RuntimeException("Read timed out after 45000ms");
            assertEquals("超时", CompactionService.classifyFailure(e));
            assertTrue(CompactionService.isRetryableFailure(e), "超时应可重试");
        });
        test("T8 401 认证失败 → 分类「认证失败」且不可重试", () -> {
            Exception e = new RuntimeException("401 Unauthorized");
            assertEquals("认证失败", CompactionService.classifyFailure(e));
            assertTrue(!CompactionService.isRetryableFailure(e), "认证失败重试无意义");
        });
        test("T9 402 余额不足 → 分类「余额不足」且不可重试", () -> {
            Exception e = new RuntimeException("402 Insufficient Balance");
            assertEquals("余额不足", CompactionService.classifyFailure(e));
            assertTrue(!CompactionService.isRetryableFailure(e), "余额不足重试无意义");
        });
        test("T10 429 限流 → 分类「请求限流」且可重试", () -> {
            Exception e = new RuntimeException("429 Too Many Requests");
            assertEquals("请求限流", CompactionService.classifyFailure(e));
            assertTrue(CompactionService.isRetryableFailure(e), "限流应可重试");
        });
        test("T11 503 服务端错误 → 分类「服务端错误」且可重试", () -> {
            Exception e = new RuntimeException("503 Service Unavailable");
            assertEquals("服务端错误", CompactionService.classifyFailure(e));
            assertTrue(CompactionService.isRetryableFailure(e), "5xx 应可重试");
        });
        test("T12 普通网络异常 → 分类「网络或协议异常」且可重试", () -> {
            Exception e = new RuntimeException("Connection reset");
            assertEquals("网络或协议异常", CompactionService.classifyFailure(e));
            assertTrue(CompactionService.isRetryableFailure(e), "网络抖动应可重试");
        });
        test("T13 null message 不抛异常", () -> {
            Exception e = new RuntimeException((String) null);
            assertEquals("网络或协议异常", CompactionService.classifyFailure(e));
            assertTrue(CompactionService.isRetryableFailure(e), "无法判断时按可重试处理");
        });

        System.out.println("\n═══════════════════════════════════════════");
        System.out.println("  通过 " + passed + " / " + (passed + failed) + "，失败 " + failed);
        System.out.println("═══════════════════════════════════════════");
        if (failed > 0) {
            System.exit(1);
        }
    }

    // ==================== 迷你断言 ====================

    static void assertEquals(String expected, String actual) {
        if (!expected.equals(actual)) {
            throw new AssertionError("期望 [" + expected + "]，实际 [" + actual + "]");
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
