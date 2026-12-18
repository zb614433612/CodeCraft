package com.example.agentdeepseek.ops.acp.client;

import com.example.agentdeepseek.ops.acp.protocol.AcpErrorCodes;
import com.example.agentdeepseek.ops.acp.protocol.AcpMethods;
import com.example.agentdeepseek.ops.acp.protocol.JsonRpcMessage;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import lombok.extern.slf4j.Slf4j;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;

/**
 * 方向 B 的反向请求处理者：**判定表 + 审批衔接 + 文件/终端执行**（T15 / T16，与 01 §6.3 逐字一致）。
 *
 * <p><b>判定表（唯一实现）</b>：</p>
 * <ul>
 *   <li>**工作目录内（且非受保护目录）的读** → 两档位（MANUAL / AUTO）均 {@link Decision#AUTO_APPROVED} + 留痕；</li>
 *   <li>其余（目录外读 / 受保护目录读 / 写·改·删 / 终端 / 其它权限请求）→ {@link Decision#NEED_APPROVAL}；</li>
 *   <li>写文件与 terminal **不提供**「本次任务内始终允许」；</li>
 *   <li>「本次任务内始终允许」按 **callId（任务）** 生效，任务终态即清除（{@link #clearTaskApprovals()}）。</li>
 * </ul>
 *
 * <p>**读线程铁律**：{@code accept()} 立刻返回 —— 审批是异步的（`Approver.request` 返回 future），
 * 结果在某条回调线程里写回，绝不在读线程上等待。</p>
 */
@Slf4j
public final class AcpPermissionGate implements Consumer<JsonRpcMessage> {

    public enum Decision {
        AUTO_APPROVED,
        NEED_APPROVAL
    }

    /** 人工确认请求（由 SubAgentApprovalService 薄门面提供实现） */
    public interface Approver {
        /**
         * @param kind               permission / file / terminal（前端按它决定渲染哪些按钮）
         * @param allowAlwaysInTask  是否允许出现「本次任务内始终允许」（写文件与 terminal 恒为 false）
         * @return true = 允许一次（或任务内始终允许）；false = 拒绝 / 超时
         */
        CompletableFuture<Boolean> request(String kind, String title, String detail, boolean allowAlwaysInTask);
    }

    private final AcpConnection connection;
    private final String callId;
    private final String workDir;
    private final String permissionLevel;
    private final Approver approver;
    private final AcpTerminalHandler terminalHandler = new AcpTerminalHandler();
    /** 任务内已批准过的「键」（callId 维度，任务终态清除） */
    private final Set<String> taskApprovedKeys = ConcurrentHashMap.newKeySet();

    public AcpPermissionGate(AcpConnection connection, String callId, String workDir,
                             String permissionLevel, Approver approver) {
        this.connection = connection;
        this.callId = callId;
        this.workDir = workDir;
        this.permissionLevel = permissionLevel == null ? "MANUAL" : permissionLevel;
        this.approver = approver;
    }

    // ==================== 判定表（唯一实现） ====================

    /**
     * 判定某次反向请求是「自动通过」还是「需要人工确认」。
     *
     * @param permissionLevel MANUAL / AUTO（**只影响**是否出现「本次任务内始终允许」，不改本表）
     * @param workDir         任务工作目录
     * @param method          反向请求方法名（AcpMethods 常量）
     * @param path            目标文件路径（仅 fs/* 有）
     */
    public static Decision decide(String permissionLevel, String workDir, String method, String path) {
        if (AcpMethods.FS_READ_TEXT_FILE.equals(method)
                && AcpFsHandler.isInsideWorkDir(workDir, path)
                && !AcpFsHandler.isProtectedDir(path)) {
            return Decision.AUTO_APPROVED;
        }
        return Decision.NEED_APPROVAL;
    }

    /**
     * 该反向请求是否允许「本次任务内始终允许」。
     *
     * <p>**只有 permission 类可以**；写 / 改 / 删文件、终端、以及**工作目录外或受保护目录的读**
     * 都只渲染「允许一次 / 拒绝」（01 §6.3）。</p>
     */
    public static boolean allowsAlwaysInTask(String method) {
        return AcpMethods.SESSION_REQUEST_PERMISSION.equals(method);
    }

    /** 任务内批准过的键（每个反向请求一个键，按 callId 维度缓存） */
    public static String approvalKey(String method, String path) {
        return method + "|" + (path == null ? "" : path);
    }

    public boolean isTaskApproved(String key) {
        return taskApprovedKeys.contains(key);
    }

