package com.example.agentdeepseek.agent.service.subagent;

import com.example.agentdeepseek.chat.service.PendingQuestionStore;
import com.example.agentdeepseek.chat.service.AgentEventBus;
import com.example.agentdeepseek.tool.PermissionContext;
import com.example.agentdeepseek.tool.Tool;
import com.example.agentdeepseek.tool.ToolExecutor;
import com.example.agentdeepseek.tool.ToolRegistry;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;

/**
 * 子 Agent 的高危工具授权等待（批次 10d-2c 从 {@code AgentForkManager.executeSubAgentCycle} 抽出）。
 *
 * <h3>这段为什么必须独立</h3>
 * <p>它是整个子 Agent 循环里<b>唯一会阻塞 120 秒</b>的地方，而且有 4 条返回路径，
 * 每条对调用方的含义都不同（终止 / 直接返回中断结果 / 继续执行）。混在 460 行循环里时，
 * 「批准后要重执行被拒工具」这个关键动作很容易在改动中被漏掉。</p>
 *
 * <h3>不变式（改动前必读，每条都对应过一次真实故障）</h3>
 * <ol>
 *   <li><b>InterruptedException 必须复位中断标志</b>（{@code Thread.currentThread().interrupt()}）——
 *       JVM 抛 InterruptedException 时会清除标志，不复位的话下一轮的 isInterrupted() 检查
 *       不再命中，取消形同虚设、孤儿线程继续跑完整循环烧 token（2026-12-07 修复）；</li>
 *   <li><b>批准后必须按原始参数重执行被拒的工具</b>，并<b>替换</b>消息历史里那条
 *       「需要授权」的 tool 回复（不是追加）——追加会出现同一 tool_call_id 两条消息，模型会困惑；</li>
 *   <li><b>批准后设置会话级批准</b>，否则同一会话里下一个高危工具还会再弹一次；</li>
 *   <li><b>超时/异常都按「跳过授权继续执行」处理</b>，不终止任务 ——
 *       授权通道故障不应该让子 Agent 整个失败；</li>
 *   <li><b>无 SSE 通道时也跳过</b>（仅记日志）—— 定时任务等无交互场景本来就没有通道。</li>
 * </ol>
 */
@Slf4j
@Component
public class SubAgentApprovalWaiter {

    /** 等待用户回答的上限（秒） */
    private static final int APPROVAL_TIMEOUT_SECONDS = 120;

    private final AgentEventBus agentEventBus;
    private final PendingQuestionStore pendingQuestionStore;
    private final ToolRegistry toolRegistry;
    private final ObjectMapper objectMapper;
    private final SubAgentFileChangeExtractor fileChangeExtractor;

    public SubAgentApprovalWaiter(AgentEventBus agentEventBus,
                                  PendingQuestionStore pendingQuestionStore,
                                  ToolRegistry toolRegistry,
                                  ObjectMapper objectMapper,
                                  SubAgentFileChangeExtractor fileChangeExtractor) {
        this.agentEventBus = agentEventBus;
        this.pendingQuestionStore = pendingQuestionStore;
        this.toolRegistry = toolRegistry;
        this.objectMapper = objectMapper;
        this.fileChangeExtractor = fileChangeExtractor;
    }

    /**
     * 等待结果。
     *
     * @param status 调用方据此决定下一步
     */
    public record Outcome(Status status) {

        public enum Status {
            /** 本轮没有被拦截的高危工具，什么都没做 */
            NO_RESTRICTED,
            /** 用户已批准，被拒工具已按原始参数重执行、消息历史已替换 */
            APPROVED,
            /** 用户拒绝 → 调用方应终止循环并置疑似未完成 */
            REJECTED,
            /** 等待中被中断 → 调用方应直接返回 interrupted 结果（标志已复位） */
            INTERRUPTED,
            /** 无通道 / 超时 / 其他异常 → 继续执行，不终止 */
            SKIPPED
        }
    }

