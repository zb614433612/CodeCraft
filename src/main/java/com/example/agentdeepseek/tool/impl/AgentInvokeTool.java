package com.example.agentdeepseek.tool.impl;

import com.example.agentdeepseek.agent.service.AgentConfigService;
import com.example.agentdeepseek.agent.model.dto.AgentInvokeRequest;
import com.example.agentdeepseek.agent.model.dto.AgentInvokeResult;
import com.example.agentdeepseek.agent.model.entity.AgentConfig;
import com.example.agentdeepseek.agent.service.AgentInvokeService;
import com.example.agentdeepseek.tool.Tool;
import com.example.agentdeepseek.tool.permission.OperationCategory;
import com.example.agentdeepseek.tool.permission.ToolPermission;
import com.example.agentdeepseek.util.ToolContext;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.annotation.Lazy;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;

/**
 * 智能体互相调用工具（Phase 19 P2）
 * <p>
 * Agent A（当前正在执行工具的智能体）委托 Agent B（agent_config 实例）执行任务：
 * create_session（为 B 新建会话）/ continue_session（按会话 ID 继续 B 任务）。
 * B 执行期间免用户授权——本工具 manual 模式弹窗即用户显式「委托凭证」
 * （affectsData=true → manual 弹窗；highRisk=false → auto 模式随 A 语境放行）。
 * </p>
 * <p>
 * 与 AgentForkManager（agent 工具 / 子 Agent）完全无关：本工具调用的是
 * {@link AgentInvokeService}，B 以独立智能体身份（自己的角色/模型/工作目录/会话）执行。
 * </p>
 */
@Slf4j
@Component
@ToolPermission(category = OperationCategory.ADMIN, affectsData = true,
        description = "跨智能体委托：调用另一个独立智能体（agent_config 实例），独立会话与工作目录；manual 模式批准即委托授权凭证")
public class AgentInvokeTool implements Tool {

    /** 工具描述中可用智能体清单的条数上限（防止清单过长膨胀工具 schema） */
    private static final int ROSTER_MAX_ITEMS = 20;
    /** 清单中单个智能体描述的截断长度 */
    private static final int ROSTER_DESC_MAX_CHARS = 60;

    private final ObjectMapper objectMapper;
    private final AgentInvokeService agentInvokeService;
    private final AgentConfigService agentConfigService;

    public AgentInvokeTool(ObjectMapper objectMapper,
                           @Lazy AgentInvokeService agentInvokeService,
                           AgentConfigService agentConfigService) {
        this.objectMapper = objectMapper;
        this.agentInvokeService = agentInvokeService;
        this.agentConfigService = agentConfigService;
    }

    @Override
    public String getName() { return "agent_invoke"; }

