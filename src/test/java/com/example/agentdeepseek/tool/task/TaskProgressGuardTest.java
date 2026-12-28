package com.example.agentdeepseek.tool.task;

import com.example.agentdeepseek.config.ToolResultBudgetConfig;
import com.example.agentdeepseek.knowledge.service.projectcontext.TaskLedgerService;
import com.example.agentdeepseek.tool.impl.TaskManagerTool;
import com.example.agentdeepseek.util.ToolResultBudget;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.RecordComponent;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 任务清单提醒（提示型）单测 —— 纯 JUnit，<b>不起 Spring 容器</b>。
 *
 * <p>覆盖 TC-01~TC-30 与 TC-34 共 31 条（TC-31~TC-33 是构建级验证，另在命令层面做）。
 * 全部断言围绕三件事：<b>节奏对</b>（K/M 何时触发、何时归零）、<b>提醒存在</b>
 * （超长结果被裁剪后提醒仍在、包装往返逐字节一致）、<b>不越界</b>
 * （文案逐字、无拦截措辞、配置里没有 mode 开关）。</p>
 *
 * <p>装配方式：直接 new 配置/Guard/Store/Support —— 与同包既有的两个 main 风格测试保持同一写法。
 * 注意：<b>改配置后必须重建实例</b>，所以改配置的用例一律用局部 config + 新建 Guard。</p>
 */
public class TaskProgressGuardTest {

    // ---------- 产品定稿文案（01-product.md §4.2 / §4.3 / §13.1，逐字，禁止改写）----------

    private static final String K1_TEXT = "[任务清单] 已 3 次推进型调用仍无清单。若需 3 步以上："
            + "先 task_manager create 建清单，每完成一步用其它工具搭 task_progress 打勾（task_manager 不接受 task_progress）。";

    private static final String K2_TEXT_6 = "[任务清单] 仍无清单（已 6 次推进型调用）。建清单用 task_manager create，"
            + "打勾用其它工具搭 task_progress（或用 task_manager batch_complete 补记）。小任务请忽略本条。";

    private static final String K2_TEXT_9 = "[任务清单] 仍无清单（已 9 次推进型调用）。建清单用 task_manager create，"
            + "打勾用其它工具搭 task_progress（或用 task_manager batch_complete 补记）。小任务请忽略本条。";

    private static final String M1_TEXT = "[任务进度] 清单尚有 3/3 项未完成，已 6 次推进型调用未更新进度。"
            + "完成一步就用其它工具搭 task_progress 打勾（或 task_manager batch_complete 补记）。";

    private static final String OPENING_RULE_TEXT =
            "3 步以上的任务先 task_manager create 建清单；每完成一步用其它工具搭 task_progress 打勾（或 task_manager batch_complete 补记）；task_manager 不接受该字段。";

    private static final List<String> DEFAULT_PUSH_TOOLS = List.of(
            "file_writer", "command", "git", "desktop", "browser", "agent", "agent_invoke", "schedule_task");

    private static final List<String> NON_PUSH_TOOLS = List.of(
            "file_explorer", "read_tool_result", "chat_attachment", "web_fetch",
            "http_request", "task_manager", "ask_clarification", "skill");

    private TaskProgressConfig cfg;
    private TaskProgressGuard guard;
    private TaskProgressStore store;
    private TaskProgressSupport support;

    @BeforeEach
    void setUp() {
        cfg = newConfig();
        guard = new TaskProgressGuard(cfg);
        store = new TaskProgressStore(cfg);
        support = new TaskProgressSupport(store, Mockito.mock(TaskLedgerService.class), cfg,
                new TaskListJson(new ObjectMapper()), guard);
    }

    // ==================== TC-01 ~ TC-17（用例名与 05-dev-design §8 逐字一致）====================

    /** TC-01 / A-1：无清单时第 3、6、9 次提醒，第 4、5 次不提醒，提醒后计数不清零 */
    @Test
    void kBranchFiresAtThresholdAndNotReset() {
        String[] texts = new String[11];
        for (int i = 1; i <= 10; i++) {
            TaskProgressGuard.ReminderResult r = guard.reminderFor(1L, "file_writer", "call_" + i, null);
            texts[i] = r.text();
            assertFalse(r.clearResidual(), "无清单不应要求清空（第 " + i + " 次）");
        }
        assertNull(texts[1]);
        assertNull(texts[2]);
        assertEquals(K1_TEXT, texts[3], "第 3 次应是 K-1");
        assertNull(texts[4]);
        assertNull(texts[5]);
        assertEquals(K2_TEXT_6, texts[6], "第 6 次应是 K-2 且含「已 6 次」");
        assertNull(texts[7]);
        assertNull(texts[8]);
        assertEquals(K2_TEXT_9, texts[9], "第 9 次应是 K-2 且含「已 9 次」");
        assertNull(texts[10]);
        assertEquals(10, guard.snapshotOf(1L).kCount(), "提醒后不清零，计数继续累加");
        assertFalse(TaskProgressGuard.hasUnfinished(null), "空清单必须 null 安全，不抛 NPE");
    }

