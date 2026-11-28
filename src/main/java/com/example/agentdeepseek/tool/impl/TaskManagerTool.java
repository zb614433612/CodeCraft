package com.example.agentdeepseek.tool.impl;

import com.example.agentdeepseek.projectcontext.TaskLedgerService;
import com.example.agentdeepseek.tool.Tool;
import com.example.agentdeepseek.util.ProjectRootContext;
import com.example.agentdeepseek.util.ToolContext;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.nio.file.Path;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.locks.ReadWriteLock;
import java.util.concurrent.locks.ReentrantReadWriteLock;
import java.util.stream.Collectors;

import com.example.agentdeepseek.tool.permission.OperationCategory;
import com.example.agentdeepseek.tool.permission.ToolPermission;

/**
 * 任务管理器工具
 * AI 在任务拆解后调用此工具登记任务，每条任务完成后标记完成，
 * 出现问题可重新标记为未完成，汇总输出前必须检查全部任务状态。
 * 数据按会话隔离，纯内存存储。
 * 
 * 支持操作：create / batch_complete / batch_reopen / complete / reopen / list
 * 返回格式：可读文本 + 末尾结构化 JSON（---TASK_JSON--- 分隔），前端优先解析 JSON
 */
@Slf4j
@Component
@ToolPermission(category = OperationCategory.ADMIN, affectsData = true, description = "管理后台任务")
public class TaskManagerTool implements Tool {

    private final ObjectMapper objectMapper;

    /** 会话ID -> 任务列表 */
    private final ConcurrentHashMap<Long, List<TaskItem>> taskMap = new ConcurrentHashMap<>();

    /** 读写锁：保护单个会话内的任务列表操作（每个会话一把锁） */
    private final ConcurrentHashMap<Long, ReadWriteLock> sessionLocks = new ConcurrentHashMap<>();

    /** 最后访问时间，用于过期清理 */
    private final ConcurrentHashMap<Long, Long> lastAccessTime = new ConcurrentHashMap<>();

    /** 会话超时时间（毫秒）：30分钟 */
    private static final long SESSION_TIMEOUT_MS = 30 * 60 * 1000;

    /**
     * 任务台账：把任务状态额外落到 {@code .codecraft/tasks/}。
     *
     * <p><b>为什么 DB 里有一份还要再落文件</b>：内存里的 {@code taskMap} 只活在当前会话，
     * 上下文一压缩或换会话，模型就再也想不起来「做到第几步」——而这恰恰是长任务最容易断的地方。
     * 文件是唯一能跨会话被读到的载体。</p>
     */
    private final TaskLedgerService taskLedgerService;

    public TaskManagerTool(ObjectMapper objectMapper, TaskLedgerService taskLedgerService) {
        this.objectMapper = objectMapper;
        this.taskLedgerService = taskLedgerService;
    }

    @Override
    public String getName() {
        return "task_manager";
    }

    @Override
    public String getDescription() {
        return "管理任务的生命周期，将拆解后的子任务登记、追踪、标记完成。每次 create 都是一个全新的任务清单，编号必须从 T1 开始连续递增，禁止延续历史清单的编号。\n"
                + "【适用场景】任何需要多步骤完成的复杂任务，如「实现用户注册功能」需拆解为建表、写API、写前端等子任务\n"
                + "【使用方式】① 先用 action=create 批量登记任务（task_id 格式 T1/T2/T3...），② 每完成一项调用 action=batch_complete 标记（推荐批量，减少调用次数），③ 执行失败需重试时用 action=batch_reopen 重新打开，④ 汇总输出前必须调用 action=list 确认全部完成\n"
                + "【任务台账】create / complete 会把任务状态自动落到工作目录的 .codecraft/tasks/<域>/ 下"
                + "（task_plan=阶段清单、progress=进度日志、findings=发现与错误），跨会话保留，无需你手工维护。"
                + "换会话后想接着做，用 action=ledger 读台账；有值得记下的结论或坑，用 action=note 写进 findings\n"
                + "【list 与 ledger 的区别】list 读本会话内存里的清单（换会话即空）；ledger 读磁盘台账（跨会话，含阶段/进度/发现）\n"
                + "【字段说明】priority（HIGH/MEDIUM/LOW）控制任务优先级，depends_on 指定前置依赖任务，group 指定任务所属分组（同组可并行），domain 指定任务域（不传则按当前会话自动派生）";
    }