    @Override
    public String getDescription() {
        StringBuilder sb = new StringBuilder();
        sb.append("【适用场景】跨智能体委托：调用另一个智能体（已保存的 agent_config 实例，有自己的角色/模型/工作目录/独立会话）执行任务。\n")
                .append("【与 agent（fork 子Agent）的区别（选错会白跑一轮）】\n")
                .append("  · agent_invoke（本工具）= 找【另一个同事】：B 是独立智能体，用自己的角色提示词与工具集，在【自己的会话】里执行；")
                .append("产出通过 poll/wait 拿回，A 的会话里不会出现 B 的思考流。")
                .append("适合：需要另一个角色的专业判断、独立工作目录，或需要 B 的会话可续跑（continue_session）。\n")
                .append("  · agent = 主 Agent 的【分身】：继承主 Agent 角色与工具集，不建独立会话，产出直接汇总回主 Agent 回复。适合同一角色并行拆活。\n")
                .append("  · 判断口诀：要「换个人 / 换个角色 / 独立目录 / 独立会话」→ 本工具；要「分身并行加速」→ agent。\n")
                .append("  · 常见误判：❌ 把一个任务拆成多份并行跑却用本工具（应改用 agent fork，更轻且能继承上下文）；\n")
                .append("             ❌ 想让「架构师」这类角色来判断却用 agent fork（fork 只有主 Agent 的人格）→ 应改用本工具。\n")
                .append("【action 说明】\n")
                .append("  invoke — 发起调用。mode=create_session（为 B 新建会话）| continue_session（按 session_id 继续 B 既有会话）\n")
                .append("  poll   — 查询进度/结果（任意时刻可用；wait_sec 可短暂等待，完成立即返回），scope=summary|full|final\n")
                .append("  wait   — 批量等待多个委托（call_ids + wait_mode=all|any）——配合 await=false 派发实现并行委托\n")
                .append("  cancel — 取消 B 侧任务（call_id 或 session_id 二选一）；取消后可重新委托\n")
                .append("【典型工作流】短任务：invoke（await=true）同步拿结果；长任务/并行：invoke await=false 派发（记下 callId）")
                .append("→ 继续其他工作或 wait/poll 查进度；超时后：poll（可 wait_sec=60）继续查，勿重复委托\n")
                .append("【注意事项】\n")
                .append("  1. invoke/poll 返回的【最终答复】【工具轨迹摘要】是 B 的真实产出，禁止编造 B 的结果\n")
                .append("  2. 返回的【B 会话 ID】用于后续继续让 B 干活：agent_invoke action=invoke mode=continue_session session_id=<B会话ID>\n")
                .append("  3. 仅当任务需要其他智能体的专业能力/独立工作目录时才委托；能自己干的小活、单纯并行拆活都不要委托\n")
                .append("  4. manual 模式下本工具需用户批准一次（= 委托授权）；B 执行期间不再弹窗\n")
                .append("  5. 禁止调用自己；信任链最深 3 层（A→B→C），环调用会被拒绝\n")
                .append("  6. 超时（TIMEOUT）≠失败：任务仍在后台执行，用 poll/wait 继续查，不要因超时重新发起相同委托\n")
                .append("  7. B 因工具循环达到上限会自行停止并把进度回报给你；此时二选一：continue_session + max_iterations 追加预算，或把未完成部分拆小后重新委托\n")
                .append("  8. 卡住自救（你可以自行决定结束）：poll 连续两次返回「无任何新进展」（事件数/最近动作都不变）或长时间无进展 → 判定可能卡住，先 agent_invoke action=cancel call_id=<ID>（或 session_id）结束 B 的任务，再重新委托：mode=create_session 开新会话重做，或 mode=continue_session 让 B 带着现状续跑；不要原地反复 poll 空等\n")
                .append("【委托预算纪律（防止工具循环失控）】\n")
                .append("  · 先判断值不值得委托：单文件/≤30 行/改文案/跑一条命令、≤2 个文件的小改、只读审查 ≤3 个文件 → 自己做，不要委托\n")
                .append("  · 单个委托上限：文件 ≤5 个、检查项 ≤3 类（不要把编译/日志/数据库混在一个委托里）、指令写明最多 15~20 次工具调用、max_iterations 设 20~30（不要留默认 50）\n")
                .append("  · 指令必须含：精确文件路径+行号区间 / 禁止读范围外文件、禁止全文读 >500 行文件 / 先结论后证据、未验证必须明说 / 拿到结论就停\n")
                .append("  · 禁止开放式指令（「全面审查一下」「顺便看看其他问题」）；超了就拆成多个小委托或改为抽样审查\n")
                .append("  · B 达上限 ≠ 失败：先 poll 看进度再决定续跑/拆小；同一任务连续 2 个智能体烧光预算 → 停止委托、自己接手");
        // 动态注入可用智能体清单（构建工具 schema 时实时查询；新建/停用智能体后下一次请求即生效）
        String roster = buildAgentRoster();
        if (roster != null && !roster.isEmpty()) {
            sb.append("\n").append(roster);
        }
        return sb.toString();
    }

