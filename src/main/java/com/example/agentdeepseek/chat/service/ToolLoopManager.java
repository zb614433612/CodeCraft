package com.example.agentdeepseek.chat.service;

import com.example.agentdeepseek.chat.service.AgentEventBus;
import com.example.agentdeepseek.config.DeepSeekConfig;
import com.example.agentdeepseek.agent.model.dto.SubAgentResult;
import com.example.agentdeepseek.tool.ToolExecutor;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import lombok.extern.slf4j.Slf4j;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import reactor.core.Disposable;

import java.time.Instant;
import java.util.*;

/**
 * 工具调用循环辅助组件
 * <p>
 * 从 DeepSeekServiceImpl 拆分出来，提供工具循环中的辅助方法：
 * - 重复调用检测
 * - SSE 事件创建
 * - 工具结果格式化
 * - 评委评估上下文构建
 * - 任务取消与状态更新
 * </p>
 */
@Slf4j
@Component
public class ToolLoopManager {

    private final DeepSeekConfig deepSeekConfig;
    private final ObjectMapper objectMapper = new ObjectMapper();
    private final JdbcTemplate jdbcTemplate;
    private final AgentEventBus agentEventBus;
    /**
     * 审批元数据登记（可为 null：既有 3 个单测构造点传 null，不影响审批主链路）。
     * <p>为什么在这里登记而不是在 DeepSeekServiceImpl：本方法是全仓 {@code ask_user} 事件的**唯一工厂**
     * （3 参重载走同一实现），在这里 annotate 一次就能覆盖 permission / clarification / iteration_confirm，
     * 而 DeepSeekServiceImpl 是只减不增的债务文件，一行都不能碰。</p>
     */
    private final PendingQuestionStore pendingQuestionStore;

    /** 兼容构造器（3 个既有单测用）；Spring 注入走下面的 4 参（已标 @Autowired）。 */
    public ToolLoopManager(DeepSeekConfig deepSeekConfig,
                           JdbcTemplate jdbcTemplate,
                           AgentEventBus agentEventBus) {
        this(deepSeekConfig, jdbcTemplate, agentEventBus, null);
    }

    @org.springframework.beans.factory.annotation.Autowired
    public ToolLoopManager(DeepSeekConfig deepSeekConfig,
                           JdbcTemplate jdbcTemplate,
                           AgentEventBus agentEventBus,
                           PendingQuestionStore pendingQuestionStore) {
        this.deepSeekConfig = deepSeekConfig;
        this.jdbcTemplate = jdbcTemplate;
        this.agentEventBus = agentEventBus;
        this.pendingQuestionStore = pendingQuestionStore;
    }

    // ==================== 评委评估内部类 ====================

    /**
     * 评委判断结果
     */
    public static class JudgeResult {
        public String judgment; // "extend" or "reject"
        public String reason;
        public int additionalIterations;
        public String summary;
    }

    // ==================== 任务管理 ====================

    /**
     * 取消正在运行的后台任务
     * @param conversationId 会话ID
     * @param taskSubscriptions 任务订阅映射（由调用方持有）
     * @param judgeGrantedIterations 评委授予映射（由调用方持有）
     * <p>
     * 注意：<b>不再 dispose 工具循环订阅</b>（Phase 18 修复）——取消改为「置位取消标志 +
     * 注销 TaskContext」，由工具循环每轮迭代的取消检查点自然终止。这样 complete 回调会正常执行
     * （任务状态保持 cancelled 不被覆盖、上下文注销、锁释放时机与循环真正结束对齐）。
     * dispose 会取消订阅导致 complete 回调不执行，破坏上述清理链。
     * </p>
     */
    public void cancelRunningTask(Long conversationId,
                                   Map<Long, Disposable> taskSubscriptions,
                                   Map<Long, Integer> judgeGrantedIterations) {
        // 不再 dispose：让取消检查点自然终止循环（见类注释）
        // taskSubscriptions.remove 仅清理引用（complete 回调里也会 remove，幂等）
        taskSubscriptions.remove(conversationId);
        agentEventBus.terminate(conversationId);
        judgeGrantedIterations.remove(conversationId);
        try {
            // 2026-09-21 双写修复（P0-2 兜底·僵尸清场）：将该会话【全部】running 记录标记为 cancelled——
            // 旧实现只标最新一条（SELECT 最新 id 再 UPDATE），多任务并存故障（双写）时会遗留僵尸 running 记录；
            // 进入新任务前清场所有 running 是正确语义（单会话同一时刻应只存在一条 running；
            // 本方法调用时点早于新任务 INSERT，不会误标新任务）。
            // 注：全量 UPDATE 的 WHERE 为 conversation_id + status（无 ORDER BY/LIMIT 子句），H2 与 MySQL 均兼容。
            jdbcTemplate.update(
                    "UPDATE agent_task SET status = 'cancelled', pending_question_uuid = NULL, "
                            + "pending_question_text = NULL, updated_at = NOW() "
                            + "WHERE conversation_id = ? AND status = 'running'",
                    conversationId);
        } catch (Exception e) {
            log.debug("取消任务记录失败: {}", e.getMessage());
        }
    }

