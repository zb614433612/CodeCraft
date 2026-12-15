package com.example.agentdeepseek.knowledge.service.projectcontext;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.List;
import java.util.stream.Stream;

/**
 * 任务台账（{@link TaskLedgerService}）单元测试。
 *
 * <p>风格与项目既有测试一致：main 方法式，无需 JUnit 容器。</p>
 *
 * <h3>这组测试在守什么</h3>
 * <p>任务台账的全部价值在于「<b>跨会话还能读到</b>」。所以断言集中在三件事：</p>
 * <ol>
 *   <li><b>骨架能建出来</b>——空文件会让模型不知道怎么下笔；</li>
 *   <li><b>进度能追加、阶段能勾选</b>——这是「做到第几步」的唯一载体；</li>
 *   <li><b>摘要只列进行中的域</b>——已完成的不该占每轮预算。</li>
 * </ol>
 *
 * <p>另有一条安全断言：域名含 {@code ..} 或斜杠必须被拒——域名会直接变成目录名。</p>
 *
 * <p>运行方式：</p>
 * <pre>
 * mvn test-compile -DskipTests
 * mvn exec:java "-Dexec.mainClass=com.example.agentdeepseek.knowledge.service.projectcontext.TaskLedgerServiceTest" "-Dexec.classpathScope=test"
 * </pre>
 */
public class TaskLedgerServiceTest {

    private static int passed = 0;
    private static int failed = 0;

    public static void main(String[] args) throws Exception {
        System.out.println("=== TaskLedgerServiceTest 开始 ===");
        Path root = Files.createTempDirectory("task-ledger-test");
        try {
            testEnsureDomainCreatesSkeleton(root);
            testAppendTodoOnExistingDomain(root);
            testAddMultiplePlanItems(root);
            testEnsureDomainWithoutTodo(root);
            testExactMatchBeatsPartial(root);
            testAddCompletedItemFallback(root);
            testInProgressMarkCompat(root);
            testAppendProgress(root);
            testCompletePlanItem(root);
            testSnippetCoversAllModules(root);
            testDecisionRequiresReason(root);
            testDecisionSectionFormat(root);
            testDomainOverview(root);
            testSnippetBudgetWithManyModules(root);
            testNoWriteWithoutDomain(root);
            testDomainResolution(root);
            testRejectUnsafeDomain(root);
            testArchiveCompleted(root);
        } finally {
            deleteDir(root);
        }

        System.out.println("=== 结束：passed=" + passed + ", failed=" + failed + " ===");
        if (failed > 0) {
            System.exit(1);
        }
    }

    // ==================== A 组：创建 ====================

    /** A1：建域后三个文件都在，且骨架有内容（不是空文件） */
    private static void testEnsureDomainCreatesSkeleton(Path root) throws IOException {
        TaskLedgerService service = new TaskLedgerService();
        Path dir = service.ensureDomain(root, "demo-a1", "实现导入功能", 1001L);

        check("A1 域目录已创建", dir != null && Files.isDirectory(dir), String.valueOf(dir));
        if (dir == null) {
            return;
        }
        for (String file : List.of(TaskLedgerService.PLAN_FILE,
                TaskLedgerService.PROGRESS_FILE, TaskLedgerService.FINDINGS_FILE)) {
            Path p = dir.resolve(file);
            check("A1 存在 " + file, Files.isRegularFile(p), "缺失");
            check("A1 " + file + " 非空", !read(p).isBlank(), "是空文件");
        }

        String plan = read(dir.resolve(TaskLedgerService.PLAN_FILE));
        check("A1 计划里含任务待办", plan.contains("- [ ] 实现导入功能"), plan);
        check("A1 计划里有决策段", plan.contains("## 决策"), plan);
        check("A1 会话标记已写入",
                Files.isRegularFile(dir.resolve(".session")), "缺 .session");
    }

    /** A2：同域再建一次不覆盖既有内容，但会把新任务追加进清单 */
    private static void testAppendTodoOnExistingDomain(Path root) throws IOException {
        // 已在 A1 建过 demo-a1，这里追加一个新任务
        TaskLedgerService service = new TaskLedgerService();
        service.ensureDomain(root, "demo-a1", "补充前端按钮", 1001L);

        String plan = read(service.domainDir(root, "demo-a1").resolve(TaskLedgerService.PLAN_FILE));
        check("A2 新任务被追加", plan.contains("- [ ] 补充前端按钮"), plan);
        check("A2 旧任务仍在", plan.contains("- [ ] 实现导入功能"), plan);
    }