    @Override
    public JsonNode getParameters() {
        ObjectNode parameters = objectMapper.createObjectNode();
        parameters.put("type", "object");

        ObjectNode properties = objectMapper.createObjectNode();

        // action
        ObjectNode action = objectMapper.createObjectNode();
        action.put("type", "string");
        action.put("description", "【必填】操作类型。用法：create=首次登记任务列表，batch_complete=完成任务后批量标记（推荐），batch_reopen=执行失败需重试时回退任务，list=汇总前确认进度，ledger=读任务台账全文（跨会话恢复），note=往台账记一条发现或错误");
        ArrayNode enumValues = objectMapper.createArrayNode();
        enumValues.add("create");
        enumValues.add("complete");
        enumValues.add("batch_complete");
        enumValues.add("batch_reopen");
        enumValues.add("list");
        enumValues.add("ledger");
        enumValues.add("note");
        action.set("enum", enumValues);
        properties.set("action", action);

        // domain（可选）：任务域标识，不传按会话派生
        ObjectNode domainField = objectMapper.createObjectNode();
        domainField.put("type", "string");
        domainField.put("description", "【可选】任务域标识——一个「抽屉」，装围绕同一件事的所有工作。不传则按当前会话自动派生。"
                + "同一会话里做两件不相关的事时，传两个不同的 domain 分开记录。小写英文与连字符，如 skill-import-export");
        properties.set("domain", domainField);

        // text（note 时必填）
        ObjectNode textField = objectMapper.createObjectNode();
        textField.put("type", "string");
        textField.put("description", "【note 时必填】要记入台账的内容（一条发现，或一条错误现象）");
        properties.set("text", textField);

        // kind（note 时可选）
        ObjectNode kindField = objectMapper.createObjectNode();
        kindField.put("type", "string");
        kindField.put("description", "【note 时可选】记录类型：finding=发现（默认），error=错误");
        ArrayNode kindEnum = objectMapper.createArrayNode();
        kindEnum.add("finding");
        kindEnum.add("error");
        kindField.set("enum", kindEnum);
        properties.set("kind", kindField);

        // attempt / solved（kind=error 时可选）
        ObjectNode attemptField = objectMapper.createObjectNode();
        attemptField.put("type", "string");
        attemptField.put("description", "【kind=error 时可选】已经尝试过的解法");
        properties.set("attempt", attemptField);

        ObjectNode solvedField = objectMapper.createObjectNode();
        solvedField.put("type", "boolean");
        solvedField.put("description", "【kind=error 时可选】是否已解决（默认 false）");
        properties.set("solved", solvedField);

        // tasks (for create)
        ObjectNode tasks = objectMapper.createObjectNode();
        tasks.put("type", "array");
        tasks.put("description", "【create 时必填】任务数组。示例：[{ \"id\": \"T1\", \"description\": \"创建 users 表\", \"priority\": \"HIGH\", \"depends_on\": [], \"group\": \"backend\" }]");
        ObjectNode taskItem = objectMapper.createObjectNode();
        taskItem.put("type", "object");
        ObjectNode taskItemProps = objectMapper.createObjectNode();
        ObjectNode idField = objectMapper.createObjectNode();
        idField.put("type", "string");
        idField.put("description", "【必填】任务编号，必须从 T1 开始连续递增（共 n 项 → T1、T2、...、Tn）。每次 create 都是全新清单，禁止延续历史清单的编号（如接着上轮编 T5、T9）");
        taskItemProps.set("id", idField);
        ObjectNode descField = objectMapper.createObjectNode();
        descField.put("type", "string");
        descField.put("description", "【必填】一句话描述任务内容。示例：\"创建 users 数据库表并添加索引\"");
        taskItemProps.set("description", descField);
        ObjectNode priorityField = objectMapper.createObjectNode();
        priorityField.put("type", "string");
        priorityField.put("description", "【可选】优先级，默认 MEDIUM。HIGH=优先处理，MEDIUM=常规，LOW=最后处理。示例：\"HIGH\"");
        ArrayNode priorityEnum = objectMapper.createArrayNode();
        priorityEnum.add("HIGH");
        priorityEnum.add("MEDIUM");
        priorityEnum.add("LOW");
        priorityField.set("enum", priorityEnum);
        taskItemProps.set("priority", priorityField);
        ObjectNode dependsOnField = objectMapper.createObjectNode();
        dependsOnField.put("type", "array");
        dependsOnField.put("description", "【可选】前置依赖任务ID列表。示例：[\"T1\"] 表示 T1 完成后才能开始本任务，[\"T1\", \"T2\"] 表示同时依赖 T1 和 T2");
        ObjectNode dependsItems = objectMapper.createObjectNode();
        dependsItems.put("type", "string");
        dependsOnField.set("items", dependsItems);
        taskItemProps.set("depends_on", dependsOnField);

        ObjectNode groupField = objectMapper.createObjectNode();
        groupField.put("type", "string");
        groupField.put("description", "【可选】任务所属分组名。同组任务可并行执行，不同组按组顺序串行。示例：group=\"backend\"（后端任务组），group=\"frontend\"（前端任务组，与 backend 组可并行）");
        taskItemProps.set("group", groupField);

        taskItem.set("properties", taskItemProps);
        ArrayNode requiredFields = objectMapper.createArrayNode();
        requiredFields.add("id");
        requiredFields.add("description");
        taskItem.set("required", requiredFields);
        tasks.set("items", taskItem);
        properties.set("tasks", tasks);

        // task_id (for complete)
        ObjectNode taskId = objectMapper.createObjectNode();
        taskId.put("type", "string");
        taskId.put("description", "【complete 时必填】单个任务编号。示例：\"T3\"（标记 T3 为完成）");
        properties.set("task_id", taskId);

        // task_ids (for batch_complete/batch_reopen)
        ObjectNode taskIds = objectMapper.createObjectNode();
        taskIds.put("type", "array");
        taskIds.put("description", "【batch_complete / batch_reopen 时必填】要操作的任务ID数组。示例：[\"T1\", \"T2\", \"T3\"]（一次标记多个任务完成或重开）");
        ObjectNode taskIdItem = objectMapper.createObjectNode();
        taskIdItem.put("type", "string");
        taskIds.set("items", taskIdItem);
        properties.set("task_ids", taskIds);

        parameters.set("properties", properties);
        ArrayNode required = objectMapper.createArrayNode();
        required.add("action");
        parameters.set("required", required);
        return parameters;
    }

