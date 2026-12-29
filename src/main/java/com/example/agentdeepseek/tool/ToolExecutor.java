package com.example.agentdeepseek.tool;

import com.example.agentdeepseek.conversation.service.ToolResultRawService;
import com.example.agentdeepseek.knowledge.service.projectcontext.TaskLedgerService;
import com.example.agentdeepseek.workspace.service.SnapshotService;
import com.example.agentdeepseek.knowledge.service.lesson.LessonRecorder;
import com.example.agentdeepseek.tool.task.TaskProgressConfig;
import com.example.agentdeepseek.tool.task.TaskProgressGuard;
import com.example.agentdeepseek.tool.task.TaskProgressSupport;
import com.example.agentdeepseek.tool.permission.ToolExecutionPipeline;
import com.example.agentdeepseek.tool.permission.ToolPermission;
import com.example.agentdeepseek.tool.permission.ToolPermissionRegistry;
import com.example.agentdeepseek.tool.service.ToolDetailService;
import com.example.agentdeepseek.util.ProjectRootContext;
import com.example.agentdeepseek.util.ToolContext;
import com.example.agentdeepseek.util.ToolResultBudget;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 工具执行器
 * 负责解析DeepSeek的工具调用请求，执行相应的工具并返回结果
 */
@Slf4j
@Component
public class ToolExecutor {

    private final ToolRegistry toolRegistry;
    private final ObjectMapper objectMapper;
    private final SnapshotService snapshotService;
    private final ToolExecutionPipeline executionPipeline;
    private final ToolPermissionRegistry permissionRegistry;
    private final ToolDetailService detailGenerator;
    private final LessonRecorder lessonRecorder;
    private final ToolResultBudget toolResultBudget;

    /** 工具结果原文存档：统一截断后把原文落库，供 read_tool_result 分页读取（2026-12-17） */
    private final ToolResultRawService toolResultRawService;

    /**
     * 任务台账：把本轮工具失败记进 {@code .codecraft/tasks/<domain>/findings.md}。
     *
     * <p>与 {@code LessonRecorder} 的分工：成长体系记「跨项目的通用经验」，
     * 台账记「这个任务里踩过的坑」——下次回到同一任务域时直接能看到，
     * 不用翻聊天记录。</p>
     */
    private final TaskLedgerService taskLedgerService;

    /**
     * 搭车式任务进度：从任意工具调用里提取进度清单，更新共享状态后把字段剥离。
     *
     * <p>为什么放在执行器这一层：这是所有工具调用的必经之路，一处接入即可覆盖全部工具，
     * 不需要改 22 个工具的入参定义。</p>
     */
    private final TaskProgressSupport taskProgressSupport;

    /** 搭车进度配置（是否开启、行数/行长上限） */
    private final TaskProgressConfig taskProgressConfig;

    public ToolExecutor(ToolRegistry toolRegistry, ObjectMapper objectMapper,
                        SnapshotService snapshotService,
                        ToolExecutionPipeline executionPipeline,
                        ToolPermissionRegistry permissionRegistry,
                        ToolDetailService detailGenerator,
                        LessonRecorder lessonRecorder,
                        ToolResultBudget toolResultBudget,
                        ToolResultRawService toolResultRawService,
                        TaskLedgerService taskLedgerService,
                        TaskProgressSupport taskProgressSupport,
                        TaskProgressConfig taskProgressConfig) {
        this.toolRegistry = toolRegistry;
        this.objectMapper = objectMapper;
        this.snapshotService = snapshotService;
        this.executionPipeline = executionPipeline;
        this.permissionRegistry = permissionRegistry;
        this.detailGenerator = detailGenerator;
        this.lessonRecorder = lessonRecorder;
        this.toolResultBudget = toolResultBudget;
        this.toolResultRawService = toolResultRawService;
        this.taskLedgerService = taskLedgerService;
        this.taskProgressSupport = taskProgressSupport;
        this.taskProgressConfig = taskProgressConfig;
    }

    // ============================================================
    // 工具调用结果
    // ============================================================

    /**
     * 结果文本 → 结构化状态。
     *
     * <p>只认两处权威信号：权限拒绝的固定文案（PermissionContext 全部含「未获批准」）
     * 与 {@link #isBusinessError(String)} + 四类异常前缀。
     * 注意不要用「已取消」做关键词：{@code git_submit} 的「✅ 已取消全部暂存」是成功。</p>
     */
    public static String deriveStatus(String content) {
        if (content == null) {
            // 与 ToolCallResult.isError() 对齐：null 一律视为失败（2026-12-07 修复）。
            // 旧实现 null 判成功、isError() 判失败，同一条结果两处结论相反。
            return "error";
        }
        if (content.isEmpty()) {
            // 空串是合法结果（命令无输出 / 文件为空），仍按成功处理
            return "success";
        }
        if (content.contains("未获批准") || content.startsWith("⛔ 任务已取消")) {
            return "cancelled";
        }
        /*
          命令类结果：退出码是唯一权威判据（2026-12-07 审查补）。
          构建日志里全是 error 字样、退出码 0 仍是成功；反过来退出码 1 但输出不带错误前缀，
          只看文本前缀表会判成功。
          ⚠ 必须认「首行是执行命令」而不是全文包含：读文件 / 看服务日志时正文里
          恰好回显「执行命令：」和一条失败退出码，会把一次成功的读取误判成失败。
        */
        if (isCommandResult(content)) {
            java.util.regex.Matcher exitMatcher = EXIT_CODE_PATTERN.matcher(content);
            if (exitMatcher.find()) {
                return "0".equals(exitMatcher.group(1)) ? "success" : "error";
            }
        }
        if (isBusinessError(content)
                || content.startsWith("工具调用失败:")
                || content.startsWith("工具参数解析失败:")
                || content.startsWith("工具执行异常:")
                || content.startsWith("错误：未知工具")) {
            return "error";
        }
        return "success";
    }

    /** 「退出码：N」——命令结果头部的唯一权威判据 */
    private static final java.util.regex.Pattern EXIT_CODE_PATTERN =
            java.util.regex.Pattern.compile("退出码[：:]\\s*(\\d+)");

    /** 结果是否是「执行命令」类（只认首行，避免正文回显误伤） */
    private static boolean isCommandResult(String content) {
        int end = content.indexOf('\n');
        String head = (end < 0 ? content : content.substring(0, end)).trim();
        return head.startsWith("执行命令：") || head.startsWith("执行命令:");
    }

    /** 失败标题关键词（固定前缀表覆盖不到的【匹配失败】【格式不支持】等） */
    private static final List<String> FAILURE_TITLE_WORDS = List.of(
            "失败", "错误", "异常", "不支持", "不存在", "超限", "拦截", "冲突", "限制",
            "未授权", "拒绝", "无法", "非法", "无效", "缺少", "过大", "为空", "未找到"
    );

    /**
     * 工具业务错误前缀：工具不抛异常、直接返回友好错误字符串（如参数缺失校验）。
     * 供 isError() 与执行后统一捕获使用；与 LessonReviewService.FRIENDLY_FAILURE_PATTERNS 保持对齐，
     * 避免「工具返回业务错误 → 成长体系漏捕获」的盲区。
     *
     * <p>本表只覆盖「固定前缀」；❌ / 错误： / 【标题含失败词】等判据在
     * {@link #isBusinessError(String)} 里，两者不要拆开看。</p>
     */
    /**
     * 状态来源：执行期异常。
     *
     * <p>最可靠的一档——Java 的异常是<b>强制</b>的：只要执行器 catch 住，失败事实就一定拿得到，
     * 与「工具作者有没有记得写错误前缀」无关。这也是「不穷举错误」的底气所在。</p>
     */
    public static final String STATUS_SOURCE_EXCEPTION = "exception";

    /**
     * 状态来源：文本判据（{@link #deriveStatus(String)}）。
     *
     * <p>兼容档：工具接口仍返回字符串，正常返回值只能靠既有前缀表推断。
     * 该档位的命中情况用 debug 日志可追溯，用于后续按数据逐步迁移高频工具。</p>
     */
    public static final String STATUS_SOURCE_TEXT = "text";

    /**
     * 错误码：文本判据判定为失败，但没有工具声明具体类别。
     *
     * <p>它精确表示「这是兜底路径得出的失败」——统计它的占比，就能知道还有多少工具
     * 值得改成抛 {@link ToolException} 自报类别。不要去扩充「更准的错误码清单」。</p>
     */
    public static final String ERROR_CODE_BUSINESS = "BUSINESS_ERROR";

    /** 错误码：未分类异常（兜底，永远可扩展，不需要穷举） */
    public static final String ERROR_CODE_INTERNAL = ToolException.INTERNAL;

    public static final List<String> BUSINESS_ERROR_PREFIXES = List.of(
            "【参数缺失】", "【缺少参数】", "【参数错误】", "【命令未找到】",
            "【执行异常】", "【启动失败】", "【权限不足】", "【文件不存在】",
            "【收集失败】", "【错误】");

    /** 工具返回的业务错误（不抛异常，直接返回友好错误字符串）判定 */
    public static boolean isBusinessError(String content) {
        if (content == null || content.isEmpty()) {
            return false;
        }
        for (String prefix : BUSINESS_ERROR_PREFIXES) {
            if (content.startsWith(prefix)) {
                return true;
            }
        }
        // 工具实现里另一套失败前缀：❌（git / browser / mcp / agent_invoke）与「错误：」（授权拒绝）
        if (content.startsWith("❌") || content.startsWith("错误：")) {
            return true;
        }
        /*
          固定前缀表覆盖不到的失败标题（2026-12-07 审查补）：
          file_writer 的【匹配失败】【批量编辑失败】【安全拦截】【内容超限】、
          excel 的【格式不支持】、project_info 的【文件未找到】……这些都不在表里，
          以前会被当成成功（前端绿标、成长体系也不记）。

          只认「标题里带失败语义」的【】块，绝不退回「以【】开头就是失败」：
          【任务台账】【项目记录】【模块结构】【最终答复】【技能详情】等成功标题不含这些词。
        */
        if (content.startsWith("【")) {
            int end = content.indexOf("】");
            if (end > 1 && end <= 25) {
                String title = content.substring(1, end);
                for (String word : FAILURE_TITLE_WORDS) {
                    if (title.contains(word)) return true;
                }
            }
        }
        /*
          双层标题（desktop / screen_capture / execute_sql）：`【错误类型】【参数错误】…`。
          首层只是分类，真正的错误类型在第二个括号里；只看前缀表会把它当成成功。
          这里只认「错误类型」这个固定分类词，不会误伤以【】开头的成功输出（【任务台账】等）。
        */
        if (content.startsWith("【错误类型】")) {
            return true;
        }
        return false;
    }

