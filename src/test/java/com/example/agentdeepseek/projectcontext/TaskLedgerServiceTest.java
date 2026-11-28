package com.example.agentdeepseek.projectcontext;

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
 * mvn exec:java "-Dexec.mainClass=com.example.agentdeepseek.projectcontext.TaskLedgerServiceTest" "-Dexec.classpathScope=test"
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
            testAppendProgress(root);
            testCompletePlanItem(root);
            testSnippetOnlyActive(root);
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

    /** C1：摘要只列「有未完成项」的域，全完成的域不出现 */
    private static void testSnippetOnlyActive(Path root) throws IOException {
        TaskLedgerService service = new TaskLedgerService();

        // demo-a1 还有一项没完成（补充前端按钮）→ 应出现
        service.ensureDomain(root, "demo-c1-done", "已完成的任务", 2002L);
        service.completePlanItem(root, "demo-c1-done", "已完成的任务");   // 全部完成

        String snippet = service.buildSnippet(root, 500);
        check("C1 摘要有内容", snippet != null && !snippet.isBlank(), String.valueOf(snippet));
        if (snippet == null) {
            return;
        }
        check("C1 进行中的域出现", snippet.contains("demo-a1"), snippet);
        check("C1 已完成的域不出现", !snippet.contains("demo-c1-done"), snippet);
        check("C1 带下一步提示", snippet.contains("下一步"), snippet);
        check("C1 在预算内", snippet.length() <= 500, "长度=" + snippet.length());

        // 全部完成时摘要应为 null（不注入）。
        // 这里用独立目录：共享 root 下还有别的用例留下的进行中域，会把断言搅乱
        Path isolated = Files.createTempDirectory("task-ledger-c1");
        try {
            TaskLedgerService s2 = new TaskLedgerService();
            s2.ensureDomain(isolated, "only-one", "唯一任务", 7007L);
            s2.completePlanItem(isolated, "only-one", "唯一任务");
            String empty = s2.buildSnippet(isolated, 500);
            check("C1 全完成后返回 null", empty == null, String.valueOf(empty));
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

        // 统计必须是 0/3 而不是 0/1——这是「只写了第一条」这个 bug 的直接指纹
        String snippet = service.buildSnippet(root, 2000);
        check("A3 统计为 0/3",
                snippet != null && snippet.contains("（0/3）"), String.valueOf(snippet));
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