    /**
     * 持久化/清除待审批问题到任务记录（支持页面刷新后重连展示审批对话框）
     */
    public void updatePendingQuestion(Long conversationId, String uuid, String text) {
        try {
            // M1 修复：同 cancelRunningTask——H2 不支持 UPDATE...ORDER BY...LIMIT，先 SELECT 最新 running id 再 UPDATE
            List<Long> ids = jdbcTemplate.queryForList(
                    "SELECT id FROM agent_task WHERE conversation_id = ? AND status = 'running' ORDER BY id DESC LIMIT 1",
                    Long.class, conversationId);
            if (ids.isEmpty()) return;
            Long taskId = ids.get(0);
            if (uuid != null) {
                jdbcTemplate.update("UPDATE agent_task SET pending_question_uuid = ?, pending_question_text = ?, updated_at = NOW() WHERE id = ?",
                        uuid, text, taskId);
            } else {
                jdbcTemplate.update("UPDATE agent_task SET pending_question_uuid = NULL, pending_question_text = NULL, updated_at = NOW() WHERE id = ?",
                        taskId);
            }
        } catch (Exception e) {
            log.debug("更新待审批问题失败: {}", e.getMessage());
        }
    }

    /**
     * 按 uuid 精确清除待审批问题（2026-12-07 补）。
     *
     * <p>旧实现清除时走「按最新 running 任务定位」：旧任务超时清理时，若新任务已启动，
     * 会把新任务刚写入的待确认问题清掉，用户刷新后看不到本该弹出的审批框。
     * 这里按 uuid 精确匹配，只清自己设置的那条。</p>
     */
    public void clearPendingQuestionByUuid(Long conversationId, String uuid) {
        if (conversationId == null || uuid == null) {
            return;
        }
        try {
            jdbcTemplate.update(
                    "UPDATE agent_task SET pending_question_uuid = NULL, pending_question_text = NULL, updated_at = NOW() "
                            + "WHERE conversation_id = ? AND pending_question_uuid = ?",
                    conversationId, uuid);
        } catch (Exception e) {
            log.debug("按 uuid 清除待审批问题失败: {}", e.getMessage());
        }
    }

    // ==================== 重复调用检测 ====================

    /**
     * 检测最近连续的工具调用是否重复（相同工具+相同关键参数）
     */
    public boolean hasRepeatedCalls(List<Map<String, Object>> messages, int threshold) {
        int repeatCount = 0;
        String lastPattern = null;

        for (int i = messages.size() - 1; i >= 0; i--) {
            Map<String, Object> msg = messages.get(i);
            if (!"assistant".equals(msg.get("role")) || !msg.containsKey("tool_calls")) {
                continue;
            }

            JsonNode toolCalls = (JsonNode) msg.get("tool_calls");
            String pattern = buildToolCallPattern(toolCalls);
            if (pattern == null || pattern.isEmpty()) continue;

            if (lastPattern == null) {
                lastPattern = pattern;
                repeatCount = 1;
            } else if (pattern.equals(lastPattern)) {
                repeatCount++;
                if (repeatCount >= threshold) return true;
            } else {
                return false;
            }
        }
        return false;
    }

    /**
     * 构建工具调用的特征签名，用于比较是否重复
     */
    public String buildToolCallPattern(JsonNode toolCalls) {
        if (toolCalls == null || !toolCalls.isArray() || toolCalls.isEmpty()) return "";
        List<String> signatures = new ArrayList<>();
        for (JsonNode call : toolCalls) {
            String name = call.path("function").path("name").asText("");
            String args = call.path("function").path("arguments").asText("");
            signatures.add(extractToolKey(name, args));
        }
        Collections.sort(signatures);
        return String.join("|", signatures);
    }