    /** 任务终态 / 取消：清除本任务的「始终允许」（ARCH-5：绝不滑成会话级） */
    public void clearTaskApprovals() {
        taskApprovedKeys.clear();
        terminalHandler.releaseAll();
    }

    // ==================== 反向请求分发 ====================

    @Override
    public void accept(JsonRpcMessage msg) {
        try {
            String method = msg.method() == null ? "" : msg.method();
            JsonNode params = msg.params() == null ? AcpMethodsOnly.EMPTY : msg.params();
            switch (method) {
                case AcpMethods.FS_READ_TEXT_FILE -> handleRead(msg, params);
                case AcpMethods.FS_WRITE_TEXT_FILE -> handleWrite(msg, params);
                case AcpMethods.TERMINAL_CREATE -> handleTerminalCreate(msg, params);
                case AcpMethods.TERMINAL_OUTPUT -> handleTerminalSimple(msg, params, "output");
                case AcpMethods.TERMINAL_WAIT_FOR_EXIT -> handleTerminalSimple(msg, params, "wait");
                case AcpMethods.TERMINAL_KILL -> handleTerminalSimple(msg, params, "kill");
                case AcpMethods.TERMINAL_RELEASE -> handleTerminalSimple(msg, params, "release");
                case AcpMethods.SESSION_REQUEST_PERMISSION -> handlePermissionRequest(msg, params);
                default -> {
                    log.warn("[ACP] 未知反向请求方法: {}", method);
                    connection.sendError(msg, AcpErrorCodes.METHOD_NOT_FOUND, "Method not found: " + method);
                }
            }
        } catch (Exception e) {
            log.warn("[ACP] 处理反向请求异常: {}", e.getMessage());
            connection.sendError(msg, AcpErrorCodes.INTERNAL_ERROR, "内部错误: " + e.getMessage());
        }
    }

    /** 常量占位（空参数树） */
    private static final class AcpMethodsOnly {
        static final JsonNode EMPTY = com.example.agentdeepseek.ops.acp.protocol.AcpCodec
                .mapper().createObjectNode();
    }

    // ---------- fs ----------

    private void handleRead(JsonRpcMessage msg, JsonNode params) {
        String path = params.path("path").asText("");
        Decision decision = decide(permissionLevel, workDir, AcpMethods.FS_READ_TEXT_FILE, path);
        if (decision == Decision.AUTO_APPROVED) {
            log.info("[ACP] 自动通过（工作目录内只读）: callId={}, path={}", callId, path);
            doRead(msg, path);
            return;
        }
        askThen(msg, "file", "读取工作目录外的文件", "文件：" + path,
                AcpMethods.FS_READ_TEXT_FILE, path, () -> doRead(msg, path));
    }

    private void handleWrite(JsonRpcMessage msg, JsonNode params) {
        String path = params.path("path").asText("");
        String content = params.path("content").asText("");
        // 写文件一律人工确认，且**不提供**「本次任务内始终允许」
        askThen(msg, "terminal".equals("file") ? "file" : "file", "写入文件", "文件：" + path,
                AcpMethods.FS_WRITE_TEXT_FILE, path, () -> {
                    try {
                        AcpFsHandler.write(workDir, path, content);
                        ObjectNode result = com.example.agentdeepseek.ops.acp.protocol.AcpCodec
                                .mapper().createObjectNode();
                        connection.sendResult(msg, result);
                        log.info("[ACP] 用户允许，已写入: callId={}, {}", callId,
                                AcpFsHandler.auditLine("write", path, content.getBytes().length));
                    } catch (Exception e) {
                        connection.sendError(msg, AcpErrorCodes.INTERNAL_ERROR, "写入失败: " + e.getMessage());
                    }
                });
    }

    private void doRead(JsonRpcMessage msg, String path) {
        try {
            String content = AcpFsHandler.read(workDir, path);
            ObjectNode result = com.example.agentdeepseek.ops.acp.protocol.AcpCodec
                    .mapper().createObjectNode();
            result.put("content", content);
            connection.sendResult(msg, result);
        } catch (Exception e) {
            connection.sendError(msg, AcpErrorCodes.INTERNAL_ERROR, "读取失败: " + e.getMessage());
        }
    }

    // ---------- terminal ----------