    /**
     * 异常 → 结构化失败（<b>异常归一化的唯一出口</b>）。
     *
     * <p><b>为什么收敛到一处</b>：状态判定曾出现「同一条结果两处结论相反」的事故
     * （null 判成功 / isError 判失败）。异常归一化如果再各写一套，同类问题必然复发。</p>
     *
     * <p><b>为什么不需要穷举错误</b>：本方法不预测任何具体故障，只做三件事——
     * 取错误码（工具声明则用声明值，否则 INTERNAL）、取消息（空则用异常类名）、
     * 生成模型与前端都能识别的固定前缀文案。任何未来才出现的异常都会被自动接住。</p>
     *
     * @param e 执行期抛出的任意异常（可为 null，防御性处理）
     * @return 模型可见文案 + 结构化错误码
     */
    public static ToolFailureInfo describeFailure(Throwable e) {
        String code = (e instanceof ToolException te) ? te.getCode() : ERROR_CODE_INTERNAL;
        String raw = (e == null) ? null : e.getMessage();
        if (raw == null || raw.isBlank()) {
            raw = (e == null) ? "未知错误" : e.getClass().getSimpleName();
        }
        String brief = raw.length() > 120 ? raw.substring(0, 120) + "..." : raw;
        // 前缀必须与 isBusinessError / deriveStatus 的识别表对齐，否则失败会被判成功
        return new ToolFailureInfo("工具执行异常: " + brief, code);
    }

    /**
     * 异常归一化结果。
     *
     * @param content   模型可见的失败文案（恒以「工具执行异常: 」开头）
     * @param errorCode 结构化错误码（{@link ToolException} 的声明值，或 INTERNAL）
     */
    public record ToolFailureInfo(String content, String errorCode) {
    }

    public static class ToolCallResult {
        private final String toolCallId;
        private final String toolName;
        private final String content;
        private final boolean restricted;
        private final String operationSummary;
        /** M5：工具要求注入 user 消息的文件资产ID列表（桌面截图等写入；null/空表示无注入） */
        private final List<Long> injectUserFileAssetIds;
        /** M5：注入来源（desktop=桌面截图 / browser=网页截图），决定注入文案措辞 */
        private final String injectKind;
        /** 结构化状态：success / error / cancelled（前端不再从文本猜成败） */
        private final String status;
        /** 展示元数据（action / target / summary），参数级信息；结果级信息由前端策略从内容补 */
        private final Map<String, Object> displayMeta;
        /**
         * 结构化错误码（null = 无错误）。
         *
         * <p>取值为 {@link ToolException} 的声明值，或 {@link #ERROR_CODE_BUSINESS} /
         * {@link #ERROR_CODE_INTERNAL} 两个兜底值。<b>它是「失败类别」不是「失败清单」</b>，
         * 新增编码的唯一理由是「需要跑不同的处理逻辑」，不是「描述得更准」。</p>
         */
        private final String errorCode;
        /**
         * 状态来源：{@link #STATUS_SOURCE_EXCEPTION} / {@link #STATUS_SOURCE_TEXT}（null = 旧调用方）。
         *
         * <p>用途是<b>可观测性而非展示</b>：统计 exception 档占比上升、text 档占比下降，
         * 就能量化「结构化改造推进了多少」，不需要人工审计每一条结果。</p>
         */
        private final String statusSource;

        public ToolCallResult(String toolCallId, String toolName, String content) {
            this(toolCallId, toolName, content, false, null, null, null);
        }

        public ToolCallResult(String toolCallId, String toolName, String content,
                              boolean restricted, String operationSummary) {
            this(toolCallId, toolName, content, restricted, operationSummary, null, null);
        }

        public ToolCallResult(String toolCallId, String toolName, String content,
                              boolean restricted, String operationSummary,
                              List<Long> injectUserFileAssetIds) {
            this(toolCallId, toolName, content, restricted, operationSummary,
                    injectUserFileAssetIds, null);
        }

        public ToolCallResult(String toolCallId, String toolName, String content,
                              boolean restricted, String operationSummary,
                              List<Long> injectUserFileAssetIds, String injectKind) {
            this(toolCallId, toolName, content, restricted, operationSummary,
                    injectUserFileAssetIds, injectKind, deriveStatus(content), null);
        }

        public ToolCallResult(String toolCallId, String toolName, String content,
                              boolean restricted, String operationSummary,
                              List<Long> injectUserFileAssetIds, String injectKind,
                              String status, Map<String, Object> displayMeta) {
            this(toolCallId, toolName, content, restricted, operationSummary,
                    injectUserFileAssetIds, injectKind, status, displayMeta, null, null);
        }

        /**
         * 全参构造（结构化结果）。
         *
         * <p>保留上面的 9 参重载是为了<b>不惊动既有调用方</b>（子 Agent、ask_user 回填等
         * 都走旧构造）：旧调用方拿不到 errorCode 时值为 null，前端按「无错误码」正常渲染，
         * 不需要一次性全量迁移——这正是本次改造能低成本落地的原因。</p>
         */
        public ToolCallResult(String toolCallId, String toolName, String content,
                              boolean restricted, String operationSummary,
                              List<Long> injectUserFileAssetIds, String injectKind,
                              String status, Map<String, Object> displayMeta,
                              String errorCode, String statusSource) {
            this.toolCallId = toolCallId;
            this.toolName = toolName;
            this.content = content;
            this.restricted = restricted;
            this.operationSummary = operationSummary;
            this.injectUserFileAssetIds = injectUserFileAssetIds;
            this.injectKind = injectKind;
            this.status = status == null ? deriveStatus(content) : status;
            this.displayMeta = displayMeta;
            this.errorCode = errorCode;
            this.statusSource = statusSource;
        }

        public String getToolCallId() { return toolCallId; }
        public String getToolName() { return toolName; }
        public String getContent() { return content; }
        public boolean isRestricted() { return restricted; }
        public String getOperationSummary() { return operationSummary; }
        public String getStatus() { return status; }
        public Map<String, Object> getDisplayMeta() { return displayMeta; }
        public String getErrorCode() { return errorCode; }
        public String getStatusSource() { return statusSource; }

        /** M5：待注入 user 消息的文件资产ID列表（可能为 null / 空） */
        public List<Long> getInjectUserFileAssetIds() { return injectUserFileAssetIds; }

        /** M5：注入来源（可能为 null，调用方应按 desktop 处理） */
        public String getInjectKind() { return injectKind; }

        /** M5：是否存在待注入的资产ID */
        public boolean hasInjections() {
            return injectUserFileAssetIds != null && !injectUserFileAssetIds.isEmpty();
        }

        /**
         * 判断工具调用是否失败（供成长体系被动注入、重试逻辑等使用）。
         * 失败结果的特征是 content 以错误标记前缀开头（见 executeSingleToolCall 各失败分支）。
         */
        public boolean isError() {
            if (content == null) {
                return true;
            }
            return content.startsWith("工具调用失败:")
                    || content.startsWith("工具参数解析失败:")
                    || content.startsWith("错误：未知工具")
                    || content.startsWith("工具执行异常:")
                    || isBusinessError(content);
        }
    }

    // ============================================================
    // 主入口
    // ============================================================

    /**
     * 解析并执行工具调用
     * @param toolCallsJson DeepSeek返回的tool_calls JSON节点
     * @return 工具调用结果列表
     */
    public List<ToolCallResult> executeToolCalls(JsonNode toolCallsJson) {
        List<ToolCallResult> results = new ArrayList<>();

        if (toolCallsJson == null || !toolCallsJson.isArray()) {
            log.warn("tool_calls is not an array or null: {}", toolCallsJson);
            return results;
        }

        for (JsonNode toolCallNode : toolCallsJson) {
            try {
                ToolCallResult result = executeSingleToolCall(toolCallNode);
                if (result != null) {
                    results.add(result);
                }
            } catch (Exception e) {
                log.error("执行工具调用失败: {}", toolCallNode, e);
                String toolCallId = toolCallNode.path("id").asText("unknown");
                String toolName = toolCallNode.path("function").path("name").asText("unknown");
                /*
                  统一走 describeFailure（2026-12-08 审查修复）：外层兑底也必须带 errorCode/statusSource。
                  旧实现拼「工具调用失败: + 原始 message」（message 可为 null → 「工具调用失败: null」），
                  且用 3 参构造导致 errorCode=null —— 同一条失败「内层有码、外层无码」，
                  违反本类「error 必带错误码」的不变式，也污染 statusSource 统计。
                 */
                ToolFailureInfo failure = describeFailure(e);
                // 📝 成长体系：异步捕获失败经验（不阻塞主流程）
                lessonRecorder.recordAsync(toolName,
                        toolCallNode.path("function").path("arguments").asText(""),
                        "工具调用整体失败: " + failure.content());
                results.add(new ToolCallResult(toolCallId, toolName, failure.content(),
                        false, null, null, null, "error", null,
                        failure.errorCode(), STATUS_SOURCE_EXCEPTION));
            }
        }

        // 任务台账：把本轮失败记进 findings（跨会话不再重踩同一个坑）
        recordFailuresToLedger(results);

        return results;
    }

    /**
     * 把本轮工具失败写进任务台账的 findings 段。
     *
     * <p><b>只在任务域已存在时写</b>：简单任务不会调 {@code task_manager create}，
     * 也就没有域——这时不该因为「顺手记个日志」而凭空造出一个目录。</p>
     *
     * <p>失败只记日志，绝不影响工具结果返回：台账是记忆增强，不是关键路径。</p>
     */
    private void recordFailuresToLedger(List<ToolCallResult> results) {
        if (results == null || results.isEmpty()) {
            return;
        }
        try {
            Path root = taskLedgerService.rootOf(ProjectRootContext.get());
            if (root == null) {
                return;
            }
            String domain = taskLedgerService.resolveDomain(
                    root, null, ToolContext.getConversationId());
            Path domainDir = taskLedgerService.domainDir(root, domain);
            if (domainDir == null || !Files.isDirectory(domainDir)) {
                return;     // 没有进行中的任务域，不写
            }
            for (ToolCallResult result : results) {
                if (!result.isError()) {
                    continue;
                }
                String error = result.getContent();
                if (error == null || error.isBlank()) {
                    // isError() 对 null content 也返回 true，但这种情况没内容可记
                    continue;
                }
                taskLedgerService.appendError(root, domain,
                        result.getToolName() + "：" + error, "（未记录）", false);
            }
        } catch (RuntimeException e) {
            log.debug("记录任务台账失败信息时出错（已忽略）: {}", e.getMessage());
        }
    }

