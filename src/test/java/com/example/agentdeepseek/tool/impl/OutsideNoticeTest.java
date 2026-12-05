package com.example.agentdeepseek.tool.impl;

import java.nio.file.Path;

/**
 * FileWriterTool「项目外操作」标注 — 自检程序
 *
 * <p>覆盖点：项目内不标注、项目外标注并保留原结果、项目根缺失时不标注、
 * 含 {@code ..} 的路径按规范化后判定（不会把项目内文件误标成项目外）。</p>
 *
 * <p>运行方式（mvn test-compile 后）：
 * {@code java -cp target/classes;target/test-classes com.example.agentdeepseek.tool.impl.OutsideNoticeTest}</p>
 */
public class OutsideNoticeTest {

    static int passed = 0;
    static int failed = 0;

    private static final String RESULT = "✅ 写入成功：/some/file.txt\n大小：1 KB";

    public static void main(String[] args) {
        Path root = Path.of("C:/work/proj");
        Path inside = Path.of("C:/work/proj/src/A.java");
        Path outside = Path.of("C:/Users/me/Desktop/a.txt");

        System.out.println("═══════════════════════════════════════════");
        System.out.println("  file_writer 项目外标注 — 自检");
        System.out.println("═══════════════════════════════════════════\n");

        test("T1 项目内文件不标注", () -> {
            String out = FileWriterTool.appendOutsideNotice(RESULT, inside, root);
            assertEquals(RESULT, out);
        });

        test("T2 项目外文件加标注", () -> {
            String out = FileWriterTool.appendOutsideNotice(RESULT, outside, root);
            assertTrue(out.startsWith(RESULT), "原结果必须完整保留");
            assertTrue(out.contains("⚠️ 项目外操作"), "应包含标注");
            assertTrue(out.contains("a.txt"), "应包含目标路径");
        });

        test("T3 项目根缺失时不标注（不影响主结果）", () -> {
            String out = FileWriterTool.appendOutsideNotice(RESULT, outside, null);
            assertEquals(RESULT, out);
        });

        test("T4 含 .. 的项目内路径判定为项目内", () -> {
            Path messy = Path.of("C:/work/proj/sub/../src/A.java");
            String out = FileWriterTool.appendOutsideNotice(RESULT, messy, root);
            assertEquals(RESULT, out);
        });

        test("T5 项目外目录下的新文件加标注", () -> {
            Path newFile = Path.of("D:/other-project/new.txt");
            String out = FileWriterTool.appendOutsideNotice(RESULT, newFile, root);
            assertTrue(out.contains("⚠️ 项目外操作"), "应包含标注");
        });

        test("T6 标注不覆盖原结果内容", () -> {
            String out = FileWriterTool.appendOutsideNotice(RESULT, outside, root);
            assertTrue(out.contains("✅ 写入成功"), "原成功信息必须保留");
            assertTrue(out.indexOf("✅") < out.indexOf("⚠️"), "原结果应在标注之前");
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