    /** TC-02 / A-2：有未完成清单时第 6 次才提醒；状态按会话维度隔离 */
    @Test
    void mBranchFiresAtThreshold() {
        List<TaskItem> tasks = unfinished3();
        for (int i = 1; i <= 5; i++) {
            assertNull(guard.reminderFor(2L, "command", "call_" + i, tasks).text(), "第 " + i + " 次不该提醒");
        }
        TaskProgressGuard.ReminderResult sixth = guard.reminderFor(2L, "command", "call_6", tasks);
        assertEquals(M1_TEXT, sixth.text());
        assertTrue(sixth.text().contains("3/3"), "应含 u/t = 3/3");
        assertTrue(sixth.text().contains("已 6 次推进型调用未更新进度"));
        assertTrue(sixth.text().startsWith("[任务进度]"));
        assertEquals(6, guard.snapshotOf(2L).mCount());
        assertEquals(0, guard.snapshotOf(2L).kCount(), "K/M 分支互斥");

        // 跨会话隔离：另一个会话独立计数，互不串
        for (int i = 1; i <= 3; i++) {
            guard.reminderFor(102L, "file_writer", "c10_" + i, null);
        }
        assertEquals(3, guard.snapshotOf(102L).kCount());
        assertEquals(6, guard.snapshotOf(2L).mCount());
        assertEquals(0, guard.snapshotOf(2L).kCount());
    }

    /** TC-03 / A-2：一次成功的进度更新把 M 归零（不是继续累加到 11） */
    @Test
    void progressAppliedResetsM() {
        List<TaskItem> tasks = unfinished3();
        for (int i = 1; i <= 5; i++) {
            assertNull(guard.reminderFor(3L, "command", "call_" + i, tasks).text());
        }
        assertEquals(5, guard.snapshotOf(3L).mCount());
        assertFalse(guard.onProgressApplied(3L, tasks), "清单里还有未完成项 → 不需要清空残留");
        assertEquals(0, guard.snapshotOf(3L).mCount(), "进度更新后 M 归零");

        for (int i = 1; i <= 5; i++) {
            assertNull(guard.reminderFor(3L, "command", "call_b" + i, tasks).text());
        }
        TaskProgressGuard.ReminderResult sixth = guard.reminderFor(3L, "command", "call_b6", tasks);
        assertEquals(M1_TEXT, sixth.text(), "归零后第 6 次仍是 m=6，不是 m=11");
    }

    /** TC-04 / 归零表：清单全 COMPLETED → K=M=0 并清空残留清单（本次照常计入） */
    @Test
    void allCompletedResetsBothAndClearsResidual() {
        List<TaskItem> done = allCompleted3();
        TaskProgressGuard.ReminderResult r = guard.reminderFor(4L, "file_writer", "call_1", done);
        assertNull(r.text());
        assertTrue(r.clearResidual(), "全 COMPLETED 时要求清空残留清单");
        assertEquals(1, guard.snapshotOf(4L).kCount(), "归零后本次调用照常计入");
        assertEquals(0, guard.snapshotOf(4L).mCount());

        store.putTasks(4L, done);
        assertNull(support.reminderFor(4L, "file_writer", "call_2"));
        assertNull(store.getTasks(4L), "走 Support 路径后残留清单应被清空");
        assertTrue(guard.onProgressApplied(4L, done), "全 COMPLETED 的清单应返回 true");
    }

    /** TC-05 / A-3：只读工具与任务工具都不计数 */
    @Test
    void readOnlyAndExcludedToolsNotCounted() {
        for (String tool : NON_PUSH_TOOLS) {
            for (int i = 1; i <= 3; i++) {
                TaskProgressGuard.ReminderResult r = guard.reminderFor(5L, tool, tool + "_" + i, null);
                assertNull(r.text(), tool + " 不该触发提醒");
                assertFalse(r.clearResidual());
            }
        }
        assertEquals(0, guard.snapshotOf(5L).kCount());
        assertEquals(0, guard.snapshotOf(5L).mCount());
    }

    /** TC-06 / A-5：同一 tool_call_id 只计数一次，且返回同一决定 */
    @Test
    void sameToolCallIdIsIdempotent() {
        guard.reminderFor(6L, "file_writer", "c1", null);
        guard.reminderFor(6L, "file_writer", "c2", null);
        assertEquals(2, guard.snapshotOf(6L).kCount());

        TaskProgressGuard.ReminderResult first = guard.reminderFor(6L, "file_writer", "call_dup", null);
        assertEquals(K1_TEXT, first.text(), "第 3 次（首次落在阈值上）应返回 K-1");
        for (int i = 0; i < 4; i++) {
            TaskProgressGuard.ReminderResult again = guard.reminderFor(6L, "file_writer", "call_dup", null);
            assertEquals(first.text(), again.text(), "重放应返回完全相同的文本");
            assertEquals(first.clearResidual(), again.clearResidual());
        }
        assertEquals(3, guard.snapshotOf(6L).kCount(), "同一 tool_call_id 只计数一次");
    }