    /**
     * 执行单个工具调用
     */
    private ToolCallResult executeSingleToolCall(JsonNode toolCallNode) {
        // M5：防御性清空"注入 user 消息"通道（若上一工具因异常残留，避免误归属到本次结果）
        ToolContext.clearInjectUserFileAssetIds();
        // 使用 .asText() 时，Jackson NullNode 返回字符串 "null"（而非空字符串），
        // 因此必须同时检查 isEmpty() 和 "null" 字面量，防止 JSON null 值穿透检查
        String toolCallId = toolCallNode.path("id").asText();
        if (toolCallId.isEmpty() || "null".equals(toolCallId)) {
            /*
              返回明确错误结果而不是 null（2026-12-07 修复）。

              旧行为返回 null 被 executeToolCalls 直接跳过，最终会给模型补一条
              「工具未执行：任务在该工具返回前被中断」的占位——真实原因是模型输出的
              tool_calls 结构缺 id，占位文案会把它误导成网络中断，模型会重试同样的错误结构。
              这里生成 fallback id 保证结果能正常配对回传（buildToolMessages 对无效 id
              也走同一套 fallback 生成规则，两处口径一致）。
             */
            String fallbackId = "call_" + java.util.UUID.randomUUID().toString().substring(0, 8);
            String fallbackName = toolCallNode.path("function").path("name").asText("");
            log.error("工具调用id字段无效 (值为'{}'): {}，使用 fallback id: {}", toolCallId, toolCallNode, fallbackId);
            // 📝 成长体系：异步捕获失败经验（id 缺失也是失败样本）
            lessonRecorder.recordAsync(fallbackName.isEmpty() ? "unknown" : fallbackName,
                    toolCallNode.path("function").path("arguments").asText(""),
                    "工具调用id字段无效: " + toolCallNode);
            return new ToolCallResult(fallbackId, fallbackName.isEmpty() ? "unknown" : fallbackName,
                    "【参数缺失】工具调用缺少 id（tool_call_id），本次调用未执行。"
                            + "请检查 tool_calls 结构：每个工具调用都必须带非空 id。");
        }

        JsonNode functionNode = toolCallNode.path("function");
        String toolName = functionNode.path("name").asText();
        if (toolName.isEmpty() || "null".equals(toolName)) {
            log.error("工具调用function.name字段无效 (值为'{}'): {}", toolName, toolCallNode);
            // 📝 成长体系：异步捕获失败经验（工具名为空也是失败样本）
            lessonRecorder.recordAsync("unknown",
                    functionNode.path("arguments").asText(""),
                    "工具调用function.name字段无效: " + toolCallNode);
            /*
              返回明确错误结果而不是 null（2026-12-07 修复）。

              旧行为返回 null 被 executeToolCalls 直接跳过，最终会给模型补一条
              「工具未执行：任务在该工具返回前被中断」的占位——真实原因是模型输出的
              tool_calls 结构缺 function.name，占位文案会把它误导成网络中断，
              模型会重试同样的错误结构。toolCallId 此时已经校验有效，可以正常配对回传。
             */
            return new ToolCallResult(toolCallId, "unknown",
                    "【参数缺失】工具调用缺少 function.name（工具名），本次调用未执行。"
                            + "请检查 tool_calls 结构：function.name 必须是非空字符串。");
        }

        JsonNode arguments;
        try {
            String argsStr = functionNode.path("arguments").asText();
            arguments = objectMapper.readTree(argsStr);
        } catch (Exception e) {
            log.error("解析工具参数失败: tool={}, arguments={}", toolName,
                    functionNode.path("arguments"), e);
            // 📝 成长体系：异步捕获失败经验
            lessonRecorder.recordAsync(toolName, functionNode.path("arguments").asText(""),
                    "工具参数解析失败: " + e.getMessage());
            return new ToolCallResult(toolCallId, toolName,
                "工具参数解析失败: " + e.getMessage());
        }

        // 查找并执行工具
        Tool tool = toolRegistry.getTool(toolName);
        if (tool == null) {
            log.warn("工具未找到: {}", toolName);
            // 📝 成长体系：异步捕获失败经验（LLM 调用了未注册工具）
            lessonRecorder.recordAsync(toolName, functionNode.path("arguments").asText(""),
                    "未知工具: " + toolName + "（LLM 调用了未注册的工具名）");
            return new ToolCallResult(toolCallId, toolName,
                "错误：未知工具 \"" + toolName + "\"，请检查工具名称是否正确");
        }

        // 搭车式任务进度：提取 → 更新共享状态 → 从参数里剥离（具体工具不该看到这个字段）。
        // 放在白名单/动作补齐/必填校验之前：进度不是业务参数，不该参与这些判断，也不该进快照。
        TaskProgressSupport.ConsumeResult progress =
                taskProgressSupport.consume(toolName, arguments, ToolContext.getConversationId());
        arguments = progress.arguments();

        // ★ 修复（P0 工具授权）：执行前做「授权白名单」校验——
        //   当前请求允许的工具集由 DeepSeekServiceImpl 写入 ToolContext（= Agent 授权列表，技能不再扩展授权）。
        //   未设置白名单（null）时保持旧行为，兼容尚未接入白名单的执行入口。
        List<String> allowedTools = ToolContext.getAllowedTools();
        // 记下本会话的授权结果：任务清单提醒据此决定要不要注入（null → 视为放行，与下面同口径）
        taskProgressSupport.noteAuthorization(ToolContext.getConversationId(), allowedTools);
        if (allowedTools != null && !allowedTools.contains(toolName)) {
            log.warn("工具未授权，拒绝执行: tool={}, conversationId={}", toolName, ToolContext.getConversationId());
            return new ToolCallResult(toolCallId, toolName,
                "错误：工具 \"" + toolName + "\" 不在当前智能体的授权工具列表内，已拒绝执行。请改用已授权的工具，或告知用户调整智能体配置。");
        }

        // ================================================================
        // 🔧 智能补齐：检测缺失的 action 参数并自动修复
        // ================================================================
        ActionFixResult actionFix = fixMissingAction(toolName, arguments);
        if (actionFix != null) {
            if (actionFix.isAutoFixed()) {
                // 智能补齐成功，使用修复后的参数
                arguments = actionFix.getFixedArguments();
                log.info("🔧 智能补齐 action={} for tool={}, 推断依据: {}",
                        actionFix.getInferredAction(), toolName, actionFix.getReason());
            } else {
                // 无法自动补齐，返回精确的修复指导（同为失败样本：LLM 漏传 action 且无法推断）
                lessonRecorder.recordAsync(toolName, functionNode.path("arguments").asText(""),
                        "工具[" + toolName + "] 缺少必填参数 action 且无法自动推断: " + actionFix.getGuidanceMessage());
                return new ToolCallResult(toolCallId, toolName, actionFix.getGuidanceMessage());
            }
        }

        // ================================================================
        // 🔧 必填参数前置校验（action 已确定后）
        //    目的：在创建快照 / 真正执行之前就拦截"参数不全"，
        //    避免工具跑到一半才失败、模型再重试——那等于白跑一整轮。
        //    只校验"缺了必然失败"的参数，可选参数一律不检，避免误伤。
        // ================================================================
        String missingParamError = validateRequiredParams(toolName, arguments);
        if (missingParamError != null) {
            log.info("🔧 必填参数校验未通过: tool={}, action={}", toolName, arguments.path("action").asText(""));
            lessonRecorder.recordAsync(toolName, functionNode.path("arguments").asText(""), missingParamError);
            return new ToolCallResult(toolCallId, toolName, missingParamError);
        }

        String filePathStr = null;
        try {
            String displayArgs = detailGenerator.generate(toolName, arguments);
            boolean isRestricted = permissionRegistry.requiresDataApproval(toolName);

            filePathStr = resolveFilePath(toolName, arguments);

            // 文件修改类工具：创建代码快照
            if (isFileModifyingTool(tool) && filePathStr != null) {
                String turnId = ToolContext.getTurnId();
                Long sessionId = ToolContext.getConversationId();
                log.info("快照创建: tool={}, filePath={}, turnId={}, sessionId={}",
                        toolName, filePathStr, turnId, sessionId);
                SnapshotService.SnapshotSummary summary = snapshotService.createSnapshot(turnId, sessionId, filePathStr);
                log.info("快照结果: {}", summary != null ? "已创建 snapshotId=" + summary.getSnapshotId() : "返回null");
            }

            // 通过三层防护管道执行工具（替代 tool.execute() 直接调用）
            String executionMode = ToolContext.getMode();
            Long conversationId = ToolContext.getConversationId();
            Long userId = ToolContext.getUserId();
            String result;
            // 当前工具调用信息：长耗时工具（图像/视频生成）执行期间上报进度时用它关联前端卡片
            ToolContext.setCurrentTool(toolCallId, toolName);
            try {
                result = executionPipeline.execute(tool, toolName, arguments,
                        executionMode, conversationId, userId);
            } finally {
                ToolContext.clearCurrentTool();
            }

            // M5：读取工具登记的"注入 user 消息"文件资产ID（桌面截图等；读取即清空）
            List<Long> injectUserFileAssetIds = ToolContext.consumeInjectUserFileAssetIds();
            // 注入来源（desktop / browser）：决定注入文案是「桌面截图 + 坐标协议」还是「网页截图」
            String injectKind = ToolContext.consumeInjectKind();

            // 📝 成长体系：工具不抛异常、直接返回业务错误（如【参数缺失】校验）也捕获失败经验
            if (isBusinessError(result)) {
                lessonRecorder.recordAsync(toolName, arguments.toString(), result);
            }

            // 工具执行后：计算文件改动统计
            if (isFileModifyingTool(tool) && filePathStr != null) {
                String turnId = ToolContext.getTurnId();
                /*
                  工具失败时先尝试丢弃空快照（2026-12-07 补）。

                  快照必须在执行前创建（保存原内容），但工具可能一个字节都没改就失败
                  （参数错误 / edit 原文未匹配 / 权限被拒），这种快照会以「本轮改了这个文件」
                  出现在回滚列表里却没有 diff。

                  discardSnapshotIfUnchanged 只在「当前内容与备份完全一致」时才丢弃；
                  同轮前面已有成功修改时内容不等，会返回 false → 照常统计 diff。
                 */
                if (isBusinessError(result)) {
                    if (!snapshotService.discardSnapshotIfUnchanged(turnId, filePathStr)) {
                        snapshotService.computeDiffStats(turnId, filePathStr);
                    }
                } else {
                    snapshotService.computeDiffStats(turnId, filePathStr);
                }
            }

            // 搭车进度回显：放在结果末尾（在业务错误识别与 diff 统计之后），
            // 模型下一轮一定读得到——比提示词可靠，且能确认自己写对了格式
            if (progress != null && progress.ack() != null && !progress.ack().isBlank()) {
                result = result + "\n" + progress.ack();
            }

            /*
              结构化展示契约（2026-12-07）：把「哪个动作 / 是否失败」从文本猜测变成显式字段。
              displayMeta 只带参数级信息（action / target / summary）；行数、退出码等结果级信息
              由前端策略从 content 里补——这样工具实现改了措辞，前端最多丢一个角标，不会误判成败。
            */
            Map<String, Object> displayMeta = null;
            try {
                displayMeta = detailGenerator.generateMeta(toolName, arguments);
            } catch (RuntimeException e) {
                // 展示元数据是「锦上添花」，生成失败不能让一次成功的工具调用变成失败
                log.debug("生成展示元数据失败（已降级为空）: tool={}, err={}", toolName, e.getMessage());
            }
            String status = deriveStatus(result);
            /*
              错误码与状态必须同源：
              - 判为 error：工具接口仍返回字符串，无法声明类别，统一记 BUSINESS_ERROR ——
                它精确表示「这是文本判据得出的失败」，用于统计还有多少结果走兜底；
              - success / cancelled：无错误码（取消不是失败，不能带错误码）。
              ⚠ 不要在这里按工具名补错误码表：那就是把「穷举错误」重新引进来。
             */
            String errorCode = "error".equals(status) ? ERROR_CODE_BUSINESS : null;
            if ("error".equals(status)) {
                // 可观测性：文本兜底命中一次，就说明该工具有一次「没自报类别」的失败
                log.debug("[tool-status] 文本判据命中失败: tool={}, statusSource={}, errorCode={}",
                        toolName, STATUS_SOURCE_TEXT, errorCode);
            }
            return new ToolCallResult(toolCallId, toolName, result,
                    isRestricted, displayArgs, injectUserFileAssetIds, injectKind,
                    status, displayMeta, errorCode, STATUS_SOURCE_TEXT);
        } catch (Exception e) {
            // M5：工具异常时丢弃注入登记，避免污染后续工具结果
            ToolContext.clearInjectUserFileAssetIds();
            // 工具抛异常时文件通常未改：尝试丢弃空快照（内容已变则内部会拒绝并保留）
            if (filePathStr != null && isFileModifyingTool(tool)) {
                try {
                    snapshotService.discardSnapshotIfUnchanged(ToolContext.getTurnId(), filePathStr);
                } catch (Exception ignore) {
                    // 清理失败不影响异常返回
                }
            }
            // 异常归一化：唯一出口，保证「任何异常都变成结构化失败」，不依赖工具作者记得写前缀
            ToolFailureInfo failure = describeFailure(e);
            log.error("工具执行异常: tool={}, arguments={}, errorCode={}, statusSource={}",
                    toolName, arguments, failure.errorCode(), STATUS_SOURCE_EXCEPTION, e);
            // 📝 成长体系：异步捕获失败经验（执行期异常，最有价值的踩坑来源）
            lessonRecorder.recordAsync(toolName, arguments.toString(), failure.content());
            return new ToolCallResult(toolCallId, toolName, failure.content(),
                    false, null, null, null, "error", null,
                    failure.errorCode(), STATUS_SOURCE_EXCEPTION);
        }
    }