    @Override
    public String execute(JsonNode arguments) {
        Long sessionId = ToolContext.getConversationId();
        if (sessionId == null) {
            return buildError("【会话无效】无法获取会话 ID，请在对话中调用此工具，不要在独立上下文中使用");
        }

        // 清理过期会话
        cleanExpiredSessions();

        String action = arguments.path("action").asText();
        if (action.isEmpty()) {
            return buildError("【缺少参数】action 字段缺失或为空。请设置 action 为 create/batch_complete/batch_reopen/list 之一");
        }

        ReadWriteLock lock = sessionLocks.computeIfAbsent(sessionId, k -> new ReentrantReadWriteLock());

        switch (action) {
            case "create":
                return handleCreate(sessionId, arguments, lock);
            case "complete":
                return handleComplete(sessionId, arguments, lock, false);
            case "batch_complete":
                return handleBatchComplete(sessionId, arguments, lock);
            case "batch_reopen":
                return handleBatchReopen(sessionId, arguments, lock);
            case "reopen":
                // 向后兼容：单个 reopen 走 batch_reopen 逻辑
                return handleComplete(sessionId, arguments, lock, true);
            case "list":
                return handleList(sessionId, lock);
            case "ledger":
                return handleLedger(sessionId, arguments);
            case "note":
                return handleNote(sessionId, arguments);
            default:
                return buildError("【不支持的操作】action 值 '" + action + "' 无效。支持的操作：create / batch_complete / batch_reopen / list / ledger / note。完整流程：先 create 登记任务，执行后用 batch_complete 标记完成，最后 list 确认");
        }
    }

    // ==================== handleLedger / handleNote（任务台账） ====================

    /**
     * 读任务台账全文（跨会话恢复用）。
     *
     * <p>与 {@code list} 的区别：{@code list} 读内存里的当前清单，换个会话就没了；
     * {@code ledger} 读磁盘文件，能拿到上个会话留下的阶段、进度、发现——
     * 这正是「关了应用第二天接着干」时唯一能接上的东西。</p>
     */
    private String handleLedger(Long sessionId, JsonNode arguments) {
        Path root = taskLedgerService.rootOf(ProjectRootContext.get());
        if (root == null) {
            return buildError("【无法读取】当前没有有效的工作目录");
        }
        String domain = taskLedgerService.resolveDomain(
                root, arguments.path("domain").asText(null), sessionId);
        String content = taskLedgerService.readDomain(root, domain);
        if (content == null) {
            // 没有台账不算错误：说明这个会话还没建过清单，可能是个简单任务
            return "任务域「" + domain + "」还没有台账记录。\n"
                    + "复杂任务（预计 5+ 次工具调用）请先用 action=create 登记清单，"
                    + "台账会自动建在 .codecraft/tasks/" + domain + "/ 下。\n"
                    + "已有其他域时可用 action=list 查看当前清单，或直接指定 domain 读取。";
        }
        return "📒 任务台账「" + domain + "」：\n" + content;
    }