    /**
     * 提取工具调用的关键参数标识，忽略不影响结果的参数差异
     */
    public String extractToolKey(String toolName, String argsJson) {
        if (argsJson == null || argsJson.isEmpty() || "null".equals(argsJson)) {
            return toolName;
        }
        try {
            JsonNode args = objectMapper.readTree(argsJson);
            return switch (toolName) {
                case "file_explorer", "file_writer" -> {
                    String path = args.path("file_path").asText("");
                    if (path.isEmpty()) path = args.path("path").asText("");
                    // file_explorer 需带上 action 区分 read/glob/grep/tree
                    String action = args.path("action").asText("");
                    String label = "file_explorer".equals(toolName) && !action.isEmpty()
                            ? toolName + ":" + action : toolName;
                    // 【修复】grep/glob 的 pattern（关键词）纳入签名：连续搜索「不同关键词」属正常批处理，
                    // 不应因「同 action+同目录」被误判为重复调用（与「连续读不同文件」同类误判场景）
                    String keyword = args.path("pattern").asText("");
                    yield label + ":" + (path.isEmpty() ? "*" : path)
                            + (keyword.isEmpty() ? "" : ":" + keyword);
                }
                case "command" -> {
                    String cmdAction = args.path("action").asText("");
                    String cmd = args.path("command").asText("");
                    String label = cmdAction.isEmpty() ? "command" : "command:" + cmdAction;
                    yield label + ":" + (cmd.isEmpty() ? "*" : cmd);
                }
                case "execute_sql" -> {
                    String sql = args.path("sql").asText("");
                    yield toolName + ":" + (sql.isEmpty() ? "*" : sql);
                }
                /*
                  Git 六合一 / 桌面二合一后的重复签名（2026-12-07 修复）。

                  旧表只认合并前的 git_submit：合并后工具名是 git，走 default 只剩工具名，
                  于是连续做「暂存 → 提交 → 推送 → 查看状态」四次不同操作，会被
                  hasRepeatedCalls 判成「连续 4 轮完全重复」直接终止循环
                  （AgentForkManager 的阈值是 4，结果按疑似未完成处理）。
                  这里按 action + 关键参数区分，不同动作不再互相误判。
                 */
                case "git", "git_submit", "git_query", "git_branch",
                     "git_stash", "git_tag", "git_remote" -> {
                    String action = args.path("action").asText("");
                    String detail = switch (action) {
                        case "add", "unstage", "restore" -> args.path("path").asText("");
                        case "commit", "stash_save", "tag_create" -> args.path("message").asText("");
                        case "push", "pull" -> args.path("branch").asText("");
                        case "show" -> args.path("ref").asText("");
                        case "diff" -> args.path("file").asText("");
                        case "branch_create", "branch_switch", "branch_merge", "branch_delete",
                             "tag_delete", "remote_remove" -> args.path("name").asText("");
                        case "remote_add", "remote_set_url" -> args.path("url").asText("");
                        case "reset" -> args.path("target").asText("");
                        case "revert" -> args.path("commit").asText("");
                        default -> action;
                    };
                    yield "git:" + action + (detail.isEmpty() ? "" : ":" + detail);
                }
                /*
                  桌面工具同理（2026-12-07）：截图与点击是不同动作，不能只按工具名判重复。
                  同一动作再带上截图专属参数，避免「连续截不同区域」被误判成原地打转。
                 */
                case "desktop", "desktop_control", "screen_capture" -> {
                    String action = args.path("action").asText("");
                    if (action.isEmpty()) {
                        boolean hasBatch = args.path("actions").isArray() && !args.path("actions").isEmpty();
                        action = hasBatch ? "batch" : "capture";
                    }
                    String detail = "";
                    if (args.has("region")) {
                        detail = args.path("region").toString();
                    } else if (args.has("mark")) {
                        detail = args.path("mark").toString();
                    } else if (args.has("marks")) {
                        detail = args.path("marks").toString();
                    } else if (args.has("actions")) {
                        detail = args.path("actions").toString();
                    }
                    if (detail.length() > 200) {
                        detail = detail.substring(0, 200);
                    }
                    yield "desktop:" + action + (detail.isEmpty() ? "" : ":" + detail);
                }
                /*
                  2026-12-07 补齐（与动作补齐体系同步，属于「第 8 张表」）。

                  这六个工具纳入 action 补齐后，模型连续做「打开→快照→点击」或「读取→改写」会变常见；
                  若仍走 default（只按工具名签名），连续 3~4 次不同动作就会被 hasRepeatedCalls
                  判成原地打转并终止循环——与 git 六合一时是同一个坑（见上方注释）。

                  签名口径：动作 + 该动作的关键参数，只用于判断「是否同一次调用」，
                  不要求参数全覆盖（漏参数只会让签名更粗，不会误伤正常批处理）。
                 */
                case "browser" -> {
                    String action = args.path("action").asText("");
                    String detail = switch (action) {
                        case "open", "navigate" -> args.path("url").asText("");
                        case "click", "fill", "select", "hover", "press" -> args.path("ref").asText("");
                        case "tab" -> args.path("tabId").asText("");
                        default -> "";
                    };
                    yield "browser:" + action + (detail.isEmpty() ? "" : ":" + detail);
                }
                case "excel_edit", "word_edit" -> {
                    String action = args.path("action").asText("");
                    String file = args.path("file_path").asText("");
                    yield toolName + ":" + action + (file.isEmpty() ? "" : ":" + file);
                }
                case "agent_invoke" -> {
                    String action = args.path("action").asText("");
                    String callId = args.path("call_id").asText("");
                    yield "agent_invoke:" + action + (callId.isEmpty() ? "" : ":" + callId);
                }
                case "lesson" -> {
                    String action = args.path("action").asText("");
                    String query = args.path("query").asText("");
                    yield "lesson:" + action + (query.isEmpty() ? "" : ":" + query);
                }
                case "mcp_server_manager" -> {
                    String action = args.path("action").asText("");
                    String id = args.path("id").asText("");
                    yield "mcp_server_manager:" + action + (id.isEmpty() ? "" : ":" + id);
                }
                /*
                  2026-12-15 新增：动作补齐体系（第 8 张表）同步。
                  签名口径：动作 + 关键参数。list / get 靠 agent_config_id 区分不同智能体，
                  update_tools 靠「被改的智能体 + 清单长度」区分（同智能体重复改同一份不算打转）。
                  2026-12 补齐：create 靠 name 区分——create 时 agent_config_id 为空，不补维度会塌成
                  agent_config_manager:create，连续建两个不同名智能体会被判原地打转；
                  delete 追加 confirm 维度——两段式「预览 → 真删」是同 id 的两次调用，
                  不补维度时模型只要多预览一轮就会命中 hasRepeatedCalls 阈值 3 而终止循环。
                  同一 name 连续 create、同一 id 连续两次预览仍判打转，属预期行为，不豁免。
                 */
                case "agent_config_manager" -> {
                    String action = args.path("action").asText("");
                    String configId = args.path("agent_config_id").asText("");
                    String detail = configId;
                    if ("update_tools".equals(action) && args.path("tools").isArray()) {
                        detail = configId + ":" + args.path("tools").size();
                    } else if ("create".equals(action)) {
                        detail = args.path("name").asText("").trim();
                    } else if ("delete".equals(action)) {
                        detail = configId + (args.path("confirm").isBoolean()
                                && args.path("confirm").booleanValue() ? ":confirm" : "");
                    }
                    yield "agent_config_manager:" + action + (detail.isEmpty() ? "" : ":" + detail);
                }
                /*
                  2026-12-07 补齐（自检 R8 挖出的历史缺失，与本次修复无关但同类）。

                  这五个工具一直是「只按工具名签名」：连续做
                  「fork 两个不同子Agent」「创建→完成→查看任务」「连开两个定时任务」
                  都会被 hasRepeatedCalls 判成原地打转。风险一直存在，只是这次 R8 把它显式化了。
                 */
                case "agent" -> {
                    String action = args.path("action").asText("");
                    String agentId = args.path("agent_id").asText("");
                    yield "agent:" + action + (agentId.isEmpty() ? "" : ":" + agentId);
                }
                case "task_manager" -> {
                    String action = args.path("action").asText("");
                    String taskId = args.path("task_id").asText("");
                    yield "task_manager:" + action + (taskId.isEmpty() ? "" : ":" + taskId);
                }
                case "skill" -> {
                    String action = args.path("action").asText("");
                    String name = args.path("name").asText("");
                    yield "skill:" + action + (name.isEmpty() ? "" : ":" + name);
                }
                case "schedule_task" -> {
                    String action = args.path("action").asText("");
                    String id = args.path("id").asText("");
                    String name = args.path("name").asText("");
                    String detail = id.isEmpty() ? name : id;
                    yield "schedule_task:" + action + (detail.isEmpty() ? "" : ":" + detail);
                }
                case "chat_attachment" -> {
                    String action = args.path("action").asText("");
                    String file = args.path("file_path").asText("");
                    String assetId = args.path("file_asset_id").asText("");
                    String detail = file.isEmpty() ? assetId : file;
                    yield "chat_attachment:" + action + (detail.isEmpty() ? "" : ":" + detail);
                }
                default -> toolName;
            };
        } catch (Exception e) {
            return toolName;
        }
    }