    @Override
    public JsonNode getParameters() {
        ObjectNode root = objectMapper.createObjectNode();
        root.put("type", "object");
        ObjectNode props = root.putObject("properties");

        // === action ===
        ObjectNode action = props.putObject("action");
        action.put("type", "string");
        action.put("description", "【必填】invoke=发起调用；poll=查询进度/结果；wait=批量等待多个委托；cancel=取消 B 侧任务（判定卡住/不再需要结果时用，取消后可重新委托）");
        ArrayNode actionEnum = action.putArray("enum");
        actionEnum.add("invoke").add("poll").add("wait").add("cancel");

        // === invoke 参数 ===
        ObjectNode targetAgent = props.putObject("target_agent");
        targetAgent.put("type", "string");
        targetAgent.put("description", "【invoke 必填】目标智能体 B：agent_config_id（数字）或名称；候选见工具描述【可用智能体清单】，推荐直接用 ID。注意：若只是想把自己手上的任务拆成多份并行跑（同一角色、同一套工具），请用 agent 工具 fork 分身，不要用本工具。");

        ObjectNode mode = props.putObject("mode");
        mode.put("type", "string");
        mode.put("description", "【invoke 必填】create_session=为 B 新建会话；continue_session=按 session_id 继续 B 既有会话");
        ArrayNode modeEnum = mode.putArray("enum");
        modeEnum.add("create_session").add("continue_session");

        ObjectNode instructions = props.putObject("instructions");
        instructions.put("type", "string");
        instructions.put("description", "【invoke 必填】任务指令（B 收到的用户消息）。要求 B 给出清晰总结：做了什么/改了哪些文件/结果");

        ObjectNode sessionId = props.putObject("session_id");
        sessionId.put("type", "integer");
        sessionId.put("description", "【continue_session 必填（与 call_id 二选一）】B 的目标会话 ID（上一次 invoke 返回的【B 会话 ID】）");

        ObjectNode callId = props.putObject("call_id");
        callId.put("type", "string");
        callId.put("description", "【continue_session 可选 / poll、cancel 必填或选】invoke 返回的调用 ID，如 call_xxx");

        ObjectNode workDir = props.putObject("work_dir");
        workDir.put("type", "string");
        workDir.put("description", "【invoke 可选】覆盖 B 的默认工作目录（默认 B.workDir）");

        ObjectNode await = props.putObject("await");
        await.put("type", "boolean");
        await.put("description", "【invoke 可选，默认 true】true=阻塞等待 B 完成并返回结果；false=立即返回 callId，稍后用 poll 查询");

        ObjectNode timeout = props.putObject("timeout");
        timeout.put("type", "integer");
        timeout.put("description", "【invoke 可选】await=true 时最大等待秒数（默认 300，最大 600）");

        ObjectNode scope = props.putObject("scope");
        scope.put("type", "string");
        scope.put("description", "【invoke/poll/wait 可选，默认 summary】summary=最终答复+工具轨迹摘要；full=完整轨迹；final=仅最终答复（省 token）");
        ArrayNode scopeEnum = scope.putArray("enum");
        scopeEnum.add("summary").add("full").add("final");

        ObjectNode waitSec = props.putObject("wait_sec");
        waitSec.put("type", "integer");
        waitSec.put("description", "【poll 可选，默认 0】短暂等待秒数（0=立即返回；1~120）：期间任务完成立即返回完整结果，到点返回最新进度快照。适合「等一会儿再查」，无需连续空转轮询");

        ObjectNode callIds = props.putObject("call_ids");
        callIds.put("type", "array");
        callIds.putObject("items").put("type", "string");
        callIds.put("description", "【wait 必填】要等待的调用 ID 列表（invoke 返回的 callId，可多个；也兼容逗号分隔字符串）");

        ObjectNode waitMode = props.putObject("wait_mode");
        waitMode.put("type", "string");
        waitMode.put("description", "【wait 可选，默认 all】all=等全部委托到达终态；any=任一委托到达终态即返回");
        ArrayNode waitModeEnum = waitMode.putArray("enum");
        waitModeEnum.add("all").add("any");

        ObjectNode timeoutSec = props.putObject("timeout_sec");
        timeoutSec.put("type", "integer");
        timeoutSec.put("description", "【wait 可选】批量等待最大秒数（默认 120，上限 300）；到点未达条件则返回各自最新状态");

        ObjectNode maxIterationsParam = props.putObject("max_iterations");
        maxIterationsParam.put("type", "integer");
        maxIterationsParam.put("description", "【invoke 可选】目标智能体 B 的工具循环迭代上限（默认 50，上限 200）。"
                + "B 因达到迭代上限停止后，用 continue_session + max_iterations 追加预算续跑；"
                + "也可不传，改为把未完成部分拆小后重新委托。");

        ArrayNode required = root.putArray("required");
        required.add("action");
        return root;
    }

    // ==================== 执行入口 ====================

    @Override
    public String execute(JsonNode arguments) {
        String action = arguments.path("action").asText("");
        if (action.isEmpty()) {
            return "【参数缺失】'action' 参数缺失或为空。agent_invoke 的 action 必须为 invoke / poll / wait / cancel 之一。\n"
                    + "示例：{ \"action\": \"invoke\", \"target_agent\": \"2\", \"mode\": \"create_session\", \"instructions\": \"...\" }";
        }
        return switch (action) {
            case "invoke" -> doInvoke(arguments);
            case "poll" -> doPoll(arguments);
            case "wait" -> doWait(arguments);
            case "cancel" -> doCancel(arguments);
            default -> "❌ 错误：未知的 action '" + action + "'，仅支持 invoke / poll / wait / cancel 四种取值。";
        };
    }

