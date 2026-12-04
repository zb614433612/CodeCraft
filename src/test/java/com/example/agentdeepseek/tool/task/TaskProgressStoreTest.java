package com.example.agentdeepseek.tool.task;

import java.util.ArrayList;
import java.util.List;

/**
 * 搭车式任务进度（{@link TaskProgressStore}）单元测试。
 *
 * <p>风格与项目既有测试一致：main 方法式，无需 JUnit 容器。</p>
 *
 * <h3>这组测试在守什么</h3>
 * <ol>
 *   <li><b>三态解析</b>：{@code [ ]} / {@code [-]} / {@code [x]} 都要认，垃圾行要忽略；</li>
 *   <li><b>防丢任务</b>：模型少传几行，未完成的任务不能被删掉（这是最危险的失败模式）；</li>
 *   <li><b>已完成的可以丢</b>：完成项被移出内存没关系，台账历史还在；</li>
 *   <li><b>上限生效</b>：行数、行长在配置范围内截断；</li>
 *   <li><b>开关可关</b>：关掉后不更新、不回显。</li>
 * </ol>
 */
public class TaskProgressStoreTest {

    private static int passed = 0;
    private static int failed = 0;

    public static void main(String[] args) {
        System.out.println("=== TaskProgressStoreTest 开始 ===");
        try {
            testParseThreeStates();
            testParseIgnoresGarbage();
            testParseEmptyAndLimits();
            testApplyFullReplace();
            testApplyKeepsDisappearedPending();
            testApplyDropsDisappearedCompleted();
            testApplyAppendsNewItem();
            testEnforceSingleInProgress();
            testPositionalMatchOnRewrite();
            testPositionalMatchWithPartialOverlap();
            testSnapshotAndAck();
            testDisabledConfig();
        } finally {
            System.out.println("=== 结束：passed=" + passed + ", failed=" + failed + " ===");
        }
        if (failed > 0) {
            System.exit(1);
        }
    }

    // ==================== 解析 ====================

    /** P1：三种状态都要能认出来 */
    private static void testParseThreeStates() {
        TaskProgressStore store = new TaskProgressStore(config());
        List<TaskProgressStore.Parsed> parsed =
                store.parse("- [ ] 待办甲\n- [-] 进行中乙\n- [x] 完成丙");

        check("P1 解析出 3 行", parsed.size() == 3, String.valueOf(parsed.size()));
        check("P1 第一行待办", parsed.get(0).status() == TaskStatus.PENDING, String.valueOf(parsed.get(0)));
        check("P1 第二行进行中", parsed.get(1).status() == TaskStatus.IN_PROGRESS, String.valueOf(parsed.get(1)));
        check("P1 第三行完成", parsed.get(2).status() == TaskStatus.COMPLETED, String.valueOf(parsed.get(2)));
        check("P1 文本正确", "进行中乙".equals(parsed.get(1).text()), parsed.get(1).text());
    }

    /** P2：容错——省略列表符号也认，垃圾行忽略，大小写 X 也认 */
    private static void testParseIgnoresGarbage() {
        TaskProgressStore store = new TaskProgressStore(config());
        List<TaskProgressStore.Parsed> parsed = store.parse(
                "随便一段散文\n[ ] 没有列表符号的待办\n* [X] 星号加完成\n- [ ] 正常\n1. 有序列表不是任务");

        check("P2 解析出 3 行", parsed.size() == 3, String.valueOf(parsed.size()));
        check("P2 无符号待办被识别", parsed.get(0).status() == TaskStatus.PENDING, String.valueOf(parsed.get(0)));
        check("P2 星号+大写X被识别", parsed.get(1).status() == TaskStatus.COMPLETED, String.valueOf(parsed.get(1)));
    }

    /** P3：空输入返回空；行数/行长按配置截断 */
    private static void testParseEmptyAndLimits() {
        TaskProgressStore store = new TaskProgressStore(config());
        check("P3 空串返回空", store.parse("").isEmpty(), "非空");
        check("P3 null 返回空", store.parse(null).isEmpty(), "非空");

        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < 30; i++) {
            sb.append("- [ ] 任务").append(i).append('\n');
        }
        List<TaskProgressStore.Parsed> parsed = store.parse(sb.toString());
        check("P3 行数被截断到 20", parsed.size() == 20, String.valueOf(parsed.size()));