    /** TC-07 / A-4：超长结果被体积预算裁剪后，提醒仍完整存在（注入点在裁剪之后） */
    @Test
    void reminderSurvivesBudgetTruncation() {
        ToolResultBudget budget = new ToolResultBudget(new ToolResultBudgetConfig());
        String raw = longCommandOutput();
        String trimmed = budget.apply("command", raw, "tc1");
        assertTrue(ToolResultBudget.isTruncated(trimmed), "前置有效：raw 确实被裁剪了");

        String reminder = M1_TEXT;
        String out = TaskProgressGuard.appendReminder(trimmed, reminder);
        assertTrue(out.startsWith(trimmed), "前段不变");
        assertTrue(out.endsWith(reminder), "提醒完整存在，没被预算裁掉");
        assertEquals(1, countOccurrences(out, "[任务进度]"), "提醒只出现 1 次");
        assertTrue(out.length() > trimmed.length());
        assertFalse(out.endsWith("\n"), "末尾不得引入换行（前缀缓存/往返还原的前提）");
    }

    /** TC-08 / A-6：包装 → 剥包装 与原始 content 逐字节相等（前缀不破） */
    @Test
    void wrapperRoundTripIsByteIdentical() throws Exception {
        String content = "正文行1\n正文行2\n" + M1_TEXT;
        assertFalse(content.endsWith("\n"), "样例本身不能以换行结尾");

        Class<?> tlmClass = Class.forName("com.example.agentdeepseek.chat.service.ToolLoopManager");
        Constructor<?> ctor = null;
        for (Constructor<?> c : tlmClass.getDeclaredConstructors()) {
            if (c.getParameterCount() == 3) {
                ctor = c;
                break;
            }
        }
        assertNotNull(ctor, "ToolLoopManager 应有 3 参兼容构造器");
        Object tlm = ctor.newInstance(null, null, null);
        Method format = tlmClass.getMethod("formatToolResult", String.class, String.class);
        String wrapped = (String) format.invoke(tlm, content, "command");

        Class<?> cbClass = Class.forName("com.example.agentdeepseek.chat.service.impl.ContextBuilder");
        Object cb = Mockito.mock(cbClass);
        Method strip = cbClass.getDeclaredMethod("stripToolResultWrapper", String.class);
        strip.setAccessible(true);
        String back = (String) strip.invoke(cb, wrapped);

        assertEquals(content, back, "剥包装必须与原始 content 逐字节相等");
        assertEquals(content.length(), back.length());
        assertTrue(back.endsWith(M1_TEXT));
        assertFalse(back.endsWith("\n"));

        // 二次往返仍相等
        String wrappedAgain = (String) format.invoke(tlm, back, "command");
        assertEquals(content, strip.invoke(cb, wrappedAgain));
    }

    /** TC-09 / A-7：未授权 task_manager 时 K 分支静默，但计数照常；授权恢复后重新生效 */
    @Test
    void unauthorizedTaskManagerSuppressesK() {
        guard.noteAuthorization(9L, List.of("file_writer"));
        assertFalse(guard.snapshotOf(9L).taskManagerAllowed());

        for (int i = 1; i <= 6; i++) {
            assertNull(guard.reminderFor(9L, "file_writer", "c" + i, null).text(),
                    "未授权时第 " + i + " 次不注入");
        }
        assertEquals(6, guard.snapshotOf(9L).kCount(), "只抑制注入，不抑制计数");

        guard.noteAuthorization(9L, null);
        assertTrue(guard.snapshotOf(9L).taskManagerAllowed(), "白名单为 null → 视为放行");
        guard.reminderFor(9L, "file_writer", "c7", null);
        guard.reminderFor(9L, "file_writer", "c8", null);
        assertEquals(K2_TEXT_9, guard.reminderFor(9L, "file_writer", "c9", null).text());
        assertEquals(9, guard.snapshotOf(9L).kCount());
    }

    /** TC-10 / A-8：开局规则逐字 117 字符，且挂在 task_manager 工具描述末尾 */
    @Test
    void openingRulePresentInTaskManagerDescription() {
        assertEquals(OPENING_RULE_TEXT, TaskManagerTool.OPENING_RULE, "开局规则必须与产品定稿逐字一致");
        assertEquals(117, TaskManagerTool.OPENING_RULE.length(), "常量本体 117 字符");

        TaskManagerTool tool = new TaskManagerTool(new ObjectMapper(), null, store,
                new TaskListJson(new ObjectMapper()));
        String desc = tool.getDescription();
        assertTrue(desc.endsWith(TaskManagerTool.OPENING_RULE), "描述应以开局规则结尾");
        assertEquals('\n', desc.charAt(desc.length() - TaskManagerTool.OPENING_RULE.length() - 1),
                "开局规则应独立成行（前面是换行）");
        assertFalse(desc.contains("---TASK_JSON---"), "描述里不得带清单快照块");

        // 拦截类措辞只扫「新增的那句」：既有描述文本（note 的 reason 缺失会被直接拒绝）本就含「拒绝」二字
        for (String word : new String[]{"拒绝", "阻断", "强制", "熔断", "不允许执行"}) {
            assertFalse(TaskManagerTool.OPENING_RULE.contains(word), "开局规则不得含「" + word + "」");
        }
        assertFalse(TaskManagerTool.OPENING_RULE.isBlank());
    }

