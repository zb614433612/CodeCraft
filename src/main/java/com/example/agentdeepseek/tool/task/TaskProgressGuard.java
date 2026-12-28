package com.example.agentdeepseek.tool.task;

import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.LongSupplier;

/**
 * 任务清单提醒（<b>提示型</b>检测：只提醒，不拦截）。
 *
 * <p><b>本类的唯一产出是「一行文本或 null」</b>，由调用方追加到工具结果尾部（{@code ToolExecutor}
 * 在体积预算裁剪之后拼接）。工具是否执行、执行结果如何，本类一概不参与——这里没有任何
 * 「阻止第 N 次调用」的计数、没有开关位、没有重试与熔断。</p>
 *
 * <p><b>节奏</b>：无未完成清单时每 K 次「推进型工具调用」提醒一次（提醒后计数<b>不清零</b>）；
 * 有未完成清单时每 M 次提醒一次，一次成功的 {@code task_progress} 更新把 M 归零；
 * 清单全部 COMPLETED → K = M = 0（并建议调用方清空残留清单）。静默超过 idle 阈值也归零。</p>
 *
 * <p><b>并发</b>：每个会话一个独立的 {@link GuardState}，其全部读写都在该会话自己的锁内；
 * <b>不复用</b> {@code TaskProgressStore.lockFor}（那是 LLM 请求拼装主链路，不该被计数阻塞）。
 * 清单快照由调用方在锁外读一次传入，本类不持有 Store。</p>
 */
@Slf4j
@Component
public class TaskProgressGuard {

    /** K-1：首次建清单提醒（无清单，第 3 次推进型调用）。产品定稿，逐字使用，禁止改写 */
    static final String K1 = "[任务清单] 已 {N} 次推进型调用仍无清单。若需 3 步以上："
            + "先 task_manager create 建清单，每完成一步用其它工具搭 task_progress 打勾（task_manager 不接受 task_progress）。";

    /** K-2：再次提醒（第 6、9… 次）。产品定稿，逐字使用，禁止改写 */
    static final String K2 = "[任务清单] 仍无清单（已 {N} 次推进型调用）。建清单用 task_manager create，"
            + "打勾用其它工具搭 task_progress（或用 task_manager batch_complete 补记）。小任务请忽略本条。";

    /** M-1：标记提醒（有未完成清单，第 6、12… 次）。产品定稿，逐字使用，禁止改写 */
    static final String M1 = "[任务进度] 清单尚有 {u}/{t} 项未完成，已 {m} 次推进型调用未更新进度。"
            + "完成一步就用其它工具搭 task_progress 打勾（或 task_manager batch_complete 补记）。";

    /** 每会话记住的最近决定条数（幂等去重 + 同批重放输出一致），超容量按 LRU 淘汰 */
    private static final int RECENT_CAPACITY = 256;

    /**
     * 会话状态过期阈值：30 分钟。
     *
     * <p>与 {@code TaskProgressStore.SESSION_TIMEOUT_MS}（30 * 60 * 1000，private）保持<b>同值</b>——
     * 那边是会话清单的过期时间，这边是提醒状态的过期时间，两者步调一致即可，不需要互相引用。</p>
     */
    private static final long SESSION_TIMEOUT_MS = 30 * 60 * 1000L;

    /** 惰性清理节流：两次扫描至少间隔 60 秒（<b>不新开定时器、不起新线程</b>） */
    private static final long SWEEP_INTERVAL_MS = 60 * 1000L;

    /** idleResetMinutes 配置非法（<= 0）时的兜底值（分钟） */
    private static final int DEFAULT_IDLE_MINUTES = 10;

    private final TaskProgressConfig config;

    /** 会话 ID → 提醒状态（跨会话并发安全） */
    private final Map<Long, GuardState> states = new ConcurrentHashMap<>();

    /** 时钟：包内可见可替换，仅单测用来推演 idle / 过期 */
    private LongSupplier clock = System::currentTimeMillis;

    /** 上次惰性清理的时间（节流用） */
    private volatile long lastSweepAt = 0L;

    public TaskProgressGuard(TaskProgressConfig config) {
        this.config = config;
    }

