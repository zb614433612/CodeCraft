package com.example.agentdeepseek.agent.service.impl;

import com.example.agentdeepseek.agent.model.dto.AgentInvokeResult;
import com.example.agentdeepseek.agent.model.entity.AgentConfig;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Map;

/**
 * 委托结果的文本打包与结果对象构造（批次 10d-3c 从 {@code AgentInvokeServiceImpl} 抽出）。
 *
 * <h3>职责边界</h3>
 * <p>这里只做「把状态翻译成人能读的文字」和「填 AgentInvokeResult 的字段」，
 * <b>不做状态变更</b>：终态打点（finishedAt / 落库）仍留在 service，
 * 因为那是业务副作用，混进格式化层会让「拼文案」变成「改数据」。</p>
 *
 * <h3>几条不能改的文案约定</h3>
 * <ol>
 *   <li><b>达到迭代上限必须单独成一种状态文案</b>（⏹️ + 【下一步二选一】）：
 *       它既不是完成也不是失败，直接按 COMPLETED 展示会让 A 以为任务做完了；</li>
 *   <li><b>【后续】【查进度】里的工具调用示例要写全参数</b>：
 *       A 是 LLM，照着文案抄就能用；省略参数会让它猜格式、试错好几轮；</li>
 *   <li><b>scope=final 时省略分隔线与工具轨迹</b>：调用方明确只要最终答复，
 *       多给的轨迹会挤占它的上下文预算。</li>
 * </ol>
 */
@Slf4j
@Component
public class InvokeResultPacker {

    /** ITERATION_LIMIT 前缀（由 DeepSeekServiceImpl.endDelegatedByIterationLimit 写入） */
    private static final String ITERATION_LIMIT_PREFIX = "ITERATION_LIMIT";

    private final InvokeMessageQuery messageQuery;

    public InvokeResultPacker(InvokeMessageQuery messageQuery) {
        this.messageQuery = messageQuery;
    }

    /**
     * 构造成功/常规结果对象。
     *
     * @param code 为 null 时置 OK
     */
    public AgentInvokeResult ok(InvokeRecord record, AgentConfig target, Long taskId,
                                String code, long start, String message) {
        AgentInvokeResult r = new AgentInvokeResult();
        r.setCode(code != null ? code : "OK");
        r.setMessage(message);
        r.setCallId(record != null ? record.callId : null);
        r.setSessionId(record != null ? record.sessionId : null);
        r.setTaskId(taskId);
        r.setTargetAgentName(target != null ? target.getName() : (record != null ? record.targetAgentName : null));
        r.setElapsedSec((System.currentTimeMillis() - start) / 1000);
        return r;
    }

    /** 构造失败结果对象（无记录、无目标智能体的场景） */
    public AgentInvokeResult fail(String code, String callId, Long sessionId, String message, long start) {
        AgentInvokeResult r = new AgentInvokeResult();
        r.setCode(code);
        r.setMessage(message);
        r.setCallId(callId);
        r.setSessionId(sessionId);
        r.setElapsedSec((System.currentTimeMillis() - start) / 1000);
        return r;
    }

    /**
     * 打包单次委托的完整结果文案。
     *
     * @param errorMessage 非空时写回记录（供后续落库使用）
     * @param scope        final=只要最终答复；full=完整轨迹；其它=摘要
     */
    public AgentInvokeResult packResult(InvokeRecord record, AgentConfig target, Long baselineMsgId,
                                        Long taskId, String errorMessage, long start, String scope) {
        if (errorMessage != null && !errorMessage.isBlank()) {
            record.errorMessage = errorMessage;
        }
        boolean finalOnly = "final".equals(scope);
        boolean full = "full".equals(scope);
        String finalReply = messageQuery.queryFinalReply(record.sessionId, baselineMsgId);
        List<String> trace = full ? messageQuery.queryToolTraceFull(record.sessionId, baselineMsgId)
                : messageQuery.queryToolTraceSummary(record.sessionId, baselineMsgId);

        StringBuilder sb = new StringBuilder();
        String status = record.status != null ? record.status : "COMPLETED";
        boolean iterationLimit = errorMessage != null && errorMessage.startsWith(ITERATION_LIMIT_PREFIX);

        sb.append(statusHeadLine(record, status, iterationLimit));
        sb.append("【状态】").append(iterationLimit ? "ITERATION_LIMIT（未完成，已达工具循环上限）" : status)
                .append("（耗时 ").append((System.currentTimeMillis() - start) / 1000).append(" 秒）\n");
        sb.append("【模式】").append("create_session".equals(record.mode) ? "create_session（新建会话）" : "continue_session（续跑会话）").append("\n");
        sb.append("【B 会话 ID】").append(record.sessionId).append("\n");
        sb.append("【调用 ID】").append(record.callId).append("\n");
        if (taskId != null) {
            sb.append("【任务 ID】").append(taskId).append("\n");
        }
        if (iterationLimit) {
            String detail = errorMessage.length() > ITERATION_LIMIT_PREFIX.length() + 1
                    ? errorMessage.substring(ITERATION_LIMIT_PREFIX.length() + 1) : "";
            if (!detail.isBlank()) {
                sb.append("【停止原因】").append(detail).append("\n");
            }
        } else if ("FAILED".equals(status) && errorMessage != null && !errorMessage.isBlank()) {
            sb.append("【失败原因】").append(errorMessage.length() > 500 ? errorMessage.substring(0, 500) : errorMessage).append("\n");
        }
        if (!finalOnly) {
            sb.append("──────────────────────────────\n");
        }
        if (finalReply != null && !finalReply.isBlank()) {
            sb.append("【最终答复】\n").append(finalReply).append("\n");
        } else if (!finalOnly) {
            sb.append("【最终答复】（无文本回复）\n");
        }
        if (!finalOnly && !trace.isEmpty()) {
            sb.append("【工具轨迹摘要】共 ").append(trace.size()).append(" 条\n");
            for (int i = 0; i < trace.size(); i++) {
                sb.append("  ").append(i + 1).append(". ").append(trace.get(i)).append("\n");
            }
            if (!full) {
                sb.append("（如需完整轨迹：agent_invoke action=poll call_id=").append(record.callId).append(" scope=full）\n");
            }
        }
        if (record.degraded) {
            sb.append("【注意】内存调用记录缺失，按会话最新任务/最近委托消息近似查询——多任务历史时请核对\n");
        }
        if (iterationLimit) {
            sb.append("【下一步二选一】\n")
                    .append("  1) 续跑（给 B 追加预算）：agent_invoke action=invoke mode=continue_session session_id=")
                    .append(record.sessionId).append(" max_iterations=80 instructions=\"继续完成：...\"\n")
                    .append("  2) 结束并重新委托：把未完成部分拆小后 create_session 重新派发\n");
        } else {
            sb.append("【后续】继续让 B 干活：agent_invoke action=invoke mode=continue_session session_id=")
                    .append(record.sessionId).append(" instructions=\"...\"");
        }

        AgentInvokeResult r = ok(record, target, taskId, iterationLimit ? "ITERATION_LIMIT" : null, start, sb.toString());
        if (!iterationLimit && !"COMPLETED".equals(status)) {
            r.setCode("FAILED".equals(status) ? "FAILED" : "CANCELLED");
        }
        return r;
    }