    /**
     * 往台账补一条发现或错误（模型主动调用）。
     *
     * <p>为什么自动捕获之外还要手动入口：自动只能覆盖「工具失败」，
     * 而架构级的结论（「这两处共用同一份缓存，改一处必须同步另一处」）只有模型自己知道，
     * 不写下来下次会话就重新踩一遍。</p>
     */
    private String handleNote(Long sessionId, JsonNode arguments) {
        String text = arguments.path("text").asText("");
        if (text.isBlank()) {
            return buildError("【缺少参数】note 操作需要 text。示例：{\"action\": \"note\", \"text\": \"UserService 与 AuthService 共用同一份缓存\"}");
        }
        Path root = taskLedgerService.rootOf(ProjectRootContext.get());
        if (root == null) {
            return buildError("【无法写入】当前没有有效的工作目录");
        }
        String domain = taskLedgerService.resolveDomain(
                root, arguments.path("domain").asText(null), sessionId);

        // 域不存在时自动建一个：note 往往是「任务开始前先记下已知信息」，此时清单可能还没建
        if (!java.nio.file.Files.isDirectory(taskLedgerService.domainDir(root, domain))) {
            // 首个待办传 null：note 只是想要个放发现的地方，不该顺手造一条
            // `- [ ] conv-123` 的假任务（那会让该域永远「进行中」，每轮白占预算）
            taskLedgerService.ensureDomain(root, domain, null, sessionId);
        }

        String kind = arguments.path("kind").asText("finding");
        if ("error".equalsIgnoreCase(kind)) {
            String attempt = arguments.path("attempt").asText("（未记录）");
            boolean solved = arguments.path("solved").asBoolean(false);
            taskLedgerService.appendError(root, domain, text, attempt, solved);
        } else {
            taskLedgerService.appendFinding(root, domain, text);
        }
        return "✅ 已记入任务台账「" + domain + "」：\n- " + text;
    }

    // ==================== handleCreate ====================

    private String handleCreate(Long sessionId, JsonNode arguments, ReadWriteLock lock) {
        JsonNode tasksNode = arguments.path("tasks");
        if (tasksNode.isMissingNode() || !tasksNode.isArray() || tasksNode.isEmpty()) {
            return buildError("【缺少参数】create 操作需要 tasks 数组。示例：{\"tasks\": [{\"id\": \"T1\", \"description\": \"创建 users 表\"}]}");
        }

        // 检查冲突
        lock.readLock().lock();
        try {
            List<TaskItem> existing = taskMap.get(sessionId);
            if (existing != null && !existing.isEmpty()) {
                long pending = existing.stream().filter(t -> t.status == TaskStatus.PENDING).count();
                if (pending > 0) {
                    return buildError("【任务冲突】当前会话已有 " + pending + " 个未完成任务。请先调用 action=list 查看进度，完成未完成任务后再 create 新任务清单。如确定要重置，先 batch_complete 剩余任务再重新 create");
                }
            }
        } finally {
            lock.readLock().unlock();
        }

        List<TaskItem> tasks = new ArrayList<>();
        for (JsonNode item : tasksNode) {
            String id = item.path("id").asText();
            String description = item.path("description").asText();
            if (id.isEmpty() || description.isEmpty()) {
                return buildError("【缺少参数】任务项的 id 和 description 不能为空。示例：{\"id\": \"T1\", \"description\": \"创建数据库连接配置\"}");
            }
            String priorityStr = item.path("priority").asText();
            TaskPriority priority = TaskPriority.MEDIUM;
            if (!priorityStr.isEmpty()) {
                try {
                    priority = TaskPriority.valueOf(priorityStr.toUpperCase());
                } catch (IllegalArgumentException e) {
                    return buildError("【无效参数】优先级值 '" + priorityStr + "' 不合法。合法值：HIGH / MEDIUM / LOW（不区分大小写），如 \"HIGH\"");
                }
            }
            List<String> dependsOn = new ArrayList<>();
            JsonNode dependsNode = item.path("depends_on");
            if (dependsNode.isArray()) {
                for (JsonNode dep : dependsNode) {
                    dependsOn.add(dep.asText());
                }
            }
            String group = item.path("group").asText("");
            tasks.add(new TaskItem(id, description, priority, dependsOn, group));
        }

        // 编号规范校验：每轮 create 都是一个全新清单，编号必须恰好为 T1..Tn 连续。
        // 防止模型参考上下文里的历史清单接着编号（T5、T9...），导致新一轮清单看起来「续上」了旧清单
        String idError = validateTaskIds(tasks);
        if (idError != null) {
            return buildError(idError);
        }

        lock.writeLock().lock();
        try {
            taskMap.put(sessionId, tasks);
            lastAccessTime.put(sessionId, System.currentTimeMillis());
        } finally {
            lock.writeLock().unlock();
        }

        log.info("会话 {} 创建了 {} 个任务", sessionId, tasks.size());

        // 按分组输出，同组可并行
        Map<String, List<TaskItem>> grouped = tasks.stream()
                .collect(java.util.stream.Collectors.groupingBy(
                    t -> t.group.isEmpty() ? "_default" : t.group,
                    java.util.stream.Collectors.toList()
                ));

        StringBuilder sb = new StringBuilder();
        sb.append("✅ 任务清单已创建（共 ").append(tasks.size()).append(" 项）：\n\n");

        // 先输出有分组的
        for (var entry : grouped.entrySet()) {
            String groupName = entry.getKey();
            List<TaskItem> groupTasks = entry.getValue();
            if ("_default".equals(groupName)) {
                for (TaskItem task : groupTasks) {
                    appendTaskItem(sb, task);
                }
            } else {
                boolean hasDeps = groupTasks.stream().anyMatch(t -> !t.dependsOn.isEmpty());
                sb.append("  ── 组: ").append(groupName)
                  .append("（").append(groupTasks.size()).append(" 项")
                  .append(hasDeps ? "，按顺序执行" : "，可并行执行")
                  .append("）──\n");
                for (TaskItem task : groupTasks) {
                    appendTaskItem(sb, task);
                }
            }
        }

        sb.append("\n请按顺序执行各项任务，每完成一项后调用 complete 操作标记。");
        if (tasks.stream().anyMatch(t -> !t.dependsOn.isEmpty())) {
            sb.append("\n注意：部分任务有依赖关系，请确保依赖任务完成后再开始。");
        }
        // 任务台账：把清单同步落一份到 .codecraft/tasks/<domain>/
        // 只在建清单时建域；后续 complete 只往里追加，域不存在时不凭空创建
        writeLedgerOnCreate(sessionId, arguments, tasks);

        // 附加结构化 JSON
        sb.append("\n\n---TASK_JSON---\n");
        sb.append(toTaskListJson(tasks));
        return sb.toString();
    }