    // ==================== 对外 API ====================

    /**
     * 判定本次工具调用是否要追加一条提醒（并推进计数）。
     *
     * <p><b>这是唯一判定入口</b>：计数、判定、文案渲染都在这里完成。{@code tasks} 由调用方在
     * <b>锁外</b>读一次后传入（本类不持 Store，判定期间不再读清单）；清单是"整体替换引用"，
     * 拿到即一份不变视图，极端并发下最多早/晚一次提醒。</p>
     *
     * @param cid        会话 ID（null / &lt;= 0 不计数）
     * @param toolName   工具名（不在推进型名单内不计数）
     * @param toolCallId 工具调用 ID（幂等键，null / 空白 / 字面量 "null" 不计数）
     * @param tasks      当前清单快照，可为 null
     * @return 判定结果（{@code text} 可为 null；{@code clearResidual} 表示应清空残留清单）
     */
    public ReminderResult reminderFor(Long cid, String toolName, String toolCallId, List<TaskItem> tasks) {
        // ── 0. 前置闸门：全部「不计数、不提醒」 ──
        if (cid == null || cid <= 0) {
            return ReminderResult.none();     // 与 ToolExecutor 的 conversationId > 0 口径一致
        }
        if (!config.isEnabled()) {
            return ReminderResult.none();     // 搭车开关关着 → 提醒静默（依赖一致性保护，不是开关位）
        }
        long now = clock.getAsLong();
        // 惰性清理放在 pushTools 闸门之前：任何工具结果都顺带清理过期会话状态（不开定时器）
        sweepExpired(now);

        TaskProgressConfig.Guard gc = guardConfig();
        List<String> pushTools = gc.getPushTools() == null ? List.of() : gc.getPushTools();
        if (toolName == null || !pushTools.contains(toolName)) {
            return ReminderResult.none();     // 名单外（只读工具 / 任务工具 / 提问工具）不计数
        }
        if (toolCallId == null || toolCallId.isBlank() || "null".equals(toolCallId)) {
            return ReminderResult.none();     // 幂等键缺失 → 不计数（否则会重复计数）
        }

        GuardState st = states.computeIfAbsent(cid, k -> new GuardState());
        st.lock.lock();
        try {
            // ── 1. idle 归零（轻量「新一轮」边界）──
            int idleMinutes = gc.getIdleResetMinutes() > 0 ? gc.getIdleResetMinutes() : DEFAULT_IDLE_MINUTES;
            if (st.lastActiveAt > 0 && now - st.lastActiveAt > idleMinutes * 60_000L) {
                st.kCount = 0;
                st.mCount = 0;                // recentByCallId 保留：同一批结果重放不会误计数
            }
            st.lastActiveAt = now;

            // ── 2. 幂等：同一 tool_call_id 只计数一次，且返回上次同一决定 ──
            ReminderResult cached = st.recentByCallId.get(toolCallId);
            if (cached != null) {
                return cached;
            }

            // ── 3. 分支判据：只用调用方传入的这一份快照（锁内不再读 store）──
            boolean hasUnfinished = hasUnfinished(tasks);          // 任一 PENDING / IN_PROGRESS
            boolean allCompleted = tasks != null && !tasks.isEmpty() && !hasUnfinished;
            boolean clearResidual = false;
            if (allCompleted) {
                st.kCount = 0;                                     // 清单全 COMPLETED → K = M = 0
                st.mCount = 0;
                clearResidual = true;                              // 调用方据此清空残留清单
            }

            // ── 4. 计数 + 判定（K / M 互斥；提醒后不清零）──
            // 归零后本次调用照常计入：该次结束 kCount = 1、mCount = 0（不让当次白算）
            String text = null;
            int kThreshold = gc.getKThreshold();
            int mThreshold = gc.getMThreshold();
            if (!hasUnfinished) {                                  // K 分支（含刚被 allCompleted 归零的情形）
                st.kCount = st.kCount + 1;
                if (kThreshold > 0 && st.kCount % kThreshold == 0) {
                    if (st.taskManagerAllowed) {                    // 未授权：只抑制注入，不抑制计数
                        text = (st.kCount == kThreshold)            // 新一轮的首次提醒仍用 K-1（重新教动作）
                                ? render(K1, "{N}", String.valueOf(st.kCount))
                                : render(K2, "{N}", String.valueOf(st.kCount));
                    } else {
                        log.debug("会话 {} 未授权 task_manager，K 分支提醒静默（kCount={}）", cid, st.kCount);
                    }
                }
            } else {                                               // M 分支
                st.mCount = st.mCount + 1;
                if (mThreshold > 0 && st.mCount % mThreshold == 0) {
                    text = render(M1, "{u}", String.valueOf(countUnfinished(tasks)),
                            "{t}", String.valueOf(tasks.size()), "{m}", String.valueOf(st.mCount));
                }
            }

            // ── 5. 记住本次决定（含「不注入」），保证同批 results 重放输出一致 ──
            ReminderResult result = new ReminderResult(text, clearResidual);
            st.recentByCallId.put(toolCallId, result);             // 超容量由 removeEldestEntry 自动淘汰
            return result;
        } finally {
            st.lock.unlock();
        }
    }

