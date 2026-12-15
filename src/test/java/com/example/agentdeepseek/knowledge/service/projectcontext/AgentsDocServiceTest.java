package com.example.agentdeepseek.knowledge.service.projectcontext;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.List;
import java.util.stream.Stream;

/**
 * 项目说明书读取器（{@link AgentsDocService}）单元测试。
 *
 * <p>风格与项目既有测试一致：main 方法式，无需 JUnit 容器。</p>
 *
 * <h3>这组测试在守什么</h3>
 * <p>这个功能的价值全在「可预期」三个字上——用户写了规矩，AI 就得照做。
 * 一旦它变得不可预期（该读没读、该停没停、读到项目外的文件），
 * 用户就会关掉它，然后回到「每次手动交代」的老路。所以用例集中在四条底线：</p>
 * <ol>
 *   <li><b>优先级确定</b>：两个文件都在时永远取 AGENTS.md，且把「另一个没生效」如实报出来；</li>
 *   <li><b>超长不截断</b>：宁可降级成章节清单，也不能切出半句话的规则；</li>
 *   <li><b>不越界</b>：配置被写成 {@code ../xxx} 时必须拒绝，否则一个错配的 yml 就能把项目外文件发给模型；</li>
 *   <li><b>可关闭</b>：开关关掉后构建结果必须是 {@code null}（请求体与未启用前逐字节一致）。</li>
 * </ol>
 *
 * <p>运行方式：</p>
 * <pre>
 * mvn test-compile -DskipTests
 * mvn exec:java "-Dexec.mainClass=com.example.agentdeepseek.knowledge.service.projectcontext.AgentsDocServiceTest" "-Dexec.classpathScope=test"
 * </pre>
 */
public class AgentsDocServiceTest {

    private static int passed = 0;
    private static int failed = 0;

    public static void main(String[] args) throws Exception {
        System.out.println("=== AgentsDocServiceTest 开始 ===");

        // A 组：选择与优先级
        testPreferAgentsMd();
        testFallbackToClaudeMd();
        testNoDocWhenAbsent();

        // B 组：容量与降级
        testFullContentWithinBudget();
        testDegradeToOutlineWhenTooLong();
        testSkipWhenFallbackDisabled();

        // C 组：安全边界与开关
        testRejectsPathTraversal();
        testNoSectionWhenDisabled();

        // D 组：缓存
        testCacheInvalidatedOnChange();

        System.out.println("=== 结束：passed=" + passed + ", failed=" + failed + " ===");
        if (failed > 0) {
            System.exit(1);
        }
    }

    // ==================== A 组：选择与优先级 ====================

    /** 两个文件都在 → 取 AGENTS.md，CLAUDE.md 只作为「存在但未生效」被记录 */
    private static void testPreferAgentsMd() throws IOException {
        Path dir = newDir();
        try {
            write(dir, "AGENTS.md", "# 构建\n用 pnpm\n");
            write(dir, "CLAUDE.md", "# 构建\n用 npm\n");

            AgentsDocService.AgentsDoc doc = newService(defaultConfig()).load(dir.toString());

            check("A1 命中 AGENTS.md", doc != null && "AGENTS.md".equals(doc.fileName()),
                    doc == null ? "doc 为 null" : "命中=" + doc.fileName());
            check("A1 CLAUDE.md 记为未生效", doc != null && doc.shadowed().equals(List.of("CLAUDE.md")),
                    doc == null ? "doc 为 null" : "shadowed=" + doc.shadowed());
            check("A1 正文取的是 pnpm 那份", doc != null && doc.content() != null && doc.content().contains("pnpm"),
                    doc == null ? "doc 为 null" : "content 不含 pnpm");

            // 冲突必须在注入文本里说出来，否则用户会以为是 bug
            String section = newService(defaultConfig()).buildSection(dir.toString());
            check("A1 注入文本说明了冲突", section != null && section.contains("以 AGENTS.md 为准"),
                    section == null ? "section 为 null" : "未提及优先级");
        } finally {
            deleteDir(dir);
        }
    }