    // ==================== 子Agent汇总 ====================

    /**
     * 构建子Agent结果汇总输入文本
     */
    public String buildSubAgentSummaryInput(List<SubAgentResult> subResults) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < subResults.size(); i++) {
            sb.append("===== 子Agent ").append(i + 1).append(" =====\n");
            sb.append(subResults.get(i).toResultString()).append("\n\n");
        }
        return sb.toString();
    }

    // ==================== 工具调用完整性 ====================

    /**
     * 合并工具调用增量（OpenAI {@code choices[].delta.tool_calls} 结构）。
     *
     * <p>从 {@code DeepSeekServiceImpl} 抽到公共组件（2026-12-08）：主链路的流式工具循环与
     * 子Agent 流式聚合器必须用同一份「按 index 合并、arguments 字符串追加」的逻辑。
     * 两份副本必然漂移——历史上 {reasoning_content} 的回传就出过这种「两个字段两种拼法」的问题。</p>
     *
     * @param accumulatedToolCalls 已累积的映射（index → toolCall 节点）
     * @param deltaToolCalls       当前 delta 中的 tool_calls 数组（可能不是数组/为 null）
     * @return 更新后的累积映射（同一对象）
     */
    public Map<Integer, ObjectNode> mergeToolCalls(Map<Integer, ObjectNode> accumulatedToolCalls, JsonNode deltaToolCalls) {
        if (deltaToolCalls == null || !deltaToolCalls.isArray()) {
            return accumulatedToolCalls;
        }

        for (int i = 0; i < deltaToolCalls.size(); i++) {
            JsonNode toolCallDelta = deltaToolCalls.get(i);
            int index = toolCallDelta.path("index").asInt(-1);
            if (index < 0) {
                // 没有 index，使用数组位置作为索引（假设与初始 delta 顺序一致）
                index = i;
            }

            ObjectNode existing = accumulatedToolCalls.get(index);
            if (existing == null) {
                existing = objectMapper.createObjectNode();
                accumulatedToolCalls.put(index, existing);
            }

            // 注意：NullNode 不是 MissingNode，必须显式排除，否则 JSON null 值会被写入对象
            JsonNode id = toolCallDelta.path("id");
            if (!id.isMissingNode() && !id.isNull()) {
                existing.set("id", id);
            }
            JsonNode type = toolCallDelta.path("type");
            if (!type.isMissingNode() && !type.isNull()) {
                existing.set("type", type);
            }
            JsonNode functionDelta = toolCallDelta.path("function");
            if (!functionDelta.isMissingNode()) {
                JsonNode existingFunction = existing.path("function");
                ObjectNode functionNode;
                if (existingFunction.isMissingNode()) {
                    functionNode = objectMapper.createObjectNode();
                    existing.set("function", functionNode);
                } else {
                    functionNode = (ObjectNode) existingFunction;
                }
                JsonNode name = functionDelta.path("name");
                if (!name.isMissingNode() && !name.isNull()) {
                    functionNode.set("name", name);
                }
                JsonNode arguments = functionDelta.path("arguments");
                if (!arguments.isMissingNode()) {
                    // 追加 arguments 字符串（增量帧只带片段）
                    String currentArgs = functionNode.path("arguments").asText("");
                    String newArgs = arguments.asText("");
                    functionNode.put("arguments", currentArgs + newArgs);
                }
            }
        }
        return accumulatedToolCalls;
    }

    /**
     * 检查所有工具调用参数是否已完整接收
     */
    /**
     * 工具调用累积状态（2026-12-08）。
     *
     * <p><b>为什么要区分原因</b>：旧实现把「arguments 不是合法 JSON」也统一当成
     * 「流没传完」。实测（用户 app.log，conversationId=1605）模型会写出
     * {@code {"ranges": 240-360}} 这种参数（值少写引号），于是整轮工具调用被
     * 判成「连接中断」丢弃，用户看到「莫名其妙断开」，排查方向也被误导到网络上。</p>
     *
     * <p>JSON 非法 ≠ 不完整：前者是模型语法错（流其实是完整的），后者是流被截断
     * （finish_reason=length 或网络真的断了）。两者要给用户不同的提示与处置。</p>
     */
    public enum ToolCallCheckStatus {
        /** 完整且 arguments 是合法 JSON */
        COMPLETE,
        /** 没有任何累积 */
        EMPTY,
        /** 缺少 function 节点 */
        MISSING_FUNCTION,
        /** 缺少 function.name */
        MISSING_NAME,
        /** 缺少 id */
        MISSING_ID,
        /** arguments 为空 */
        EMPTY_ARGUMENTS,
        /** arguments 非空但不是合法 JSON（模型把参数写错了，不是网络中断） */
        INVALID_JSON
    }

    /**
     * 检查工具调用累积状态（无日志，可被每帧高频调用）。
     *
     * <p>调用方在「最终失败」时再用返回的状态打一条 warn，避免参数累积期间刷屏。</p>
     */
    public ToolCallCheckStatus checkToolCallsStatus(Map<Integer, ObjectNode> accumulatedToolCalls) {
        if (accumulatedToolCalls == null || accumulatedToolCalls.isEmpty()) {
            return ToolCallCheckStatus.EMPTY;
        }
        for (ObjectNode toolCall : accumulatedToolCalls.values()) {
            JsonNode function = toolCall.path("function");
            if (function.isMissingNode()) {
                return ToolCallCheckStatus.MISSING_FUNCTION;
            }
            JsonNode name = function.path("name");
            String nameText = name.asText("");
            if (name.isMissingNode() || name.isNull() || nameText.isEmpty() || "null".equals(nameText)) {
                return ToolCallCheckStatus.MISSING_NAME;
            }
            JsonNode id = toolCall.path("id");
            String idText = id.asText("");
            if (id.isMissingNode() || id.isNull() || idText.isEmpty() || "null".equals(idText)) {
                return ToolCallCheckStatus.MISSING_ID;
            }
            JsonNode arguments = function.path("arguments");
            if (arguments.isMissingNode() || arguments.asText("").isEmpty()) {
                return ToolCallCheckStatus.EMPTY_ARGUMENTS;
            }
            try {
                objectMapper.readTree(arguments.asText());
            } catch (Exception e) {
                return ToolCallCheckStatus.INVALID_JSON;
            }
        }
        return ToolCallCheckStatus.COMPLETE;
    }

    public boolean isToolCallsComplete(Map<Integer, ObjectNode> accumulatedToolCalls) {
        return checkToolCallsStatus(accumulatedToolCalls) == ToolCallCheckStatus.COMPLETE;
    }

    /**
     * 将累积的工具调用映射转换为JsonNode数组
     */
    public JsonNode convertAccumulatedToolCallsToArray(Map<Integer, ObjectNode> accumulatedToolCalls) {
        ArrayNode arrayNode = objectMapper.createArrayNode();
        accumulatedToolCalls.entrySet().stream()
                .sorted(Map.Entry.comparingByKey())
                .forEach(entry -> {
                    ObjectNode tc = entry.getValue();
                    // 防御性清理：确保 id 和 function.name 不为 null/空
                    // （正常情况下 isToolCallsComplete 已确保这些字段有效，此处作为安全网）
                    String id = tc.path("id").asText("");
                    String name = tc.path("function").path("name").asText("");
                    if (!id.isEmpty() && !"null".equals(id) && !name.isEmpty() && !"null".equals(name)) {
                        arrayNode.add(tc);
                    } else {
                        log.warn("跳过无效工具调用 (id={}, name={}): {}", id, name, tc);
                    }
                });
        return arrayNode;
    }

    // ==================== SSE 事件创建 ====================

    /**
     * 创建包含reasoning_content的SSE事件
     */
    public String createReasoningSSEEvent(String reasoningContent) {
        try {
            ObjectNode root = objectMapper.createObjectNode();
            root.put("id", UUID.randomUUID().toString());
            root.put("object", "chat.completion.chunk");
            root.put("created", Instant.now().getEpochSecond());
            root.put("model", deepSeekConfig.getDefaultModel());
            root.put("system_fingerprint", "fp_" + UUID.randomUUID().toString().substring(0, 8));

            ObjectNode choices = objectMapper.createObjectNode();
            choices.put("index", 0);

            ObjectNode delta = objectMapper.createObjectNode();
            delta.putNull("content");
            delta.put("reasoning_content", reasoningContent != null ? reasoningContent : "");

            choices.set("delta", delta);
            choices.putNull("logprobs");
            choices.putNull("finish_reason");

            ArrayNode choicesArray = objectMapper.createArrayNode();
            choicesArray.add(choices);
            root.set("choices", choicesArray);

            return objectMapper.writeValueAsString(root);
        } catch (Exception e) {
            log.error("创建SSE事件失败", e);
            return "{\"error\": \"无法生成工具调用事件\"}";
        }
    }

    /**
     * 工具调用条目（结构化下发，替代「只给名字」）。
     *
     * <p>为什么必须带 action：同一个工具名承载多个动作（file_explorer 的 read/glob/grep/tree、
     * git 的 30 个动作），动作不在结果文本里，前端靠文本猜必然错。</p>
     */
    public static class ToolCallInfo {
        public final String callId;
        public final String name;
        public final String action;
        public final String summary;

        public ToolCallInfo(String callId, String name, String action, String summary) {
            this.callId = callId == null ? "" : callId;
            this.name = name == null ? "" : name;
            this.action = action == null ? "" : action;
            this.summary = summary;
        }
    }

    /**
     * 创建工具调用开始事件（带 calls[] 结构化数组）。
     *
     * <p>兼容策略：同时下发旧的 tools / summaries，且 <b>summaries 与 tools 严格等长</b>
     * （无摘要填 null）。旧实现只把「能生成摘要」的工具塞进 summaries，前端按 index 取，
     * 从第一个无摘要工具起后面全部错位。</p>
     */
    public String createToolCallStartEventWithCalls(List<ToolCallInfo> calls) {
        try {
            ObjectNode root = objectMapper.createObjectNode();
            root.put("event", "tool_call_start");
            root.put("id", UUID.randomUUID().toString());
            root.put("created", Instant.now().getEpochSecond());

            ArrayNode toolsArr = objectMapper.createArrayNode();
            ArrayNode summariesArr = objectMapper.createArrayNode();
            ArrayNode callsArr = objectMapper.createArrayNode();
            if (calls != null) {
                for (ToolCallInfo info : calls) {
                    toolsArr.add(info.name);
                    if (info.summary == null || info.summary.isBlank()) {
                        summariesArr.addNull();
                    } else {
                        summariesArr.add(info.summary);
                    }
                    ObjectNode callNode = objectMapper.createObjectNode();
                    callNode.put("callId", info.callId);
                    callNode.put("name", info.name);
                    if (!info.action.isBlank()) callNode.put("action", info.action);
                    if (info.summary != null && !info.summary.isBlank()) callNode.put("summary", info.summary);
                    callsArr.add(callNode);
                }
            }
            root.set("tools", toolsArr);
            root.set("summaries", summariesArr);
            root.set("calls", callsArr);
            return objectMapper.writeValueAsString(root);
        } catch (Exception e) {
            log.error("创建工具调用开始事件失败", e);
            List<String> names = new ArrayList<>();
            if (calls != null) for (ToolCallInfo info : calls) names.add(info.name);
            String msg = names.isEmpty() ? "正在调用工具..." : "调用 " + String.join(", ", names);
            return createReasoningSSEEvent(msg);
        }
    }

    /**
     * 结构化工具结果事件（tool_result）：前端据此更新卡片状态，不再从文本猜成败。
     *
     * <p>content 与 thinking 包装里的正文是同一份（同源），只是额外带了 status / action / meta。</p>
     */
    public String createStructuredToolResultEvent(ToolExecutor.ToolCallResult result) {
        try {
            ObjectNode root = objectMapper.createObjectNode();
            root.put("event", "tool_result");
            root.put("callId", result.getToolCallId() == null ? "" : result.getToolCallId());
            root.put("name", result.getToolName() == null ? "" : result.getToolName());
            root.put("status", result.getStatus());
            /*
              结构化错误码（2026-12-07）：与 status 一起下发。
              前端可据此做差异化提示（如 INVALID_ARGS → 提示补齐参数重试），
              不必再从正文里抠关键词。旧调用方没有该字段时为 null，JSON 里直接省略。
             */
            if (result.getErrorCode() != null && !result.getErrorCode().isBlank()) {
                root.put("errorCode", result.getErrorCode());
            }
            Map<String, Object> meta = result.getDisplayMeta();
            if (meta != null) {
                Object action = meta.get("action");
                if (action != null && !String.valueOf(action).isBlank()) {
                    root.put("action", String.valueOf(action));
                }
                Object summary = meta.get("summary");
                if (summary != null && !String.valueOf(summary).isBlank()) {
                    root.put("summary", String.valueOf(summary));
                }
                root.set("meta", objectMapper.valueToTree(meta));
            }
            if (result.getContent() == null) {
                root.putNull("content");
            } else {
                root.put("content", clipForEvent(result.getContent()));
            }
            return objectMapper.writeValueAsString(root);
        } catch (Exception e) {
            log.error("创建结构化工具结果事件失败: tool={}", result != null ? result.getToolName() : "?", e);
            return "";
        }
    }

    /**
     * 从 tool_calls JSON 数组中提取工具名称
     */
    public List<String> extractToolNames(JsonNode toolCalls) {
        List<String> names = new ArrayList<>();
        if (toolCalls != null && toolCalls.isArray()) {
            for (JsonNode call : toolCalls) {
                JsonNode func = call.path("function");
                String name = func.path("name").asText("");
                // 过滤 NullNode 返回的 "null" 字符串
                if (!name.isEmpty() && !"null".equals(name)) {
                    names.add(name);
                }
            }
        }
        return names;
    }

    /**
     * 格式化工具调用结果
     */
    public String formatToolResult(String toolResult, String toolName) {
        String dashLine = "-".repeat(48);
        String header = dashLine + "工具调用:" + dashLine;
        String toolNameLine = (toolName != null && !toolName.isEmpty()) ? "> **" + toolName + "**\n" : "";

        if (toolResult == null || toolResult.isEmpty()) {
            return "\n\n" + header + "\n" + toolNameLine + "\n\n";
        }
        return "\n\n" + header + "\n" + toolNameLine + toolResult + "\n\n";
    }

    /**
     * 事件里的 content 截断：**保头去尾**，与统一工具结果截断（ToolResultBudget）同一语义。
     *
     * <p>文本包装仍发原始 content（模型上下文与历史需要）；这里只限制结构化事件体积，
     * 避免一条大文件读取让 SSE 流量翻倍。</p>
     *
     * <p><b>为何不再保尾（2026-12-17）</b>：旧实现保头又保尾（中间省略），与模型侧统一的
     * 「去尾保留头部 + 剩余字符数提示」口径不一致，同一个工具卡片看起来像另一种截断；
     * 改为只保留开头，并带上「原文共 / 已显示 / 剩余」提示，与上下文里模型看到的一致。
     * 仅保留两个必须完整存在的尾部特殊块：{@code [TOOL_RESULT]…[/TOOL_RESULT]}（前端差异卡片）与
     * {@code ---TASK_JSON---}（任务清单解析）。</p>
     */
    static String clipForEvent(String content) {
        final int max = 8000;
        if (content == null || content.length() <= max) {
            return content;
        }
        int original = content.length();
        String tailBlocks = extractPreservedTailBlocks(content, max);
        int tailLen = tailBlocks.length();
        // 标记预留：保证「原文共 / 已显示 / 剩余」三个数字写全（位数变化不影响预算收敛，这里直接留余量）
        int markerReserve = 120;
        int head = Math.max(0, max - markerReserve - (tailLen > 0 ? tailLen + 1 : 0));
        if (head <= 0) {
            // 极端：尾部特殊块就占满预算，宁可只给头部 + 提示
            tailBlocks = "";
            tailLen = 0;
            head = Math.max(0, max - markerReserve);
        }
        String marker = "\n…（显示已截断：原文共 " + original + " 字符，已显示前 " + head
                + " 字符，后面还有 " + Math.max(0, original - head) + " 字符未在卡片展示）…\n";
        return content.substring(0, Math.min(head, original)) + marker + tailBlocks;
    }

    /**
     * 提取必须完整保留的尾部特殊块（{@code [TOOL_RESULT]} 块 / {@code ---TASK_JSON---} 块）。
     *
     * <p>这两个块是前端差异卡片与任务看板的数据源，被截掉会导致「大输出时徽章 / 任务清单不更新」。
     * 容量上限取事件预算的 2/5，防单块异常膨胀反客为主。</p>
     */
    private static String extractPreservedTailBlocks(String content, int max) {
        int preserveStart = -1;
        int toolResultStart = content.lastIndexOf("[TOOL_RESULT]");
        if (toolResultStart >= 0) {
            preserveStart = toolResultStart;
        }
        int taskJsonStart = content.lastIndexOf("---TASK_JSON---");
        if (taskJsonStart >= 0 && (preserveStart < 0 || taskJsonStart < preserveStart)) {
            preserveStart = taskJsonStart;
        }
        if (preserveStart < 0) {
            return "";
        }
        String tail = content.substring(preserveStart);
        int tailCap = max * 2 / 5;
        if (tail.length() > tailCap) {
            tail = tail.substring(tail.length() - tailCap);
        }
        return tail;
    }

    /**
     * 创建工具调用结果的SSE事件（以 thinking 事件发送，前端按标记折叠展示）
     */
    public String createToolResultEvent(String toolName, String toolResult) {
        String dashLine = "-".repeat(48);
        String header = dashLine + "工具调用:" + dashLine;
        String toolNameLine = "> **" + toolName + "**";
        if (toolResult == null || toolResult.isEmpty()) {
            return createReasoningSSEEvent("\n\n" + header + "\n" + toolNameLine + "\n\n");
        }
        return createReasoningSSEEvent("\n\n" + header + "\n" + toolNameLine + "\n" + toolResult + "\n\n");
    }

    /**
     * 创建 ask_user 事件的 SSE 事件
     */
    public String createAskUserEvent(String uuid, String question, String askType) {
        return createAskUserEvent(uuid, question, askType, null, null, null);
    }

    /**
     * 创建 ask_user 事件的 SSE 事件（带工具详情，用于 edit_file/write_file 等）
     */
    public String createAskUserEvent(String uuid, String question, String askType,
                                      String toolName, String filePath, String fullDetail) {
        try {
            // 审批元数据登记（侧表）：askType 原样写，归一/截断在 annotate 内部做
            if (pendingQuestionStore != null) {
                pendingQuestionStore.annotate(uuid, askType, toolName,
                        fullDetail != null && !fullDetail.isBlank() ? fullDetail : question);
            }
            ObjectNode root = objectMapper.createObjectNode();
            root.put("event", "ask_user");
            root.put("uuid", uuid);
            root.put("question", question);
            root.put("askType", askType != null ? askType : "clarification");
            if (toolName != null) root.put("toolName", toolName);
            if (filePath != null) root.put("filePath", filePath);
            if (fullDetail != null) root.put("fullDetail", fullDetail);
            return objectMapper.writeValueAsString(root);
        } catch (Exception e) {
            log.error("创建ask_user事件失败", e);
            return "{\"event\":\"error\",\"message\":\"创建ask_user事件失败\"}";
        }
    }

    /**
     * 创建恢复事件的 SSE 事件（通知前端继续接收流）
     */
    public String createResumeEvent() {
        return "{\"event\":\"resume\"}";
    }

    // ==================== 评委评估 ====================

    /**
     * 解析评委 JSON 响应
     */
    public JudgeResult parseJudgeResult(String response) {
        try {
            if (response.startsWith("错误：")) {
                log.warn("评委 API 调用返回错误: {}", response);
                return null;
            }
            String jsonStr = response;
            if (jsonStr.contains("```json")) {
                jsonStr = jsonStr.substring(jsonStr.indexOf("```json") + 7);
                int endIdx = jsonStr.indexOf("```");
                if (endIdx < 0) {
                    log.warn("评委响应中找到 ```json 但未找到结束的 ```，原始响应: {}", response);
                    return null;
                }
                jsonStr = jsonStr.substring(0, endIdx);
            } else if (jsonStr.contains("```")) {
                jsonStr = jsonStr.substring(jsonStr.indexOf("```") + 3);
                int endIdx = jsonStr.indexOf("```");
                if (endIdx < 0) {
                    log.warn("评委响应中找到 ``` 但未找到结束的 ```，原始响应: {}", response);
                    return null;
                }
                jsonStr = jsonStr.substring(0, endIdx);
            }
            jsonStr = jsonStr.trim();

            JsonNode root = objectMapper.readTree(jsonStr);
            JudgeResult result = new JudgeResult();
            result.judgment = root.path("judgment").asText("");
            result.reason = root.path("reason").asText("");
            result.additionalIterations = root.path("additional_iterations").asInt(10);
            result.summary = root.path("summary").asText("");

            if (!"extend".equals(result.judgment) && !"reject".equals(result.judgment)) {
                log.warn("评委返回未知判断: {}", result.judgment);
                return null;
            }
            if (result.judgment.isEmpty()) return null;

            return result;
        } catch (Exception e) {
            log.warn("解析评委响应失败: {}", e.getMessage());
            return null;
        }
    }

    /**
     * M3：提取消息 content 的纯文本（兼容多模态内容块数组）
     * <p>数组形态下拼接所有 text 块（图片等非文本块忽略）；其他类型 String.valueOf 兜底。</p>
     */
    private static String extractTextContent(Object content) {
        if (content == null) {
            return null;
        }
        if (content instanceof String text) {
            return text;
        }
        if (content instanceof List<?> parts) {
            StringBuilder sb = new StringBuilder();
            for (Object item : parts) {
                if (item instanceof Map<?, ?> block && "text".equals(block.get("type"))) {
                    Object text = block.get("text");
                    if (text != null) {
                        sb.append(text);
                    }
                }
            }
            return sb.toString();
        }
        return String.valueOf(content);
    }

    /**
     * 构建评委评估上下文
     */
    public String buildJudgeContext(List<Map<String, Object>> messages) {
        StringBuilder sb = new StringBuilder();

        // ===== 1. 提取多轮对话历史 =====
        sb.append("## 对话历史（多轮）\n");
        int round = 0;
        for (Map<String, Object> msg : messages) {
            if ("user".equals(msg.get("role"))) {
                round++;
                String uc = extractTextContent(msg.get("content"));
                if (uc != null && !uc.isEmpty()) {
                    String truncated = uc.length() > 300 ? uc.substring(0, 300) + "..." : uc;
                    sb.append("[轮次 ").append(round).append("] ").append(truncated).append("\n");
                }
            }
        }
        if (round == 0) {
            sb.append("(无用户消息)\n");
        }

        // ===== 2. 提取工具调用历史摘要 =====
        sb.append("\n## 工具调用历史\n");
        int iter = 0;
        int currentRound = 0;

        List<Integer> userMsgPositions = new ArrayList<>();
        for (int i = 0; i < messages.size(); i++) {
            if ("user".equals(messages.get(i).get("role"))) {
                userMsgPositions.add(i);
            }
        }

        for (int i = 0; i < messages.size(); i++) {
            Map<String, Object> msg = messages.get(i);
            for (int pos : userMsgPositions) {
                if (i == pos) {
                    currentRound++;
                    break;
                }
            }
            if ("assistant".equals(msg.get("role")) && msg.containsKey("tool_calls")) {
                JsonNode toolCalls = (JsonNode) msg.get("tool_calls");
                if (toolCalls != null && toolCalls.isArray()) {
                    for (JsonNode tc : toolCalls) {
                        String name = tc.path("function").path("name").asText("");
                        String args = tc.path("function").path("arguments").asText("");
                        if (args.length() > 200) args = args.substring(0, 200) + "...";
                        sb.append("  [R").append(currentRound).append("][I").append(iter).append("] ")
                                .append(name).append("(").append(args).append(")\n");
                    }
                }
                iter++;
            }
        }

        // ===== 3. 重复检测 =====
        boolean hasRepeat = hasRepeatedCalls(messages, 3);
        sb.append("\n## 重复检测\n");
        sb.append("连续重复调用: ").append(hasRepeat ? "是（可能存在死循环）" : "否（调用模式正常）").append("\n");
        sb.append("总迭代次数: ").append(iter).append("\n");

        return sb.toString();
    }
}