    /**
     * 建任务清单时同步创建台账域并登记待办。
     *
     * <p>失败只记日志：台账是记忆增强，写不进去也不能让 create 失败——
     * 否则「日志目录权限不对」会把整个任务管理拖死。</p>
     */
    private void writeLedgerOnCreate(Long sessionId, JsonNode arguments, List<TaskItem> tasks) {
        try {
            Path root = taskLedgerService.rootOf(ProjectRootContext.get());
            if (root == null) {
                return;
            }
            // 域：默认按会话派生，模型显式传 domain 时用它（一个会话里做两件不相关的事时分开）
            String domain = taskLedgerService.resolveDomain(
                    root, arguments.path("domain").asText(null), sessionId);
            // 跨重启后内存清单已空，磁盘上可能还压着上次未完成的清单：
            // 先归档它，否则新任务会追加到旧清单下面，两份混成一份、进度彻底失真
            taskLedgerService.archiveExistingPlan(root, domain);
            // 域标题取第一项任务名——清单通常是围绕一件事拆出来的
            String title = tasks.isEmpty() ? domain : tasks.get(0).description;
            taskLedgerService.ensureDomain(root, domain, title, sessionId);
            // 逐条写入阶段清单：ensureDomain 只放第一条，其余必须在这里补齐，
            // 否则 complete 时找不到目标项，勾选会静默失败（清单永远停在 0/1）
            for (TaskItem task : tasks) {
                taskLedgerService.addPlanItem(root, domain, task.description);
                taskLedgerService.appendProgress(root, domain,
                        "登记：" + task.id + " " + task.description);
            }
        } catch (RuntimeException e) {
            log.debug("同步任务台账失败（已忽略）: {}", e.getMessage());
        }
    }

    /**
     * 标记完成时同步台账：勾选阶段清单 + 追加一条进度。
     *
     * <p>只对「完成」生效，reopen 不写——重新打开不是进展，写进去会把日志搞乱。</p>
     */
    private void writeLedgerOnComplete(Long sessionId, TaskItem task) {
        try {
            Path root = taskLedgerService.rootOf(ProjectRootContext.get());
            if (root == null) {
                return;
            }
            String domain = taskLedgerService.resolveDomain(root, null, sessionId);
            boolean marked = taskLedgerService.completePlanItem(root, domain, task.description);
            if (!marked) {
                // 清单里找不到（描述被改过，或台账是后来补建的）→ 补一条已完成项，
                // 保证 plan 反映真实进度；否则该任务永远挂在未完成，域也不会归档
                taskLedgerService.addCompletedItem(root, domain, task.description);
            }
            taskLedgerService.appendProgress(root, domain, "完成：" + task.id + " " + task.description);
        } catch (RuntimeException e) {
            log.debug("同步任务台账失败（已忽略）: {}", e.getMessage());
        }
    }

    // ==================== handleComplete (单个) ====================