    /**
     * 工具是否会直接改写文件内容（决定「执行前建快照、执行后算 diff」）。
     *
     * <p>判据来自 {@link ToolPermission#modifiesFiles()}，不再按工具名硬编码。
     * 此前只认 file_writer，导致 word_edit / excel_edit 修改 .docx / .xlsx 时
     * 既不建快照也不做 diff —— 用户改坏了才发现没有回滚点，而工具描述里承诺了
     * 「每次文件修改前自动创建快照」。</p>
     *
     * <p>新增会改文件的工具时，在它的 {@code @ToolPermission} 上标
     * {@code modifiesFiles = true} 即可，不需要改这里。</p>
     */
    private boolean isFileModifyingTool(Tool tool) {
        if (tool == null) {
            return false;
        }
        ToolPermission permission = tool.getClass().getAnnotation(ToolPermission.class);
        return permission != null && permission.modifiesFiles();
    }

    /**
     * 从工具参数中提取文件路径，返回标准化绝对路径
     *
     * <p><b>目录必须返回 null（2026-11-16 修复）</b>：本方法的返回值同时驱动
     * 「创建快照」与「计算 diff 统计」两条链路。而 {@code file_writer} 的
     * {@code action=delete} 允许 {@code path} 指向一个**目录**，此前会被当成
     * 「待修改文件」一路传下去，导致：</p>
     * <ul>
     *   <li>{@code SnapshotService.createSnapshot} 对目录调 {@code Files.copy}，
     *       只会在快照目录里建出一个空目录；</li>
     *   <li>{@code computeDiffStats} 随后对那个空目录调 {@code Files.readAllBytes}，
     *       Windows 上抛 {@code AccessDeniedException}，日志里刷
     *       {@code computeDiffStats 失败: file=...\service\sso}。</li>
     * </ul>
     * <p>判据必须是「<b>存在且非普通文件</b>」：文件尚不存在时是合法的"即将创建"场景，
     * 快照需要把它记为 wasNewFile（回滚时据此删除），不能一并拦掉。</p>
     */
    private String resolveFilePath(String toolName, JsonNode arguments) {
        String filePathStr = arguments.path("file_path").asText("");
        if (filePathStr == null || filePathStr.isEmpty()) {
            filePathStr = arguments.path("path").asText("");
        }
        if (filePathStr == null || filePathStr.isEmpty()) {
            return null;
        }
        Path filePath = Path.of(filePathStr);
        if (!filePath.isAbsolute()) {
            String root = ProjectRootContext.get();
            if (root != null) {
                filePath = Path.of(root, filePathStr).normalize();
            }
        } else {
            filePath = filePath.normalize();
        }
        // 目录/设备文件不支持 diff 统计与回滚：直接返回 null，让调用方跳过快照与统计
        if (java.nio.file.Files.exists(filePath) && !java.nio.file.Files.isRegularFile(filePath)) {
            log.debug("跳过非普通文件路径（目录等不支持快照/diff）: tool={}, path={}", toolName, filePath);
            return null;
        }
        return filePath.toString();
    }

    // ============================================================
    // 消息构建
    // ============================================================

    /**
     * 将工具调用结果转换为DeepSeek API期望的消息格式
     * <p>
     * ★ 这里是「工具结果体积」的唯一闸门：截断在<b>写入前</b>执行一次，
     * 落库（{@code saveToolMessage}）与发送 LLM 用的是<b>同一份</b>裁剪后内容。
     * 这样历史消息每轮重新组装时文本完全不变，前缀缓存才能持续命中。
     * </p>
     * <p>
     * ⚠️ 不要再在本类或调用方新增私有截断阈值——规则只在
     * {@link ToolResultBudget} 里定义（按工具分级 + 幂等 + 附带续读指引）。
     * 前端展示走 {@code createToolResultEvent} 使用原始 content，不受此处影响。
     * </p>
     */
    public List<ObjectNode> buildToolMessages(List<ToolCallResult> toolCallResults) {
        return buildToolMessages(toolCallResults, null);
    }

    /**
     * 按工具预算统一裁剪 + 把被截断结果的原文存档（2026-12-17）。
     *
     * <p>裁剪用的 result_id 就是 tool_call_id，与落库的原文行、截断提示里写给模型的
     * result_id 三者同一个值——任何一处对不上，read_tool_result 就查不到原文。</p>
     *
     * @param toolCallResults 工具调用结果
     * @param conversationId  会话ID（null / <=0 时不存原文，截断提示里也不会给 result_id）
     */
    public List<ObjectNode> buildToolMessages(List<ToolCallResult> toolCallResults, Long conversationId) {
        List<ObjectNode> messages = new ArrayList<>();
        for (ToolCallResult result : toolCallResults) {
            ObjectNode message = objectMapper.createObjectNode();
            message.put("role", "tool");
            // 防御：tool_call_id 为 null / 空 / "null" 时生成 fallback，
            // 避免 API 返回 400 "id is null"
            String tcId = result.getToolCallId();
            if (tcId == null || tcId.isEmpty() || "null".equals(tcId)) {
                tcId = "call_" + java.util.UUID.randomUUID().toString().substring(0, 8);
                log.warn("tool_call_id 无效，使用 fallback: {} -> {}", result.getToolName(), tcId);
            }
            // ★ 单条工具结果按工具预算统一裁剪（去尾保留头部 + 剩余字符数提示 + 分页引用号）
            String raw = result.getContent();
            boolean canArchive = conversationId != null && conversationId > 0;
            // 不能存档（无会话ID）时传 null 引用号：提示里不会承诺「原文已存档 + result_id」，
            // 避免模型照着提示调用 read_tool_result 却查不到（提示与实际不一致）
            String trimmed = toolResultBudget.apply(result.getToolName(), raw, canArchive ? tcId : null);
            // 任务清单提醒（提示型）：拼在体积裁剪【之后】，超长结果被裁剪时提醒仍完整存在。
            // 同一 tool_call_id 幂等（Guard 内 LRU）；无会话不计数、不提醒；不动 raw / result。
            // 判空 taskProgressSupport：本类有「测试友好型 null 依赖」惯例（见 ReadToolResultToolTest
            // 构造时该依赖传 null，但会带 conversationId 走本方法）；提醒是可选增强，缺依赖时静默跳过。
            if (conversationId != null && conversationId > 0 && taskProgressSupport != null) {
                String reminder = taskProgressSupport.reminderFor(conversationId, result.getToolName(), tcId);
                if (reminder != null && !reminder.isBlank()) {
                    trimmed = TaskProgressGuard.appendReminder(trimmed, reminder);
                }
            }
            message.put("content", trimmed);
            // 被截断过 → 把原文整份存档（不进上下文），供 read_tool_result 分页读取
            if (canArchive
                    && ToolResultBudget.isTruncated(trimmed)
                    && (raw == null || !trimmed.equals(raw))) {
                saveRawToolResult(conversationId, tcId, result.getToolName(), raw);
            }
            message.put("tool_call_id", tcId);
            message.put("tool_name", result.getToolName());
            messages.add(message);
        }
        return messages;
    }

    /** 保存被截断工具结果的原文；失败只记日志，不影响结果回传 */
    private void saveRawToolResult(Long conversationId, String toolCallId, String toolName, String content) {
        try {
            toolResultRawService.saveRaw(conversationId, toolCallId, toolName, content);
        } catch (Exception e) {
            log.error("保存工具结果原文失败（该结果将无法通过 read_tool_result 分页读取）: conversationId={}, tool={}, toolCallId={}",
                    conversationId, toolName, toolCallId, e);
        }
    }

    /**
     * 从DeepSeek响应中提取tool_calls节点
     */
    public JsonNode extractToolCalls(JsonNode messageNode) {
        return messageNode.path("tool_calls");
    }

    // ============================================================
    // 工具定义构建
    // ============================================================