    // ==================== B 组：写入 ====================

    /** B1：进度只追加，不重写 */
    private static void testAppendProgress(Path root) throws IOException {
        TaskLedgerService service = new TaskLedgerService();
        service.appendProgress(root, "demo-a1", "完成：写 Service");
        service.appendProgress(root, "demo-a1", "完成：写接口");

        String content = read(service.domainDir(root, "demo-a1").resolve(TaskLedgerService.PROGRESS_FILE));
        check("B1 第一条进度在", content.contains("完成：写 Service"), content);
        check("B1 第二条进度在", content.contains("完成：写接口"), content);
        // 追加而非覆盖：两条必须同时存在
        check("B1 是追加不是覆盖",
                content.indexOf("写 Service") < content.indexOf("写接口"), "顺序不对");
    }

    /** B2：勾选阶段清单（按子串匹配，容忍模型传的措辞与当初略有差异） */
    private static void testCompletePlanItem(Path root) throws IOException {
        TaskLedgerService service = new TaskLedgerService();
        boolean ok = service.completePlanItem(root, "demo-a1", "实现导入功能");

        check("B2 勾选成功", ok, "没匹配上");
        String plan = read(service.domainDir(root, "demo-a1").resolve(TaskLedgerService.PLAN_FILE));
        check("B2 已标记完成", plan.contains("- [x] 实现导入功能"), plan);
        check("B2 未完成项保持不变", plan.contains("- [ ] 补充前端按钮"), plan);

        // 不存在的项不该误改
        boolean miss = service.completePlanItem(root, "demo-a1", "根本不存在的任务");
        check("B2 不存在的项返回 false", !miss, "竟然返回 true");
    }

    // ==================== C 组：读取 ====================

    /** C1：摘要列「全部模块」（不按完成状态 / 时间淘汰），并带每个模块的最新决策 */
    private static void testSnippetCoversAllModules(Path root) throws IOException {
        TaskLedgerService service = new TaskLedgerService();

        // demo-a1 还有一项没完成（补充前端按钮）；再给它补一条决策
        service.ensureDomain(root, "demo-c1-done", "已完成的任务", 2002L);
        service.completePlanItem(root, "demo-c1-done", "已完成的任务");   // 全部完成

        boolean ok = service.appendDecision(root, "demo-a1", "decision",
                "注入内容必须与落库一致", "只注入不落库会让重建序列分叉", "DeepSeekServiceImpl:1084");
        check("C1 决策写入成功", ok, "appendDecision 返回 false");

        String snippet = service.buildSnippet(root, 1200);
        check("C1 摘要有内容", snippet != null && !snippet.isBlank(), String.valueOf(snippet));
        if (snippet == null) {
            return;
        }
        check("C1 进行中的模块出现", snippet.contains("demo-a1"), snippet);
        check("C1 已完成的模块也出现（全量保留）", snippet.contains("demo-c1-done"), snippet);
        check("C1 决策摘要出现", snippet.contains("注入内容必须与落库一致"), snippet);
        check("C1 带导航提示", snippet.contains("ledger"), snippet);
        check("C1 在预算内", snippet.length() <= 1200, "长度=" + snippet.length());

        // 只有已完成模块时也应有摘要（旧实现返回 null，等于把历史决策全部藏起来）
        Path isolated = Files.createTempDirectory("task-ledger-c1");
        try {
            TaskLedgerService s2 = new TaskLedgerService();
            s2.ensureDomain(isolated, "only-one", "唯一任务", 7007L);
            s2.completePlanItem(isolated, "only-one", "唯一任务");
            String stillThere = s2.buildSnippet(isolated, 500);
            check("C1 全完成时仍有摘要", stillThere != null && stillThere.contains("only-one"),
                    String.valueOf(stillThere));
        } finally {
            deleteDir(isolated);
        }
    }

