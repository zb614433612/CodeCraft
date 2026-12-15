package com.example.agentdeepseek.knowledge.service.projectcontext;

import com.fasterxml.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.List;
import java.util.stream.Stream;

/**
 * 项目说明书「按需注入」单元测试。
 *
 * <p>风格与项目既有测试一致：main 方法式，无需 JUnit 容器。</p>
 *
 * <h3>两条铁律</h3>
 * <ol>
 *   <li><b>发送与落库必须同步</b>：一旦某轮「注入了却没落库」，当轮发出去的列表里多出一条注入块、
 *       数据库里却没有，下一轮重建时那个位置是别的块 —— 两条序列从该点分叉，其后所有内容全部
 *       重新 prefill，而且每轮都会新增一个分叉点。所以只有两种合法状态：
 *       <b>不注入 + 不落库</b>，或<b>注入 + 必须落库</b>。中间态不存在。</li>
 *   <li><b>「不可见」必须重新注入</b>：内容虽然没变，但上一份已被压缩水位线挡在上下文之外，
 *       模型已经看不到了。这时若还跳过注入，模型会在毫无提示的情况下丢规矩 ——
 *       用户以为约定还在生效，实际早就没了。</li>
 * </ol>
 *
 * <p>本测试把「上一份内容是否仍可见」抽象成参数 {@code previousInjectionContent}：
 * 传具体内容 = 仍可见；传 {@code null} = 不可见或不存在。真实判定在
 * {@code DeepSeekServiceImpl.latestVisibleAgentsContent} 里（查库 + 比水位线）。</p>
 *
 * <p>运行方式：</p>
 * <pre>
 * mvn test-compile -DskipTests
 * mvn exec:java "-Dexec.mainClass=com.example.agentdeepseek.projectcontext.AgentsDocDedupeTest" "-Dexec.classpathScope=test"
 * </pre>
 */
public class AgentsDocDedupeTest {

    private static int passed = 0;
    private static int failed = 0;

    public static void main(String[] args) throws Exception {
        System.out.println("=== AgentsDocDedupeTest 开始 ===");

        testFirstTurnGivesFullText();
        testSameContentAndVisibleReturnsNull();
        testChangedContentGivesNewFullText();
        testCompactedAndInvisibleForcesReinjection();
        testNoDocReturnsNull();
        testRepeatedVisibleTurnsStayNull();

        System.out.println("=== 结束：passed=" + passed + ", failed=" + failed + " ===");
        if (failed > 0) {
            System.exit(1);
        }
    }

    /** E1：首次注入（历史里没有 + 不可见）必须给全文 */
    private static void testFirstTurnGivesFullText() throws IOException {
        Path dir = newDir();
        try {
            write(dir, "AGENTS.md", "# 构建\n用 pnpm，不要用 npm\n");
            ProjectContextProvider provider = newProvider();

            String section = provider.buildAgentsSectionForTurn(dir.toString(), null);

            check("E1 首轮给全文", isFullText(section), describe(section));
        } finally {
            deleteDir(dir);
        }
    }

    /**
     * E2：内容一字不差 + 上一份仍在上下文里 → 返回 null（本轮不注入，调用方也不会落库）。
     * <p>{@code null} 是契约的一部分：{@code persistTurnInjection} 见到 null 直接跳过，
     * 于是「本轮没注入」与「DB 里没这条」天然一致。</p>
     */
    private static void testSameContentAndVisibleReturnsNull() throws IOException {
        Path dir = newDir();
        try {
            write(dir, "AGENTS.md", "# 构建\n用 pnpm，不要用 npm\n");
            ProjectContextProvider provider = newProvider();

            String first = provider.buildAgentsSectionForTurn(dir.toString(), null);
            String second = provider.buildAgentsSectionForTurn(dir.toString(), first);

            check("E2 首轮是全文", isFullText(first), describe(first));
            check("E2 内容未变且可见 → null（不注入、不落库）", second == null,
                    "应为 null，实际=" + describe(second));
        } finally {
            deleteDir(dir);
        }
    }

    /** E3：内容变了 → 必须重新注入全文（哪怕上一份还看得见） */
    private static void testChangedContentGivesNewFullText() throws IOException {
        Path dir = newDir();
        try {
            write(dir, "AGENTS.md", "# 构建\n用 npm\n");
            ProjectContextProvider provider = newProvider();

            String first = provider.buildAgentsSectionForTurn(dir.toString(), null);
            check("E3 首次是全文", isFullText(first), describe(first));

            // 改成不同长度 + 不同内容，确保 mtime/size 缓存必然失效
            write(dir, "AGENTS.md", "# 构建\n现在改用 pnpm 了，这条是改过的\n");
            String second = provider.buildAgentsSectionForTurn(dir.toString(), first);

            check("E3 内容变化后重新给全文", isFullText(second), describe(second));
            check("E3 新内容已生效", second != null && second.contains("这条是改过的"), describe(second));
        } finally {
            deleteDir(dir);
        }
    }