    // ================================================================
    //                      action=invoke
    // ================================================================

    private String doInvoke(JsonNode args) {
        // 校验调用方身份：必须由「智能体」在其会话的工具循环中发起（A 身份 = 委托凭证的前提）
        Long callerAgentConfigId = ToolContext.getAgentConfigId();
        Long callerConversationId = ToolContext.getConversationId();
        if (callerAgentConfigId == null || callerConversationId == null) {
            return "❌ 无法发起智能体互调：当前上下文缺少智能体身份（agentConfigId=" + callerAgentConfigId
                    + ", conversationId=" + callerConversationId + "）。\n"
                    + "【说明】agent_invoke 只能由「智能体 A」在其会话执行中调用；请切换到智能体会话（如 AI 助手/自定义智能体）后重试。";
        }

        String targetAgent = args.path("target_agent").asText();
        String mode = args.path("mode").asText();
        String instructions = args.path("instructions").asText();
        if (targetAgent.isEmpty()) {
            return "【参数缺失】action=invoke 需要 target_agent（B 的 agent_config_id 或名称）。";
        }
        if (mode.isEmpty()) {
            return "【参数缺失】action=invoke 需要 mode（create_session / continue_session）。";
        }
        if (instructions.isEmpty()) {
            return "【参数缺失】action=invoke 需要 instructions（任务指令）。";
        }

        AgentInvokeRequest req = new AgentInvokeRequest();
        req.setTargetAgent(targetAgent);
        req.setMode(mode);
        req.setInstructions(instructions);
        if (args.hasNonNull("session_id")) {
            req.setSessionId(args.get("session_id").asLong());
        }
        if (args.hasNonNull("call_id") && !args.path("call_id").asText().isEmpty()) {
            req.setCallId(args.path("call_id").asText());
        }
        if (args.hasNonNull("work_dir") && !args.path("work_dir").asText().isEmpty()) {
            req.setWorkDir(args.path("work_dir").asText());
        }
        req.setAwait(args.hasNonNull("await") ? args.get("await").asBoolean() : null);
        if (args.hasNonNull("timeout")) {
            req.setTimeoutSec(args.get("timeout").asInt());
        }
        if (args.hasNonNull("scope") && !args.path("scope").asText().isEmpty()) {
            req.setScope(args.path("scope").asText());
        }
        // 迭代预算（可选）：A 判断「再给 N 次就能收尾」时显式指定，避免把任务拆了重派
        if (args.hasNonNull("max_iterations")) {
            int maxIter = args.get("max_iterations").asInt();
            if (maxIter > 0) {
                req.setMaxIterations(Math.min(maxIter, 200));
            }
        }
        // ===== 调用方上下文（服务内部信任依据，非 LLM 可注入）=====
        req.setCallerAgentConfigId(callerAgentConfigId);
        req.setCallerConversationId(callerConversationId);
        // 2026-09-21：携带当前任务 id（任务级精确级联取消：仅取消「被取消任务发起」的委托，防误杀独立后台委托）
        req.setCallerTaskId(ToolContext.getTaskId());
        // 2026-12-08：携带当前轮次（消息行固定入口按 turnId 挂载委托历史）
        req.setCallerTurnId(ToolContext.getTurnId());
        req.setCallerAgentName(resolveCallerName(callerAgentConfigId));
        req.setCallerUserId(ToolContext.getUserId());
        // 信任链传递：A 若本身处于某委托链中（B→C 场景），链信息来自 apiRequest._trustChain
        req.setTrustChain(ToolContext.getTrustChain());

        try {
            AgentInvokeResult result = agentInvokeService.invoke(req);
            if (result == null) {
                return "❌ 智能体互调服务返回空结果（内部异常）。";
            }
            // INVOKED / RUNNING / PENDING 都是「已成功受理的异步态」（外部 ACP 任务固定回 INVOKED），
            // 不是失败 —— 否则日志会出现「委托未成功: code=INVOKED」这种误导文案
            boolean accepted = result.isSuccess() || "INVOKED".equals(result.getCode())
                    || "RUNNING".equals(result.getCode()) || "PENDING".equals(result.getCode());
            if (accepted) {
                log.info("[AgentInvokeTool] 委托已受理: code={}, caller={}, target={}, sessionId={}, callId={}, elapsed={}s",
                        result.getCode(), callerAgentConfigId, targetAgent, result.getSessionId(), result.getCallId(), result.getElapsedSec());
            } else {
                log.info("[AgentInvokeTool] 委托未成功: code={}, caller={}, target={}, sessionId={}",
                        result.getCode(), callerAgentConfigId, targetAgent, result.getSessionId());
            }
            return result.getMessage();
        } catch (Exception e) {
            log.error("[AgentInvokeTool] 委托调用异常: target={}, err={}", targetAgent, e.getMessage(), e);
            return "❌ 智能体互调执行异常，请稍后重试（详情见服务端日志）。";
        }
    }