    private String handleComplete(Long sessionId, JsonNode arguments, ReadWriteLock lock, boolean isReopen) {
        String taskId = arguments.path("task_id").asText();
        if (taskId.isEmpty()) {
            return buildError("【缺少参数】" + (isReopen ? "batch_reopen" : "complete") + " 操作需要 task_id。示例：{\"action\": \"complete\", \"task_id\": \"T1\"}");
        }

        lock.writeLock().lock();
        try {
            List<TaskItem> tasks = getTasksOrNull(sessionId);
            if (tasks == null) {
                return buildError("【无任务记录】当前会话没有已创建的任务。请先调用 action=create 登记任务列表，然后再标记单个任务完成");
            }

            for (TaskItem task : tasks) {
                if (task.id.equals(taskId)) {
                    TaskStatus targetStatus = isReopen ? TaskStatus.PENDING : TaskStatus.COMPLETED;
                    if (task.status == targetStatus) {
                        return buildResult(taskId + (isReopen ? " 已经是待完成状态" : " 已经标记为完成"));
                    }
                    task.status = targetStatus;
                    lastAccessTime.put(sessionId, System.currentTimeMillis());
                    log.info("会话 {} 任务 {} {}", sessionId, taskId, isReopen ? "重新打开" : "标记完成");

                    // 台账：完成时勾选阶段 + 记一条进度（reopen 不算进展，不写）
                    if (!isReopen) {
                        writeLedgerOnComplete(sessionId, task);
                    }
                    String icon = isReopen ? "🔄" : "✅";
                    String actionText = isReopen ? "已重新打开" : "已完成";
                    return buildResult(icon + " 任务 " + taskId + " " + actionText + "！\n" + getProgressSummary(tasks), tasks);
                }
            }
            return buildError("【任务不存在】未找到任务 " + taskId + "。请用 action=list 查看当前任务列表，确认正确的 task_id 后重试");
        } finally {
            lock.writeLock().unlock();
        }
    }

    // ==================== handleBatchComplete ====================

    private String handleBatchComplete(Long sessionId, JsonNode arguments, ReadWriteLock lock) {
        JsonNode idsNode = arguments.path("task_ids");
        if (idsNode.isMissingNode() || !idsNode.isArray() || idsNode.isEmpty()) {
            return buildError("【缺少参数】batch_complete 操作需要 task_ids 数组。示例：{\"action\": \"batch_complete\", \"task_ids\": [\"T1\", \"T2\"]}");
        }

        List<String> ids = new ArrayList<>();
        for (JsonNode idNode : idsNode) {
            ids.add(idNode.asText());
        }

        lock.writeLock().lock();
        try {
            List<TaskItem> tasks = getTasksOrNull(sessionId);
            if (tasks == null) {
                return buildError("【无任务记录】当前会话没有已创建的任务。请先调用 action=create 登记任务列表，然后再批量标记完成");
            }

            List<String> completed = new ArrayList<>();
            List<String> notFound = new ArrayList<>();
            List<String> alreadyDone = new ArrayList<>();

            for (String id : ids) {
                boolean found = false;
                for (TaskItem task : tasks) {
                    if (task.id.equals(id)) {
                        found = true;
                        if (task.status == TaskStatus.COMPLETED) {
                            alreadyDone.add(id);
                        } else {
                            task.status = TaskStatus.COMPLETED;
                            completed.add(id);
                        }
                        break;
                    }
                }
                if (!found) {
                    notFound.add(id);
                }
            }

            lastAccessTime.put(sessionId, System.currentTimeMillis());
            log.info("会话 {} 批量完成任务: {}", sessionId, completed);

            // 台账：批量完成时逐条勾选 + 记进度（复用单条的逻辑，保证两条路径写出的内容一致）
            for (String id : completed) {
                for (TaskItem task : tasks) {
                    if (task.id.equals(id)) {
                        writeLedgerOnComplete(sessionId, task);
                        break;
                    }
                }
            }

            StringBuilder sb = new StringBuilder();
            if (!completed.isEmpty()) {
                sb.append("✅ 批量完成任务：").append(String.join(", ", completed)).append("\n");
            }
            if (!alreadyDone.isEmpty()) {
                sb.append("⚠️ 已是完成状态：").append(String.join(", ", alreadyDone)).append("\n");
            }
            if (!notFound.isEmpty()) {
                sb.append("❌ 未找到任务：").append(String.join(", ", notFound)).append("\n");
            }
            sb.append(getProgressSummary(tasks));
            return buildResult(sb.toString(), tasks);
        } finally {
            lock.writeLock().unlock();
        }
    }

    // ==================== handleBatchReopen ====================