    /** TC-11 / FR-6：静默超过 idle 阈值 → 计数归零（recentByCallId 保留） */
    @Test
    void idleResetClearsCounters() {
        long[] now = {System.currentTimeMillis()};
        guard.useClock(() -> now[0]);
        guard.reminderFor(11L, "file_writer", "c1", null);
        guard.reminderFor(11L, "file_writer", "c2", null);
        assertEquals(2, guard.snapshotOf(11L).kCount());

        now[0] += 11 * 60_000L;
        assertNull(guard.reminderFor(11L, "file_writer", "c3", null).text(),
                "idle 归零后本次照常计入为 1，不该触发 K-1");
        assertEquals(1, guard.snapshotOf(11L).kCount());
        assertEquals(0, guard.snapshotOf(11L).mCount());

        // 旧 tool_call_id 重放：仍返回缓存的上次决定，且不重新计数
        TaskProgressGuard.ReminderResult replay = guard.reminderFor(11L, "file_writer", "c1", null);
        assertNull(replay.text());
        assertEquals(1, guard.snapshotOf(11L).kCount());
    }

    /** TC-12 / A-P1：三份文案与产品定稿逐字一致、均 ≤120 字符、无快照块；K-1 的「3 步以上」不参与替换 */
    @Test
    void messageTextMatchesProductSpec() {
        // K-1（第 3 次）
        TaskProgressGuard g1 = new TaskProgressGuard(cfg);
        String k1 = null;
        for (int i = 1; i <= 3; i++) {
            k1 = g1.reminderFor(121L, "file_writer", "k1_" + i, null).text();
        }
        assertEquals(K1_TEXT, k1, "K-1 必须与 §4.2 定稿逐字一致");
        assertEquals(118, k1.length(), "K-1 实测 118 字符");

        // K-2（第 6 次）
        TaskProgressGuard g2 = new TaskProgressGuard(cfg);
        String k2 = null;
        for (int i = 1; i <= 6; i++) {
            k2 = g2.reminderFor(122L, "file_writer", "k2_" + i, null).text();
        }
        assertEquals(K2_TEXT_6, k2, "K-2 必须与 §4.2 定稿逐字一致");
        assertTrue(k2.length() <= 120, "K-2 整条 ≤120 字符（实测 " + k2.length() + "）");

        // M-1（第 6 次）
        TaskProgressGuard g3 = new TaskProgressGuard(cfg);
        String m1 = null;
        for (int i = 1; i <= 6; i++) {
            m1 = g3.reminderFor(123L, "command", "m1_" + i, unfinished3()).text();
        }
        assertEquals(M1_TEXT, m1, "M-1 必须与 §4.3 定稿逐字一致");
        assertEquals(100, m1.length(), "M-1 实测 100 字符");

        for (String text : new String[]{k1, k2, m1}) {
            assertTrue(text.length() <= 120, "单条提醒整条 ≤120 字符");
            assertFalse(text.contains("---TASK_JSON---"), "提醒里不得带清单快照块");
            for (String word : new String[]{"系统提示", "阈值", "配置项", "实验"}) {
                assertFalse(text.contains(word), "提醒不解释机制：不得含「" + word + "」");
            }
        }

        // kThreshold 改成 5：K-1 的「若需 3 步以上」仍是 3（固定文案，不是占位符）
        TaskProgressConfig c5 = newConfig();
        c5.getGuard().setKThreshold(5);
        TaskProgressGuard g5 = new TaskProgressGuard(c5);
        String k1at5 = null;
        for (int i = 1; i <= 5; i++) {
            k1at5 = g5.reminderFor(124L, "file_writer", "k5_" + i, null).text();
        }
        assertNotNull(k1at5);
        assertTrue(k1at5.contains("若需 3 步以上"), "「3 步以上」是固定文案，不随阈值变");
        assertTrue(k1at5.contains("已 5 次推进型调用仍无清单"), "占位符 N 取当前计数");
    }

