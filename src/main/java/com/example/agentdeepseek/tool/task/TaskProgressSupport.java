package com.example.agentdeepseek.tool.task;

import com.example.agentdeepseek.knowledge.service.projectcontext.TaskLedgerService;
import com.example.agentdeepseek.util.ProjectRootContext;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.nio.file.Path;
import java.util.List;

/**
 * 搭车式任务进度的「提取 → 更新 → 剥离」入口。
 *
 * <p>在统一执行管道里被调用一次：从任意工具的参数里取出 {@code task_progress}，
 * 更新会话清单与台账，然后把这个字段<b>从参数里删掉</b>——具体工具不该收到陌生参数。</p>
 *
 * <p><b>任何失败都不阻断主工具执行</b>：进度是记忆增强，不是主链路。失败时只回一行提示，
 * 工具本身照常跑。</p>
 */
@Slf4j
@Component
public class TaskProgressSupport {

    /** 搭车字段名（与 Cline 保持一致的命名，模型见得多的名字更容易用对） */
    public static final String FIELD = "task_progress";

    /**
     * 不需要搭车字段的工具：任务工具自身（避免「更新任务」时又带一份进度）、
     * 问用户问题的工具（提问时不夹带进度）。
     *
     * <p>下发与执行共用这一份集合——两处各写一份迟早会不一致，
     * 出现「schema 说支持、执行时却不认」的鬼故事。</p>
     */
    private static final java.util.Set<String> EXCLUDED_TOOLS =
            java.util.Set.of("task_manager", "ask_clarification");

    /** 该工具是否不参与搭车 */
    public static boolean isExcluded(String toolName) {
        return toolName != null && EXCLUDED_TOOLS.contains(toolName);
    }

    private final TaskProgressStore store;
    private final TaskLedgerService taskLedgerService;
    private final TaskProgressConfig config;
    /** 清单 → 结构化 JSON（与任务工具共用，前端只认一种格式） */
    private final TaskListJson taskListJson;

    /** 任务清单提醒（提示型检测：只提醒、不拦截） */
    private final TaskProgressGuard guard;

    public TaskProgressSupport(TaskProgressStore store,
                               TaskLedgerService taskLedgerService,
                               TaskProgressConfig config,
                               TaskListJson taskListJson,
                               TaskProgressGuard guard) {
        this.store = store;
        this.taskLedgerService = taskLedgerService;
        this.config = config;
        this.taskListJson = taskListJson;
        this.guard = guard;
    }

    /**
     * 消费一次搭车进度。
     *
     * @param toolName       即将执行的工具名
     * @param arguments      原始参数（若是 ObjectNode 会被就地删除该字段）
     * @param conversationId 会话 ID
     * @return 处理后的参数 + 可选的回显行（回显应追加到工具结果末尾）
     */
    public ConsumeResult consume(String toolName, JsonNode arguments, Long conversationId) {
        if (!config.isEnabled() || isExcluded(toolName)
                || !(arguments instanceof ObjectNode obj)) {
            return new ConsumeResult(arguments, null);
        }
        JsonNode raw = obj.get(FIELD);
        if (raw == null || raw.isNull()) {
            return new ConsumeResult(arguments, null);
        }

        // 先剥离：无论后续成功与否，工具都不该看到这个字段。
        // 会话无效时也要剥离——否则主工具会收到陌生参数，校验/实现可能因此报错。
        obj.remove(FIELD);

        if (conversationId == null) {
            return new ConsumeResult(obj, "【任务】当前会话无效，进度未更新");
        }
        if (!raw.isTextual()) {
            return new ConsumeResult(obj, "【任务】进度字段应是文本清单，已忽略本次更新");
        }
        String markdown = raw.asText("");
        if (markdown.isBlank()) {
            return new ConsumeResult(obj, "【任务】进度清单为空，已忽略（不允许清空任务）");
        }

        TaskProgressStore.ApplyResult result = store.applyProgress(conversationId, markdown);
        if (result.applied()) {
            syncLedger(conversationId, result);
            // 进度成功更新 → M 计数归零；清单全部完成时同时把 K 归零并清空残留清单
            if (guard.onProgressApplied(conversationId, result.tasks())) {
                store.putTasks(conversationId, List.of());
            }
        }
        return new ConsumeResult(obj, buildAck(result));
    }

