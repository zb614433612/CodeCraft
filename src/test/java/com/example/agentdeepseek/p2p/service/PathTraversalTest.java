package com.example.agentdeepseek.p2p.service;

import java.nio.file.Path;
import java.nio.file.Paths;

/**
 * 文件传输路径穿越防护 — 自检程序
 *
 * <p>覆盖点：设备 ID / 传输 ID 的字符白名单、长度上限、以及「拼出来的路径必须
 * 仍在收件根内」的第二道保险。</p>
 *
 * <p>运行方式（mvn test-compile 后）：
 * {@code java -cp target/classes;target/test-classes com.example.agentdeepseek.p2p.service.PathTraversalTest}</p>
 */
public class PathTraversalTest {

    static int passed = 0;
    static int failed = 0;

    public static void main(String[] args) {
        System.out.println("═══════════════════════════════════════════");
        System.out.println("  文件传输路径穿越防护 — 自检");
        System.out.println("═══════════════════════════════════════════\n");

        // ===== ① 合法的正常值必须放行 =====
        test("T1 64 位 hex 设备 ID 放行", () -> {
            String hex = "a".repeat(64);
            assertEquals(hex, FileTransferManager.sanitizePathSegment(hex));
        });
        test("T2 UUID 传输 ID 放行", () -> {
            String uuid = "550e8400-e29b-41d4-a716-446655440000";
            assertEquals(uuid, FileTransferManager.sanitizePathSegment(uuid));
        });
        test("T3 下划线/点/连字符放行", () -> {
            assertEquals("a_b-c.d1", FileTransferManager.sanitizePathSegment("a_b-c.d1"));
        });
        test("T4 前后空白被 trim", () -> {
            assertEquals("abc", FileTransferManager.sanitizePathSegment("  abc  "));
        });

        // ===== ② 路径穿越与非法字符必须拒绝 =====
        test("T5 上一级目录 .. 拒绝", () -> assertNull(FileTransferManager.sanitizePathSegment("..")));
        test("T6 ../.. 拒绝", () -> assertNull(FileTransferManager.sanitizePathSegment("../..")));
        test("T7 ..\\..\\Windows 拒绝（反斜杠）", () -> assertNull(FileTransferManager.sanitizePathSegment("..\\..\\Windows")));
        test("T8 a/b 拒绝（正斜杠）", () -> assertNull(FileTransferManager.sanitizePathSegment("a/b")));
        test("T9 C:\\Windows 拒绝（盘符与冒号）", () -> assertNull(FileTransferManager.sanitizePathSegment("C:\\Windows")));
        test("T10 隐藏项 .ssh 拒绝（点开头）", () -> assertNull(FileTransferManager.sanitizePathSegment(".ssh")));
        test("T11 内嵌连续点 a..b 拒绝", () -> assertNull(FileTransferManager.sanitizePathSegment("a..b")));
        test("T12 超长（65 字符）拒绝", () -> assertNull(FileTransferManager.sanitizePathSegment("a".repeat(65))));
        test("T13 空值与 null 拒绝", () -> {
            assertNull(FileTransferManager.sanitizePathSegment(""));
            assertNull(FileTransferManager.sanitizePathSegment(null));
        });
        test("T14 控制字符拒绝", () -> assertNull(FileTransferManager.sanitizePathSegment("abc\nxyz")));

        // ===== ③ 第二道保险：拼接后必须仍在收件根内 =====
        test("T15 合法值拼接后位于收件根内", () -> {
            Path root = Paths.get("data/p2p/received").toAbsolutePath().normalize();
            Path peerDir = root.resolve("a".repeat(64)).normalize();
            assertTrue(peerDir.startsWith(root), "合法设备目录必须在收件根内");
        });
        test("T16 即使白名单被绕过的穿越串也无法通过拼接校验", () -> {
            Path root = Paths.get("data/p2p/received").toAbsolutePath().normalize();
            Path evil = root.resolve("../../../../Windows/System32").normalize();
            assertTrue(!evil.startsWith(root), "穿越串归一化后必须落在收件根之外（由第二道校验拦截）");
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

    static void assertNull(String actual) {
        if (actual != null) {
            throw new AssertionError("期望被拒绝（null），实际返回 [" + actual + "]");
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
