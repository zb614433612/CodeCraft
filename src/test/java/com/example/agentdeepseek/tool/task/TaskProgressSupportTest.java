package com.example.agentdeepseek.tool.task;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.util.ArrayList;
import java.util.List;

/**
 * 搭车字段的「提取 → 剥离 → 回显」测试。
 *
 * <p>守三件事：</p>
 * <ol>
 *   <li><b>必须剥离</b>：具体工具不能收到 {@code task_progress} 这个陌生参数——否则参数校验/工具实现可能报错；</li>
 *   <li><b>必须回显</b>：成功或失败都要让模型看到一行结果，否则它不知道自己写没写对；</li>
 *   <li><b>必须带快照</b>：成功时要带 {@code ---TASK_JSON---} 清单，前端任务面板靠它实时刷新，
 *       历史回放也靠它还原——不带就是「面板不刷新、刷新页面进度倒退」。</li>
 * </ol>
 */
public class TaskProgressSupportTest {

    private static int passed = 0;
    private static int failed = 0;

    public static void main(String[] args) {
        System.out.println("=== TaskProgressSupportTest 开始 ===");
        try {
            testExtractAndStrip();
            testNoFieldPassthrough();
            testSkipSelfTool();
            testNonTextValue();
            testEmptyList();
            testInvalidFormat();
            testNullConversationStillStrips();
            testAskClarificationExcluded();
            testNoSnapshotOnFailure();
        } finally {
            System.out.println("=== 结束：passed=" + passed + ", failed=" + failed + " ===");
        }
        if (failed > 0) {
            System.exit(1);
        }
    }

    /** S1：带清单 → 更新生效、字段被剥离、回显含进度与结构化快照 */
    private static void testExtractAndStrip() {
        TaskProgressStore store = new TaskProgressStore(config());
        store.putTasks(1L, tasks(item("T1", "建表"), item("T2", "写接口")));
        TaskProgressSupport support = support(store);

        ObjectMapper mapper = new ObjectMapper();
        ObjectNode args = mapper.createObjectNode();
        args.put("action", "read");
        args.put("task_progress", "- [x] 建表\n- [-] 写接口");

        TaskProgressSupport.ConsumeResult result = support.consume("file_explorer", args, 1L);

        check("S1 字段已剥离", !result.arguments().has(TaskProgressSupport.FIELD),
                result.arguments().toString());
        check("S1 业务参数保留", "read".equals(result.arguments().path("action").asText()),
                result.arguments().toString());
        check("S1 有回显", result.ack() != null && result.ack().contains("已完成 1/2"),
                String.valueOf(result.ack()));
        check("S1 状态已更新", store.getTasks(1L).get(0).status == TaskStatus.COMPLETED,
                String.valueOf(store.getTasks(1L).get(0).status));

        // 前端任务面板的核心依赖：回显里必须带结构化清单
        check("S1 回显带 TASK_JSON", result.ack() != null && result.ack().contains("---TASK_JSON---"),
                String.valueOf(result.ack()));
        check("S1 快照含已完成状态", result.ack() != null && result.ack().contains("\"status\":\"completed\""),
                String.valueOf(result.ack()));
        check("S1 快照含进行中状态", result.ack() != null && result.ack().contains("\"status\":\"in_progress\""),
                String.valueOf(result.ack()));
    }

    /** S2：没带字段 → 原样返回，不回显（避免每轮刷屏） */
    private static void testNoFieldPassthrough() {
        TaskProgressStore store = new TaskProgressStore(config());
        TaskProgressSupport support = support(store);

        ObjectMapper mapper = new ObjectMapper();
        ObjectNode args = mapper.createObjectNode();
        args.put("action", "grep");

        TaskProgressSupport.ConsumeResult result = support.consume("file_explorer", args, 2L);

        check("S2 无回显", result.ack() == null, String.valueOf(result.ack()));
        check("S2 参数不变", "grep".equals(result.arguments().path("action").asText()),
                result.arguments().toString());
    }

    /** S3：任务工具自身不处理该字段（它本来也不该收到） */
    private static void testSkipSelfTool() {
        TaskProgressStore store = new TaskProgressStore(config());
        TaskProgressSupport support = support(store);

        ObjectMapper mapper = new ObjectMapper();
        ObjectNode args = mapper.createObjectNode();
        args.put("action", "list");
        args.put("task_progress", "- [x] 随便");

        TaskProgressSupport.ConsumeResult result = support.consume("task_manager", args, 3L);

        check("S3 任务工具不回显", result.ack() == null, String.valueOf(result.ack()));
    }

    /** S4：字段不是文本 → 剥离 + 提示，主流程不受影响 */
    private static void testNonTextValue() {
        TaskProgressStore store = new TaskProgressStore(config());
        TaskProgressSupport support = support(store);

        ObjectMapper mapper = new ObjectMapper();
        ObjectNode args = mapper.createObjectNode();
        args.put("action", "read");
        args.putArray("task_progress").add("数组形式");

        TaskProgressSupport.ConsumeResult result = support.consume("file_explorer", args, 4L);

        check("S4 字段已剥离", !result.arguments().has(TaskProgressSupport.FIELD),
                result.arguments().toString());
        check("S4 提示应为文本", result.ack() != null && result.ack().contains("文本"),
                String.valueOf(result.ack()));
    }