    /**
     * 回显 = 一行进度摘要 + 结构化清单快照。
     *
     * <p><b>为什么要带快照</b>：前端任务面板只在工具输出里遇到
     * {@code ---TASK_JSON---} 时才刷新，历史回放也是靠扫消息里的这一段还原。
     * 搭车更新不经过任务工具，不带这份快照，面板就会一直停在「上次调用任务工具时」
     * 的样子——实时不刷新、刷新页面还会进度倒退。</p>
     *
     * <p>只在实际更新成功时附带（失败/忽略只给一行提示），避免每次工具调用都被塞进多余内容。</p>
     */
    private String buildAck(TaskProgressStore.ApplyResult result) {
        String line = result.ackLine();
        if (!result.applied()) {
            return line;
        }
        String json = taskListJson.toJson(result.tasks());
        return json == null ? line : line + "\n---TASK_JSON---\n" + json;
    }

    /**
     * 把本次进度同步进磁盘台账（尽力而为）。
     *
     * <p>只做两件事：把已有行改成对应状态；匹配不到的新项追加一行。
     * 不删除任何行——台账是历史资产，宁可多留。</p>
     */
    private void syncLedger(Long conversationId, TaskProgressStore.ApplyResult result) {
        try {
            Path root = taskLedgerService.rootOf(ProjectRootContext.get());
            if (root == null) {
                return;
            }
            String domain = taskLedgerService.resolveDomain(root, null, conversationId);
            for (TaskProgressStore.Parsed item : result.items()) {
                String mark = item.status().mark();
                boolean updated = taskLedgerService.updatePlanStatus(root, domain, item.text(), mark);
                if (!updated) {
                    // 新出现的任务：先追加为待办，再改成它实际的状态
                    taskLedgerService.addPlanItem(root, domain, item.text());
                    if (!"[ ]".equals(mark)) {
                        taskLedgerService.updatePlanStatus(root, domain, item.text(), mark);
                    }
                }
            }
        } catch (RuntimeException e) {
            log.debug("进度同步台账失败（已忽略）: {}", e.getMessage());
        }
    }

    /**
     * 取本次工具结果应追加的任务清单提醒（提示型，不拦截任何执行）。
     *
     * <p>清单快照在此<b>锁外</b>读一次传进 Guard（Guard 不持 store）；若 Guard 判定「清单全部完成」，
     * 则<b>先清空残留清单</b>再返回文本——清空发生在判定之后、调用方拼接提醒之前，
     * 不影响本次判定所用的快照。</p>
     *
     * @return 提醒文本；null 表示本次不提醒
     */
    public String reminderFor(Long conversationId, String toolName, String toolCallId) {
        if (conversationId == null || conversationId <= 0) {
            return null;
        }
        List<TaskItem> tasks = store.getTasks(conversationId);
        TaskProgressGuard.ReminderResult reminder =
                guard.reminderFor(conversationId, toolName, toolCallId, tasks);
        if (reminder.clearResidual()) {
            // 旧清单全部完成却留在内存里，会让后续分支判定与面板快照都失真，这里顺手清掉
            store.putTasks(conversationId, List.of());
            log.debug("会话 {} 残留清单已全部完成，已清空", conversationId);
        }
        return reminder.text();
    }

    /**
     * 记录本会话的工具授权结果（决定 K 分支提醒是否注入）。
     *
     * @param allowedTools 当前允许的工具名；null 视为放行（与执行器旧行为同口径）
     */
    public void noteAuthorization(Long conversationId, List<String> allowedTools) {
        guard.noteAuthorization(conversationId, allowedTools);
    }

    /** 提取结果：处理后的参数 + 需要追加到工具结果末尾的回显行（可为 null） */
    public record ConsumeResult(JsonNode arguments, String ack) {
    }
}