    /**
     * E4（本组最关键）：内容完全没变，但上一份已经被压缩覆盖（不可见）。
     *
     * <p>这是方案 C 存在的唯一理由。若不处理，长会话压缩后模型手里一份 AGENTS 都没有，
     * 而它又不会报错——只会安静地不守规矩。</p>
     */
    private static void testCompactedAndInvisibleForcesReinjection() throws IOException {
        Path dir = newDir();
        try {
            write(dir, "AGENTS.md", "# 构建\n用 pnpm\n");
            ProjectContextProvider provider = newProvider();

            String first = provider.buildAgentsSectionForTurn(dir.toString(), null);
            String second = provider.buildAgentsSectionForTurn(dir.toString(), first);
            // 模拟「压缩水位线越过了那条注入块」：文件一个字没改，但上一份已不可见
            String afterCompact = provider.buildAgentsSectionForTurn(dir.toString(), null);

            check("E4 首轮全文", isFullText(first), describe(first));
            check("E4 未变且可见 → null", second == null, "应为 null，实际=" + describe(second));
            check("E4 内容未变但已不可见 → 重新注入全文", isFullText(afterCompact), describe(afterCompact));
        } finally {
            deleteDir(dir);
        }
    }

    /** E5：项目里没有说明书 → null（不注入，也不能报错） */
    private static void testNoDocReturnsNull() throws IOException {
        Path dir = newDir();
        try {
            String section = newProvider().buildAgentsSectionForTurn(dir.toString(), null);
            check("E5 无说明书时返回 null", section == null, "应为 null，实际=" + describe(section));
        } finally {
            deleteDir(dir);
        }
    }

    /**
     * E6：连续多轮「可见且未变」都必须是 null，不能出现「null / 全文」交替。
     *
     * <p>实现是把上一轮的注入内容原样回传，所以只要比对逻辑正确就恒为 null。
     * 若哪天有人把判断改成「拿本轮内容跟自己比」之类的写法，这里会立刻红。</p>
     */
    private static void testRepeatedVisibleTurnsStayNull() throws IOException {
        Path dir = newDir();
        try {
            write(dir, "AGENTS.md", "# 构建\n用 pnpm\n");
            ProjectContextProvider provider = newProvider();

            String first = provider.buildAgentsSectionForTurn(dir.toString(), null);
            check("E6 第1轮是全文", isFullText(first), describe(first));

            int nonNull = 0;
            String previous = first;
            for (int i = 2; i <= 6; i++) {
                String current = provider.buildAgentsSectionForTurn(dir.toString(), previous);
                if (current != null) {
                    nonNull++;
                }
                // 模拟「本轮没注入，所以下一轮能看到的还是上一轮那份」
                previous = current != null ? current : previous;
            }
            check("E6 第2~6轮全部为 null（不出现交替）", nonNull == 0, "有 " + nonNull + " 轮又注入了");
        } finally {
            deleteDir(dir);
        }
    }

    // ==================== 辅助 ====================

    /** 是否注入了全文（后端在正文前会打这一行分隔） */
    private static boolean isFullText(String section) {
        return section != null && section.contains("---- 以下是");
    }

    private static String describe(String section) {
        if (section == null) {
            return "section 为 null";
        }
        return "长度=" + section.length() + "，前 60 字=" +
                section.substring(0, Math.min(60, section.length())).replace("\n", "\\n");
    }

    private static ProjectContextProvider newProvider() {
        ProjectContextConfig config = new ProjectContextConfig();
        config.setEnabled(true);
        config.setInjectAgentsDoc(true);
        config.setAgentsDocFiles(List.of("AGENTS.md", "CLAUDE.md"));
        config.setBudgetAgentsDoc(4000);
        config.setAgentsDocOutlineFallback(true);

        AgentsDocService agentsDocService = new AgentsDocService(config);
        // 代码地图已移除，Provider 现在只依赖「项目说明书」与「任务台账」两件事
        return new ProjectContextProvider(config, agentsDocService, new TaskLedgerService());
    }

    private static Path newDir() throws IOException {
        return Files.createTempDirectory("agentsdoc-dedupe");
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
                    // 清理失败不影响结论
                }
            });
        } catch (IOException ignore) {
            // 同上
        }
    }

    private static void check(String name, boolean ok, String detail) {
        if (ok) {
            passed++;
            System.out.println("  OK  " + name);
        } else {
            failed++;
            System.out.println("  NG  " + name + " —— " + detail);
        }
    }
}