    /**
     * 若有被拦截的高危工具，向用户发起授权请求并等待。
     *
     * @param toolResults       本轮工具执行结果（含 restricted 标记）
     * @param context           子 Agent 上下文（取会话 ID、名称、agentId）
     * @param originalToolCalls 原始 tool_calls（批准后按原始参数重执行）
     * @param messages          消息历史（批准后原地替换 tool 回复）
     * @param modifiedFiles     文件变更收集器（重执行后补充）
     * @param createdFiles      新建文件收集器（重执行后补充）
     */
    public Outcome await(List<ToolExecutor.ToolCallResult> toolResults,
                         SubAgentContext context,
                         JsonNode originalToolCalls,
                         List<Map<String, Object>> messages,
                         List<String> modifiedFiles,
                         List<String> createdFiles) {

        // ① 收集被拦截的工具，拼成给用户看的清单
        StringBuilder restrictedSummary = new StringBuilder();
        for (ToolExecutor.ToolCallResult tr : toolResults) {
            if (tr.isRestricted()) {
                restrictedSummary.append("• ")
                        .append(tr.getOperationSummary() != null ? tr.getOperationSummary() : tr.getToolName())
                        .append("\n");
            }
        }
        if (restrictedSummary.length() == 0) {
            return new Outcome(Outcome.Status.NO_RESTRICTED);
        }

        // ② 无会话或无通道：没有可交互的对象，跳过（定时任务等场景本来就没有通道）
        Long convId = context.getConversationId();
        if (convId == null || !agentEventBus.hasSink(convId)) {
            log.warn("子Agent {} 无SSE事件通道，跳过授权（仅记录日志）", context.getAgentId());
            return new Outcome(Outcome.Status.SKIPPED);
        }

        // ③ 发 ask_user 事件并阻塞等待
        String uuid = java.util.UUID.randomUUID().toString();
        String question = restrictedSummary
                + "子Agent「" + context.getName() + "」需要您的批准，回复「批准」继续或输入其他内容拒绝";
        pendingQuestionStore.open(uuid, question, convId);

        boolean sent = agentEventBus.emitAskUser(convId, uuid, question, "permission");
        if (!sent) {
            log.warn("子Agent {} 发送授权事件失败，跳过授权等待", context.getAgentId());
            pendingQuestionStore.remove(uuid);
            return new Outcome(Outcome.Status.SKIPPED);
        }
        // 审批元数据登记（侧表）：让 /pet 待处理表能看到工具名与摘要；
        // restrictedSummary 带 "• " 多行前缀，归一与截 120 字交给 annotate 内部做（唯一实现）。
        pendingQuestionStore.annotate(uuid, "permission",
                toolResults.stream().filter(ToolExecutor.ToolCallResult::isRestricted)
                        .map(ToolExecutor.ToolCallResult::getToolName).findFirst().orElse(null),
                restrictedSummary.toString());

        log.info("子Agent {} 等待用户授权: uuid={}, question={}", context.getAgentId(), uuid, question);
        try {
            String answer = pendingQuestionStore.awaitAnswer(uuid, APPROVAL_TIMEOUT_SECONDS, TimeUnit.SECONDS);

            if (!isApprovedAnswer(answer)) {
                log.warn("子Agent {} 工具调用被用户拒绝", context.getAgentId());
                return new Outcome(Outcome.Status.REJECTED);
            }

            log.info("子Agent {} 工具调用已获用户批准", context.getAgentId());
            // 会话级批准：同一会话后续高危工具不再弹框
            PermissionContext.setSessionApproved(convId);
            reExecuteRestrictedTools(originalToolCalls, toolResults, context.getAgentId(),
                    messages, modifiedFiles, createdFiles);
            return new Outcome(Outcome.Status.APPROVED);

        } catch (java.util.concurrent.TimeoutException e) {
            log.warn("子Agent {} 等待用户授权超时({}s)，继续执行", context.getAgentId(), APPROVAL_TIMEOUT_SECONDS);
            pendingQuestionStore.remove(uuid);
            return new Outcome(Outcome.Status.SKIPPED);

        } catch (InterruptedException ie) {
            /*
              收集超时/取消会对执行线程 interrupt()，get() 抛出的 InterruptedException
              会清除中断标志。必须复位，否则下一轮的 isInterrupted() 检查不再命中——
              取消形同虚设，孤儿线程继续跑完整工具循环烧 token（2026-12-07 修复）。
             */
            Thread.currentThread().interrupt();
            pendingQuestionStore.remove(uuid);
            log.warn("子Agent {} 等待用户授权被中断（任务已取消或收集超时），停止执行", context.getAgentId());
            return new Outcome(Outcome.Status.INTERRUPTED);

        } catch (Exception e) {
            log.warn("子Agent {} 等待用户授权异常: {}", context.getAgentId(), e.getMessage());
            pendingQuestionStore.remove(uuid);
            return new Outcome(Outcome.Status.SKIPPED);
        }
    }