    private String handleBatchReopen(Long sessionId, JsonNode arguments, ReadWriteLock lock) {
        JsonNode idsNode = arguments.path("task_ids");
        if (idsNode.isMissingNode() || !idsNode.isArray() || idsNode.isEmpty()) {
            return buildError("【缺少参数】batch_reopen 操作需要 task_ids 数组。示例：{\"action\": \"batch_reopen\", \"task_ids\": [\"T1\", \"T2\"]}");
        }

        List<String> ids = new ArrayList<>();
        for (JsonNode idNode : idsNode) {
            ids.add(idNode.asText());
        }

        lock.writeLock().lock();
        try {
            List<TaskItem> tasks = getTasksOrNull(sessionId);
            if (tasks == null) {
                return buildError("【无任务记录】当前会话没有已创建的任务。请先调用 action=create 登记任务列表，然后再批量重新打开");
            }

            List<String> reopened = new ArrayList<>();
            List<String> notFound = new ArrayList<>();
            List<String> alreadyPending = new ArrayList<>();

            for (String id : ids) {
                boolean found = false;
                for (TaskItem task : tasks) {
                    if (task.id.equals(id)) {
                        found = true;
                        if (task.status == TaskStatus.PENDING) {
                            alreadyPending.add(id);
                        } else {
                            task.status = TaskStatus.PENDING;
                            reopened.add(id);
                        }
                        break;
                    }
                }
                if (!found) {
                    notFound.add(id);
                }
            }

            lastAccessTime.put(sessionId, System.currentTimeMillis());
            log.info("会话 {} 批量重开任务: {}", sessionId, reopened);

            StringBuilder sb = new StringBuilder();
            if (!reopened.isEmpty()) {
                sb.append("🔄 批量重开任务：").append(String.join(", ", reopened)).append("\n");
            }
            if (!alreadyPending.isEmpty()) {
                sb.append("⚠️ 已是待完成状态：").append(String.join(", ", alreadyPending)).append("\n");
            }
            if (!notFound.isEmpty()) {
                sb.append("❌ 未找到任务：").append(String.join(", ", notFound)).append("\n");
            }
            sb.append(getProgressSummary(tasks));
            return buildResult(sb.toString(), tasks);
        } finally {
            lock.writeLock().unlock();
        }
    }

    // ==================== handleList ====================

    private String handleList(Long sessionId, ReadWriteLock lock) {
        lock.readLock().lock();
        try {
            List<TaskItem> tasks = getTasksOrNull(sessionId);
            if (tasks == null) {
                // 内存里的清单只活在本会话；换会话后模型会以为「什么都没做过」。
                // 这里主动指路到磁盘台账，否则它永远不会想到去读历史任务。
                return buildResult("当前会话没有任务记录。\n"
                        + "若需要接着之前的任务继续做，可用 action=ledger 读取本工作目录的任务台账"
                        + "（.codecraft/tasks/ 下，跨会话保留）。");
            }

            lastAccessTime.put(sessionId, System.currentTimeMillis());

            long completed = tasks.stream().filter(t -> t.status == TaskStatus.COMPLETED).count();
            long total = tasks.size();
            boolean allDone = completed == total;

            StringBuilder sb = new StringBuilder();
            if (allDone) {
                sb.append("✅ 全部任务已完成（").append(total).append("/").append(total).append("）\n\n");
            } else {
                sb.append("⏳ 任务进度：").append(completed).append("/").append(total).append(" 已完成\n\n");
            }

            // 按分组输出
            Map<String, List<TaskItem>> grouped = tasks.stream()
                    .collect(java.util.stream.Collectors.groupingBy(
                        t -> t.group.isEmpty() ? "_default" : t.group,
                        java.util.stream.Collectors.toList()
                    ));
            for (var entry : grouped.entrySet()) {
                String groupName = entry.getKey();
                List<TaskItem> groupTasks = entry.getValue();
                if (!"_default".equals(groupName)) {
                    sb.append("  ── 组: ").append(groupName).append(" ──\n");
                }
                for (TaskItem task : groupTasks) {
                    appendTaskItem(sb, task);
                }
            }
            if (!allDone) {
                sb.append("\n⚠️ 还有 ").append(total - completed).append(" 个任务未完成，请继续处理。");
            }

            return buildResult(sb.toString(), tasks);
        } finally {
            lock.readLock().unlock();
        }
    }

    // ==================== 辅助方法 ====================

    private List<TaskItem> getTasksOrNull(Long sessionId) {
        List<TaskItem> tasks = taskMap.get(sessionId);
        if (tasks == null || tasks.isEmpty()) return null;
        return tasks;
    }


    private String getProgressSummary(List<TaskItem> tasks) {
        long completed = tasks.stream().filter(t -> t.status == TaskStatus.COMPLETED).count();
        long total = tasks.size();
        return "当前进度：" + completed + "/" + total + " 已完成";
    }

    /**
     * 构建任务列表的结构化 JSON
     */
    private String toTaskListJson(List<TaskItem> tasks) {
        try {
            ArrayNode arr = objectMapper.createArrayNode();
            for (TaskItem t : tasks) {
                ObjectNode node = objectMapper.createObjectNode();
                node.put("id", t.id);
                node.put("description", t.description);
                node.put("status", t.status.name().toLowerCase());
                node.put("priority", t.priority.name());
                if (!t.group.isEmpty()) {
                    node.put("group", t.group);
                }
                if (!t.dependsOn.isEmpty()) {
                    ArrayNode deps = objectMapper.createArrayNode();
                    for (String dep : t.dependsOn) deps.add(dep);
                    node.set("depends_on", deps);
                }
                arr.add(node);
            }
            return objectMapper.writeValueAsString(arr);
        } catch (Exception e) {
            return "[]";
        }
    }

    /**
     * 构建返回结果（文本 + 结构化 JSON）
     */
    private String buildResult(String text) {
        return text;
    }