    /**
     * 批量等待中单条委托的展示文本。
     *
     * <p><b>不改终态打点</b>：调用方拿到 {@code terminal=true} 后自己决定是否打点，
     * 因为打点会写库，属于业务副作用。</p>
     *
     * @param row 任务行；null 表示任务尚未开始
     */
    public BatchEntry describeBatchEntry(int index, InvokeRecord rec, Map<String, Object> row, String effScope) {
        StringBuilder sb = new StringBuilder();
        sb.append("──────────\n");
        sb.append(index).append(". ");
        if (row == null) {
            sb.append("🕐 智能体 B「").append(rec.targetAgentName).append("」：任务尚未开始（callId=").append(rec.callId).append("）\n");
            return new BatchEntry(sb.toString(), false, null);
        }
        Long baseline = rec.baselineMsgId != null ? rec.baselineMsgId : 0L;
        String status = messageQuery.str(row.get("status"));
        Long taskId = messageQuery.num(row.get("id"));

        if ("running".equals(status)) {
            rec.status = "RUNNING";
            sb.append("⏳ 智能体 B「").append(rec.targetAgentName).append("」：仍在执行中 · 已运行 ")
                    .append(messageQuery.formatElapsed(messageQuery.elapsedSinceRow(row.get("created_at"), rec.createdAt)));
            sb.append("（callId=").append(rec.callId).append("）\n");
            String action = messageQuery.queryLatestToolAction(rec.sessionId, baseline);
            if (action != null && !action.isBlank()) {
                sb.append("   最近动作：").append(messageQuery.truncate(action, 120)).append("\n");
            }
            return new BatchEntry(sb.toString(), false, null);
        }

        String up = status.toUpperCase();
        rec.status = up;
        String icon = "COMPLETED".equals(up) ? "✅" : ("FAILED".equals(up) ? "❌" : "ℹ️");
        sb.append(icon).append(" 智能体 B「").append(rec.targetAgentName).append("」：").append(up);
        if (taskId != null) {
            sb.append("（任务 ").append(taskId).append("）");
        }
        sb.append("（callId=").append(rec.callId).append("）\n");
        String errMsg = messageQuery.str(row.get("error_message"));
        if ("FAILED".equals(up) && errMsg != null && !errMsg.isBlank()) {
            sb.append("   失败原因：").append(messageQuery.truncate(errMsg, 300)).append("\n");
        }
        String finalReply = messageQuery.queryFinalReply(rec.sessionId, baseline);
        if (finalReply != null && !finalReply.isBlank()) {
            int cap = "full".equals(effScope) ? 2000 : ("final".equals(effScope) ? 300 : 500);
            sb.append("   最终答复：").append(messageQuery.truncate(finalReply, cap)).append("\n");
        }
        return new BatchEntry(sb.toString(), true, up);
    }

    /**
     * 批量单条结果。
     *
     * @param terminal    是否已进入终态（调用方据此计数并打点）
     * @param upperStatus 终态的大写状态名（terminal=false 时为 null）
     */
    public record BatchEntry(String text, boolean terminal, String upperStatus) {
    }

    /** 头部一行：迭代上限 / 完成 / 失败 / 其它状态 各自一句话 */
    private String statusHeadLine(InvokeRecord record, String status, boolean iterationLimit) {
        if (iterationLimit) {
            return "⏹️ 智能体 B「" + record.targetAgentName + "」达到工具循环迭代上限，已停止\n";
        }
        if ("COMPLETED".equals(status)) {
            return "✅ 智能体 B「" + record.targetAgentName + "」任务已完成\n";
        }
        if ("FAILED".equals(status)) {
            return "❌ 智能体 B「" + record.targetAgentName + "」任务失败\n";
        }
        return "ℹ️ 智能体 B「" + record.targetAgentName + "」任务状态：" + status + "\n";
    }
}