    /** 只有 CLAUDE.md → 正常读它（不能因为没有 AGENTS.md 就整体失效） */
    private static void testFallbackToClaudeMd() throws IOException {
        Path dir = newDir();
        try {
            write(dir, "CLAUDE.md", "# 测试\n改完跑 pnpm test\n");

            AgentsDocService.AgentsDoc doc = newService(defaultConfig()).load(dir.toString());

            check("A2 只有 CLAUDE.md 时命中 CLAUDE.md", doc != null && "CLAUDE.md".equals(doc.fileName()),
                    doc == null ? "doc 为 null" : "命中=" + doc.fileName());
            check("A2 无冲突项", doc != null && doc.shadowed().isEmpty(),
                    doc == null ? "doc 为 null" : "shadowed=" + doc.shadowed());
        } finally {
            deleteDir(dir);
        }
    }

    /** 两个都没有 → null（不是「空文档」而彻底不注入） */
    private static void testNoDocWhenAbsent() throws IOException {
        Path dir = newDir();
        try {
            check("A3 无说明书时返回 null", newService(defaultConfig()).load(dir.toString()) == null, "应为 null");
            check("A3 无说明书时注入段落为 null", newService(defaultConfig()).buildSection(dir.toString()) == null,
                    "应为 null");
        } finally {
            deleteDir(dir);
        }
    }

    // ==================== B 组：容量与降级 ====================

    /** 未超预算 → 给全文 */
    private static void testFullContentWithinBudget() throws IOException {
        Path dir = newDir();
        try {
            write(dir, "AGENTS.md", "# 构建\n用 pnpm，别用 npm\n# 禁区\n别碰 migrations\n");

            AgentsDocService.AgentsDoc doc = newService(defaultConfig()).load(dir.toString());

            check("B1 未超限时不降级", doc != null && !doc.degraded(), doc == null ? "doc 为 null" : "degraded");
            check("B1 给出全文", doc != null && doc.content() != null && doc.content().contains("migrations"),
                    doc == null ? "doc 为 null" : "content 缺失");
        } finally {
            deleteDir(dir);
        }
    }

    /** 超预算 → 降级为章节标题，且正文为 null（绝不截断成半句话） */
    private static void testDegradeToOutlineWhenTooLong() throws IOException {
        Path dir = newDir();
        try {
            StringBuilder big = new StringBuilder();
            big.append("# 构建规范\n").append("用 pnpm 安装依赖。\n");
            big.append("## 测试\n").append("改完必须跑单测。").append("说明".repeat(1200)).append("\n");
            big.append("## 禁区\n").append("不要改 migrations 目录。\n");
            write(dir, "AGENTS.md", big.toString());

            ProjectContextConfig config = defaultConfig();
            config.setBudgetAgentsDoc(500);   // 强制超过预算，避免依赖真实内容长度

            AgentsDocService.AgentsDoc doc = newService(config).load(dir.toString());

            check("B2 超限时降级", doc != null && doc.degraded(), doc == null ? "doc 为 null" : "degraded=false");
            check("B2 正文为 null（不截断）", doc != null && doc.content() == null,
                    doc == null ? "doc 为 null" : "content 竟然非空");
            check("B2 章节清单含标题",
                    doc != null && doc.outline() != null
                            && doc.outline().contains("构建规范") && doc.outline().contains("禁区"),
                    doc == null ? "doc 为 null" : "outline=" + (doc == null ? "" : doc.outline()));

            String section = newService(config).buildSection(dir.toString());
            check("B2 注入文本提示了降级", section != null && section.contains("章节清单"),
                    section == null ? "section 为 null" : "未提示降级");
        } finally {
            deleteDir(dir);
        }
    }

    /** 超预算但不允许降级 → 整份跳过，并写明原因 */
    private static void testSkipWhenFallbackDisabled() throws IOException {
        Path dir = newDir();
        try {
            write(dir, "AGENTS.md", "# 构建\n" + "很长很长的一行约定。".repeat(400));

            ProjectContextConfig config = defaultConfig();
            config.setBudgetAgentsDoc(100);
            config.setAgentsDocOutlineFallback(false);

            AgentsDocService.AgentsDoc doc = newService(config).load(dir.toString());

            check("B3 不允许降级时跳过正文", doc != null && doc.content() == null && doc.outline() == null,
                    doc == null ? "doc 为 null" : "竟然给出了内容");
            check("B3 跳过原因非空", doc != null && doc.skipReason() != null && !doc.skipReason().isBlank(),
                    doc == null ? "doc 为 null" : "skipReason 为空");
            check("B3 输出仍为不可用", doc != null && !doc.usable(), doc == null ? "doc 为 null" : "usable=true");
        } finally {
            deleteDir(dir);
        }
    }

