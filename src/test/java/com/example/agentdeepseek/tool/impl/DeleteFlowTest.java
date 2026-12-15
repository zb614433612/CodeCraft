package com.example.agentdeepseek.tool.impl;

import com.example.agentdeepseek.config.DeleteFileConfig;
import com.example.agentdeepseek.workspace.support.TrashService;
import com.example.agentdeepseek.tool.postedit.Diagnostic;
import com.example.agentdeepseek.tool.postedit.Formatter;
import com.example.agentdeepseek.util.ProjectRootContext;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.support.DefaultListableBeanFactory;

import java.nio.file.Files;
import java.nio.file.Path;

/**
 * file_writer delete 两区模型 — 端到端自检程序
 *
 * <p>用真实 FileWriterTool 跑删除流程，覆盖：项目内文件/目录删除、项目外进回收站
 * （或明确拒绝）、磁盘根/主目录/受保护目录硬拦、大目录确认后继续。</p>
 *
 * <p>所有测试目标都在临时目录内自建，磁盘根与主目录只做「拒绝」断言，不会真正删除。</p>
 *
 * <p>运行方式（mvn test-compile + dependency:build-classpath 后）：
 * {@code java -cp "target/classes;target/test-classes;<依赖cp>" com.example.agentdeepseek.tool.impl.DeleteFlowTest}</p>
 */
public class DeleteFlowTest {

    static int passed = 0;
    static int failed = 0;
    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static FileWriterTool tool;

    public static void main(String[] args) throws Exception {
        Path temp = Files.createTempDirectory("delete-flow-test").toRealPath();
        Path projectRoot = Files.createDirectories(temp.resolve("proj"));
        Path srcDir = Files.createDirectories(projectRoot.resolve("src"));
        Path outsideDir = Files.createDirectories(temp.resolve("outside"));
        ProjectRootContext.set(projectRoot.toString());

        DeleteFileConfig config = new DeleteFileConfig();
        config.setDeleteWarningThreshold(20);

        DefaultListableBeanFactory beanFactory = new DefaultListableBeanFactory();
        ObjectProvider<Formatter> formatterProvider = beanFactory.getBeanProvider(Formatter.class);
        ObjectProvider<Diagnostic> diagnosticProvider = beanFactory.getBeanProvider(Diagnostic.class);

        tool = new FileWriterTool(
                MAPPER,
                formatterProvider,
                diagnosticProvider,
                null,              // PostEditPipeline：delete 路径不使用
                config,
                new TrashService(),
                null               // ProjectContextProvider：delete 路径不使用
        );

        System.out.println("═══════════════════════════════════════════");
        System.out.println("  file_writer delete 两区模型 — 端到端自检");
        System.out.println("  项目根：" + projectRoot);
        System.out.println("═══════════════════════════════════════════\n");

        test("T1 项目内文件 → 直接删除", () -> {
            Path f = srcDir.resolve("A.java");
            Files.writeString(f, "class A {}");
            String r = del(f.toString());
            assertTrue(r.contains("文件已删除"), "应删除成功，实际：" + r);
            assertTrue(!Files.exists(f), "文件应已不存在");
        });

        test("T2 项目内目录 → 直接删除", () -> {
            Path d = Files.createDirectories(srcDir.resolve("tmpdir"));
            Files.writeString(d.resolve("x.txt"), "x");
            String r = del(d.toString());
            assertTrue(r.contains("目录已删除"), "应删除目录，实际：" + r);
            assertTrue(!Files.exists(d), "目录应已不存在");
        });

        test("T3 项目外文件 → 回收站，或明确拒绝（绝不永久删除）", () -> {
            Path f = outsideDir.resolve("codecraft-delete-flow-test.txt");
            Files.writeString(f, "data");
            String r = del(f.toString());
            boolean moved = r.contains("已移入系统回收站");
            boolean refused = r.contains("无法删除") || r.contains("删除失败") || r.contains("安全限制");
            assertTrue(moved || refused, "必须进回收站或明确拒绝，实际：" + r);
            if (moved) {
                assertTrue(!Files.exists(f), "移入回收站后不应存在");
                System.out.println("     → 本机回收站可用，文件已进回收站");
            } else {
                assertTrue(Files.exists(f), "拒绝删除时文件必须保持原样");
                System.out.println("     → 本机回收站不可用，已按设计拒绝（文件保留）");
            }
        });

        test("T4 磁盘根目录 → 硬拦", () -> {
            Path diskRoot = temp.getRoot();
            if (diskRoot == null) {
                System.out.println("     （当前平台无盘符根概念，跳过）");
                return;
            }
            String r = del(diskRoot.toString());
            assertTrue(r.contains("安全限制"), "应拒绝，实际：" + r);
            assertTrue(Files.exists(diskRoot), "磁盘根必须仍然存在");
        });

        test("T5 用户主目录本身 → 硬拦", () -> {
            Path home = Path.of(System.getProperty("user.home"));
            String r = del(home.toString());
            assertTrue(r.contains("安全限制"), "应拒绝，实际：" + r);
            assertTrue(Files.exists(home), "主目录必须仍然存在");
        });

        test("T6 项目内受保护目录（.git）→ 硬拦", () -> {
            Path git = Files.createDirectories(projectRoot.resolve(".git"));
            String r = del(git.toString());
            assertTrue(r.contains("受保护目录"), "应拒绝，实际：" + r);
            assertTrue(Files.exists(git), ".git 必须仍然存在");
        });

        test("T7 大目录超阈值 → 先确认，confirm=true 后继续", () -> {
            Path big = Files.createDirectories(srcDir.resolve("big"));
            for (int i = 0; i < 25; i++) {
                Files.writeString(big.resolve("f" + i + ".txt"), "x");
            }
            String r1 = del(big.toString());
            assertTrue(r1.contains("删除确认"), "应返回确认提示，实际：" + r1);
            assertTrue(Files.exists(big), "未确认时不应删除");

            String r2 = del(big.toString(), true);
            assertTrue(r2.contains("目录已删除"), "确认后应删除，实际：" + r2);
            assertTrue(!Files.exists(big), "确认后目录应已删除");
        });

        System.out.println("\n═══════════════════════════════════════════");
        System.out.println("  通过 " + passed + " / " + (passed + failed) + "，失败 " + failed);
        System.out.println("═══════════════════════════════════════════");
        if (failed > 0) {
            System.exit(1);
        }
    }

    // ==================== 辅助 ====================

    static String del(String path) {
        return del(path, false);
    }

    static String del(String path, boolean confirm) {
        ObjectNode args = MAPPER.createObjectNode();
        args.put("action", "delete");
        args.put("path", path);
        if (confirm) {
            args.put("confirm", true);
        }
        return tool.execute(args);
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

    static void assertTrue(boolean condition, String message) {
        if (!condition) {
            throw new AssertionError(message);
        }
    }

    interface ThrowingRunnable {
        void run() throws Exception;
    }
}