    private String buildResult(String text, List<TaskItem> tasks) {
        if (tasks == null) return text;
        return text + "\n\n---TASK_JSON---\n" + toTaskListJson(tasks);
    }

    private String buildError(String message) {
        return message;
    }

    /**
     * 清理过期会话数据
     */
    private void cleanExpiredSessions() {
        long now = System.currentTimeMillis();
        List<Long> expired = new ArrayList<>();
        for (var entry : lastAccessTime.entrySet()) {
            if (now - entry.getValue() > SESSION_TIMEOUT_MS) {
                expired.add(entry.getKey());
            }
        }
        for (Long id : expired) {
            taskMap.remove(id);
            sessionLocks.remove(id);
            lastAccessTime.remove(id);
            log.info("清理过期会话任务数据: {}", id);
        }
    }

    /**
     * 校验任务编号规范：必须恰好为 T1..Tn 连续递增（n = 任务总数），不重号、不缺号、格式合法。
     *
     * <p>背景：数据本就按会话隔离、create 是整体替换（每轮一个新清单），但编号由模型自行填写——
     * 上一轮清单全部完成后，模型容易参考上下文里的历史编号接着编（T5、T9...），让新一轮清单
     * 看起来「续上」了旧清单。工具端强制编号从 T1 开始；校验失败返回带纠正指引的错误，
     * 模型按提示重置 id 与 depends_on 后重试即可。顺带覆盖此前缺失的重复 id 校验
     * （重号会导致缺号，complete 时还会命中错误任务）。</p>
     *
     * @return null = 合法；否则返回可直接返回给模型的错误信息
     */
    private String validateTaskIds(List<TaskItem> tasks) {
        int size = tasks.size();
        Set<Integer> seen = new HashSet<>();
        List<String> invalidIds = new ArrayList<>();
        for (TaskItem task : tasks) {
            if (!task.id.matches("T[1-9][0-9]*")) {
                invalidIds.add(task.id.isEmpty() ? "(空)" : task.id);
                continue;
            }
            int num = Integer.parseInt(task.id.substring(1));
            if (!seen.add(num)) {
                return "【编号不规范】任务编号 '" + task.id + "' 重复。编号必须恰好为 T1..T" + size
                        + " 连续且不重复——每轮 create 都是一个全新清单，编号从 T1 开始，不要延续历史清单的编号；"
                        + "请重置所有 id（depends_on 同步改用新编号）后重新调用 create";
            }
        }
        if (!invalidIds.isEmpty()) {
            return "【编号不规范】以下任务 id 不是 T+数字 格式：" + String.join("、", invalidIds)
                    + "。编号必须恰好为 T1..T" + size + " 连续递增——每轮 create 都是一个全新清单，编号从 T1 开始；"
                    + "请重置所有 id（depends_on 同步改用新编号）后重新调用 create";
        }
        for (int i = 1; i <= size; i++) {
            if (!seen.contains(i)) {
                String passed = seen.stream().sorted().map(n -> "T" + n)
                        .collect(Collectors.joining("、"));
                return "【编号不规范】编号应恰好为 T1..T" + size + " 连续递增，当前缺少 T" + i
                        + "（传入：" + passed + "）。"
                        + "每轮 create 都是一个全新清单，编号从 T1 开始，不要延续历史清单的编号（如 T5、T9）；"
                        + "请重置所有 id（depends_on 同步改用新编号）后重新调用 create";
            }
        }
        return null;
    }

    // ==================== 内部类 ====================

    private enum TaskStatus {
        PENDING, COMPLETED
    }

    private enum TaskPriority {
        HIGH, MEDIUM, LOW
    }

    private static class TaskItem {
        final String id;
        final String description;
        final TaskPriority priority;
        final List<String> dependsOn;
        final String group;
        TaskStatus status;

        TaskItem(String id, String description, TaskPriority priority, List<String> dependsOn, String group) {
            this.id = id;
            this.description = description;
            this.priority = priority != null ? priority : TaskPriority.MEDIUM;
            this.dependsOn = dependsOn != null ? dependsOn : new ArrayList<>();
            this.group = group != null ? group : "";
            this.status = TaskStatus.PENDING;
        }
    }

    /**
     * 添加任务项到 StringBuilder（含状态、优先级、依赖信息）
     */
    private void appendTaskItem(StringBuilder sb, TaskItem task) {
        String statusIcon = task.status == TaskStatus.COMPLETED ? "✅" : "⏳";
        sb.append("  ").append(statusIcon).append(" ").append(task.id).append(" - ").append(task.description);
        if (task.priority == TaskPriority.HIGH) {
            sb.append(" [HIGH]");
        }
        if (!task.dependsOn.isEmpty()) {
            sb.append(" ← 依赖: ").append(String.join(", ", task.dependsOn));
        }
        sb.append("\n");
    }
}
