package com.example.agentdeepseek.ops.support;

import com.example.agentdeepseek.conversation.service.ConversationService;
import com.example.agentdeepseek.ops.mapper.ScheduleTaskMapper;
import com.example.agentdeepseek.conversation.model.entity.Conversation;
import com.example.agentdeepseek.ops.model.entity.ScheduleTask;
import com.example.agentdeepseek.chat.service.DeepSeekService;
import jakarta.annotation.PostConstruct;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.scheduling.support.CronExpression;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.LocalDateTime;
import java.time.ZonedDateTime;
import java.util.List;

@Component
@Slf4j
public class ScheduleTaskScheduler {

    @Autowired
    private ScheduleTaskMapper taskMapper;

    @Autowired
    private ConversationService conversationService;

    @Autowired
    private DeepSeekService deepSeekService;

    @Autowired
    private javax.sql.DataSource dataSource;

    @Autowired
    private PlatformTransactionManager transactionManager;

    /**
     * 显式事务模板（2026-12-06）。
     *
     * <p>不能用 {@code @Transactional}：本类的写入方法都由同类 {@link #scanAndExecute}
     * 直接调用（{@code this.executeTask(...)}），Spring AOP 代理对自调用不生效，
     * 注解会静默失效 —— 实际长期无事务保护，中途异常会留下「会话已建、任务统计未更新」
     * 的半状态。同类做法见 CompactionService 的落库事务。</p>
     */
    private TransactionTemplate transactionTemplate;

    @PostConstruct
    public void init() {
        this.transactionTemplate = new TransactionTemplate(transactionManager);
        try (var conn = dataSource.getConnection();
             var stmt = conn.createStatement()) {
            stmt.execute("CREATE TABLE IF NOT EXISTS schedule_task (" +
                    "  id BIGINT AUTO_INCREMENT PRIMARY KEY," +
                    "  name VARCHAR(100) NOT NULL," +
                    "  agent_type VARCHAR(50) NOT NULL," +
                    "  agent_config_id BIGINT," +
                    "  instruction CLOB NOT NULL," +
                    "  cron_expression VARCHAR(100)," +
                    "  execute_time TIMESTAMP," +
                    "  status VARCHAR(20) DEFAULT 'ENABLED'," +
                    "  last_execute_time TIMESTAMP," +
                    "  last_conversation_id BIGINT," +
                    "  execute_count INT DEFAULT 0," +
                    "  max_execute_count INT DEFAULT 0," +
                    "  reuse_conversation BOOLEAN DEFAULT FALSE," +
                    "  permission_level VARCHAR(20) DEFAULT 'workspace'," +
                    "  max_iterations INT DEFAULT 100," +
                    "  user_id BIGINT NOT NULL," +
                    "  created_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP," +
                    "  updated_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP" +
                    ")");
            // 兼容旧表：添加 agent_config_id 列
            try { stmt.execute("ALTER TABLE schedule_task ADD COLUMN agent_config_id BIGINT"); }
            catch (Exception ignored) { /* 列已存在 */ }
            /*
              兼容旧表：周期任务是否复用上次会话（2026-12-06）。

              不写 ADD COLUMN IF NOT EXISTS —— 那是 H2 / PostgreSQL 的语法，MySQL 8 不支持，
              语句会报错并被下面的 catch 静默吞掉，结果是「列没加上，但启动看起来一切正常」，
              直到用户新建任务时 INSERT 引用了不存在的列才炸。
              与上面 agent_config_id 的处理保持一致：不带 IF NOT EXISTS，靠 catch 吞「列已存在」。
             */
            try { stmt.execute("ALTER TABLE schedule_task ADD COLUMN reuse_conversation BOOLEAN DEFAULT FALSE"); }
            catch (Exception ignored) { /* 列已存在 */ }
            // 权限档位与轮次预算（2026-12-08）：旧表补列，规则同上（不带 IF NOT EXISTS，靠 catch 吞「列已存在」）
            try { stmt.execute("ALTER TABLE schedule_task ADD COLUMN permission_level VARCHAR(20) DEFAULT 'workspace'"); }
            catch (Exception ignored) { /* 列已存在 */ }
            try { stmt.execute("ALTER TABLE schedule_task ADD COLUMN max_iterations INT DEFAULT 100"); }
            catch (Exception ignored) { /* 列已存在 */ }
            log.info("定时任务表初始化完成");
        } catch (Exception e) {
            log.warn("定时任务表初始化异常: {}", e.getMessage());
        }
    }