    // ================================================================
    //                      action=poll / cancel
    // ================================================================

    private String doPoll(JsonNode args) {
        // 与 invoke 一致：必须有会话上下文（归属校验依据，防跨会话窥探）
        Long callerConversationId = ToolContext.getConversationId();
        if (callerConversationId == null) {
            return "❌ 无法执行 poll：当前缺少会话上下文（conversationId 为空）。\n【说明】agent_invoke 只能在智能体会话执行中调用。";
        }
        String callId = args.path("call_id").asText("");
        Long sessionId = args.hasNonNull("session_id") ? args.get("session_id").asLong() : null;
        if (callId.isEmpty() && sessionId == null) {
            return "【参数缺失】action=poll 需要 call_id 或 session_id（二选一）。";
        }
        String scope = args.path("scope").asText("summary");
        int waitSec = args.hasNonNull("wait_sec") ? Math.max(0, args.get("wait_sec").asInt()) : 0;
        try {
            AgentInvokeResult result = agentInvokeService.poll(callId.isEmpty() ? null : callId, sessionId, scope, waitSec, callerConversationId);
            return result != null ? result.getMessage() : "❌ 查询结果为空（内部异常）。";
        } catch (Exception e) {
            log.error("[AgentInvokeTool] poll 异常: callId={}, err={}", callId, e.getMessage(), e);
            return "❌ poll 执行异常，请稍后重试（详情见服务端日志）。";
        }
    }

    private String doWait(JsonNode args) {
        Long callerConversationId = ToolContext.getConversationId();
        if (callerConversationId == null) {
            return "❌ 无法执行 wait：当前缺少会话上下文（conversationId 为空）。\n【说明】agent_invoke 只能在智能体会话执行中调用。";
        }
        // call_ids：数组或逗号分隔字符串（兼容两种写法）
        List<String> callIds = new ArrayList<>();
        JsonNode idsNode = args.path("call_ids");
        if (idsNode.isArray()) {
            for (JsonNode n : idsNode) {
                String v = n.asText("").trim();
                if (!v.isEmpty()) {
                    callIds.add(v);
                }
            }
        } else if (idsNode.isTextual() && !idsNode.asText().isBlank()) {
            for (String v : idsNode.asText().split(",")) {
                if (!v.trim().isEmpty()) {
                    callIds.add(v.trim());
                }
            }
        }
        if (callIds.isEmpty()) {
            return "【参数缺失】action=wait 需要 call_ids（invoke 返回的调用 ID 列表，数组或逗号分隔字符串）。\n"
                    + "示例：{ \"action\": \"wait\", \"call_ids\": [\"call_xxx\", \"call_yyy\"], \"wait_mode\": \"all\", \"timeout_sec\": 120 }";
        }
        String waitMode = args.path("wait_mode").asText("all");
        int timeoutSec = args.hasNonNull("timeout_sec") ? args.get("timeout_sec").asInt() : 0;
        String scope = args.path("scope").asText("summary");
        try {
            AgentInvokeResult result = agentInvokeService.waitBatch(callIds, waitMode, timeoutSec, scope, callerConversationId);
            return result != null ? result.getMessage() : "❌ 等待结果为空（内部异常）。";
        } catch (Exception e) {
            log.error("[AgentInvokeTool] wait 异常: callIds={}, err={}", callIds, e.getMessage(), e);
            return "❌ wait 执行异常，请稍后重试（详情见服务端日志）。";
        }
    }