    private void handleTerminalCreate(JsonRpcMessage msg, JsonNode params) {
        List<String> command = new ArrayList<>();
        JsonNode arr = params.path("command");
        if (arr.isArray()) {
            arr.forEach(n -> command.add(n.asText("")));
        }
        String cwd = params.path("cwd").asText(workDir);
        String detail = "命令行：" + String.join(" ", command) + "\n工作目录：" + cwd;
        // terminal 每次人工确认，且不提供「本次任务内始终允许」
        askThen(msg, "terminal", "执行终端命令", detail, AcpMethods.TERMINAL_CREATE, "cmd", () -> {
            try {
                String terminalId = terminalHandler.create(cwd.isBlank() ? workDir : cwd, command);
                ObjectNode result = com.example.agentdeepseek.ops.acp.protocol.AcpCodec
                        .mapper().createObjectNode();
                result.put("terminalId", terminalId);
                connection.sendResult(msg, result);
            } catch (Exception e) {
                connection.sendError(msg, AcpErrorCodes.INTERNAL_ERROR, "启动终端失败: " + e.getMessage());
            }
        });
    }

    private void handleTerminalSimple(JsonRpcMessage msg, JsonNode params, String op) {
        String terminalId = params.path("terminalId").asText("");
        String detail = "终端 " + terminalId + " · 操作 " + op;
        askThen(msg, "terminal", "终端操作", detail, AcpMethods.TERMINAL_CREATE, terminalId, () -> {
            ObjectNode result = com.example.agentdeepseek.ops.acp.protocol.AcpCodec
                    .mapper().createObjectNode();
            switch (op) {
                case "output" -> result.put("output", terminalHandler.output(terminalId));
                case "wait" -> {
                    Integer code = terminalHandler.waitForExit(terminalId, params.path("timeoutSec").asInt(30));
                    if (code == null) {
                        result.putNull("exitCode");
                    } else {
                        result.put("exitCode", code);
                    }
                }
                case "kill" -> terminalHandler.kill(terminalId);
                default -> terminalHandler.release(terminalId);
            }
            connection.sendResult(msg, result);
        });
    }

    // ---------- session/request_permission（外部 agent 自带的权限请求） ----------

    private void handlePermissionRequest(JsonRpcMessage msg, JsonNode params) {
        String title = params.path("tool").path("title").asText("权限请求");
        JsonNode options = params.path("options");
        String optionId = null;
        if (options.isArray() && options.size() > 0) {
            optionId = options.get(0).path("optionId").asText(null);
        }
        String detail = "外部 Agent 请求权限：" + title;
        final String selectedApproved = optionId;
        askThen(msg, "permission", "权限请求", detail, AcpMethods.SESSION_REQUEST_PERMISSION, title, () -> {
            ObjectNode result = com.example.agentdeepseek.ops.acp.protocol.AcpCodec
                    .mapper().createObjectNode();
            ObjectNode outcome = com.example.agentdeepseek.ops.acp.protocol.AcpCodec
                    .mapper().createObjectNode();
            outcome.put("outcome", "selected");
            outcome.put("optionId", selectedApproved == null ? "allow_once" : selectedApproved);
            result.set("outcome", outcome);
            connection.sendResult(msg, result);
        });
    }

    // ==================== 审批 → 执行 ====================

    /**
     * 需要确认时：先看任务内是否已批准过 → 否则异步请求人工确认 → 批准则执行 {@code action}。
     * 被拒 / 超时：回可读文本「用户拒绝」（ARCH-6，不给裸码）。
     */
    private void askThen(JsonRpcMessage msg, String kind, String title, String detail,
                         String method, String path, Runnable action) {
        boolean allowAlways = allowsAlwaysInTask(method) && !"file".equals(kind) && !"terminal".equals(kind);
        String key = approvalKey(method, path);
        if (allowAlways && isTaskApproved(key)) {
            action.run();
            return;
        }
        CompletableFuture<Boolean> decision;
        try {
            decision = approver.request(kind, title, detail, allowAlways);
        } catch (Exception e) {
            decision = CompletableFuture.completedFuture(Boolean.FALSE);
        }
        decision.whenComplete((approved, err) -> {
            if (Boolean.TRUE.equals(approved)) {
                if (allowAlways) {
                    taskApprovedKeys.add(key);
                }
                action.run();
            } else {
                connection.sendError(msg, AcpErrorCodes.PERMISSION_DENIED, AcpErrorCodes.TEXT_USER_REJECTED);
            }
        });
    }

    /** 供测试 / 诊断：当前任务内已批准键（只读快照） */
    public Set<String> approvedKeys() {
        return Set.copyOf(taskApprovedKeys);
    }

    private static ArrayNode unusedArray() {
        return com.example.agentdeepseek.ops.acp.protocol.AcpCodec.mapper().createArrayNode();
    }
}