    /**
     * 构建工具定义列表
     */
    public ArrayNode buildToolDefinitions(List<String> toolNames) {
        ArrayNode toolsArray = objectMapper.createArrayNode();
        if (toolNames == null || toolNames.isEmpty()) {
            return toolsArray;
        }

        Collection<Tool> tools = new ArrayList<>();
        for (String toolName : toolNames) {
            Tool tool = toolRegistry.getTool(toolName);
            if (tool != null) {
                tools.add(tool);
            } else {
                log.warn("工具未找到: {}", toolName);
            }
        }

        for (Tool tool : tools) {
            ObjectNode toolNode = objectMapper.createObjectNode();
            toolNode.put("type", "function");

            ObjectNode functionNode = objectMapper.createObjectNode();
            functionNode.put("name", tool.getName());
            functionNode.put("description", tool.getDescription());
            // 统一在这里注入「搭车式任务进度」字段：一处生效，覆盖全部工具
            functionNode.set("parameters", withTaskProgress(tool.getName(), tool.getParameters()));

            toolNode.set("function", functionNode);
            toolsArray.add(toolNode);
        }
        return toolsArray;
    }

    /**
     * 给工具参数注入「搭车式任务进度」可选字段（{@code task_progress}）。
     *
     * <p><b>为什么不逐个改工具类</b>：22 个工具各写一遍既啰嗦又必然漏；
     * 这里是所有工具定义下发的唯一出口，改一处即覆盖全部（含只读工具——
     * 「读代码时顺手更新进度」是最自然的搭车时机）。</p>
     *
     * <p>深拷贝后再改：工具虽然每次新建 schema，但污染它会在未来加缓存时留下脏字段。</p>
     */
    JsonNode withTaskProgress(String toolName, JsonNode parameters) {
        if (!taskProgressConfig.isEnabled()
                || TaskProgressSupport.isExcluded(toolName)
                || !(parameters instanceof ObjectNode params)) {
            return parameters;
        }
        ObjectNode copy = params.deepCopy();
        ObjectNode props;
        JsonNode rawProps = copy.get("properties");
        if (rawProps instanceof ObjectNode p) {
            props = p;
        } else {
            props = objectMapper.createObjectNode();
            copy.set("properties", props);
        }
        ObjectNode field = objectMapper.createObjectNode();
        field.put("type", "string");
        field.put("description", "【可选·搭车更新任务进度】本次调用后，当前任务清单的完整最新状态（Markdown）。"
                + "格式：每行 `- [ ] 待办` / `- [-] 进行中（同一时间最多一项）` / `- [x] 已完成`，最多 "
                + taskProgressConfig.getMaxLines() + " 行。"
                + "完成一项或开始下一项时顺手带上，不要为了标记单独发起一次调用；清单没有变化就不要传。");
        props.set(TaskProgressSupport.FIELD, field);
        return copy;
    }

    // ============================================================
    // 🔧 智能补齐：缺失 action 参数的自动修复
    // ============================================================

    /**
     * 需要 action 参数的工具集合
     */
    private static final Set<String> ACTION_REQUIRED_TOOLS = Set.of(
            "file_explorer", "file_writer", "command",
            /*
              Git 六合一后的统一工具（2026-12-07 清理）：旧名 git_query / git_submit /
              git_branch 已改为内部工具、不注册，执行时解析不到工具；继续登记只会让
              「四张表一致」的假设失焦（下一个人会以为漏登记而补错）。历史配置里的旧名
              由 normalizeToolNames 在工具列表阶段已归一化为 git。
             */
            "git",
            "agent", "skill", "task_manager",
            "chat_attachment", "schedule_task",
            // 桌面双工具已合并为 desktop；旧名 screen_capture / desktop_control 同理不再登记
            "desktop",
            /*
              2026-12-07 补齐（工具元数据一致性自检 R7 挖出的 6 个缺口）：
              这些工具早已是多动作、且模型可见，但一直没纳入动作补齐体系——
              模型漏传 action 时不会被前置拦截，要等工具执行到内部才报错，白白多烧一轮。
              推断策略一律「只猜意图明确且安全的」，写操作/破坏性动作绝不猜（见各自 inferXxx 方法）。
             */
            "agent_invoke", "browser", "excel_edit", "lesson", "mcp_server_manager", "word_edit",
            /*
              2026-12-15 新增：模型自管理智能体。
              写操作（create / delete / update_tools / update_prompt）绝不猜——create / delete 不参与推断，
              参数里带 tools / system_prompt 才自证 update_tools / update_prompt（见 inferAgentConfigManagerAction）。
             */
            "agent_config_manager"
    );

    /**
     * 智能补齐缺失 action 参数的结果
     */
    private static class ActionFixResult {
        private final boolean autoFixed;
        private final String inferredAction;
        private final String reason;
        private final JsonNode fixedArguments;
        private final String guidanceMessage;

        private ActionFixResult(boolean autoFixed, String inferredAction, String reason,
                                JsonNode fixedArguments, String guidanceMessage) {
            this.autoFixed = autoFixed;
            this.inferredAction = inferredAction;
            this.reason = reason;
            this.fixedArguments = fixedArguments;
            this.guidanceMessage = guidanceMessage;
        }

        boolean isAutoFixed() { return autoFixed; }
        String getInferredAction() { return inferredAction; }
        String getReason() { return reason; }
        JsonNode getFixedArguments() { return fixedArguments; }
        String getGuidanceMessage() { return guidanceMessage; }
    }

    /**
     * 检测并修复缺失的 action 参数。
     * 返回 null 表示不需要修复（已有 action 或该工具不需要 action）。
     * 返回 ActionFixResult(true) 表示已自动补齐。
     * 返回 ActionFixResult(false) 表示无法自动补齐，附带修复指导。
     */
    private ActionFixResult fixMissingAction(String toolName, JsonNode arguments) {
        // 不需要 action 的工具直接跳过
        if (!ACTION_REQUIRED_TOOLS.contains(toolName)) {
            return null;
        }

        // 已有 action 参数，无需修复
        if (arguments.has("action") && !arguments.path("action").asText("").isEmpty()) {
            return null;
        }

        // 桌面工具批量形态特判：顶层 actions 数组存在即视为已提供动作（无需顶层 action）
        //
        // 2026-12-07 修复：此前只认旧名 desktop_control，合并后的 desktop 传 actions 数组
        // 会被误判为「缺 action」直接拦下（schema 里 desktop 一个必填项都没有，
        // 无参截图和 actions 批量都是合法调用）。
        boolean isDesktopTool = "desktop".equals(toolName) || "desktop_control".equals(toolName);
        if (isDesktopTool
                && arguments.path("actions").isArray() && !arguments.path("actions").isEmpty()) {
            return null;
        }

        // 尝试推断 action
        String inferred = inferAction(toolName, arguments);

        if (inferred != null) {
            // 可以安全推断，自动补齐
            ObjectNode fixedArgs = arguments.deepCopy();
            fixedArgs.put("action", inferred);
            String reason = buildInferReason(toolName, arguments, inferred);
            return new ActionFixResult(true, inferred, reason, fixedArgs, null);
        } else {
            /*
              桌面工具「无动作 = 截图」的兼容形态（2026-12-07 修复）。

              工具实现（DesktopTool#execute）对「没有 action 也没有 actions」一律按截图处理，
              并支持 region / mark / marks / screen 这些 capture 专属参数。旧实现只在参数
              完全为空时才放行，导致 desktop({"region":…}) 这类合法调用被误拦成「缺少 action」。
              这里把判据放宽为「参数里出现 capture 专属字段」；其余情况（如只给 x/y）
              仍走推断，避免把有副作用的动作误判成截图。
             */
            if ("desktop".equals(toolName) && isCaptureFormArguments(arguments)) {
                return null;
            }
            // 无法推断，返回精确的修复指导
            String guidance = buildActionGuidance(toolName, arguments);
            return new ActionFixResult(false, null, null, null, guidance);
        }
    }

    /**
     * 桌面工具参数是否是「无动作截图」形态：参数为空，或只带截图专属字段。
     *
     * <p>判据以工具实现为准（DesktopTool#execute：没有 action 也没有 actions → 截图），
     * 不要求模型额外补一个 action=capture。</p>
     */
    private static boolean isCaptureFormArguments(JsonNode arguments) {
        if (arguments == null || arguments.isEmpty()) {
            return true;
        }
        return arguments.has("region") || arguments.has("mark")
                || arguments.has("marks") || arguments.has("screen");
    }

    /**
     * 各工具在特定 action 下的必填参数表
     * <p>
     * 只收录「缺了必然失败」的参数：可选参数一律不检，避免误伤正常调用。
     * 特别地，git 的 projectRoot 虽然有默认值 "."，因此<b>不</b>纳入校验。
     * </p>
     */
    private static final Map<String, Map<String, String[]>> REQUIRED_PARAMS = buildRequiredParamsTable();

