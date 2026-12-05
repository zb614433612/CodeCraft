package com.example.agentdeepseek.tool.permission;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

/**
 * DeleteBoundary（两区模型 + 三类禁区）— 自检程序
 *
 * <p>覆盖点：项目内外两区判定、磁盘根/主目录/系统目录三类硬拦、
 * 主目录子目录（桌面）不被误拦、不存在的路径（即将创建）判定一致。
 * 纯逻辑，无需 Spring 上下文。</p>
 *
 * <p>运行方式（mvn test-compile 后）：
 * {@code java -cp target/classes;target/test-classes com.example.agentdeepseek.tool.permission.DeleteBoundaryTest}</p>
 */
public class DeleteBoundaryTest {

    static int passed = 0;
    static int failed = 0;

    public static void main(String[] args) throws Exception {
        // toRealPath：Windows 的临时目录可能是短名（RUNNER~1），先转长名保证前缀比较与生产环境一致
        Path temp = Files.createTempDirectory("delete-boundary-test").toRealPath();
        Path projectRoot = Files.createDirectories(temp.resolve("proj"));
        Path projectSrc = Files.createDirectories(projectRoot.resolve("src"));
        Path home = Files.createDirectories(temp.resolve("home"));
        Path desktop = Files.createDirectories(home.resolve("Desktop"));
        Path sysDir = Files.createDirectories(temp.resolve("sys"));
        Path sysChild = Files.createDirectories(sysDir.resolve("child"));
        Path outside = Files.createDirectories(temp.resolve("outside"));

        List<Path> systemRoots = List.of(sysDir);

        System.out.println("═══════════════════════════════════════════");
        System.out.println("  DeleteBoundary 两区 + 三类禁区 — 自检");
        System.out.println("═══════════════════════════════════════════\n");

        test("T1 项目内已有文件 → INSIDE", () -> {
            Path file = projectSrc.resolve("A.java");
            Files.writeString(file, "class A {}");
            assertZone(DeleteBoundary.classify(file, projectRoot, home, systemRoots), DeleteBoundary.Zone.INSIDE);
        });

        test("T2 项目内不存在的文件（即将创建）→ INSIDE", () -> {
            assertZone(DeleteBoundary.classify(projectSrc.resolve("NewFile.java"), projectRoot, home, systemRoots),
                    DeleteBoundary.Zone.INSIDE);
        });

        test("T3 项目根自身 → INSIDE（由 safetyCheck 再做项目根拦截）", () -> {
            assertZone(DeleteBoundary.classify(projectRoot, projectRoot, home, systemRoots), DeleteBoundary.Zone.INSIDE);
        });

        test("T4 项目外普通目录 → OUTSIDE", () -> {
            assertZone(DeleteBoundary.classify(outside, projectRoot, home, systemRoots), DeleteBoundary.Zone.OUTSIDE);
        });

        test("T5 主目录的子目录（桌面）→ OUTSIDE（不得被主目录规则误拦）", () -> {
            assertZone(DeleteBoundary.classify(desktop, projectRoot, home, systemRoots), DeleteBoundary.Zone.OUTSIDE);
        });

        test("T6 用户主目录本身 → BLOCKED_HOME", () -> {
            assertZone(DeleteBoundary.classify(home, projectRoot, home, systemRoots), DeleteBoundary.Zone.BLOCKED_HOME);
        });

        test("T7 系统目录本身 → BLOCKED_SYSTEM", () -> {
            assertZone(DeleteBoundary.classify(sysDir, projectRoot, home, systemRoots), DeleteBoundary.Zone.BLOCKED_SYSTEM);
        });

        test("T8 系统目录的子目录 → BLOCKED_SYSTEM", () -> {
            assertZone(DeleteBoundary.classify(sysChild, projectRoot, home, systemRoots), DeleteBoundary.Zone.BLOCKED_SYSTEM);
        });

        test("T9 磁盘根目录 → BLOCKED_DISK_ROOT", () -> {
            Path diskRoot = temp.getRoot();
            if (diskRoot == null) {
                System.out.println("     （当前平台无盘符根概念，跳过）");
                return;
            }
            assertZone(DeleteBoundary.classify(diskRoot, projectRoot, home, systemRoots),
                    DeleteBoundary.Zone.BLOCKED_DISK_ROOT);
        });

        test("T10 项目外不存在的路径 → OUTSIDE", () -> {
            assertZone(DeleteBoundary.classify(temp.resolve("not-exists").resolve("x.txt"), projectRoot, home, systemRoots),
                    DeleteBoundary.Zone.OUTSIDE);
        });

        test("T11 isBlocked 语义：两区放行、三类禁区拦截", () -> {
            assertTrue(!DeleteBoundary.Zone.INSIDE.isBlocked(), "INSIDE 不应被拦截");
            assertTrue(!DeleteBoundary.Zone.OUTSIDE.isBlocked(), "OUTSIDE 不应被拦截（由回收站兜底）");
            assertTrue(DeleteBoundary.Zone.BLOCKED_DISK_ROOT.isBlocked(), "磁盘根应被拦截");
            assertTrue(DeleteBoundary.Zone.BLOCKED_HOME.isBlocked(), "主目录应被拦截");
            assertTrue(DeleteBoundary.Zone.BLOCKED_SYSTEM.isBlocked(), "系统目录应被拦截");
        });

        test("T12 项目根为 null（未设置工作目录）时不抛异常", () -> {
            DeleteBoundary.Zone zone = DeleteBoundary.classify(outside, null, home, systemRoots);
            assertZone(zone, DeleteBoundary.Zone.OUTSIDE);
        });

        System.out.println("\n═══════════════════════════════════════════");
        System.out.println("  通过 " + passed + " / " + (passed + failed) + "，失败 " + failed);
        System.out.println("═══════════════════════════════════════════");
        if (failed > 0) {
            System.exit(1);
        }
    }

    // ==================== 迷你断言（与项目现有自检程序风格一致） ====================

    static void test(String name, ThrowingRunnable body) {
        try {
            body.run();
            passed++;
            System.out.println("  ✅ " + name);
        } catch (AssertionError e) {
            failed++;
            System.out.println("  ❌ " + name + " — " + e.getMessage());
        } catch (Exception e) {
            failed++;
            System.out.println("  ❌ " + name + " — 异常: " + e);
        }
    }

    static void assertZone(DeleteBoundary.Zone actual, DeleteBoundary.Zone expected) {
        if (actual != expected) {
            throw new AssertionError("期望 " + expected + "（" + expected.getLabel() + "），实际 " + actual
                    + (actual != null ? "（" + actual.getLabel() + "）" : ""));
        }
    }

    static void assertTrue(boolean condition, String message) {
        if (!condition) {
            throw new AssertionError(message);
        }
    }

    interface ThrowingRunnable {
        void run() throws Exception;
    }
}