    /** C1b：决策缺 reason 必须拒写——「记录必须完整」的硬约束 */
    private static void testDecisionRequiresReason(Path root) throws IOException {
        TaskLedgerService service = new TaskLedgerService();
        service.ensureDomain(root, "demo-c1b", "随便一个任务", 2003L);

        boolean noReason = service.appendDecision(root, "demo-c1b", "decision",
                "注入顺序不能动", null, null);
        check("C1b 缺 reason 拒绝写入", !noReason, "竟然写入成功");

        boolean blankReason = service.appendDecision(root, "demo-c1b", "constraint",
                "注入顺序不能动", "   ", null);
        check("C1b 空白 reason 拒绝写入", !blankReason, "竟然写入成功");

        boolean noText = service.appendDecision(root, "demo-c1b", "decision", "", "有原因但没结论", null);
        check("C1b 缺结论拒绝写入", !noText, "竟然写入成功");

        List<String> decisions = service.readDecisionLines(root, "demo-c1b");
        check("C1b 决策区保持为空", decisions.isEmpty(), String.valueOf(decisions));
    }

    /** C1c：决策条目格式——出现在 plan 的「## 决策」段，且带日期与原因 */
    private static void testDecisionSectionFormat(Path root) throws IOException {
        TaskLedgerService service = new TaskLedgerService();
        service.ensureDomain(root, "demo-c1c", "先做点事", 2004L);

        boolean ok = service.appendDecision(root, "demo-c1c", "constraint",
                "不要在注入内容里放时间戳", "每轮漂移会让前缀缓存全量失效", "ProjectContextProvider:121");
        check("C1c 约束写入成功", ok, "appendDecision 返回 false");

        String plan = read(service.domainDir(root, "demo-c1c").resolve(TaskLedgerService.PLAN_FILE));
        check("C1c 有决策区", plan.contains(TaskLedgerService.DECISION_SECTION), plan);
        check("C1c 条目带 kind", plan.contains("- [constraint]"), plan);
        check("C1c 条目带原因", plan.contains("← 因为 每轮漂移会让前缀缓存全量失效"), plan);
        check("C1c 条目带文件证据", plan.contains("文件：ProjectContextProvider:121"), plan);
        check("C1c 占位行已移除", !plan.contains("（暂无）"), plan);

        List<String> decisions = service.readDecisionLines(root, "demo-c1c");
        check("C1c 能读回 1 条决策", decisions.size() == 1, String.valueOf(decisions));
    }

    /** C1d：模块总览——不传模块名时的入口，必须列出每个模块与决策条数 */
    private static void testDomainOverview(Path root) {
        TaskLedgerService service = new TaskLedgerService();
        String overview = service.buildDomainOverview(root);
        check("C1d 总览有内容", overview != null && !overview.isBlank(), String.valueOf(overview));
        if (overview == null) {
            return;
        }
        check("C1d 列出 demo-a1", overview.contains("demo-a1"), overview);
        check("C1d 列出 demo-c1c", overview.contains("demo-c1c"), overview);
        check("C1d 带最新决策", overview.contains("不要在注入内容里放时间戳"), overview);
        check("C1d 带查看提示", overview.contains("domain=<模块名>"), overview);
    }

    /**
     * C1e：模块很多时，索引也不能超预算。
     *
     * <p>这条是审查发现的一个真 bug 的回归测试：最早只有「决策行」做了预算保护，
     * 「模块名列表」那一行没有——模块上百个时光名单就能把预算吃光。修复后必须
     * 同时满足：总长不超预算 + 截断时明确说明。</p>
     */
    private static void testSnippetBudgetWithManyModules(Path root) throws IOException {
        Path isolated = Files.createTempDirectory("task-ledger-c1e");
        try {
            TaskLedgerService service = new TaskLedgerService();
            // 60 个模块，每个都带决策：名单行与决策行都会撞到预算
            for (int i = 0; i < 60; i++) {
                String domain = String.format("module-%02d-long-name-for-budget", i);
                service.ensureDomain(isolated, domain, "任务 " + i, 9000L + i);
                service.appendDecision(isolated, domain, "decision",
                        "这是第 " + i + " 个模块的结论", "用来验证预算截断不会失控", "SomeFile.java:" + i);
            }
            String snippet = service.buildSnippet(isolated, 1200);
            check("C1e 摘要有内容", snippet != null && !snippet.isBlank(), String.valueOf(snippet));
            if (snippet == null) {
                return;
            }
            check("C1e 不超过预算", snippet.length() <= 1200, "长度=" + snippet.length());
            check("C1e 名单截断有明确说明", snippet.contains("名单较长"), snippet);
            check("C1e 决策段收口有提示", snippet.contains("其余模块的决策见模块总览"), snippet);
        } finally {
            deleteDir(isolated);
        }
    }