    private static Map<String, Map<String, String[]>> buildRequiredParamsTable() {
        Map<String, Map<String, String[]>> table = new HashMap<>();

        Map<String, String[]> fileExplorer = new HashMap<>();
        fileExplorer.put("read", new String[]{"file_path"});
        fileExplorer.put("grep", new String[]{"pattern"});
        fileExplorer.put("glob", new String[]{"pattern"});
        table.put("file_explorer", fileExplorer);

        /*
          ⚠️ 参数名必须与 FileWriterTool 实际读取的字段一致（2026-11-16 修复）。

          此前 write / edit 在这里登记为 "path"，而 FileWriterTool.doWrite / doEdit 读的是
          `args.path("file_path")`（工具 schema 里也是 file_path）。两边不一致的直接后果：
          模型按 schema 规范传 {"action":"write","file_path":"...","content":"..."} 时，
          校验器找不到 "path" 键，直接返回「缺少必填参数：path」，工具根本没被执行。
          只有 delete 是真的读 "path"，所以它保持 "path" 不变。
         */
        Map<String, String[]> fileWriter = new HashMap<>();
        fileWriter.put("write", new String[]{"file_path", "content"});
        // edit 单条模式只需 file_path + old_text（new_text 省略=删除，与 schema 描述一致）；
        // 批量模式（edits 数组非空）只读 file_path —— 由 validateRequiredParams 短路放开。
        fileWriter.put("edit", new String[]{"file_path", "old_text"});
        fileWriter.put("delete", new String[]{"path"});
        table.put("file_writer", fileWriter);

        Map<String, String[]> command = new HashMap<>();
        command.put("exec", new String[]{"command"});
        command.put("start", new String[]{"command"});
        command.put("logs", new String[]{"service_id"});
        command.put("stop", new String[]{"service_id"});
        table.put("command", command);

        Map<String, String[]> desktop = new HashMap<>();
        desktop.put("mouse_move", new String[]{"x", "y"});
        desktop.put("mouse_click", new String[]{"x", "y"});
        desktop.put("mouse_drag", new String[]{"fromX", "fromY", "toX", "toY"});
        desktop.put("mouse_scroll", new String[]{"amount"});
        desktop.put("key", new String[]{"key"});
        desktop.put("type", new String[]{"text"});
        table.put("desktop", desktop);

        Map<String, String[]> git = new HashMap<>();
        git.put("commit", new String[]{"message"});
        git.put("add", new String[]{"path"});
        git.put("unstage", new String[]{"path"});
        git.put("restore", new String[]{"path"});
        git.put("reset", new String[]{"target"});
        for (String a : new String[]{"branch_create", "branch_switch", "branch_merge", "branch_delete"}) {
            git.put(a, new String[]{"name"});
        }
        git.put("tag_create", new String[]{"name"});
        git.put("tag_delete", new String[]{"name"});
        git.put("remote_add", new String[]{"name", "url"});
        git.put("remote_set_url", new String[]{"name", "url"});
        git.put("remote_remove", new String[]{"name"});
        table.put("git", git);

        /*
          多动作工具的动作级必填（2026-12-07 补）：只收「缺了必然失败、且能前置校验」的标量参数。
          数组型参数（excel 的 rows、agent_invoke 的 call_ids）不在此表 —— 它们可能是数组也可能是
          逗号分隔字符串，交给工具内部校验，避免重蹈「参数名/形态对不上导致误拦」的覆车。
         */
        Map<String, String[]> excelEdit = new HashMap<>();
        excelEdit.put("read", new String[]{"file_path"});
        excelEdit.put("set_cell", new String[]{"file_path", "cell", "value"});   // value 允许空串（清空单元格）
        excelEdit.put("set_formula", new String[]{"file_path", "cell", "formula"});
        excelEdit.put("set_range", new String[]{"file_path", "start_cell"});
        table.put("excel_edit", excelEdit);

        Map<String, String[]> wordEdit = new HashMap<>();
        wordEdit.put("read", new String[]{"file_path"});
        wordEdit.put("replace_text", new String[]{"file_path", "find"});              // replace 允许空串（删除）
        wordEdit.put("set_paragraph", new String[]{"file_path", "paragraph_id", "text"}); // text 允许空串（清空）
        wordEdit.put("set_table_cell", new String[]{"file_path", "table_id", "row", "col", "text"});
        table.put("word_edit", wordEdit);

        Map<String, String[]> agentInvoke = new HashMap<>();
        agentInvoke.put("invoke", new String[]{"target_agent", "mode", "instructions"});
        // poll / wait / cancel 是「call_id 或 session_id 二选一」或数组参数，不做前置校验
        table.put("agent_invoke", agentInvoke);

        /*
          browser 只登记「缺了必然失败且参数不允许为空」的两条（2026-12-07 补）：
          navigate 缺 url / click 缺 ref 是 100% 失败；
          fill 虽然也必填 ref+value，但 value 允许空串（清空输入框），
          登记它就必须同步空串白名单，为避免重踩「空文件被永久拦截」的覆车，本轮不登记。
         */
        Map<String, String[]> browser = new HashMap<>();
        browser.put("navigate", new String[]{"url"});
        browser.put("click", new String[]{"ref"});
        table.put("browser", browser);

        /*
          无 action 参数的工具：用 "" 键登记本工具必填。
          validateRequiredParams 在 action 为空且该工具不参与动作补齐时取这条规则。
         */
        table.put("execute_sql", Map.of("", new String[]{"sql"}));
        table.put("web_fetch", Map.of("", new String[]{"url"}));
        table.put("http_request", Map.of("", new String[]{"url"}));
        table.put("web_search", Map.of("", new String[]{"query"}));
        table.put("ask_clarification", Map.of("", new String[]{"question"}));
        table.put("project_info", Map.of("", new String[]{"scope"}));
        table.put("read_tool_result", Map.of("", new String[]{"result_id"}));

        return table;
    }

    /**
     * 必填参数前置校验
     *
     * @return {@code null} 表示通过；否则返回面向模型的可操作错误提示（模型据此补齐即可，无需整轮重试）
     */
    private String validateRequiredParams(String toolName, JsonNode arguments) {
        if (arguments == null || !arguments.isObject()) {
            return null;
        }

        // desktop / desktop_control 批量模式：顶层 actions 数组非空时不校验单动作参数
        if ("desktop".equals(toolName) || "desktop_control".equals(toolName)) {
            if (arguments.path("actions").isArray() && !arguments.path("actions").isEmpty()) {
                return null;
            }
        }

        Map<String, String[]> actionRules = REQUIRED_PARAMS.get(toolName);
        if (actionRules == null) {
            return null;
        }
        String action = arguments.path("action").asText("");
        String[] required;
        if (action.isEmpty()) {
            /*
              有 action 的工具：动作缺失交给 fixMissingAction 处理（可能能推断 / 补齐）。
              无 action 的工具（execute_sql / web_fetch / web_search / http_request /
              ask_clarification / project_info）：取 "" 键登记的本工具必填规则（2026-12-07 补）。
             */
            if (ACTION_REQUIRED_TOOLS.contains(toolName)) {
                return null;
            }
            required = actionRules.get("");
        } else {
            required = actionRules.get(action);
        }
        // file_writer 批量模式：edits 数组非空时走 doEditBatch，只读 file_path，
        // old_text / new_text 完全不参与（2026-12-04 修复：4.5.0 新增 edits 时漏同步本表，
        // 只传 edits 会被误拦为「缺少 old_text、new_text」，把模型逼回「改一处调一次」）
        if ("file_writer".equals(toolName) && "edit".equals(action)
                && arguments.path("edits").isArray() && !arguments.path("edits").isEmpty()) {
            required = new String[]{"file_path"};
        }
        if (required == null || required.length == 0) {
            return null;
        }

        List<String> missing = new ArrayList<>();
        for (String param : required) {
            if (!isParamPresent(arguments, param, toolName, action)) {
                missing.add(param);
            }
        }
        if (missing.isEmpty()) {
            return null;
        }

        StringBuilder sb = new StringBuilder();
        sb.append("【缺少参数】").append(toolName).append("(action=").append(action)
                .append(") 缺少必填参数：").append(String.join("、", missing)).append("\n");
        sb.append("【下一步】补齐上述参数后重新调用一次即可，不要重复已完成的其他步骤。\n");
        if ("file_writer".equals(toolName) && "write".equals(action) && missing.contains("content")) {
            sb.append("【提示】确实要创建空文件时，显式传 content=\"\"。\n");
        }
        return sb.toString();
    }

    /**
     * 根据已有参数推断 action 值
     */
    private String inferAction(String toolName, JsonNode args) {
        return switch (toolName) {
            case "file_explorer" -> inferFileExplorerAction(args);
            case "file_writer" -> inferFileWriterAction(args);
            case "command" -> inferCommandAction(args);
            case "git_query" -> inferGitQueryAction(args);
            case "git_submit" -> inferGitSubmitAction(args);
            case "git_branch" -> inferGitBranchAction(args);
            case "agent" -> inferAgentAction(args);
            case "skill" -> inferSkillAction(args);
            case "task_manager" -> inferTaskManagerAction(args);
            case "chat_attachment" -> inferChatAttachmentAction(args);
            case "schedule_task" -> inferScheduleTaskAction(args);
            case "desktop_control" -> inferDesktopControlAction(args);
            // 合并后的新名（2026-12-07 修复：此前推断表只有旧名，新名漏 action 一律落到「未知」）
            case "desktop" -> inferDesktopControlAction(args);
            // git 合并后 30 个动作：只推断无副作用的读操作，写操作交给提示纠正
            case "git" -> inferGitAction(args);
            // 2026-12-07 补齐的六个多动作工具（策略见各自 inferXxx 方法）
            case "agent_invoke" -> inferAgentInvokeAction(args);
            case "browser" -> inferBrowserAction(args);
            case "excel_edit" -> inferExcelEditAction(args);
            case "lesson" -> inferLessonAction(args);
            case "mcp_server_manager" -> inferMcpServerManagerAction(args);
            case "word_edit" -> inferWordEditAction(args);
            case "agent_config_manager" -> inferAgentConfigManagerAction(args);
            default -> null;
        };
    }

    private String inferFileExplorerAction(JsonNode args) {
        boolean hasFilePath = isNonEmpty(args, "file_path");
        boolean hasPattern = isNonEmpty(args, "pattern");
        boolean hasDepth = args.has("depth") || args.has("show_file_count");
        boolean hasInclude = isNonEmpty(args, "include");
        boolean hasContextLines = args.has("context_lines");
        boolean hasMaxResults = args.has("max_results");

        if (hasFilePath && !hasPattern) return "read";
        if (hasPattern && hasInclude) return "grep";
        if (hasPattern && hasContextLines) return "grep";
        if (hasPattern && hasMaxResults) return "grep";
        if (hasPattern) return "glob";  // 仅有 pattern 默认 glob
        if (hasDepth) return "tree";
        return null; // 无法确定
    }

    private String inferFileWriterAction(JsonNode args) {
        /*
          content 键存在即视为「写文件」意图：空串是合法的创建空文件（与 doWrite 的校验一致）。
          不能用 isNonEmpty 判空串，否则漏 action 的空文件创建推断不出 write（2026-12-07 自审补）。
         */
        boolean hasContent = args.has("content") && !args.path("content").isNull();
        boolean hasOldText = isNonEmpty(args, "old_text");
        boolean hasForce = args.has("force");
        boolean hasPath = isNonEmpty(args, "path");

        if (hasContent) return "write";
        if (hasOldText) return "edit";
        if (hasForce && hasPath) return "write"; // force + path 暗示 write
        // delete 比较危险，不自动推断
        return null;
    }

    private String inferCommandAction(JsonNode args) {
        boolean hasCommand = isNonEmpty(args, "command");
        boolean hasServiceId = args.has("service_id");
        boolean hasWaitFor = isNonEmpty(args, "wait_for");
        boolean hasTail = args.has("tail");

        if (hasServiceId && hasTail) return "logs";
        if (hasServiceId) return "logs"; // 默认 logs
        if (hasCommand && hasWaitFor) return "start";
        if (hasCommand) return "exec";
        return null;
    }

    private String inferGitQueryAction(JsonNode args) {
        boolean hasFile = isNonEmpty(args, "file");
        boolean hasMaxCount = args.has("max_count");
        boolean hasGraph = args.has("graph");
        boolean hasStaged = args.has("staged");

        if (hasFile && hasStaged) return "diff";
        if (hasFile) return "diff";
        if (hasMaxCount || hasGraph) return "log";
        // 无特殊参数默认 status（查看状态）
        return "status";
    }

