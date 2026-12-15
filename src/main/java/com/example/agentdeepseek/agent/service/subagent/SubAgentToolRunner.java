package com.example.agentdeepseek.agent.service.subagent;

import com.example.agentdeepseek.tool.PermissionContext;
import com.example.agentdeepseek.tool.Tool;
import com.example.agentdeepseek.tool.ToolExecutor;
import com.example.agentdeepseek.tool.ToolRegistry;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/**
 * 子 Agent 的单轮工具执行（批次 10d-2 从 {@code AgentForkManager.executeSubAgentCycle} 抽出）。
 *
 * <h3>为什么单独成类</h3>
 * <p>这段逻辑有两条安全相关的守卫，历史上都出过问题（注释里的「P0 修复」就是痕迹），
 * 却混在 460 行的循环里、一个测试都没有：</p>
 * <ol>
 *   <li><b>授权工具集校验</b>：fork 时指定的工具集之外的工具必须直接拒绝，
 *       且<b>不能进入高危授权流程</b> —— 否则用户点「批准」会把授权外的工具放行；</li>
 *   <li><b>会话级批准</b>：会话已获批时高危工具不再标记 restricted，
 *       避免同一次会话里反复弹同一个框。</li>
 * </ol>
 *
 * <h3>不变式（改动前必读）</h3>
 * <ul>
 *   <li>未知工具返回错误文案而不是抛异常 —— 模型可能幻觉出不存在的工具名；</li>
 *   <li>工具自身抛异常时转成「工具执行异常: xxx」文本回给模型 ——
 *       异常抛出去会让整个子 Agent 崩掉，而模型看到错误文本还能自我修正；</li>
 *   <li>JSON 参数解析失败时用空对象而不是报错 —— 部分模型会给出不合法 JSON，
 *       此时按「无参数调用」处理，让工具自己报参数缺失的错，语义更清晰。</li>
 * </ul>
 */
@Slf4j
@Component
public class SubAgentToolRunner {

    /** 需要用户批准的高危工具（会话已获批时自动放行） */
    private static final Set<String> HIGH_RISK_TOOLS = Set.of("file_writer", "execute_sql", "command");

    private final ToolRegistry toolRegistry;
    private final ObjectMapper objectMapper;

    public SubAgentToolRunner(ToolRegistry toolRegistry, ObjectMapper objectMapper) {
        this.toolRegistry = toolRegistry;
        this.objectMapper = objectMapper;
    }

    /**
     * 执行本轮的全部工具调用。
     *
     * <p>逐个执行并收集结果；单个工具失败不影响同轮其它工具。</p>
     *
     * @param toolCalls      本轮 tool_calls 数组（调用方已确认非空）
     * @param allowedTools   该子 Agent 被授权的工具名集合（fork 时指定）
     * @param agentId        子 Agent ID（仅用于日志）
     * @param conversationId 所属会话 ID（会话级批准检查用，可为 null）
     * @return 与 toolCalls 顺序一致的执行结果列表（无效调用会被跳过）
     */
    public List<ToolExecutor.ToolCallResult> execute(JsonNode toolCalls,
                                                     List<String> allowedTools,
                                                     String agentId,
                                                     Long conversationId) {
        List<ToolExecutor.ToolCallResult> results = new ArrayList<>();
        if (toolCalls == null || !toolCalls.isArray() || toolCalls.isEmpty()) {
            return results;
        }

        for (JsonNode tc : toolCalls) {
            // 防御 NullNode：asText() 对 JSON null 返回字符串 "null"，必须显式排除
            String tcId = tc.path("id").asText();
            String tcName = tc.path("function").path("name").asText();
            if (tcId.isEmpty() || "null".equals(tcId) || tcName.isEmpty() || "null".equals(tcName)) {
                log.warn("子Agent工具调用缺少有效 id/name，跳过: id={}, name={}", tcId, tcName);
                continue;
            }

            String argsStr = tc.path("function").path("arguments").asText();
            JsonNode args = parseArgs(argsStr);
            Tool tool = toolRegistry.getTool(tcName);

            // ★ 修复（P0 工具授权）：只允许执行 fork 时指定的工具集；
            //   未授权工具直接拒绝，且不进高危授权流程——
            //   否则用户点「批准」会把授权外的工具放行。
            if (tool != null && !allowedTools.contains(tcName)) {
                log.warn("子Agent {} 工具 {} 不在其授权工具集内，拒绝执行", agentId, tcName);
                results.add(new ToolExecutor.ToolCallResult(tcId, tcName,
                        "错误：工具 \"" + tcName + "\" 不在本子Agent的授权工具列表内，已拒绝执行", false, ""));
                continue;
            }

            boolean restricted = HIGH_RISK_TOOLS.contains(tcName);
            if (restricted && conversationId != null && PermissionContext.isSessionApproved(conversationId)) {
                restricted = false;   // 已获批：不设为受限，避免反复弹同一个框
            }

            String content;
            String displayArgs = "";
            if (tool != null && !restricted) {
                try {
                    // displayArgs 用原始参数串（保持改动前的日志形态）
                    displayArgs = tcName + "(" + (argsStr.length() > 100
                            ? argsStr.substring(0, 100) : argsStr) + ")";
                    content = tool.execute(args);
                    log.info("子Agent {} 执行工具 {} 成功", agentId, tcName);
                } catch (Exception e) {
                    // 工具抛异常转成文本回给模型：抛出去会让整个子Agent崩掉，
                    // 而模型看到错误文本还能自我修正
                    content = "工具执行异常: " + e.getMessage();
                    log.warn("子Agent {} 执行工具 {} 失败: {}", agentId, tcName, e.getMessage());
                }
            } else if (tool != null) {
                content = "高危操作未获批准，已取消。工具 " + tcName + " 需要用户授权。";
                log.warn("子Agent {} 高危工具 {} 被拒绝", agentId, tcName);
                displayArgs = tcName + "(需要授权)";
            } else {
                content = "错误：未知工具 \"" + tcName + "\"";
            }
            results.add(new ToolExecutor.ToolCallResult(tcId, tcName, content, restricted, displayArgs));
        }
        return results;
    }

    /** 解析工具参数：不合法 JSON 按空对象处理（让工具自己报参数缺失，语义更清晰） */
    private JsonNode parseArgs(String argsStr) {
        try {
            return objectMapper.readTree(argsStr);
        } catch (Exception e) {
            return objectMapper.createObjectNode();
        }
    }
}