    /** S5：空清单 → 拒绝（不允许清空任务）+ 提示 */
    private static void testEmptyList() {
        TaskProgressStore store = new TaskProgressStore(config());
        store.putTasks(5L, tasks(item("T1", "任务甲")));
        TaskProgressSupport support = support(store);

        ObjectMapper mapper = new ObjectMapper();
        ObjectNode args = mapper.createObjectNode();
        args.put("task_progress", "   ");

        TaskProgressSupport.ConsumeResult result = support.consume("file_explorer", args, 5L);

        check("S5 提示清单为空", result.ack() != null && result.ack().contains("为空"),
                String.valueOf(result.ack()));
        check("S5 任务未被清空", store.getTasks(5L) != null && store.getTasks(5L).size() == 1,
                String.valueOf(store.getTasks(5L)));
    }

    /** S6：格式全错 → 不改动 + 提示格式 */
    private static void testInvalidFormat() {
        TaskProgressStore store = new TaskProgressStore(config());
        store.putTasks(6L, tasks(item("T1", "任务甲")));
        TaskProgressSupport support = support(store);

        ObjectMapper mapper = new ObjectMapper();
        ObjectNode args = mapper.createObjectNode();
        args.put("task_progress", "我今天做了很多事\n还有一点点没做完");

        TaskProgressSupport.ConsumeResult result = support.consume("file_explorer", args, 6L);

        check("S6 提示格式未识别", result.ack() != null && result.ack().contains("格式"),
                String.valueOf(result.ack()));
        check("S6 任务未被改动", store.getTasks(6L).size() == 1, String.valueOf(store.getTasks(6L)));
    }

    /** S7：会话无效时也要剥离字段（否则主工具收到陌生参数，可能校验失败） */
    private static void testNullConversationStillStrips() {
        TaskProgressStore store = new TaskProgressStore(config());
        TaskProgressSupport support = support(store);

        ObjectMapper mapper = new ObjectMapper();
        ObjectNode args = mapper.createObjectNode();
        args.put("action", "read");
        args.put("task_progress", "- [x] 任务");

        TaskProgressSupport.ConsumeResult result = support.consume("file_explorer", args, null);

        check("S7 字段已剥离", !result.arguments().has(TaskProgressSupport.FIELD),
                result.arguments().toString());
        check("S7 提示会话无效", result.ack() != null && result.ack().contains("会话无效"),
                String.valueOf(result.ack()));
    }

    /** S8：提问工具不参与搭车（提问时不夹带进度） */
    private static void testAskClarificationExcluded() {
        TaskProgressStore store = new TaskProgressStore(config());
        TaskProgressSupport support = support(store);

        ObjectMapper mapper = new ObjectMapper();
        ObjectNode args = mapper.createObjectNode();
        args.put("question", "选哪个？");
        args.put("task_progress", "- [x] 任务");

        TaskProgressSupport.ConsumeResult result = support.consume("ask_clarification", args, 9L);

        check("S8 提问工具不回显", result.ack() == null, String.valueOf(result.ack()));
        check("S8 参数原样（不处理）", result.arguments().has(TaskProgressSupport.FIELD),
                result.arguments().toString());
    }

    /** S9：更新失败时不要附带快照（避免每次调用都塞一段无用 JSON） */
    private static void testNoSnapshotOnFailure() {
        TaskProgressStore store = new TaskProgressStore(config());
        TaskProgressSupport support = support(store);

        ObjectMapper mapper = new ObjectMapper();
        ObjectNode args = mapper.createObjectNode();
        args.put("task_progress", "这段不是清单");

        TaskProgressSupport.ConsumeResult result = support.consume("file_explorer", args, 11L);

        check("S9 失败提示存在", result.ack() != null, String.valueOf(result.ack()));
        check("S9 失败不带快照", result.ack() != null && !result.ack().contains("---TASK_JSON---"),
                String.valueOf(result.ack()));
    }

    // ==================== 辅助 ====================

    private static TaskProgressSupport support(TaskProgressStore store) {
        return new TaskProgressSupport(store, null, config(), new TaskListJson(new ObjectMapper()),
                new TaskProgressGuard(config()));
    }

    private static TaskProgressConfig config() {
        TaskProgressConfig cfg = new TaskProgressConfig();
        cfg.setEnabled(true);
        cfg.setMaxLines(20);
        cfg.setMaxLineLength(120);
        return cfg;
    }

    private static TaskItem item(String id, String desc) {
        return new TaskItem(id, desc, TaskPriority.MEDIUM, new ArrayList<>(), null, TaskStatus.PENDING);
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