    /** C2：域不存在时不写（不能因为「顺手记一条」而凭空建目录） */
    private static void testNoWriteWithoutDomain(Path root) {
        TaskLedgerService service = new TaskLedgerService();
        service.appendProgress(root, "never-created", "不该被写入");
        service.appendFinding(root, "never-created", "同样不该写");

        Path dir = service.domainDir(root, "never-created");
        check("C2 未创建的域仍不存在", !Files.isDirectory(dir), "被凭空创建了");
    }

    /** C3：域解析三条优先级——显式 &gt; 已建过的域 &gt; 会话派生 */
    private static void testDomainResolution(Path root) {
        TaskLedgerService service = new TaskLedgerService();

        check("C3 显式优先",
                "explicit-name".equals(service.resolveDomain(root, "explicit-name", 9999L)),
                service.resolveDomain(root, "explicit-name", 9999L));

        check("C3 未建过时按会话派生",
                "conv-9999".equals(service.resolveDomain(root, null, 9999L)),
                service.resolveDomain(root, null, 9999L));

        // demo-a1 是用 1001L 建的，传 null 应找回它而不是 conv-1001
        check("C3 已建过的域能被找回",
                "demo-a1".equals(service.resolveDomain(root, null, 1001L)),
                service.resolveDomain(root, null, 1001L));
    }

    /** C4：域名带路径穿越必须被拒（域名会变成目录名） */
    private static void testRejectUnsafeDomain(Path root) {
        TaskLedgerService service = new TaskLedgerService();
        String resolved = service.resolveDomain(root, "../../etc", 7777L);
        check("C4 路径穿越被拒（回退到会话派生）",
                "conv-7777".equals(resolved), resolved);

        String resolved2 = service.resolveDomain(root, "a/b", 7777L);
        check("C4 斜杠被拒（回退到会话派生）",
                "conv-7777".equals(resolved2), resolved2);
    }

    // ==================== D 组：归档 ====================

    /** D1：已完成的域在超过保留期后归档 */
    private static void testArchiveCompleted(Path root) throws IOException {
        TaskLedgerService service = new TaskLedgerService();
        // keepDays=0 → 不按时间判断，只归档「全部阶段完成」的域
        int archived = service.archiveCompleted(root, 0);
        Path archiveRoot = service.tasksRoot(root).resolve(TaskLedgerService.ARCHIVE_DIR);

        check("D1 归档了至少一个域", archived >= 1, "实际=" + archived);
        check("D1 归档目录存在", Files.isDirectory(archiveRoot), "缺失");
        check("D1 已完成的域被移走",
                Files.isDirectory(archiveRoot.resolve("demo-c1-done")), "没移走");
        check("D1 归档后原位置不存在",
                !Files.isDirectory(service.tasksRoot(root).resolve("demo-c1-done")), "还在原地");
    }

    /** A3：一个清单的多条待办必须全部进 task_plan，不能只写第一条 */
    private static void testAddMultiplePlanItems(Path root) throws IOException {
        TaskLedgerService service = new TaskLedgerService();
        service.ensureDomain(root, "demo-a3", "第一项", 3003L);
        service.addPlanItem(root, "demo-a3", "第二项");
        service.addPlanItem(root, "demo-a3", "第三项");

        String plan = read(service.domainDir(root, "demo-a3").resolve(TaskLedgerService.PLAN_FILE));
        check("A3 第一项在", plan.contains("- [ ] 第一项"), plan);
        check("A3 第二项在", plan.contains("- [ ] 第二项"), plan);
        check("A3 第三项在", plan.contains("- [ ] 第三项"), plan);

        // 三条待办都必须进 plan（旧实现只写第一条，这是那个 bug 的直接指纹）。
        // 不再断言摘要里的 x/y——新摘要按模块给决策，不再输出进度数字
        long todoCount = plan.lines().filter(l -> l.strip().startsWith("- [ ]")).count();
        check("A3 待办条数为 3", todoCount == 3, "实际=" + todoCount);
    }

    /** A4：没有待办建域时不能编一条假任务（note 场景） */
    private static void testEnsureDomainWithoutTodo(Path root) throws IOException {
        TaskLedgerService service = new TaskLedgerService();
        service.ensureDomain(root, "demo-a4", null, 4004L);

        String plan = read(service.domainDir(root, "demo-a4").resolve(TaskLedgerService.PLAN_FILE));
        check("A4 不含任何待办行", !plan.contains("- [ ]"), plan);
        check("A4 有计划段", plan.contains("## 阶段"), plan);
        check("A4 有占位说明", plan.contains("暂无待办"), plan);
    }