    /**
     * 搭车进度更新成功的回调：M 归零；清单全部 COMPLETED 时 K = M = 0。
     *
     * @param tasksAfter 更新后的清单
     * @return true 表示调用方应清空残留清单（本类不持有 Store）
     */
    public boolean onProgressApplied(Long cid, List<TaskItem> tasksAfter) {
        if (cid == null || cid <= 0) {
            return false;
        }
        GuardState st = states.computeIfAbsent(cid, k -> new GuardState());
        st.lock.lock();
        try {
            st.mCount = 0;                                          // 未 applied 时调用方根本不会调本方法
            st.lastActiveAt = clock.getAsLong();
            if (tasksAfter != null && !tasksAfter.isEmpty() && !hasUnfinished(tasksAfter)) {
                st.kCount = 0;
                st.mCount = 0;
                return true;
            }
            return false;
        } finally {
            st.lock.unlock();
        }
    }

    /**
     * 记录本会话的工具授权结果（K 分支是否允许注入提醒的依据）。
     *
     * @param allowedTools 当前允许的工具名；<b>null 视为放行</b>（与 ToolExecutor 的旧行为口径一致）
     */
    public void noteAuthorization(Long cid, List<String> allowedTools) {
        if (cid == null || cid <= 0) {
            return;
        }
        GuardState st = states.computeIfAbsent(cid, k -> new GuardState());
        st.lock.lock();
        try {
            st.taskManagerAllowed = allowedTools == null || allowedTools.contains("task_manager");
            // 只在该会话首次被看到时给一个过期计时起点（lastActiveAt 保持 0 会被惰性清理当成「早已过期」立刻扫掉）
            if (st.lastActiveAt <= 0) {
                st.lastActiveAt = clock.getAsLong();
            }
        } finally {
            st.lock.unlock();
        }
        // 注意：不刷新 lastActiveAt —— 授权记录不是推进动作，不该刷新 idle 计时
    }

    /** 显式清理某会话的提醒状态（会话过期清理挂点 / 单测用） */
    public void evict(Long cid) {
        if (cid != null) {
            states.remove(cid);
        }
    }

    /**
     * 把提醒拼到工具结果尾部（<b>唯一</b>的拼接实现）。
     *
     * <p>只在中间插入一个换行，<b>末尾不引入换行</b>——这是「包装 → 剥包装」逐字节还原
     * （前缀缓存不破）的前提。</p>
     */
    public static String appendReminder(String content, String reminder) {
        if (reminder == null || reminder.isBlank()) {
            return content;
        }
        if (content == null || content.isEmpty()) {
            return reminder;
        }
        return content + "\n" + reminder;
    }

    // ==================== 包内可见（单测用） ====================

    /** 只读快照：测试断言 K/M 计数与授权状态 */
    record GuardSnapshot(int kCount, int mCount, boolean taskManagerAllowed) {
    }

    GuardSnapshot snapshotOf(Long cid) {
        GuardState st = cid == null ? null : states.get(cid);
        if (st == null) {
            return new GuardSnapshot(0, 0, true);
        }
        st.lock.lock();
        try {
            return new GuardSnapshot(st.kCount, st.mCount, st.taskManagerAllowed);
        } finally {
            st.lock.unlock();
        }
    }

