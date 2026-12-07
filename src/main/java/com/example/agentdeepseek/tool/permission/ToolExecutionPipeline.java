package com.example.agentdeepseek.tool.permission;

import com.example.agentdeepseek.tool.PermissionContext;
import com.example.agentdeepseek.tool.Tool;
import com.fasterxml.jackson.databind.JsonNode;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.util.List;

/**
 * 三层防护执行管道 — 取代工具类内部的零散权限检查。
 *
 * <pre>
 * 阶段 0: 会话级「全部同意」→ 跳过全部检查
 * 阶段 0.5: 无副作用预检（SideEffectFreePreflight）→ 免授权直接执行（本次调用不会产生副作用）
 * 阶段 1: 三层权限检查
 *   1.1 层面一: manual + affectsData → 弹窗授权
 *   1.2 层面二: manual + isPathSensitive + 路径越界 → 弹窗授权（auto 模式放行）
 *   1.3 层面三: auto + highRisk → 弹窗授权
 * 阶段 2: 审计日志
 * 阶段 3: 执行工具
 * </pre>
 */
@Slf4j
@Component
public class ToolExecutionPipeline {

    private final ToolPermissionRegistry permissionRegistry;
    private final PathSecurityChecker pathSecurityChecker;
    private final ToolAuditLogger auditLogger;

    public ToolExecutionPipeline(ToolPermissionRegistry permissionRegistry,
                                  PathSecurityChecker pathSecurityChecker,
                                  ToolAuditLogger auditLogger) {
        this.permissionRegistry = permissionRegistry;
        this.pathSecurityChecker = pathSecurityChecker;
        this.auditLogger = auditLogger;
    }

    /**
     * 管道执行入口
     *
     * @return 执行结果字符串；若被权限拦截则返回拒绝信息
     */
    public String execute(Tool tool, String toolName, JsonNode arguments,
                          String executionMode, Long conversationId, Long userId) {

        ToolPermissionMetadata meta = permissionRegistry.getMetadata(toolName);
        String taskPermissionLevel = PermissionContext.getTaskPermissionLevel();

        // ===== 阶段 0：会话级别自动批准 =====
        // 如果用户选择了「全部同意」（会话级持续授权），跳过所有权限检查（包括高危操作）
        //
        // 定时任务档位优先于会话级批准（2026-12-08）：复用上次会话时，该会话可能早先点过
        // 「全部同意」——不能让它把 read/workspace 档的边界拆掉。
        // 档位是用户创建任务时的约定，在无人值守场景下必须由它说了算。
        if (taskPermissionLevel == null && PermissionContext.isSessionApproved(conversationId)) {
            log.debug("会话 {} 已获「全部同意」授权，跳过工具 {} 的权限检查", conversationId, toolName);
            // 直接跳到阶段 2：审计日志
            auditLogger.log(toolName, arguments, userId, executionMode);
            return tool.execute(arguments);
        }

        // ===== 阶段 0.5：无副作用预检免授权 =====
        // 工具声明"本次调用为无副作用预检"（如 desktop_control 坐标预检：仅生成校验图、不执行动作）时，
        // 免授权直接执行——避免"预检轮 + 执行轮"两次弹窗；契约见 SideEffectFreePreflight（判定与执行逻辑须同源）
        if (tool instanceof SideEffectFreePreflight preflight && preflight.isSideEffectFreePreflight(arguments)) {
            log.debug("工具 {} 本次调用判定为无副作用预检，免授权直接执行", toolName);
            auditLogger.log(toolName, arguments, userId, executionMode);
            return tool.execute(arguments);
        }

        // ===== 阶段 1.0：定时任务权限档位（2026-12-08，无人值守场景）=====
        //   read      — 拒绝一切会改数据或高危的工具（只读任务）
        //   workspace — 路径敏感工具必须有路径在工作区内，越界直接拒绝
        //               （不能发起授权请求：定时任务执行时没人可以回答，等 5 分钟超时等于白跑）
        //   full      — 建立上下文时已 setApproved，这里不做额外限制
        if ("read".equals(taskPermissionLevel) && (meta.affectsData() || meta.highRisk())) {
            return "定时任务为「只读」档位：工具 " + toolName + " 会修改数据或属高危操作，已拒绝执行。";
        }
        if ("workspace".equals(taskPermissionLevel) && meta.isPathSensitive()) {
            List<String> violations = pathSecurityChecker.detectViolations(arguments);
            if (!violations.isEmpty()) {
                return "定时任务为「工作区可写」档位：以下路径超出工作区，已拒绝：\n" + String.join("\n", violations);
            }
        }

        // ===== 阶段 1.1：层面一 — 数据影响防护（仅 manual 模式）=====
        if ("manual".equals(executionMode) && meta.affectsData()) {
            String denial = PermissionContext.requestPermission(toolName, arguments, conversationId);
            if (denial != null) return denial;
        }

        // ===== 阶段 1.2：层面二 — 路径穿透防护（仅 manual 模式）=====
        if ("manual".equals(executionMode) && meta.isPathSensitive()) {
            String pathViolation = pathSecurityChecker.checkAndRequest(
                    toolName, arguments, conversationId);
            if (pathViolation != null) return pathViolation;
        }

        // ===== 阶段 1.3：层面三 — 高危操作防护（auto 模式也需授权）=====
        if ("auto".equals(executionMode) && meta.highRisk()) {
            String denial = PermissionContext.requestHighRiskPermission(toolName, arguments, conversationId);
            if (denial != null) return denial;
        }

        // ===== 阶段 2：审计日志 =====
        auditLogger.log(toolName, arguments, userId, executionMode);

        // ===== 阶段 3：执行工具 =====
        return tool.execute(arguments);
    }
}