        String longLine = "- [ ] " + "很".repeat(200);
        List<TaskProgressStore.Parsed> one = store.parse(longLine);
        check("P3 单行被截断到 120", one.get(0).text().length() == 120,
                String.valueOf(one.get(0).text().length()));
    }

    // ==================== 更新 ====================

    /** U1：全量替换——状态以新清单为准，编号保持不变 */
    private static void testApplyFullReplace() {
        TaskProgressStore store = new TaskProgressStore(config());
        store.putTasks(1L, tasks(
                item("T1", "建表"),
                item("T2", "写接口"),
                item("T3", "写前端")));

        TaskProgressStore.ApplyResult r = store.applyProgress(1L,
                "- [x] 建表\n- [-] 写接口\n- [ ] 写前端");

        check("U1 更新成功", r.applied(), String.valueOf(r.error()));
        check("U1 已完成 1 项", r.completed() == 1, String.valueOf(r.completed()));
        check("U1 总数 3", r.total() == 3, String.valueOf(r.total()));
        check("U1 进行中是写接口", "写接口".equals(r.inProgress()), String.valueOf(r.inProgress()));

        List<TaskItem> after = store.getTasks(1L);
        check("U1 编号保持 T2", after != null && "T2".equals(after.get(1).id), String.valueOf(after));
        check("U1 T2 状态为进行中", after != null && after.get(1).status == TaskStatus.IN_PROGRESS,
                String.valueOf(after == null ? null : after.get(1).status));
    }

    /** U2：模型少传行 → 未完成项必须保留（防丢任务） */
    private static void testApplyKeepsDisappearedPending() {
        TaskProgressStore store = new TaskProgressStore(config());
        store.putTasks(2L, tasks(
                item("T1", "任务A"),
                item("T2", "任务B")));

        // 只传 A 已完成，B 被漏掉
        TaskProgressStore.ApplyResult r = store.applyProgress(2L, "- [x] 任务A");

        check("U2 更新成功", r.applied(), String.valueOf(r.error()));
        check("U2 总数仍为 2（B 被保留）", r.total() == 2, String.valueOf(r.total()));
        check("U2 有保留告警", r.keptTexts().contains("任务B"), String.valueOf(r.keptTexts()));
        check("U2 回显含告警", r.ackLine().contains("已保留"), r.ackLine());
    }

    /** U3：已完成项被移出新清单 → 从内存丢弃（台账历史仍在） */
    private static void testApplyDropsDisappearedCompleted() {
        TaskProgressStore store = new TaskProgressStore(config());
        store.putTasks(3L, tasks(
                item("T1", "已完成的老任务", TaskStatus.COMPLETED),
                item("T2", "还在做的任务")));

        TaskProgressStore.ApplyResult r = store.applyProgress(3L, "- [ ] 还在做的任务");

        check("U3 更新成功", r.applied(), String.valueOf(r.error()));
        check("U3 总数变为 1", r.total() == 1, String.valueOf(r.total()));
        check("U3 无保留告警", r.keptTexts().isEmpty(), String.valueOf(r.keptTexts()));
    }

    /** U4：新出现的任务要能追加，编号顺延 */
    private static void testApplyAppendsNewItem() {
        TaskProgressStore store = new TaskProgressStore(config());
        store.putTasks(4L, tasks(item("T1", "老任务")));

        store.applyProgress(4L, "- [x] 老任务\n- [ ] 新发现的任务");

        List<TaskItem> after = store.getTasks(4L);
        check("U4 有两项", after != null && after.size() == 2, String.valueOf(after));
        check("U4 新项编号为 T2", after != null && "T2".equals(after.get(1).id),
                String.valueOf(after == null ? null : after.get(1).id));
        check("U4 新项文本正确", after != null && "新发现的任务".equals(after.get(1).description),
                String.valueOf(after));
    }

    /** U4b：多个「进行中」只保留第一个，其余降级为待办（规范：同一时间最多一项） */
    private static void testEnforceSingleInProgress() {
        TaskProgressStore store = new TaskProgressStore(config());
        TaskProgressStore.ApplyResult r = store.applyProgress(7L,
                "- [-] 任务A\n- [-] 任务B\n- [ ] 任务C");

        List<TaskItem> after = store.getTasks(7L);
        long doing = after == null ? -1 : after.stream()
                .filter(t -> t.status == TaskStatus.IN_PROGRESS).count();
        check("U4b 更新成功", r.applied(), String.valueOf(r.error()));
        check("U4b 只剩一项进行中", doing == 1, String.valueOf(after));
        check("U4b 第一项保持进行中", after != null && after.get(0).status == TaskStatus.IN_PROGRESS,
                String.valueOf(after));
        check("U4b 第二项被降级为待办", after != null && after.get(1).status == TaskStatus.PENDING,
                String.valueOf(after));
    }

    /**
     * U4c：模型把清单措辞整体重写（文本全变、行数不变）→ 按位置复用编号。
     *
     * <p>不做这个兜底，旧任务会被当成「消失但仍未完成」保留、新文本又当新任务追加，
     * 一进一出清单直接翻倍——这是最容易被忽视的膨胀路径。</p>
     */
    private static void testPositionalMatchOnRewrite() {
        TaskProgressStore store = new TaskProgressStore(config());
        store.putTasks(8L, tasks(item("T1", "建表"), item("T2", "写接口"), item("T3", "写前端")));

        TaskProgressStore.ApplyResult r = store.applyProgress(8L,
                "- [x] 创建数据表\n- [-] 实现后端接口\n- [ ] 实现前端页面");

        List<TaskItem> after = store.getTasks(8L);
        check("U4c 更新成功", r.applied(), String.valueOf(r.error()));
        check("U4c 总数仍为 3（没翻倍）", after != null && after.size() == 3, String.valueOf(after));
        check("U4c 编号按位置复用", after != null
                        && "T1".equals(after.get(0).id) && "T3".equals(after.get(2).id),
                String.valueOf(after));
        check("U4c 描述更新为新文本", after != null && "创建数据表".equals(after.get(0).description),
                String.valueOf(after));
        check("U4c 无保留告警", r.keptTexts().isEmpty(), String.valueOf(r.keptTexts()));
    }

    /**
     * U4d：只有一行文本相同、其余都被改写 → 仍要按位置复用，不能翻倍。
     *
     * <p>这是 U4c 的回归用例。旧判据是「文本零匹配才按位置」，只要有一行碰巧包含相同片段
     * （例如「汇总验证报告并清理测试产物」这种通用描述），整套清单就退化成纯追加，
     * 旧项又被「消失但仍未完成」保留，6 项实测翻成 11 项、进度显示 0/11。</p>
     */
    private static void testPositionalMatchWithPartialOverlap() {
        TaskProgressStore store = new TaskProgressStore(config());
        store.putTasks(9L, tasks(
                item("T1", "验证 Word 编辑能力，核对空段落编号与 Run 格式保留"),
                item("T2", "验证 Excel 编辑能力，核对前导零不丢失"),
                item("T3", "验证文件读取增强"),
                item("T4", "验证命令等待增强"),
                item("T5", "验证网页抓取重构"),
                item("T6", "汇总验证报告并清理测试产物")));

        TaskProgressStore.ApplyResult r = store.applyProgress(9L,
                "- [x] 验证 word_edit（读结构 / 替换 / 改段落 / 改表格）\n"
                        + "- [x] 验证 excel_edit（读结构 / 单元格 / 公式 / 区域）\n"
                        + "- [x] 验证 file_explorer 增强（symbol / 骨架 / 总行数）\n"
                        + "- [x] 验证 command 增强（拦截 / 拒绝 wait / 智能延长）\n"
                        + "- [x] 验证 web_search / web_fetch 重构\n"
                        + "- [-] 汇总验证报告并清理测试产物");

        List<TaskItem> after = store.getTasks(9L);
        check("U4d 更新成功", r.applied(), String.valueOf(r.error()));
        check("U4d 总数仍为 6（没翻倍）", after != null && after.size() == 6, String.valueOf(after));
        check("U4d 编号全部复用", after != null
                        && "T1".equals(after.get(0).id) && "T6".equals(after.get(5).id),
                String.valueOf(after));
        check("U4d 描述已按新清单更新", after != null
                && after.get(0).description.startsWith("验证 word_edit"), String.valueOf(after));
        check("U4d 无保留告警", r.keptTexts().isEmpty(), String.valueOf(r.keptTexts()));
        check("U4d 已完成 5 项", r.completed() == 5, String.valueOf(r.completed()));
    }

    /** U5：快照与回显格式 */
    private static void testSnapshotAndAck() {
        TaskProgressStore store = new TaskProgressStore(config());
        store.putTasks(5L, tasks(
                item("T1", "建表", TaskStatus.COMPLETED),
                item("T2", "写接口", TaskStatus.IN_PROGRESS),
                item("T3", "写前端")));

        String snapshot = store.snapshotLine(5L);
        check("U5 快照有内容", snapshot != null && !snapshot.isBlank(), String.valueOf(snapshot));
        check("U5 快照含进度", snapshot != null && snapshot.contains("已完成 1/3"), String.valueOf(snapshot));
        check("U5 快照含进行中", snapshot != null && snapshot.contains("进行中「写接口」"), String.valueOf(snapshot));

        check("U5 无清单时快照为 null", store.snapshotLine(999L) == null, "非 null");
    }

    /** U6：开关关闭后不更新 */
    private static void testDisabledConfig() {
        TaskProgressConfig cfg = config();
        cfg.setEnabled(false);
        TaskProgressStore store = new TaskProgressStore(cfg);
        store.putTasks(6L, tasks(item("T1", "任务")));

        TaskProgressStore.ApplyResult r = store.applyProgress(6L, "- [x] 任务");
        check("U6 关闭时不更新", !r.applied(), "竟然更新了");
        check("U6 提示已关闭", r.error() != null && r.error().contains("关闭"), String.valueOf(r.error()));
    }

    // ==================== 辅助 ====================

    private static TaskProgressConfig config() {
        TaskProgressConfig cfg = new TaskProgressConfig();
        cfg.setEnabled(true);
        cfg.setMaxLines(20);
        cfg.setMaxLineLength(120);
        return cfg;
    }

    private static TaskItem item(String id, String desc) {
        return item(id, desc, TaskStatus.PENDING);
    }

    private static TaskItem item(String id, String desc, TaskStatus status) {
        return new TaskItem(id, desc, TaskPriority.MEDIUM, new ArrayList<>(), null, status);
    }

    private static List<TaskItem> tasks(TaskItem... items) {
        return new ArrayList<>(List.of(items));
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