    /** TC-13 / A-P6、A-P7：阈值与名单由配置驱动（改配置必须重建实例） */
    @Test
    void configDrivesRhythm() {
        // ① kThreshold = 5
        TaskProgressConfig c1 = newConfig();
        c1.getGuard().setKThreshold(5);
        TaskProgressGuard g1 = new TaskProgressGuard(c1);
        String k1 = null;
        for (int i = 1; i <= 5; i++) {
            k1 = g1.reminderFor(131L, "file_writer", "a" + i, null).text();
        }
        assertNotNull(k1);
        assertTrue(k1.contains("已 5 次推进型调用仍无清单") && k1.contains("若需 3 步以上"),
                "第 5 次提醒且用 K-1");

        // ② pushTools 为空 → 永不计数
        TaskProgressConfig c2 = newConfig();
        c2.getGuard().setPushTools(List.of());
        TaskProgressGuard g2 = new TaskProgressGuard(c2);
        for (int i = 1; i <= 9; i++) {
            assertNull(g2.reminderFor(132L, "command", "b" + i, null).text());
        }
        assertEquals(0, g2.snapshotOf(132L).kCount());

        // ③ mThreshold = 2
        TaskProgressConfig c3 = newConfig();
        c3.getGuard().setMThreshold(2);
        TaskProgressGuard g3 = new TaskProgressGuard(c3);
        List<TaskItem> tasks = unfinished3();
        assertNull(g3.reminderFor(133L, "command", "c1", tasks).text());
        String m = g3.reminderFor(133L, "command", "c2", tasks).text();
        assertNotNull(m);
        assertTrue(m.contains("已 2 次推进型调用未更新进度"), "m 取实际计数，不写死 6");

        // ④ idleResetMinutes = 1
        TaskProgressConfig c4 = newConfig();
        c4.getGuard().setIdleResetMinutes(1);
        TaskProgressGuard g4 = new TaskProgressGuard(c4);
        long[] now = {System.currentTimeMillis()};
        g4.useClock(() -> now[0]);
        g4.reminderFor(134L, "file_writer", "d1", null);
        g4.reminderFor(134L, "file_writer", "d2", null);
        assertEquals(2, g4.snapshotOf(134L).kCount());
        now[0] += 2 * 60_000L;
        g4.reminderFor(134L, "file_writer", "d3", null);
        assertEquals(1, g4.snapshotOf(134L).kCount(), "idleResetMinutes=1 → 2 分钟即归零");
    }

    /** TC-14 / A-10：文案无拦截类措辞；判定结果里没有「是否继续执行」语义字段 */
    @Test
    void noInterceptionWords() {
        String[] templates = {TaskProgressGuard.K1, TaskProgressGuard.K2, TaskProgressGuard.M1};
        for (String t : templates) {
            for (String word : new String[]{"拒绝", "阻断", "强制", "熔断", "不允许执行"}) {
                assertFalse(t.contains(word), "文案不得含「" + word + "」");
            }
            assertFalse(t.contains("---TASK_JSON---"), "文案不得带清单快照块");
        }

        Set<String> components = new HashSet<>();
        for (RecordComponent rc : TaskProgressGuard.ReminderResult.class.getRecordComponents()) {
            components.add(rc.getName());
        }
        for (String name : components) {
            String lower = name.toLowerCase();
            assertFalse(lower.contains("allow") || lower.contains("blocked")
                            || lower.contains("continue") || lower.contains("enforce"),
                    "ReminderResult 不应有强制语义字段: " + name);
        }
        assertEquals(Set.of("text", "clearResidual"), components);
    }

    /** TC-15：无会话 / 名单外工具 → Support 返回 null 且不计数 */
    @Test
    void supportReminderForNullConversation() {
        assertNull(support.reminderFor(null, "file_writer", "call_1"));
        assertNull(support.reminderFor(1L, "file_explorer", "call_2"));
        assertEquals(0, guard.snapshotOf(null).kCount());
        assertEquals(0, guard.snapshotOf(1L).kCount());
        assertFalse(guard.hasState(1L), "名单外工具不该留下计数状态");
    }

    /** TC-16：搭车进度更新成功 → M 归零；全 COMPLETED 时清空残留清单；回显语义不变 */
    @Test
    void supportConsumeResetsGuard() {
        store.putTasks(1L, unfinished3());
        for (int i = 1; i <= 5; i++) {
            guard.reminderFor(1L, "command", "m" + i, store.getTasks(1L));
        }
        assertEquals(5, guard.snapshotOf(1L).mCount());

        ObjectMapper mapper = new ObjectMapper();
        ObjectNode args = mapper.createObjectNode();
        args.put("task_progress", "- [-] 任务1\n- [ ] 任务2\n- [ ] 任务3");
        TaskProgressSupport.ConsumeResult result = support.consume("file_writer", args, 1L);
        assertEquals(0, guard.snapshotOf(1L).mCount(), "进度更新成功后 M 归零");
        assertNotNull(result.ack(), "回显语义不变，仍给一行结果");
        assertTrue(result.ack().contains("已完成"));

        // 清单全 COMPLETED 的搭车更新 → 残留清单被清空
        store.putTasks(1L, allCompleted3());
        ObjectNode allArgs = mapper.createObjectNode();
        allArgs.put("task_progress", "- [x] 任务1\n- [x] 任务2\n- [x] 任务3");
        support.consume("file_writer", allArgs, 1L);
        assertNull(store.getTasks(1L), "全 COMPLETED 后残留清单应被清空");
    }

    /** TC-17：惰性清理 —— 过期会话状态被清，未过期的不受影响 */
    @Test
    void expiredStatesSweptLazily() {
        long[] now = {1_000_000L};
        guard.useClock(() -> now[0]);
        guard.reminderFor(17L, "file_writer", "c17", null);
        assertTrue(guard.hasState(17L));

        now[0] += 31 * 60_000L;                      // 前推 31 分钟（越过 30 分钟阈值 + 60s 节流）
        guard.reminderFor(18L, "file_writer", "c18", null);
        assertFalse(guard.hasState(17L), "过期会话的状态应被清掉");
        assertEquals(0, guard.snapshotOf(17L).kCount());
        assertEquals(1, guard.snapshotOf(18L).kCount(), "新会话正常计数");

        now[0] += 61_000L;                           // 再过 61 秒：18L 只静默了 61 秒，不该被清
        guard.reminderFor(18L, "file_writer", "c18b", null);
        assertEquals(2, guard.snapshotOf(18L).kCount(), "未过期会话状态保留");
    }