    @Scheduled(fixedRate = 30000)
    public void scanAndExecute() {
        List<ScheduleTask> dueTasks = taskMapper.selectDueTasks();
        if (dueTasks.isEmpty()) return;

        log.info("定时任务扫描: 发现 {} 个到期任务", dueTasks.size());
        for (ScheduleTask task : dueTasks) {
            try {
                executeTask(task);
            } catch (Exception e) {
                log.error("执行定时任务失败: taskId={}, name={}", task.getId(), task.getName(), e);
            }
        }
    }

    /**
     * 执行到期的定时任务：建会话 + 推进调度状态（同一事务），再异步触发 AI。
     *
     * <p>三次写（建会话 / 更新统计 / 推进执行时间或禁用）包在同一个 TransactionTemplate 里：
     * 任何一步失败都整体回滚，不会出现「会话已建、任务没推进 → 下一轮扫描又触发一次」的重复执行。</p>
     *
     * <p>LLM 调用放在事务之外：它不可回滚且耗时长（可能是几分钟），包进事务等于长时间占用连接。</p>
     */
    public void executeTask(ScheduleTask task) {
        Long conversationId = transactionTemplate.execute(status -> {
            // 1. 确定本次落在哪个会话（复用上次 / 新建）
            Long cid = resolveConversationId(task);

            // 2. 更新任务统计（消息由 streamChat 内部自动保存，避免重复）
            taskMapper.updateExecuteInfo(task.getId(), cid);

            log.info("定时任务已触发: taskId={}, name={}, conversationId={}", task.getId(), task.getName(), cid);

            // 3. 执行后处理：防止下次扫描重复触发
            //
            //    次数上限优先判断（2026-12-07 修复）：前端编辑抽屉明确承诺「达到上限后任
            //    务自动停用」，旧实现只靠 selectDueTasks 的查询条件过滤，status 一直停在
            //    ENABLED —— 任务永远不再执行，页面却显示「已启用」，用户看不出原因。
            if (reachedExecuteLimit(task)) {
                taskMapper.updateStatus(task.getId(), "DISABLED");
                log.info("定时任务已达执行次数上限，已停用: taskId={}, count={}/{}",
                        task.getId(), executeCountAfter(task), task.getMaxExecuteCount());
                return cid;
            }
            String cronExpr = task.getCronExpression();
            if (cronExpr != null && !cronExpr.isEmpty()) {
                // cron 任务：计算下次执行时间
                try {
                    CronExpression cron = CronExpression.parse(cronExpr);
                    ZonedDateTime next = cron.next(ZonedDateTime.now());
                    if (next != null) {
                        taskMapper.updateExecuteTime(task.getId(), next.toLocalDateTime());
                        log.info("定时任务下次执行时间: taskId={}, nextTime={}", task.getId(), next.toLocalDateTime());
                    } else {
                        taskMapper.updateStatus(task.getId(), "DISABLED");
                        log.info("定时任务cron已过期，已禁用: taskId={}", task.getId());
                    }
                } catch (Exception e) {
                    log.warn("cron表达式解析失败，已禁用任务: taskId={}, cron={}", task.getId(), cronExpr);
                    taskMapper.updateStatus(task.getId(), "DISABLED");
                }
            } else {
                // 一次性或立即执行任务：执行后禁用
                taskMapper.updateStatus(task.getId(), "DISABLED");
                log.info("一次性定时任务执行完毕，已禁用: taskId={}", task.getId());
            }
            return cid;
        });

        // 4. 异步调用 AI 处理（事务外）
        if (conversationId != null) {
            deepSeekService.processConversationAsync(
                    conversationId, task.getInstruction(), task.getAgentType(), task.getAgentConfigId(),
                    task.getPermissionLevel(), task.getMaxIterations());
        }
    }

    /**
     * 本次执行后是否达到次数上限（0 或 null = 不限）。
     *
     * <p>task 是执行前查出的快照，executeCount 还是累加前的值，所以目标值要 +1。</p>
     */
    private boolean reachedExecuteLimit(ScheduleTask task) {
        int max = task.getMaxExecuteCount() != null ? task.getMaxExecuteCount() : 0;
        if (max <= 0) return false;
        return executeCountAfter(task) >= max;
    }

    /** 本次执行后的累计次数（task 为执行前快照，未回写计数） */
    private int executeCountAfter(ScheduleTask task) {
        return (task.getExecuteCount() != null ? task.getExecuteCount() : 0) + 1;
    }

