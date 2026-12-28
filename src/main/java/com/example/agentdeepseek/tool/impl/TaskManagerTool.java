package com.example.agentdeepseek.tool.impl;

import com.example.agentdeepseek.knowledge.service.projectcontext.TaskLedgerService;
import com.example.agentdeepseek.tool.Tool;
import com.example.agentdeepseek.tool.task.TaskItem;
import com.example.agentdeepseek.tool.task.TaskListJson;
import com.example.agentdeepseek.tool.task.TaskPriority;
import com.example.agentdeepseek.tool.task.TaskProgressStore;
import com.example.agentdeepseek.tool.task.TaskStatus;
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

    /** 任务清单 → 结构化 JSON（与搭车更新共用同一份格式，前端才不会一半能解析一半不能） */
    private final TaskListJson taskListJson;

    /**
     * 会话级任务清单共享状态。
     *
     * <p>原来这里是本类私有的内存映射（任务清单 / 会话锁 / 最后访问时间）。
     * 搭车式进度更新发生在统一执行管道里，必须与工具共用同一份状态——
     * 否则两边各改各的，进度会「看起来更新了、下次查又变回去」。</p>
     */
    private final TaskProgressStore progressStore;

    /**
     * 任务台账：把任务状态额外落到 {@code .codecraft/tasks/}。
     *
     * <p><b>为什么内存里有一份还要再落文件</b>：内存清单只活在当前会话，
     * 上下文一压缩或换会话，模型就再也想不起来「做到第几步」——而这恰恰是长任务最容易断的地方。
     * 文件是唯一能跨会话被读到的载体。</p>
     */
    private final TaskLedgerService taskLedgerService;

    public TaskManagerTool(ObjectMapper objectMapper, TaskLedgerService taskLedgerService,
                           TaskProgressStore progressStore, TaskListJson taskListJson) {
        this.objectMapper = objectMapper;
        this.taskLedgerService = taskLedgerService;
        this.progressStore = progressStore;
        this.taskListJson = taskListJson;
    }

    /**
     * 开局规则（“3 步以上先建清单、每完成一步顺手打勾”）：产品定稿，逐字贴进工具描述，
     * <b>不得改写任何字符</b>。放在工具 description 而不是系统提示里，
     * 是因为工具定义每轮随请求下发，存量长会话也能读到；未授权 task_manager 的会话
     * 该工具不下发，规则自然不存在。
     */
    public static final String OPENING_RULE =
            "3 步以上的任务先 task_manager create 建清单；每完成一步用其它工具搭 task_progress 打勾（或 task_manager batch_complete 补记）；task_manager 不接受该字段。";

    @Override
    public String getName() {
        return "task_manager";
    }

    @Override
    public String getDescription() {
        return "管理任务与项目记录。两种用法按任务大小选：\n"
                + "【大任务】create 登记清单后，进度用「搭车」方式更新（下一次工具调用带上 task_progress 字段），"
                + "不要等全部做完再批量标记；batch_complete 只用于补记历史。每次 create 都是全新清单，编号从 T1 连续递增。\n"
                + "【小改动 / bug 修复】不必 create，直接用 note 记一条决策——这是本项目「记住为什么」的唯一入口。\n"
                + "【note 硬要求】kind=decision（默认）或 constraint 时，text 写【结论】、reason 写【为什么】，"
                + "reason 缺失会被直接拒绝——不允许落「改了 X 文件」这类半截记录。kind=finding/error 用于过程发现与报错。\n"
                + "【什么必须记】改缓存 / 上下文拼装 / 协议与序列化 / 并发与锁 / 事务边界 / 配置语义；"
                + "修了排查超过两轮的 bug（记清为什么会坏）；做了方案取舍（另一个方案为什么不行）；"
                + "加了「看着能删其实不能删」的约束。改文案、调样式、重命名不用记。\n"
                + "【怎么记】domain 用【模块名】（英文短横线，如 sandbox-delivery、context-cache），不要用会话编号——"
                + "索引按模块名组织，乱命名等于以后搜不到。同一模块继续用同一个 domain。\n"
                + "【先查再写（硬性）】动任何有记录的模块前，必须先 action=ledger domain=<模块名> 读一遍——"
                + "记录里有「为什么这么定」和「不能破坏什么」，不读就改容易推翻以前的取舍；"
                + "不确定有哪些模块时先不传 domain 看总览。\n"
                + "【三个文件】.codecraft/tasks/<模块>/：task_plan（阶段 + 决策）、progress（每轮做了什么 + 为什么）、findings（发现与错误），跨会话保留。\n"
                + "【list 与 ledger】list 读本会话内存清单（换会话即空）；ledger 读磁盘记录（跨会话，含决策与历史）。\n"
                + "【字段说明】priority（HIGH/MEDIUM/LOW）、depends_on（前置依赖）、group（同组可并行）、domain（模块名）\n"
                + OPENING_RULE;
    }

    @Override
    public JsonNode getParameters() {
        ObjectNode parameters = objectMapper.createObjectNode();
        parameters.put("type", "object");

        ObjectNode properties = objectMapper.createObjectNode();

        // action
        ObjectNode action = objectMapper.createObjectNode();
        action.put("type", "string");
        action.put("description", "【必填】操作类型。create=登记多步任务清单（小改动不需要）；batch_complete=批量打勾（仅用于补记历史；正常进度请在下一次工具调用里带 task_progress 搭车更新）；batch_reopen=回退任务；list=看本会话清单；"
                + "ledger=读项目记录（不传 domain = 模块总览，传 domain = 该模块完整记录）；"
                + "note=记一条决策/约束/发现（不要求先 create，这是「改动即记录」的入口）");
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
        domainField.put("description", "【可选】模块名——记录按模块分目录（.codecraft/tasks/<模块名>/），索引也按模块名组织。"
                + "用语义化名字（小写英文 + 连字符），如 sandbox-delivery、context-cache、tool-registry；不要用会话编号。"
                + "同一模块的后续记录必须用同一个 domain。不传时按会话派生（只适合临时事项，事后基本搜不到）");
        properties.set("domain", domainField);

        // text（note 时必填）
        ObjectNode textField = objectMapper.createObjectNode();
        textField.put("type", "string");
        textField.put("description", "【note 时必填】一句话结论——写「判断/结论」而不是「改了某文件」。"
                + "好例子：注入内容必须与落库保持一致 / 旧工具不再注册进工具表。坏例子：修改了 DeepSeekServiceImpl");
        properties.set("text", textField);

        // kind（note 时可选）：默认 decision —— 大多数 note 记的都是「定成什么样、为什么」
        ObjectNode kindField = objectMapper.createObjectNode();
        kindField.put("type", "string");
        kindField.put("description", "【note 时可选】decision=决策（默认，必须有 reason）、constraint=约束（以后不能破坏什么，必须有 reason）、"
                + "finding=过程发现、error=报错。decision / constraint 缺 reason 会被直接拒绝写入");
        ArrayNode kindEnum = objectMapper.createArrayNode();
        kindEnum.add("decision");
        kindEnum.add("constraint");
        kindEnum.add("finding");
        kindEnum.add("error");
        kindField.set("enum", kindEnum);
        properties.set("kind", kindField);

        // reason（decision / constraint 必填）
        ObjectNode reasonField = objectMapper.createObjectNode();
        reasonField.put("type", "string");
        reasonField.put("description", "【kind=decision/constraint 必填】为什么这么定（渲染成「← 因为 ...」）。"
                + "缺了会被直接拒绝——不允许落「改了 X」这类半截记录");
        properties.set("reason", reasonField);

        // files（note 时可选）
        ObjectNode filesField = objectMapper.createObjectNode();
        filesField.put("type", "string");
        filesField.put("description", "【note 时可选】涉及文件（带行号更好），如 DeepSeekServiceImpl:1084、ContextBuilder:472，方便以后核对证据");
        properties.set("files", filesField);

        // why（complete / batch_complete 可选）
        ObjectNode whyField = objectMapper.createObjectNode();
        whyField.put("type", "string");
        whyField.put("description", "【complete / batch_complete 可选】这一步为什么这么做。涉及核心逻辑时必须传——"
                + "progress 会记成「完成：xxx ← 因为 yyy」");
        properties.set("why", whyField);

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
        progressStore.cleanExpired();

        String action = arguments.path("action").asText();
        if (action.isEmpty()) {
            return buildError("【缺少参数】action 字段缺失或为空。请设置 action 为 create / complete / batch_complete / batch_reopen / list / ledger / note 之一");
        }

        ReadWriteLock lock = progressStore.lockFor(sessionId);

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
                return buildError("【不支持的操作】action 值 '" + action + "' 无效。支持：create / complete / batch_complete / batch_reopen / list / ledger / note。"
                        + "大任务先 create 登记清单；小改动直接用 note 记决策（text=结论、reason=为什么）");
        }
    }

    // ==================== handleLedger / handleNote（任务台账） ====================

    /**
     * 读项目记录：不传 domain = 模块总览；传 domain = 该模块完整台账。
     *
     * <p>与 {@code list} 的区别：{@code list} 读内存里的当前清单，换个会话就没了；
     * {@code ledger} 读磁盘文件，能拿到上个会话（甚至几个月前）留下的阶段、进度、决策、发现——
     * 这正是「新会话一上手就知道这块以前怎么定的」的唯一来源。</p>
     */
    private String handleLedger(Long sessionId, JsonNode arguments) {
        Path root = taskLedgerService.rootOf(ProjectRootContext.get());
        if (root == null) {
            return buildError("【无法读取】当前没有有效的工作目录");
        }
        String explicit = arguments.path("domain").asText(null);
        // 不传模块名 → 模块总览（「索引 → 详情」导航的第一步，解决"不知道有哪些模块"）
        if (explicit == null || explicit.isBlank()) {
            String overview = taskLedgerService.buildDomainOverview(root);
            if (overview == null) {
                return "本工作目录还没有任何项目记录（.codecraft/tasks/ 为空）。\n"
                        + "涉及核心逻辑的改动完成后，用 action=note 记一条："
                        + "text=结论、reason=为什么（不要求先 create 任务清单）。";
            }
            return overview;
        }
        String domain = taskLedgerService.resolveDomain(root, explicit, sessionId);
        String content = taskLedgerService.readDomain(root, domain);
        if (content == null) {
            String overview = taskLedgerService.buildDomainOverview(root);
            return "模块「" + domain + "」还没有记录。\n"
                    + (overview == null ? "" : "\n当前已有模块：\n" + overview)
                    + "\n要新建记录：action=note domain=" + domain
                    + " kind=decision text=\"结论\" reason=\"为什么\"（会自动建目录）。";
        }
        return "📒 模块记录「" + domain + "」：\n" + content;
    }

    /**
     * 往模块记录里写一条：决策 / 约束 / 发现 / 错误（模型主动调用）。
     *
     * <p><b>这是「改动即记录」的入口，不要求先 create 任务清单</b>：简单任务、单点 bug 修复
     * 也必须留痕，否则下次会话只知道「代码长这样」，不知道「为什么长这样」。</p>
     *
     * <p><b>决策必须带原因</b>：{@code kind=decision/constraint} 时 {@code reason} 必填，
     * 缺了直接拒绝并回明确的补全指引——宁可这次没写进去，也不落一条「改了 X」的半截记录。</p>
     */
    private String handleNote(Long sessionId, JsonNode arguments) {
        String text = arguments.path("text").asText("");
        if (text.isBlank()) {
            return buildError("【缺少参数】note 需要 text（一句话结论）。示例："
                    + "{\"action\":\"note\",\"kind\":\"decision\",\"text\":\"注入内容必须与落库保持一致\","
                    + "\"reason\":\"只注入不落库会让下一轮重建序列分叉，前缀缓存整段失效\"}");
        }
        Path root = taskLedgerService.rootOf(ProjectRootContext.get());
        if (root == null) {
            return buildError("【无法写入】当前没有有效的工作目录");
        }
        String domain = taskLedgerService.resolveDomain(
                root, arguments.path("domain").asText(null), sessionId);

        // 域不存在时自动建一个：note 经常发生在「任务开始前」或「单点修复后」，此时清单可能还没建
        if (!java.nio.file.Files.isDirectory(taskLedgerService.domainDir(root, domain))) {
            // 首个待办传 null：note 只是想要个记录的地方，不该顺手造一条假任务
            // （那会让该域永远「进行中」，每轮白占预算）
            taskLedgerService.ensureDomain(root, domain, null, sessionId);
        }

        String kind = arguments.path("kind").asText("decision");
        String reason = arguments.path("reason").asText("");
        String files = arguments.path("files").asText("");

        if ("error".equalsIgnoreCase(kind)) {
            String attempt = arguments.path("attempt").asText("（未记录）");
            boolean solved = arguments.path("solved").asBoolean(false);
            taskLedgerService.appendError(root, domain, text, attempt, solved);
            return "✅ 已记入模块「" + domain + "」的错误记录：\n- " + text;
        }
        if ("finding".equalsIgnoreCase(kind)) {
            taskLedgerService.appendFinding(root, domain, text);
            return "✅ 已记入模块「" + domain + "」的过程发现：\n- " + text;
        }

        // decision / constraint：必须完整（结论 + 原因），否则拒绝写入
        if (reason.isBlank()) {
            return buildError("【记录不完整，已拒绝写入】kind=" + kind
                    + " 必须同时给出 reason（为什么这么定）。半截记录比不记录更糟——"
                    + "下次会话看到「" + text + "」仍然不知道为什么。\n"
                    + "请补全后重试：{\"action\":\"note\",\"domain\":\"" + domain + "\",\"kind\":\"" + kind
                    + "\",\"text\":\"" + text + "\",\"reason\":\"<为什么>\",\"files\":\"<涉及文件:行号>\"}");
        }
        boolean ok = taskLedgerService.appendDecision(root, domain, kind, text, reason, files);
        if (!ok) {
            return buildError("【写入失败】模块「" + domain + "」的决策写入失败（目录不可写或参数异常），"
                    + "请确认工作目录有效后重试");
        }
        String kindLabel = "constraint".equalsIgnoreCase(kind) ? "约束" : "决策";
        return "✅ 已记入模块「" + domain + "」的" + kindLabel + "：\n- " + text + " ← 因为 " + reason
                + (files.isBlank() ? "" : "\n  文件：" + files)
                + "\n（下次会话会通过索引看到这条结论；完整来龙去脉用 action=ledger domain=" + domain + " 查看）";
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
            List<TaskItem> existing = progressStore.getTasks(sessionId);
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
            // 写回共享状态（内部会刷新访问时间）
            progressStore.putTasks(sessionId, tasks);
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

        // 附加结构化 JSON（统一走 TaskListJson，与搭车更新格式一致）
        String json = taskListJson.toJson(tasks);
        if (json != null) {
            sb.append("\n\n---TASK_JSON---\n").append(json);
        }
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
    private void writeLedgerOnComplete(Long sessionId, TaskItem task, String why) {
        try {
            Path root = taskLedgerService.rootOf(ProjectRootContext.get());
            if (root == null) {
                return;
            }
            String domain = taskLedgerService.resolveDomain(root, null, sessionId);
            boolean marked = taskLedgerService.completePlanItem(root, domain, task.description);
            if (!marked) {
                // 清单里找不到（描述被改过，或台账是后来补建的）→ 补一条已完成项，
                // 保证 plan 反映真实进度；否则该任务永远挂在未完成
                taskLedgerService.addCompletedItem(root, domain, task.description);
            }
            // why 由调用方传入：涉及核心逻辑的步骤必须带原因，否则 progress 会退化成流水账
            taskLedgerService.appendProgress(root, domain, "完成：" + task.id + " " + task.description, why);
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
                    progressStore.touch(sessionId);
                    log.info("会话 {} 任务 {} {}", sessionId, taskId, isReopen ? "重新打开" : "标记完成");

                    // 台账：完成时勾选阶段 + 记一条进度（reopen 不算进展，不写）
                    if (!isReopen) {
                        writeLedgerOnComplete(sessionId, task, arguments.path("why").asText(null));
                    }
                    String icon = isReopen ? "🔄" : "✅";
                    String actionText = isReopen ? "已重新打开" : "已完成";
                    // 完成但没写原因 → 明确提示补全：progress 只有「完成：xxx」属于半截记录，
                    // 与「自动记录必须完整」的约定不符。提示不阻断（完成事实本身有效），但必须可见。
                    String reminder = "";
                    if (!isReopen && arguments.path("why").asText("").isBlank()) {
                        reminder = "\nⓘ 本次完成没有记录原因。若这一步涉及核心逻辑（缓存/上下文拼装/协议/并发/配置语义等），"
                                + "请补一条：action=note kind=decision text=\"结论\" reason=\"为什么\"——不要留半截记录。\n";
                    }
                    return buildResult(icon + " 任务 " + taskId + " " + actionText + "！\n"
                            + getProgressSummary(tasks) + reminder, tasks);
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

            progressStore.touch(sessionId);
            log.info("会话 {} 批量完成任务: {}", sessionId, completed);

            // 台账：批量完成时逐条勾选 + 记进度（复用单条的逻辑，保证两条路径写出的内容一致）
            String why = arguments.path("why").asText(null);
            for (String id : completed) {
                for (TaskItem task : tasks) {
                    if (task.id.equals(id)) {
                        writeLedgerOnComplete(sessionId, task, why);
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
            if (!completed.isEmpty() && (why == null || why.isBlank())) {
                sb.append("\nⓘ 本次批量完成没有记录原因。若其中有涉及核心逻辑（缓存/上下文拼装/协议/并发/配置语义等）的步骤，")
                        .append("请补一条：action=note kind=decision text=\"结论\" reason=\"为什么\"。\n");
            }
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

            progressStore.touch(sessionId);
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

            progressStore.touch(sessionId);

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
        List<TaskItem> tasks = progressStore.getTasks(sessionId);
        if (tasks == null || tasks.isEmpty()) return null;
        return tasks;
    }


    private String getProgressSummary(List<TaskItem> tasks) {
        long completed = tasks.stream().filter(t -> t.status == TaskStatus.COMPLETED).count();
        long total = tasks.size();
        return "当前进度：" + completed + "/" + total + " 已完成";
    }

    /**
     * 构建返回结果（文本 + 结构化 JSON）
     */
    private String buildResult(String text) {
        return text;
    }

    private String buildResult(String text, List<TaskItem> tasks) {
        if (tasks == null) return text;
        // JSON 生成统一走 TaskListJson：搭车更新用的是同一个类，
        // 两处格式永远一致，前端不需要区分「这份清单是谁写的」
        String json = taskListJson.toJson(tasks);
        return json == null ? text : text + "\n\n---TASK_JSON---\n" + json;
    }

    private String buildError(String message) {
        return message;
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

    // ==================== 内部工具 ====================

    // 任务项 / 状态 / 优先级已抽到 com.example.agentdeepseek.tool.task 包：
    // 搭车式进度更新在统一执行管道里读写同一份状态，类型必须共享

    /**
     * 添加任务项到 StringBuilder（含状态、优先级、依赖信息）
     */
    private void appendTaskItem(StringBuilder sb, TaskItem task) {
        // 三态各用各的图标：进行中不能被显示成「等着做」，否则用户看不出进展
        String statusIcon = switch (task.status) {
            case COMPLETED -> "✅";
            case IN_PROGRESS -> "🔄";
            case PENDING -> "⏳";
        };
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