    // ==================== TC-18 ~ TC-30、TC-34（边界与配置用例）====================

    /** TC-18 / S-5：会话 ID 非法（null / 0 / 负数）不计数、不留状态 */
    @Test
    void conversationIdNonPositiveNotCounted() {
        for (Long cid : new Long[]{null, 0L, -1L}) {
            for (int i = 1; i <= 6; i++) {
                assertNull(guard.reminderFor(cid, "file_writer", "c" + i, null).text());
            }
        }
        assertEquals(0, guard.snapshotOf(0L).kCount());
        assertEquals(0, guard.snapshotOf(-1L).kCount());
        assertFalse(guard.hasState(0L));
        assertFalse(guard.hasState(-1L));
    }

    /** TC-19：搭车开关关闭时提醒静默且不计数（依赖一致性保护，不是 mode 开关） */
    @Test
    void disabledSwitchKeepsSilent() {
        TaskProgressConfig c = newConfig();
        c.setEnabled(false);
        TaskProgressGuard g = new TaskProgressGuard(c);
        for (int i = 1; i <= 6; i++) {
            assertNull(g.reminderFor(19L, "file_writer", "c" + i, null).text());
        }
        assertEquals(0, g.snapshotOf(19L).kCount());
        g.noteAuthorization(19L, List.of("file_writer"));
        assertFalse(g.onProgressApplied(19L, unfinished3()));
        assertEquals(0, g.snapshotOf(19L).kCount());
    }

    /** TC-20：阈值为 0 / 负数时不注入，也不能抛 % 0 异常 */
    @Test
    void nonPositiveThresholdNeverInjects() {
        TaskProgressConfig c1 = newConfig();
        c1.getGuard().setKThreshold(0);
        TaskProgressGuard g1 = new TaskProgressGuard(c1);
        for (int i = 1; i <= 4; i++) {
            assertNull(g1.reminderFor(201L, "file_writer", "a" + i, null).text());
        }

        TaskProgressConfig c2 = newConfig();
        c2.getGuard().setKThreshold(-1);
        TaskProgressGuard g2 = new TaskProgressGuard(c2);
        for (int i = 1; i <= 4; i++) {
            assertNull(g2.reminderFor(202L, "file_writer", "b" + i, null).text());
        }

        TaskProgressConfig c3 = newConfig();
        c3.getGuard().setMThreshold(0);
        TaskProgressGuard g3 = new TaskProgressGuard(c3);
        for (int i = 1; i <= 7; i++) {
            assertNull(g3.reminderFor(203L, "command", "c" + i, unfinished3()).text());
        }
    }

    /** TC-21：名单为空 / 为 null / guard 配置缺失 —— 都不 NPE，兜底默认名单生效 */
    @Test
    void pushToolsEmptyOrNullNeverCounts() {
        // ① 名单空
        TaskProgressConfig c1 = newConfig();
        c1.getGuard().setPushTools(List.of());
        TaskProgressGuard g1 = new TaskProgressGuard(c1);
        for (int i = 1; i <= 9; i++) {
            assertNull(g1.reminderFor(211L, "command", "a" + i, null).text());
        }
        assertEquals(0, g1.snapshotOf(211L).kCount());

        // ② 名单 null
        TaskProgressConfig c2 = newConfig();
        c2.getGuard().setPushTools(null);
        TaskProgressGuard g2 = new TaskProgressGuard(c2);
        for (int i = 1; i <= 9; i++) {
            assertNull(g2.reminderFor(212L, "command", "b" + i, null).text());
        }
        assertEquals(0, g2.snapshotOf(212L).kCount());

        // ③ guard 配置整个为 null → 兜底默认 8 项名单与默认阈值，第 3 次出 K-1
        TaskProgressConfig c3 = newConfig();
        c3.setGuard(null);
        TaskProgressGuard g3 = new TaskProgressGuard(c3);
        assertNull(g3.reminderFor(213L, "command", "c1", null).text());
        assertNull(g3.reminderFor(213L, "command", "c2", null).text());
        assertEquals(K1_TEXT, g3.reminderFor(213L, "command", "c3", null).text(),
                "兜底 new Guard() 使默认 8 项名单生效");
    }

    /** TC-22 / S-4：null / 空清单安全，走 K 分支；空清单不算「全部完成」 */
    @Test
    void nullOrEmptyTaskListIsSafe() {
        assertFalse(TaskProgressGuard.hasUnfinished(null));
        assertEquals(0, TaskProgressGuard.countUnfinished(null));
        assertFalse(TaskProgressGuard.hasUnfinished(List.of()));
        assertEquals(0, TaskProgressGuard.countUnfinished(List.of()));

        assertNull(guard.reminderFor(221L, "file_writer", "c1", null).text());
        assertNull(guard.reminderFor(221L, "file_writer", "c2", null).text());
        assertEquals(K1_TEXT, guard.reminderFor(221L, "file_writer", "c3", List.of()).text(),
                "空清单走 K 分支（不是 M）");
        assertNull(guard.reminderFor(221L, "file_writer", "c4", List.of()).text());
        assertEquals(4, guard.snapshotOf(221L).kCount());
        assertEquals(0, guard.snapshotOf(221L).mCount(), "空清单不该走 M 分支");

        assertFalse(guard.onProgressApplied(221L, null), "空清单不算全部完成，不得误清残留");
        assertFalse(guard.onProgressApplied(221L, List.of()));
    }