    private String doCancel(JsonNode args) {
        Long callerConversationId = ToolContext.getConversationId();
        if (callerConversationId == null) {
            return "❌ 无法执行 cancel：当前缺少会话上下文（conversationId 为空）。\n【说明】agent_invoke 只能在智能体会话执行中调用。";
        }
        String callId = args.path("call_id").asText("");
        Long sessionId = args.hasNonNull("session_id") ? args.get("session_id").asLong() : null;
        if (callId.isEmpty() && sessionId == null) {
            return "【参数缺失】action=cancel 需要 call_id 或 session_id（二选一）。";
        }
        try {
            AgentInvokeResult result = agentInvokeService.cancel(callId.isEmpty() ? null : callId, sessionId, callerConversationId);
            return result != null ? result.getMessage() : "❌ 取消结果为空（内部异常）。";
        } catch (Exception e) {
            log.error("[AgentInvokeTool] cancel 异常: callId={}, err={}", callId, e.getMessage(), e);
            return "❌ cancel 执行异常，请稍后重试（详情见服务端日志）。";
        }
    }

    // ==================== 辅助 ====================

    /**
     * 动态构建可用智能体清单（注入工具描述，供调用方 A 自主发现委托目标）。
     * <p>
     * 查询范围 = 全部 enabled=1 的智能体（单机产品不做用户过滤，与 resolveAgent/selectById 调用链语义一致）；
     * 构建工具 schema 时 ToolContext 通常为空，故不依赖请求上下文（agentConfigId 可用时防御性排除自身）。
     * 任何异常（如启动期 DB 未就绪）降级为不注入清单，绝不阻断工具注册与请求构建。
     * </p>
     */
    private String buildAgentRoster() {
        try {
            List<AgentConfig> candidates = agentConfigService.listAllEnabled();
            Long selfId = ToolContext.getAgentConfigId();
            StringBuilder sb = new StringBuilder("【可用智能体清单】（委托目标的候选，推荐直接用 ID 调用）：");
            int listed = 0;
            int omitted = 0;
            if (candidates != null) {
                for (AgentConfig cfg : candidates) {
                    if (cfg == null || cfg.getId() == null) {
                        continue;
                    }
                    if (selfId != null && selfId.equals(cfg.getId())) {
                        continue; // 防御性排除自身（调用自己会被环检测拒绝）
                    }
                    if (listed >= ROSTER_MAX_ITEMS) {
                        omitted++;
                        continue;
                    }
                    String name = (cfg.getName() != null && !cfg.getName().isBlank())
                            ? cfg.getName() : ("Agent#" + cfg.getId());
                    sb.append("\n  - ").append(name).append("（ID: ").append(cfg.getId()).append("）");
                    String desc = cfg.getDescription();
                    if (desc != null && !desc.isBlank()) {
                        sb.append("：").append(truncateRosterDesc(desc));
                    }
                    listed++;
                }
            }
            if (listed == 0) {
                return "【可用智能体清单】（当前没有其他可委托的智能体，可在「智能体管理」页创建或启用）";
            }
            if (omitted > 0) {
                sb.append("\n  …其余 ").append(omitted).append(" 个智能体未列出");
            }
            log.debug("[AgentInvokeTool] 工具描述注入可用智能体清单: listed={}, omitted={}", listed, omitted);
            return sb.toString();
        } catch (Exception e) {
            log.warn("[AgentInvokeTool] 构建可用智能体清单失败（降级为不注入）: {}", e.getMessage());
            return null;
        }
    }

    /** 清单描述压缩：空白归一 + 超长截断 */
    private String truncateRosterDesc(String desc) {
        String oneLine = desc.replaceAll("\\s+", " ").trim();
        return oneLine.length() > ROSTER_DESC_MAX_CHARS
                ? oneLine.substring(0, ROSTER_DESC_MAX_CHARS) + "…"
                : oneLine;
    }

    /** 解析调用方 A 的名称（溯源注记展示；查不到时降级占位） */
    private String resolveCallerName(Long callerAgentConfigId) {
        try {
            if (callerAgentConfigId != null) {
                AgentConfig cfg = agentConfigService.getById(callerAgentConfigId);
                if (cfg != null && cfg.getName() != null && !cfg.getName().isBlank()) {
                    return cfg.getName();
                }
            }
        } catch (Exception e) {
            log.debug("[AgentInvokeTool] 查询调用方名称失败: {}", e.getMessage());
        }
        return callerAgentConfigId != null ? "Agent#" + callerAgentConfigId : null;
    }
}