    /**
     * 手动「立即执行一次」。
     * <p>
     * 与定时触发共用「建会话 → 异步跑指令」的流程，但默认**不改** {@code status} 与 {@code execute_time}：
     * 手动执行属于用户临时插队，不应打乱既有调度计划（否则 cron 任务会因手动执行被算成一次到期，
     * 一次性任务会被直接禁用）。执行统计（execute_count / last_execute_time / last_conversation_id）
     * 照常累加，页面上的「已执行 N 次」与「查看会话」因此同样可用。
     *
     * <p>唯一例外：累计次数达到任务上限时置为停用（2026-12-07 补）—— 手动执行同样累加计数，
     * 达到上限后任务不会再被调度，状态却仍显示「已启用」，与页面提示相矛盾。</p>
     *
     * @param taskId 任务 id
     * @return 新建会话 id；任务不存在时返回 {@code null}
     */
    public Long runNow(Long taskId) {
        ScheduleTask task = taskMapper.selectById(taskId);
        if (task == null) {
            log.warn("立即执行失败，任务不存在: taskId={}", taskId);
            return null;
        }

        String name = task.getName() == null ? "定时任务" : task.getName();
        // 建会话 + 更新统计同样走显式事务：两次写必须原子（见 executeTask 的注释）
        Long conversationId = transactionTemplate.execute(status -> {
            Long cid = resolveConversationId(task);
            taskMapper.updateExecuteInfo(taskId, cid);
            // 手动执行也累加计数：达到上限一并停用，避免「计数满了但状态还是启用」
            if (reachedExecuteLimit(task)) {
                taskMapper.updateStatus(taskId, "DISABLED");
                log.info("定时任务手动执行后达到次数上限，已停用: taskId={}, count={}/{}",
                        taskId, executeCountAfter(task), task.getMaxExecuteCount());
            }
            return cid;
        });
        log.info("定时任务手动执行: taskId={}, name={}, conversationId={}", taskId, name, conversationId);

        if (conversationId != null) {
            deepSeekService.processConversationAsync(conversationId, task.getInstruction(), task.getAgentType(),
                    task.getAgentConfigId(), task.getPermissionLevel(), task.getMaxIterations());
        }
        return conversationId;
    }

    /**
     * 确定本次执行落在哪个会话：复用上次的，还是新建一个。
     *
     * @return 会话 id（新建时已落库）
     */
    private Long resolveConversationId(ScheduleTask task) {
        Long reusable = reusableConversationId(task);
        if (reusable != null) {
            log.info("定时任务复用上次会话: taskId={}, conversationId={}", task.getId(), reusable);
            return reusable;
        }
        String name = task.getName() == null ? "定时任务" : task.getName();
        Conversation conv = new Conversation();
        conv.setName(name.length() > 20 ? name.substring(0, 20) : name);
        conv.setUserId(task.getUserId());
        conv.setAgentType(task.getAgentType());
        conv.setAgentConfigId(task.getAgentConfigId());
        conv.setCreatedAt(LocalDateTime.now());
        conv.setUpdatedAt(LocalDateTime.now());
        conversationService.createConversation(conv);
        return conv.getId();
    }

    /**
     * 上次会话能否复用；不能复用时返回 {@code null}（调用方改新建）。
     *
     * <p>四个条件必须全部满足：</p>
     * <ol>
     *   <li>任务开启了「复用上次会话」（默认关闭，即保持原有「每次新建」行为）；</li>
     *   <li>是周期任务 —— 一次性任务执行完就停用，所谓「下次复用」永远不会发生；</li>
     *   <li>上次的会话还在 —— 用户完全可能已经到聊天列表里把它删了；</li>
     *   <li>那个会话当前没有活跃任务 —— 定时链路真正启动时会对该会话调
     *       {@code cancelRunningTask} 再 {@code startBackgroundTask}，也就是说：这里不拦的话，
     *       上一次还没跑完的任务、或用户正在这个会话里的对话，会被直接取消。
     *       宁可本次新建会话丢了上下文，也不能打断正在进行的执行。</li>
     * </ol>
     */
    private Long reusableConversationId(ScheduleTask task) {
        if (!Boolean.TRUE.equals(task.getReuseConversation())) return null;
        if (task.getCronExpression() == null || task.getCronExpression().isEmpty()) return null;
        Long lastId = task.getLastConversationId();
        if (lastId == null) return null;
        try {
            if ((conversationService.getById(lastId) == null)) {
                log.info("定时任务上次会话已被删除，本次新建: taskId={}, conversationId={}", task.getId(), lastId);
                return null;
            }
        } catch (Exception e) {
            log.warn("检查定时任务上次会话失败，本次新建: taskId={}, conversationId={}, err={}",
                    task.getId(), lastId, e.getMessage());
            return null;
        }
        try {
            if (deepSeekService.getActiveTask(lastId) != null) {
                log.warn("定时任务上次会话仍在执行，本次改用新会话（避免同会话并发写）: taskId={}, conversationId={}",
                        task.getId(), lastId);
                return null;
            }
        } catch (Exception e) {
            log.warn("检查定时任务上次会话活跃状态失败，本次新建: taskId={}, err={}", task.getId(), e.getMessage());
            return null;
        }
        return lastId;
    }
}