    /** TC-23 / S-8：被授权拒绝的调用也计数（授权记录在拒绝分支之前）——固化当前口径 */
    @Test
    void unauthorizedToolCallStillCounts() {
        guard.noteAuthorization(23L, List.of("file_writer"));
        for (int i = 1; i <= 6; i++) {
            assertNull(guard.reminderFor(23L, "command", "c" + i, null).text(),
                    "未授权 task_manager → K 分支静默");
        }
        assertEquals(6, guard.snapshotOf(23L).kCount(), "被拒绝的调用也计数（口径固化）");
        assertFalse(guard.snapshotOf(23L).taskManagerAllowed());
    }

    /** TC-24：tool_call_id 非法（null / 空白 / 字面量 "null"）时不计数、不入 LRU */
    @Test
    void blankOrLiteralNullCallIdNotCounted() {
        for (String id : new String[]{null, "", "   ", "null"}) {
            for (int i = 1; i <= 4; i++) {
                assertNull(guard.reminderFor(24L, "file_writer", id, null).text());
            }
        }
        assertEquals(0, guard.snapshotOf(24L).kCount());
        assertFalse(guard.hasState(24L));
    }

    /** TC-25 / S-6：默认推进型名单恰为 8 项，顺序与 00-requirement §3.3 一致 */
    @Test
    void defaultPushToolsExactlyEight() {
        List<String> actual = new TaskProgressConfig().getGuard().getPushTools();
        assertEquals(8, actual.size());
        assertEquals(DEFAULT_PUSH_TOOLS, actual, "名单与顺序都要与需求一致");
        for (String tool : NON_PUSH_TOOLS) {
            assertFalse(actual.contains(tool), "不计数工具不该在名单里: " + tool);
        }
    }

    /** TC-26 / A-P6：第 12 次仍有提醒，m 取实际计数；u/t 随清单快照变化 */
    @Test
    void mReminderAtTwelfthStillHolds() {
        List<TaskItem> five = unfinished5();
        String sixth = null;
        for (int i = 1; i <= 6; i++) {
            sixth = guard.reminderFor(26L, "command", "c" + i, five).text();
        }
        assertNotNull(sixth);
        assertTrue(sixth.contains("5/5") && sixth.contains("已 6 次"));

        List<TaskItem> mixed = mixed1of5();
        String twelfth = null;
        for (int i = 7; i <= 12; i++) {
            twelfth = guard.reminderFor(26L, "command", "c" + i, mixed).text();
        }
        assertNotNull(twelfth, "第 12 次仍应提醒");
        assertTrue(twelfth.contains("1/5"), "u/t 随快照变化");
        assertTrue(twelfth.contains("已 12 次推进型调用未更新进度"), "m 取实际计数，不写死 6");
        assertTrue(twelfth.startsWith("[任务进度]"));
    }

    /** TC-27：appendReminder 的边界（空 content / 空 reminder / 只加一个中间换行） */
    @Test
    void appendReminderEdgeCases() {
        String r = M1_TEXT;
        assertEquals(r, TaskProgressGuard.appendReminder(null, r));
        assertEquals(r, TaskProgressGuard.appendReminder("", r));
        assertEquals("正文", TaskProgressGuard.appendReminder("正文", null));
        assertEquals("正文", TaskProgressGuard.appendReminder("正文", "   "));
        String out = TaskProgressGuard.appendReminder("正文", r);
        assertEquals("正文\n" + r, out);
        assertFalse(out.endsWith("\n"), "末尾不引入换行");
        assertEquals(1, countOccurrences(out, "\n"), "只加一个中间换行");
    }

    /** TC-28 / N-2②：kThreshold=1 时，归零那次会同时清空并注入 K-1（固有语义，不得断言 text==null） */
    @Test
    void kThresholdOneClearsAndReminds() {
        TaskProgressConfig c = newConfig();
        c.getGuard().setKThreshold(1);
        TaskProgressGuard g = new TaskProgressGuard(c);
        TaskProgressGuard.ReminderResult result = g.reminderFor(28L, "file_writer", "c1", allCompleted3());
        assertTrue(result.clearResidual());
        assertEquals(1, g.snapshotOf(28L).kCount());
        assertEquals(0, g.snapshotOf(28L).mCount());
        assertNotNull(result.text());
        assertEquals(K1_TEXT.replace("已 3 次", "已 1 次"), result.text(),
                "归零后本次照常计数且 1 % 1 == 0 → K-1，占位符 N 取实际计数 1");
    }