    /**
     * 解析用户回答。
     *
     * <p>新格式 {@code __ACTION__:actionType:userMessage}，actionType 取
     * approve / approve_all / reject / custom；旧格式纯文本只要非 null 即视为批准（兼容）。</p>
     */
    private boolean isApprovedAnswer(String answer) {
        if (answer == null) {
            return false;
        }
        if (!answer.startsWith("__ACTION__:")) {
            return true;   // 兼容旧格式：用户直接回了内容
        }
        String[] parts = answer.split(":", 3);
        if (parts.length < 3) {
            return false;
        }
        String action = parts[1];
        return "approve".equals(action) || "approve_all".equals(action);
    }

    /**
     * 批准后按原始参数重执行被拒工具，并<b>替换</b>消息历史里对应的 tool 回复。
     *
     * <p>替换而不是追加：追加会出现同一 tool_call_id 两条 tool 消息，模型会困惑。
     * 从后往前找是为了命中最近的那条（历史里可能有重复 tool_call_id 的极端情况）。</p>
     */
    private void reExecuteRestrictedTools(JsonNode originalToolCalls,
                                          List<ToolExecutor.ToolCallResult> toolResults,
                                          String agentId,
                                          List<Map<String, Object>> messages,
                                          List<String> modifiedFiles,
                                          List<String> createdFiles) {
        if (originalToolCalls == null || !originalToolCalls.isArray()) {
            return;
        }
        for (JsonNode originalCall : originalToolCalls) {
            String origToolName = originalCall.path("function").path("name").asText();
            String origToolCallId = originalCall.path("id").asText();

            // 只重执行那些确实被拦截过的（批准前已执行的工具不能再跑一遍）
            boolean wasRestricted = false;
            for (ToolExecutor.ToolCallResult tr : toolResults) {
                if (tr.getToolName().equals(origToolName) && tr.isRestricted()) {
                    wasRestricted = true;
                    break;
                }
            }
            if (!wasRestricted) {
                continue;
            }

            Tool tool = toolRegistry.getTool(origToolName);
            if (tool == null) {
                continue;
            }
            try {
                String argsStr = originalCall.path("function").path("arguments").asText();
                JsonNode args = objectMapper.readTree(argsStr);
                log.info("子Agent {} 重新执行被授权工具: {}", agentId, origToolName);
                String newResult = tool.execute(args);

                // 替换原来那条「需要授权」的 tool 回复
                for (int i = messages.size() - 1; i >= 0; i--) {
                    Map<String, Object> msg = messages.get(i);
                    if ("tool".equals(msg.get("role")) && origToolCallId.equals(msg.get("tool_call_id"))) {
                        msg.put("content", newResult);
                        break;
                    }
                }
                if (newResult != null) {
                    fileChangeExtractor.extract(origToolName, newResult, modifiedFiles, createdFiles);
                }
            } catch (Exception e) {
                // 单个工具重执行失败不影响其它：记日志并继续
                log.warn("子Agent {} 重新执行工具 {} 失败: {}", agentId, origToolName, e.getMessage());
            }
        }
    }
}