    /** 测试替换时钟（推演 idle 归零 / 会话过期） */
    void useClock(LongSupplier supplier) {
        if (supplier != null) {
            this.clock = supplier;
        }
    }

    /** 该会话是否有状态（测试断言「未计数不留状态」用） */
    boolean hasState(Long cid) {
        return cid != null && states.containsKey(cid);
    }

    // ==================== 内部实现 ====================

    /** 逐对替换占位符（顺序无关）；不用 String.format（避免 % 转义坑），不碰模板里的字面量数字 */
    static String render(String template, String... pairs) {
        String out = template;
        for (int i = 0; i + 1 < pairs.length; i += 2) {
            out = out.replace(pairs[i], pairs[i + 1]);
        }
        return out;
    }

    /** 清单是否有未完成项（null 安全：null / 空清单 → false） */
    static boolean hasUnfinished(List<TaskItem> tasks) {
        if (tasks == null) {
            return false;
        }
        for (TaskItem t : tasks) {
            if (t != null && (t.status == TaskStatus.PENDING || t.status == TaskStatus.IN_PROGRESS)) {
                return true;
            }
        }
        return false;
    }

    /** 未完成项数（null 安全：null / 空清单 → 0） */
    static int countUnfinished(List<TaskItem> tasks) {
        if (tasks == null) {
            return 0;
        }
        int count = 0;
        for (TaskItem t : tasks) {
            if (t != null && (t.status == TaskStatus.PENDING || t.status == TaskStatus.IN_PROGRESS)) {
                count++;
            }
        }
        return count;
    }

    /** 提醒阈值与名单（配置缺失时兜底一份默认值，避免 NPE） */
    private TaskProgressConfig.Guard guardConfig() {
        TaskProgressConfig.Guard gc = config.getGuard();
        return gc == null ? new TaskProgressConfig.Guard() : gc;
    }

    /**
     * 惰性过期清理：移除静默超过 30 分钟的会话状态。
     *
     * <p>没有定时器、没有新线程——就在工具结果进入上下文的热路径上顺手扫一遍，
     * 并用 60 秒节流把成本摊平。状态本身只有几百字节，晚一点清掉不是问题。</p>
     */
    private void sweepExpired(long now) {
        if (states.isEmpty() || now - lastSweepAt < SWEEP_INTERVAL_MS) {
            return;
        }
        lastSweepAt = now;
        int before = states.size();
        states.entrySet().removeIf(e -> now - e.getValue().lastActiveAt > SESSION_TIMEOUT_MS);
        int removed = before - states.size();
        if (removed > 0) {
            log.debug("清理过期任务提醒状态: {} 个会话", removed);
        }
    }

    /** 一次判定的结果：提醒文本（可为 null）+ 是否需清空残留清单 */
    public record ReminderResult(String text, boolean clearResidual) {

        public static ReminderResult none() {
            return new ReminderResult(null, false);
        }
    }

    /** 每会话状态；所有可变字段只在 {@link #lock} 内读写 */
    private static final class GuardState {

        final ReentrantLock lock = new ReentrantLock();

        /** 无未完成清单时的计数（K 分支）；提醒后不清零 */
        int kCount;

        /** 有未完成清单时的计数（M 分支）；进度成功更新后归零 */
        int mCount;

        /** 最后一次计数时间（清理在锁外读，故 volatile） */
        volatile long lastActiveAt;

        /** 该会话是否被授权使用 task_manager；默认 true（白名单为 null 时保持旧行为） */
        boolean taskManagerAllowed = true;

        /** tool_call_id → 上次决定（含「不注入」）；LRU 容量 256 自动淘汰最老条目 */
        final Map<String, ReminderResult> recentByCallId =
                new LinkedHashMap<>(16, 0.75f, true) {
                    @Override
                    protected boolean removeEldestEntry(Map.Entry<String, ReminderResult> eldest) {
                        return size() > RECENT_CAPACITY;
                    }
                };
    }
}