    private String inferGitSubmitAction(JsonNode args) {
        boolean hasMessage = isNonEmpty(args, "message");
        boolean hasPath = isNonEmpty(args, "path");
        boolean hasBranch = isNonEmpty(args, "branch");
        boolean hasSetUpstream = args.has("set_upstream");

        if (hasMessage) return "commit";
        if (hasBranch || hasSetUpstream) return "push";
        if (hasPath) return "add";
        return null;
    }

    private String inferGitBranchAction(JsonNode args) {
        boolean hasName = isNonEmpty(args, "name");
        boolean hasAll = args.has("all");
        boolean hasForce = args.has("force");

        if (hasAll) return "list";
        if (hasName && hasForce) return "delete";
        if (hasName) return "switch"; // 最常用的非 list 操作
        // 无参数默认 list
        return "list";
    }

    private String inferAgentAction(JsonNode args) {
        boolean hasInstructions = isNonEmpty(args, "instructions");
        boolean hasTools = args.has("tools");
        boolean hasScope = isNonEmpty(args, "scope");
        boolean hasAgentId = isNonEmpty(args, "agent_id");
        boolean hasTimeout = args.has("timeout");

        if (hasInstructions || hasTools) return "fork";
        if ((hasAgentId && hasTimeout) || (hasAgentId && hasScope)) return "collect";
        if (hasScope) return "inspect";
        if (hasAgentId) return "collect"; // 最常用
        return null;
    }

    private String inferSkillAction(JsonNode args) {
        boolean hasName = isNonEmpty(args, "name");
        boolean hasSkillId = args.has("skill_id");
        boolean hasSuccess = args.has("success");
        boolean hasTriggerWords = args.has("trigger_words");

        if (hasSuccess) return "report";
        if (hasName && hasTriggerWords) return "create";
        if (hasName) return "create";
        if (hasSkillId && !hasSuccess) return "update";
        // 无参数默认 list
        if (!hasName && !hasSkillId) return "list";
        return null;
    }

    private String inferTaskManagerAction(JsonNode args) {
        boolean hasTasks = args.has("tasks");
        boolean hasTaskIds = args.has("task_ids");
        boolean hasTaskId = isNonEmpty(args, "task_id");

        if (hasTasks) return "create";
        if (hasTaskIds) return "batch_complete";
        if (hasTaskId) return "complete";
        // 无参数默认 list（查看全部任务）
        return "list";
    }

    private String inferChatAttachmentAction(JsonNode args) {
        boolean hasAttachmentId = isNonEmpty(args, "attachment_id");
        boolean hasFilePath = isNonEmpty(args, "file_path");
        boolean hasFileAssetId = isNonEmpty(args, "file_asset_id");

        if (hasFileAssetId) return "read_by_file_asset";
        if (hasAttachmentId) return "read_by_attachment";
        if (hasFilePath) return "read_by_path";
        return null;
    }

    private String inferScheduleTaskAction(JsonNode args) {
        boolean hasName = isNonEmpty(args, "name");
        boolean hasId = args.has("id");
        boolean hasEnabled = args.has("enabled");
        boolean hasNaturalTime = isNonEmpty(args, "natural_time");
        boolean hasCronExpr = isNonEmpty(args, "cron_expression");
        boolean hasExecuteTime = isNonEmpty(args, "execute_time");

        if (hasEnabled && hasId) return "toggle";
        if (hasName && (hasNaturalTime || hasCronExpr || hasExecuteTime)) return "create";
        if (hasName) return "create";
        if (hasId) return "update";
        // 无参数默认 list
        return "list";
    }

    /**
     * 推断 desktop_control 的单动作类型（仅单动作兼容形态；批量形态由 actions 数组携带 action，不走此处）。
     * 按参数特征安全推断：文本→type、按键→key、滚轮→mouse_scroll、拖拽→mouse_drag、
     * 按键次数→mouse_click；★ 带 waitMs/capture 特征→hover（悬停探测）；仅有坐标时最保守推断为
     * mouse_move（移动无副作用）。
     */
    private String inferDesktopControlAction(JsonNode args) {
        boolean hasText = isNonEmpty(args, "text");
        boolean hasKey = isNonEmpty(args, "key");
        boolean hasAmount = args.has("amount");
        boolean hasFrom = args.has("fromX") || args.has("fromY");
        boolean hasButton = isNonEmpty(args, "button") || args.has("clicks");
        boolean hasHoverHint = args.has("waitMs") || args.has("capture");
        boolean hasXY = args.has("x") && args.has("y");

        if (hasText) return "type";
        if (hasKey) return "key";
        if (hasAmount) return "mouse_scroll";
        if (hasFrom) return "mouse_drag";
        if (hasButton) return "mouse_click";
        if (hasHoverHint) return "hover";
        if (hasXY) return "mouse_move";
        return null;
    }

    /**
     * git 合并后的动作推断（2026-12-07 补）。
     *
     * <p>git 工具有 30 个动作，只对<b>无副作用</b>的读操作做自动推断；
     * 任何写操作（add / commit / push / reset / stash 等）一律返回 null，
     * 交给修复提示让模型明确指定——误推断成写操作会真的改仓库。</p>
     *
     * <p>无任何参数时推断 status（最安全）；有 ref 推断 show；有 graph/max_count
     * 推断 log；有 file 推断 diff。</p>
     */
    private String inferGitAction(JsonNode args) {
        boolean hasWriteHint = isNonEmpty(args, "path") || isNonEmpty(args, "message")
                || isNonEmpty(args, "remote") || isNonEmpty(args, "name")
                || isNonEmpty(args, "branch") || isNonEmpty(args, "url");
        if (hasWriteHint) return null;

        if (isNonEmpty(args, "ref")) return "show";
        if (args.has("graph") || args.has("max_count")) return "log";
        if (isNonEmpty(args, "file")) return "diff";
        if (args.isEmpty()) return "status";
        return null;
    }

    /**
     * agent_invoke 的动作推断（2026-12-07 补，属于「补齐六缺口」的一部分）。
     *
     * <p>只推断三种意图能由参数自证的场景；<b>cancel 一律不推断</b>——猜错会取消一个
     * 正在跑的任务，代价远大于让模型补一次 action。</p>
     */
    private String inferAgentInvokeAction(JsonNode args) {
        if (isNonEmpty(args, "target_agent") && isNonEmpty(args, "instructions")) return "invoke";
        if (args.has("call_ids")) return "wait";
        if (isNonEmpty(args, "call_id")) return "poll";   // 读操作，最常用
        return null;
    }

    /**
     * browser 的动作推断（2026-12-07 补）。
     *
     * <p>browser 有 19 个动作，绝大多数无法从参数安全区分（同一个 ref 可能是 click/select/hover）。
     * 只推断「无参 = 看页面」和「给了 url = 打开」这两种意图最明确的；
     * 其余一律返回 null 交给修复提示——<b>猜错动作会真的点在页面上</b>，代价远大于多一轮。</p>
     */
    private String inferBrowserAction(JsonNode args) {
        if (isNonEmpty(args, "url")) return "open";
        if (isNonEmpty(args, "ref") && args.has("value")) return "fill";  // click 不需要 value，两者可区分
        if (isNonEmpty(args, "key")) return "press";
        if (args.has("direction") || args.has("amount")) return "scroll";
        if (args.has("waitFor") || args.has("timeoutMs") || isNonEmpty(args, "text")) return "wait";
        if (args.isEmpty()) return "snapshot";   // 无参 = 看当前页面，纯读操作
        return null;   // 只有 ref：click/hover/select 无法区分，不猜
    }

    /**
     * excel_edit 的动作推断（2026-12-07 补）。
     *
     * <p>写动作靠「参数存在性」自证（formula / rows / cell+value），
     * 只剩 file_path 时推断 read（安全）。</p>
     */
    private String inferExcelEditAction(JsonNode args) {
        if (isNonEmpty(args, "formula")) return "set_formula";
        if (args.has("rows")) return "set_range";
        if (args.has("cell")) return args.has("value") ? "set_cell" : null;
        if (isNonEmpty(args, "file_path")) return "read";
        return null;
    }

    /**
     * word_edit 的动作推断（2026-12-07 补）。
     *
     * <p>与 excel_edit 同构：写动作靠参数自证，只剩 file_path 时推断 read。</p>
     */
    private String inferWordEditAction(JsonNode args) {
        if (isNonEmpty(args, "find")) return "replace_text";
        if (args.has("paragraph_id")) return "set_paragraph";
        if (args.has("table_id")) return "set_table_cell";
        if (isNonEmpty(args, "file_path")) return "read";
        return null;
    }

    /**
     * lesson 的动作推断（2026-12-07 补）。
     *
     * <p>search / list 是读操作可安全推断；feedback 靠「经验ID + 有效性」自证。
     * record（写经验库）与 complete（补全草稿）需要大量文本参数，猜错会把垃圾写进经验库，
     * 因此只在参数明确时由模型自己指定。</p>
     */
    private String inferLessonAction(JsonNode args) {
        if (isNonEmpty(args, "query")) return "search";
        if (args.has("lesson_id") && args.has("effective")) return "feedback";
        if (args.isEmpty()) return "list";
        return null;
    }

    /**
     * mcp_server_manager 的动作推断（2026-12-07 补）。
     *
     * <p>无参 → list（安全读）；create 靠「名字 + 端点/命令」自证。
     * <b>带 id 的一律不猜</b>：update / delete / connect / disconnect / refresh / tools
     * 都可能只带一个 id，猜成 delete 会真的删掉服务器配置。</p>
     */
    private String inferMcpServerManagerAction(JsonNode args) {
        if (isNonEmpty(args, "name") && (isNonEmpty(args, "url") || isNonEmpty(args, "command"))) {
            return "create";
        }
        if (args.isEmpty()) return "list";
        return null;
    }

    /**
     * agent_config_manager 的动作推断（2026-12-15 新增）。
     *
     * <p>只推断「参数足以自证意图」的两种：</p>
     * <ul>
     *   <li>带 {@code tools} 数组 → {@code update_tools}（写工具清单，参数形态唯一）；</li>
     *   <li>带 {@code system_prompt} → {@code update_prompt}（写提示词，参数形态唯一）。</li>
     * </ul>
     * <p>其余一律不猜：{@code list} / {@code get} 都是只读，猜错的代价是白跑一轮；
     * 而写操作猜错会真的改掉别人的智能体配置。<b>{@code create} / {@code delete} 永不参与推断</b>
     * （新建 / 不可逆类操作必须由模型自己写 action）。</p>
     * <p><b>护栏</b>：参数同时含 {@code name} 且不含 {@code agent_config_id} 时直接返回 null——
     * 否则「想创建却忘传 action」会被带 {@code tools} 推断成 {@code update_tools}，
     * 而 {@code update_tools} 缺 {@code agent_config_id} 会回退「当前会话智能体」（见 {@code resolveConfigId}），
     * 等于把当前会话的工具清单覆盖掉，代价远大于新建失败。</p>
     */
    private String inferAgentConfigManagerAction(JsonNode args) {
        boolean hasName = args.has("name") && !args.path("name").asText("").trim().isEmpty();
        boolean hasConfigId = args.has("agent_config_id") && !args.path("agent_config_id").isNull();
        // 护栏：带 name 却没有任何 agent_config_id → 语义是「要新建」，绝不推断成 update_tools
        if (hasName && !hasConfigId) {
            return null;
        }
        if (args.has("tools") && args.path("tools").isArray()) {
            return "update_tools";
        }
        if (args.has("system_prompt") && !args.path("system_prompt").isNull()) {
            return "update_prompt";
        }
        return null;
    }

