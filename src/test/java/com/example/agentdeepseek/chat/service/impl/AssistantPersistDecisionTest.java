package com.example.agentdeepseek.chat.service.impl;

import reactor.core.publisher.SignalType;

/**
 * 助手回复落库决策 — 自检程序
 *
 * <p>核心约定：**用户看到的与落库的必须一致**。正常完成、取消、异常三种终止都要有明确结论：
 * 取消/异常时已生成内容要保存并标注，空内容不保存（避免空气泡）。</p>
 *
 * <p>运行方式（mvn test-compile 后）：
 * {@code java -cp target/classes;target/test-classes com.example.agentdeepseek.service.impl.AssistantPersistDecisionTest}</p>
 */
public class AssistantPersistDecisionTest {

    static int passed = 0;
    static int failed = 0;

    public static void main(String[] args) {
        System.out.println("═══════════════════════════════════════════");
        System.out.println("  助手回复落库决策 — 自检");
        System.out.println("═══════════════════════════════════════════\n");

        // ===== 正常完成 =====
        test("T1 正常完成 + 有内容 → 原样保存", () -> {
            String out = DeepSeekServiceImpl.decidePersistContent("完整回答", SignalType.ON_COMPLETE, false);
            assertEquals("完整回答", out);
        });
        test("T2 正常完成 + 空内容 → 用提示文案占位", () -> {
            String out = DeepSeekServiceImpl.decidePersistContent("", SignalType.ON_COMPLETE, false);
            assertTrue(out != null && out.contains("未产出正文"), "实际: " + out);
        });
        test("T3 正常完成 + 只有空白 → 视为空，用提示文案占位", () -> {
            String out = DeepSeekServiceImpl.decidePersistContent("   \n\t ", SignalType.ON_COMPLETE, false);
            assertTrue(out != null && out.contains("未产出正文"), "实际: " + out);
        });
        test("T4 正常完成 + 有内容 → 不得追加任何中断标记", () -> {
            String out = DeepSeekServiceImpl.decidePersistContent("完整回答", SignalType.ON_COMPLETE, false);
            assertTrue(!out.contains("已中断") && !out.contains("生成中断"), "实际: " + out);
        });

        // ===== 用户取消（本次修复的核心） =====
        test("T5 用户取消 + 有内容 → 保存并标注「已中断」", () -> {
            String out = DeepSeekServiceImpl.decidePersistContent("说到一半", SignalType.CANCEL, false);
            assertTrue(out != null, "取消时已生成内容必须保存");
            assertTrue(out.startsWith("说到一半"), "原内容必须保留，实际: " + out);
            assertTrue(out.contains("（已中断）"), "应包含中断标注，实际: " + out);
        });
        test("T6 用户取消 + 空内容 → 不保存（用户什么都没看到）", () -> {
            String out = DeepSeekServiceImpl.decidePersistContent("", SignalType.CANCEL, false);
            assertTrue(out == null, "取消且无内容不应保存空气泡，实际: " + out);
        });

        // ===== 异常 =====
        test("T7 异常 + 有内容 → 保存并标注「生成中断」", () -> {
            String out = DeepSeekServiceImpl.decidePersistContent("说到一半", SignalType.ON_ERROR, false);
            assertTrue(out != null && out.contains("（生成中断）"), "实际: " + out);
        });
        test("T8 异常 + 空内容 → 不保存（错误事件另行告知）", () -> {
            String out = DeepSeekServiceImpl.decidePersistContent("", SignalType.ON_ERROR, false);
            assertTrue(out == null, "实际: " + out);
        });
        test("T9 发生过错误但错误被转成正常完成 + 有内容 → 标注「生成中断」", () -> {
            String out = DeepSeekServiceImpl.decidePersistContent("说到一半", SignalType.ON_COMPLETE, true);
            assertTrue(out != null && out.contains("（生成中断）"), "实际: " + out);
        });
        test("T10 发生过错误但错误被转成正常完成 + 空内容 → 不保存占位", () -> {
            String out = DeepSeekServiceImpl.decidePersistContent("", SignalType.ON_COMPLETE, true);
            assertTrue(out == null, "出错时不应保存「未产出正文」占位，实际: " + out);
        });

        // ===== 边界 =====
        test("T11 null 内容按空处理", () -> {
            String out = DeepSeekServiceImpl.decidePersistContent(null, SignalType.CANCEL, false);
            assertTrue(out == null, "实际: " + out);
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