    /** TC-29 / N-2①：同一 tool_call_id 重放时 clearResidual 仍为真 → 再次清空，幂等无害 */
    @Test
    void clearResidualReplayIsIdempotent() {
        store.putTasks(29L, allCompleted3());
        assertNull(support.reminderFor(29L, "file_writer", "c_dup"));
        assertNull(store.getTasks(29L));
        assertEquals(1, guard.snapshotOf(29L).kCount());

        assertNull(support.reminderFor(29L, "file_writer", "c_dup"), "重放不抛异常、不产生新提醒");
        assertNull(store.getTasks(29L), "再次清空仍是空清单（幂等）");
        assertEquals(1, guard.snapshotOf(29L).kCount(), "重放不重复计数");
    }

    /** TC-30：判定 → 清空 → 返回的时序（清空发生在判定之后、返回之前） */
    @Test
    void supportReminderForTimingOrder() {
        store.putTasks(30L, allCompleted3());
        assertNull(support.reminderFor(30L, "file_writer", "c_1"), "首次：全完成 → 清空且不计入提醒");
        assertNull(store.getTasks(30L), "清空发生在判定之后、返回之前");
        assertEquals(1, guard.snapshotOf(30L).kCount(), "归零后本次照常计入");

        assertNull(support.reminderFor(30L, "file_writer", "c_2"));
        assertEquals(2, guard.snapshotOf(30L).kCount());

        assertEquals(K1_TEXT, support.reminderFor(30L, "file_writer", "c_3"), "第 3 次累计到阈值 → K-1");
        assertEquals(3, guard.snapshotOf(30L).kCount());
        assertEquals(0, guard.snapshotOf(30L).mCount(), "已清空残留清单，后续走 K 分支");
    }

    /** TC-34 / A-10：配置类无 mode 开关；仍是 @Component（不是 @Configuration）；guard 默认非 null */
    @Test
    void configHasNoModeOrMasterSwitch() {
        Set<String> names = new HashSet<>();
        for (Field f : TaskProgressConfig.Guard.class.getDeclaredFields()) {
            names.add(f.getName());
        }
        assertEquals(Set.of("kThreshold", "mThreshold", "idleResetMinutes", "pushTools"), names,
                "Guard 只应有 4 个业务阈值字段：无 mode / warn / enforce / 总开关");

        assertTrue(TaskProgressConfig.class.isAnnotationPresent(
                        org.springframework.stereotype.Component.class),
                "配置类必须仍是 @Component");
        assertFalse(TaskProgressConfig.class.isAnnotationPresent(
                        org.springframework.context.annotation.Configuration.class),
                "改成 @Configuration 会因 CGLIB 代理导致绑定静默失效");
        assertNotNull(new TaskProgressConfig().getGuard(), "guard 字段必须默认初始化");
    }

    // ==================== 测试数据与工具 ====================

    private static TaskProgressConfig newConfig() {
        TaskProgressConfig c = new TaskProgressConfig();
        c.setEnabled(true);
        c.setMaxLines(20);
        c.setMaxLineLength(120);
        c.getGuard().setKThreshold(3);
        c.getGuard().setMThreshold(6);
        c.getGuard().setIdleResetMinutes(10);
        return c;
    }

    private static List<TaskItem> items(TaskStatus... statuses) {
        List<TaskItem> list = new ArrayList<>();
        for (int i = 0; i < statuses.length; i++) {
            list.add(new TaskItem("T" + (i + 1), "任务" + (i + 1), TaskPriority.MEDIUM,
                    new ArrayList<>(), null, statuses[i]));
        }
        return list;
    }

    /** 3 项：1 进行中 + 2 待办 → u/t = 3/3 */
    private static List<TaskItem> unfinished3() {
        return items(TaskStatus.IN_PROGRESS, TaskStatus.PENDING, TaskStatus.PENDING);
    }

    /** 5 项：2 进行中 + 3 待办 → u/t = 5/5 */
    private static List<TaskItem> unfinished5() {
        return items(TaskStatus.IN_PROGRESS, TaskStatus.IN_PROGRESS, TaskStatus.PENDING,
                TaskStatus.PENDING, TaskStatus.PENDING);
    }

    /** 5 项：1 待办 + 4 已完成 → u/t = 1/5 */
    private static List<TaskItem> mixed1of5() {
        return items(TaskStatus.PENDING, TaskStatus.COMPLETED, TaskStatus.COMPLETED,
                TaskStatus.COMPLETED, TaskStatus.COMPLETED);
    }

    private static List<TaskItem> allCompleted3() {
        return items(TaskStatus.COMPLETED, TaskStatus.COMPLETED, TaskStatus.COMPLETED);
    }

    /** 远超 command 预算（默认 12000 字符）的长输出，用来触发真实裁剪 */
    private static String longCommandOutput() {
        StringBuilder sb = new StringBuilder();
        String line = "行".repeat(200);
        for (int i = 0; i < 200; i++) {
            sb.append(line).append('\n');
        }
        return sb.toString();
    }

    private static int countOccurrences(String text, String needle) {
        int count = 0;
        int from = 0;
        while (true) {
            int idx = text.indexOf(needle, from);
            if (idx < 0) {
                break;
            }
            count++;
            from = idx + needle.length();
        }
        return count;
    }
}