    private boolean isNonEmpty(JsonNode node, String key) {
        if (!node.has(key) || node.get(key).isNull()) return false;
        return !node.path(key).asText("").isEmpty();
    }

    /**
     * 判断必填参数是否「已提供」。
     *
     * <p>默认要求非空字符串；但 file_writer 写文件的 content 允许空串 ——
     * 工具实现（FileWriterTool#doWrite）只检查键存在且非 null，空串表示创建空文件。
     * 旧实现用「非空」判空串，导致创建空文件被前置校验永久拦截，而返回的提示
     * 又让模型「显式传 content=""」，自相矛盾（2026-12-07 修复）。</p>
     */
    /**
     * 允许空串的必填参数（格式 {@code action:参数名}）。
     *
     * <p>这些参数的空串是合法值，不是「没传」：
     * <ul>
     *   <li>file_writer write 的 content="" → 创建空文件；</li>
     *   <li>excel_edit set_cell 的 value="" → 清空单元格；</li>
     *   <li>word_edit 的 text="" → 清空段落 / 单元格。</li>
     * </ul>
     * 旧实现统一用「非空」判空串，会把上述合法调用全部拦下（2026-12-07 修复）。</p>
     */
    private static final Map<String, java.util.Set<String>> EMPTY_ALLOWED_PARAMS = Map.of(
            "file_writer", java.util.Set.of("write:content"),
            "excel_edit", java.util.Set.of("set_cell:value"),
            "word_edit", java.util.Set.of("set_paragraph:text", "set_table_cell:text")
    );

    private boolean isParamPresent(JsonNode node, String key, String toolName, String action) {
        if (!node.has(key) || node.get(key).isNull()) {
            return false;
        }
        boolean allowEmpty = EMPTY_ALLOWED_PARAMS
                .getOrDefault(toolName, java.util.Set.of())
                .contains(action + ":" + key);
        return allowEmpty || !node.path(key).asText("").isEmpty();
    }

    private String buildInferReason(String toolName, JsonNode args, String inferredAction) {
        // 提取关键参数名用于日志
        List<String> keys = new ArrayList<>();
        args.fieldNames().forEachRemaining(keys::add);
        List<String> keyParams = keys.stream()
                .filter(k -> !k.equals("action"))
                .limit(3)
                .toList();
        return toolName + " 缺少 action，根据参数 " + String.join(", ", keyParams)
                + " 自动推断为 " + inferredAction;
    }

    /**
     * 构建无法自动补齐时的精确修复指导
     */
    private String buildActionGuidance(String toolName, JsonNode args) {
        String actionOptions = getActionOptions(toolName);
        String argsJson = args.toString();
        if (argsJson.length() > 300) argsJson = argsJson.substring(0, 300) + "...";

        /*
          必须以「【参数缺失】」开头（2026-12-07 修复）：
          deriveStatus / isBusinessError 只认固定失败前缀，旧文案以「🔧」开头，
          这条「什么都没执行」的提示会被判成功（前端绿标、成长体系漏记）。
         */
        return "【参数缺失】🔧 自动修复提示：工具 '" + toolName + "' 缺少必填参数 'action'。\n"
                + "你的参数: " + argsJson + "\n"
                + "可选的 action 值: " + actionOptions + "\n\n"
                + "请根据你的意图选择一个 action 并重新调用。正确示例：\n"
                + buildCorrectExample(toolName) + "\n\n"
                + "💡 提示：系统已尝试自动推断但信息不足，请明确指定 action。\n"
                + "如果你想执行最常见的操作，建议 action=\"" + getDefaultAction(toolName) + "\"。";
    }

    private String getActionOptions(String toolName) {
        return switch (toolName) {
            case "file_explorer" -> "read / glob / grep / tree";
            case "file_writer" -> "write / edit / delete";
            case "command" -> "exec / start / list / logs / stop";
            case "git_query" -> "status / diff / log";
            case "git_submit" -> "add / commit / push";
            case "git_branch" -> "list / create / switch / delete";
            case "agent" -> "fork / collect / inspect";
            case "skill" -> "create / update / delete / list / report";
            case "task_manager" -> "create / complete / batch_complete / batch_reopen / list";
            case "chat_attachment" -> "read_by_path / read_by_attachment / read_by_file_asset";
            case "schedule_task" -> "create / list / update / delete / toggle";
            case "desktop_control" -> "mouse_move / mouse_click / mouse_drag / mouse_scroll / key / type / hover / screen_size"
                    + "（多动作用 actions 数组）";
            case "desktop" -> "capture / mouse_move / mouse_click / mouse_drag / mouse_scroll / key / type / hover / screen_size"
                    + "（无参 = 截图；多动作用 actions 数组）";
            case "git" -> "status / diff / log / show / add / commit / push / pull / fetch / unstage / restore / reset / revert"
                    + " / branch_list / branch_create / branch_switch / branch_merge / branch_delete"
                    + " / stash_save / stash_list / stash_pop / stash_drop"
                    + " / tag_list / tag_create / tag_delete / tag_push"
                    + " / remote_list / remote_add / remote_set_url / remote_remove";
            case "agent_invoke" -> "invoke / poll / wait / cancel";
            case "browser" -> "open / navigate / snapshot / click / fill / select / press / hover / scroll"
                    + " / wait / screenshot / console / eval / show / hide / close / tab / status / list";
            case "excel_edit" -> "read / set_cell / set_formula / set_range";
            case "lesson" -> "search / record / complete / feedback / list";
            case "mcp_server_manager" -> "list / create / update / delete / connect / disconnect / refresh / tools";
            case "word_edit" -> "read / replace_text / set_paragraph / set_table_cell";
            case "agent_config_manager" -> "list / get / update_tools / update_prompt / create / delete";
            default -> "（未知）";
        };
    }

    private String getDefaultAction(String toolName) {
        return switch (toolName) {
            case "file_explorer" -> "read";
            case "file_writer" -> "write";
            case "command" -> "exec";
            case "git_query" -> "status";
            case "git_submit" -> "add";
            case "git_branch" -> "list";
            case "agent" -> "fork";
            case "skill" -> "list";
            case "task_manager" -> "list";
            case "chat_attachment" -> "read_by_path";
            case "schedule_task" -> "list";
            case "desktop_control" -> "screen_size";
            case "desktop" -> "capture";
            case "git" -> "status";
            case "agent_invoke" -> "poll";
            case "browser" -> "snapshot";
            case "excel_edit" -> "read";
            case "lesson" -> "list";
            case "mcp_server_manager" -> "list";
            case "word_edit" -> "read";
            case "agent_config_manager" -> "list";
            default -> "";
        };
    }

    private String buildCorrectExample(String toolName) {
        return switch (toolName) {
            case "file_explorer" -> "{ \"action\": \"read\", \"file_path\": \"src/main/App.java\" }";
            case "file_writer" -> "{ \"action\": \"write\", \"file_path\": \"src/main/NewFile.java\", \"content\": \"...\" }";
            case "command" -> "{ \"action\": \"exec\", \"command\": \"mvn clean compile\" }";
            case "git_query" -> "{ \"action\": \"status\" }";
            case "git_submit" -> "{ \"action\": \"add\", \"path\": \"src/main/App.java\" }";
            case "git_branch" -> "{ \"action\": \"list\" }";
            case "agent" -> "{ \"action\": \"fork\", \"agent_id\": \"sub-1\", \"name\": \"子Agent\", \"instructions\": \"...\", \"tools\": [\"file_explorer\"] }";
            case "skill" -> "{ \"action\": \"list\" }";
            case "task_manager" -> "{ \"action\": \"list\" }";
            case "chat_attachment" -> "{ \"action\": \"read_by_path\", \"file_path\": \"E:\\\\docs\\\\report.pdf\" }";
            case "schedule_task" -> "{ \"action\": \"list\" }";
            case "desktop_control" -> "{ \"actions\": [{\"action\": \"mouse_click\", \"x\": 640, \"y\": 360}] }"
                    + " 或单动作 { \"action\": \"mouse_click\", \"x\": 640, \"y\": 360 }"
                    + " 或悬停探测 { \"action\": \"hover\", \"x\": 640, \"y\": 360, \"waitMs\": 800 }";
            case "desktop" -> "{ \"action\": \"capture\" }（或完全无参 = 截图）"
                    + " 或单动作 { \"action\": \"mouse_click\", \"x\": 640, \"y\": 360 }"
                    + " 或批量 { \"actions\": [{\"action\": \"mouse_click\", \"x\": 640, \"y\": 360}] }";
            case "git" -> "{ \"action\": \"status\" }"
                    + " 或 { \"action\": \"show\", \"ref\": \"HEAD~1\", \"stat\": true }";
            case "agent_invoke" -> "{ \"action\": \"poll\", \"call_id\": \"call_xxx\" }"
                    + " 或 { \"action\": \"invoke\", \"target_agent\": \"2\", \"mode\": \"create_session\", \"instructions\": \"...\" }";
            case "browser" -> "{ \"action\": \"snapshot\" }"
                    + " 或 { \"action\": \"open\", \"url\": \"https://example.com\" }";
            case "excel_edit" -> "{ \"action\": \"read\", \"file_path\": \"data/销售.xlsx\" }";
            case "lesson" -> "{ \"action\": \"list\" } 或 { \"action\": \"search\", \"query\": \"编译 依赖\" }";
            case "mcp_server_manager" -> "{ \"action\": \"list\" }";
            case "word_edit" -> "{ \"action\": \"read\", \"file_path\": \"docs/报告.docx\" }";
            case "agent_config_manager" -> "{ \"action\": \"list\" }"
                    + " 或 { \"action\": \"get\", \"agent_config_id\": 1 }"
                    + " 或 { \"action\": \"update_tools\", \"agent_config_id\": 1, \"tools\": [\"file_explorer\",\"command\"] }"
                    + " 或 { \"action\": \"create\", \"name\": \"代码评审助手\", \"tools\": [\"file_explorer\",\"file_writer\"] }"
                    + " 或 { \"action\": \"delete\", \"agent_config_id\": 57, \"confirm\": true }";
            default -> "{ \"action\": \"...\" }";
        };
    }
}