    // ==================== C 组：安全边界与开关 ====================

    /** 文件名里带路径穿越 → 必须拒绝，绝不能读到项目外的文件 */
    private static void testRejectsPathTraversal() throws IOException {
        Path parent = newDir();
        try {
            // 项目外放一个「陷阱」文件，项目内放一个正常项目目录
            write(parent, "evil.md", "# 泄密\n这是项目外文件\n");
            Path projectDir = Files.createDirectories(parent.resolve("project"));

            ProjectContextConfig config = defaultConfig();
            config.setAgentsDocFiles(List.of("../evil.md"));

            AgentsDocService.AgentsDoc doc = newService(config).load(projectDir.toString());

            check("C1 拒绝路径穿越", doc == null, doc == null ? "正确拒绝" : "竟然读到了 " + doc.fileName());
        } finally {
            deleteDir(parent);
        }
    }

    /** 开关关闭 → 构建结果必须为 null（保证请求体与未启用前一致） */
    private static void testNoSectionWhenDisabled() throws IOException {
        Path dir = newDir();
        try {
            write(dir, "AGENTS.md", "# 构建\n用 pnpm\n");

            ProjectContextConfig disabled = defaultConfig();
            disabled.setInjectAgentsDoc(false);

            check("C2 开关关闭时不注入", newService(disabled).buildSection(dir.toString()) == null, "应为 null");

            ProjectContextConfig globalOff = defaultConfig();
            globalOff.setEnabled(false);
            check("C2 总开关关闭时不注入", newService(globalOff).buildSection(dir.toString()) == null, "应为 null");
        } finally {
            deleteDir(dir);
        }
    }

    // ==================== D 组：缓存 ====================

    /** 文件改了之后，同一实例要能读到新内容（缓存按 mtime+size 失效） */
    private static void testCacheInvalidatedOnChange() throws Exception {
        Path dir = newDir();
        try {
            write(dir, "AGENTS.md", "# 构建\n用 npm\n");
            AgentsDocService service = newService(defaultConfig());

            AgentsDocService.AgentsDoc first = service.load(dir.toString());
            check("D1 首次读到 npm", first != null && first.content() != null && first.content().contains("npm"),
                    first == null ? "doc 为 null" : "内容不符");

            // 内容长度不同，mtime 也可能相同（部分文件系统精度低），所以 size 一定变化
            write(dir, "AGENTS.md", "# 构建\n用 pnpm 而不是 npm，这条改了\n");
            AgentsDocService.AgentsDoc second = service.load(dir.toString());

            check("D1 改文件后读到新内容",
                    second != null && second.content() != null && second.content().contains("这条改了"),
                    second == null ? "doc 为 null" : "仍是旧内容");
        } finally {
            deleteDir(dir);
        }
    }

    // ==================== 辅助 ====================

    private static ProjectContextConfig defaultConfig() {
        ProjectContextConfig config = new ProjectContextConfig();
        config.setEnabled(true);
        config.setInjectAgentsDoc(true);
        config.setAgentsDocFiles(List.of("AGENTS.md", "CLAUDE.md"));
        config.setBudgetAgentsDoc(4000);
        config.setAgentsDocOutlineFallback(true);
        return config;
    }

    private static AgentsDocService newService(ProjectContextConfig config) {
        return new AgentsDocService(config);
    }

    private static Path newDir() throws IOException {
        return Files.createTempDirectory("agentsdoc-test");
    }

    private static void write(Path dir, String name, String content) throws IOException {
        Files.write(dir.resolve(name), content.getBytes(StandardCharsets.UTF_8));
    }

    private static void deleteDir(Path dir) {
        try (Stream<Path> walk = Files.walk(dir)) {
            walk.sorted(Comparator.reverseOrder()).forEach(p -> {
                try {
                    Files.deleteIfExists(p);
                } catch (IOException ignore) {
                    // 清理失败不影响测试结论
                }
            });
        } catch (IOException ignore) {
            // 同上
        }
    }

    private static void check(String name, boolean ok, String detail) {
        if (ok) {
            passed++;
            System.out.println("  ✅ " + name);
        } else {
            failed++;
            System.out.println("  ❌ " + name + " —— " + detail);
        }
    }
}