    /** B3：任务名前缀相同时，精确匹配优先，不能误伤 */
    private static void testExactMatchBeatsPartial(Path root) throws IOException {
        TaskLedgerService service = new TaskLedgerService();
        service.ensureDomain(root, "demo-b3", "写 Service 测试", 5005L);
        service.addPlanItem(root, "demo-b3", "写 Service");

        // 目标「写 Service」应命中第二项（精确），而不是第一项（子串包含）
        boolean ok = service.completePlanItem(root, "demo-b3", "写 Service");
        check("B3 勾选成功", ok, "没匹配上");

        String plan = read(service.domainDir(root, "demo-b3").resolve(TaskLedgerService.PLAN_FILE));
        check("B3 精确项被勾选", plan.contains("- [x] 写 Service\n"), plan);
        check("B3 前缀项未被误勾", plan.contains("- [ ] 写 Service 测试"), plan);
    }

    /** B4：勾选不到的项能补成已完成（兜底），避免任务永远挂在未完成 */
    private static void testAddCompletedItemFallback(Path root) throws IOException {
        TaskLedgerService service = new TaskLedgerService();
        service.ensureDomain(root, "demo-b4", "会被改名成别的描述", 6006L);

        boolean miss = service.completePlanItem(root, "demo-b4", "真实描述");
        check("B4 不存在的项勾不上", !miss, "竟然勾上了");

        service.addCompletedItem(root, "demo-b4", "真实描述");
        String plan = read(service.domainDir(root, "demo-b4").resolve(TaskLedgerService.PLAN_FILE));
        check("B4 兜底写入已完成项", plan.contains("- [x] 真实描述"), plan);
    }

    /**
     * B5：「进行中」标记（- [-]）的三个兼容点。
     *
     * <p>搭车式更新会写出 `- [-]`，而台账的其他读写路径原本只认 `- [ ]` / `- [x]`。
     * 漏一处就会出现同一任务两行（1/2 的假进度）或勾不掉（永远未完成）。</p>
     */
    private static void testInProgressMarkCompat(Path root) throws IOException {
        TaskLedgerService service = new TaskLedgerService();

        // ① 追加去重：已有「进行中」的同名任务，不能再追加一行
        service.ensureDomain(root, "demo-b5", "任务甲", 5005L);
        Path plan = service.domainDir(root, "demo-b5").resolve(TaskLedgerService.PLAN_FILE);
        Files.writeString(plan, read(plan).replace("- [ ] 任务甲", "- [-] 任务甲"),
                StandardCharsets.UTF_8);
        service.addPlanItem(root, "demo-b5", "任务甲");
        String afterAppend = read(plan);
        check("B5 进行中行不被重复追加", countOccurrences(afterAppend, "任务甲") == 1, afterAppend);

        // ② 兜底完成：应原地改成已完成，而不是再追加一行完成项
        service.addCompletedItem(root, "demo-b5", "任务甲");
        String afterComplete = read(plan);
        check("B5 兜底完成是原地替换", afterComplete.contains("- [x] 任务甲"), afterComplete);
        check("B5 完成后仍只有一行", countOccurrences(afterComplete, "任务甲") == 1, afterComplete);

        // ③ 勾选：能直接勾掉「进行中」的行
        service.ensureDomain(root, "demo-b6", "任务乙", 6006L);
        Path plan6 = service.domainDir(root, "demo-b6").resolve(TaskLedgerService.PLAN_FILE);
        Files.writeString(plan6, read(plan6).replace("- [ ] 任务乙", "- [-] 任务乙"),
                StandardCharsets.UTF_8);
        boolean marked = service.completePlanItem(root, "demo-b6", "任务乙");
        String afterPick = read(plan6);
        check("B5 进行中项能被勾选", marked, "没勾上");
        check("B5 勾选后变为已完成", afterPick.contains("- [x] 任务乙"), afterPick);
    }

    private static int countOccurrences(String text, String needle) {
        int count = 0;
        int idx = 0;
        while ((idx = text.indexOf(needle, idx)) >= 0) {
            count++;
            idx += needle.length();
        }
        return count;
    }

    // ==================== 辅助 ====================

    private static String read(Path path) throws IOException {
        return Files.readString(path, StandardCharsets.UTF_8);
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
