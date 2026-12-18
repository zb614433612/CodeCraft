package com.example.agentdeepseek.ops.controller;

import com.example.agentdeepseek.common.response.ApiResponse;
import com.example.agentdeepseek.ops.acp.client.AcpClientManager;
import com.example.agentdeepseek.ops.acp.model.dto.AcpAgentDtos;
import com.example.agentdeepseek.ops.acp.model.entity.AcpAgentConfig;
import com.example.agentdeepseek.ops.acp.service.AcpAgentConfigService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import lombok.extern.slf4j.Slf4j;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Map;

/**
 * ACP 管理页（PG-1B / PG-2，方向 B）控制器：外部 ACP Agent 配置、连接控制、试连接、可委托列表。
 *
 * <p>全部端点**要求管理员**（读 {@code request.getAttribute("userRole")}，与一期
 * {@code AcpConfigController} 同口径）。</p>
 */
@Slf4j
@RestController
@RequestMapping("/api/acp/agents")
@Tag(name = "ACP 管理 · 方向 B", description = "外部 ACP Agent 配置 / 连接控制 / 试连接 / 可委托列表")
public class AcpAgentController {

    private static final String TEXT_FORBIDDEN = "权限不足，需要管理员权限";

    private final AcpAgentConfigService configService;
    private final AcpClientManager clientManager;

    public AcpAgentController(AcpAgentConfigService configService, AcpClientManager clientManager) {
        this.configService = configService;
        this.clientManager = clientManager;
    }

    // ==================== B-1 / B-2 ====================

    @GetMapping
    @Operation(summary = "B-1 外部 ACP Agent 列表（含六态 / 是否正忙；env 永不回显）")
    public ApiResponse<List<AcpAgentDtos.AgentVO>> list(HttpServletRequest request) {
        if (!isAdmin(request)) {
            return ApiResponse.error(403, TEXT_FORBIDDEN);
        }
        return ApiResponse.success(configService.listAll());
    }

    @GetMapping("/{id}")
    @Operation(summary = "B-2 详情（回填 argsLines + envKeys，无 env value）")
    public ApiResponse<AcpAgentDtos.AgentVO> detail(@PathVariable Long id, HttpServletRequest request) {
        if (!isAdmin(request)) {
            return ApiResponse.error(403, TEXT_FORBIDDEN);
        }
        try {
            return ApiResponse.success(configService.getDetail(id));
        } catch (IllegalArgumentException e) {
            return ApiResponse.error(404, e.getMessage());
        }
    }

    @GetMapping("/delegatable")
    @Operation(summary = "B-9 可委托列表（state / busy / reason / selectable）")
    public ApiResponse<List<AcpAgentDtos.DelegatableVO>> delegatable(HttpServletRequest request) {
        if (!isAdmin(request)) {
            return ApiResponse.error(403, TEXT_FORBIDDEN);
        }
        return ApiResponse.success(configService.listDelegatable());
    }

    // ==================== B-3 / B-4 / B-5 ====================

    @PostMapping
    @Operation(summary = "B-3 新建（需 riskAcknowledged=true；重名 409）")
    public ApiResponse<AcpAgentDtos.AgentVO> create(@RequestBody AcpAgentDtos.SaveRequest body,
                                                   HttpServletRequest request) {
        if (!isAdmin(request)) {
            return ApiResponse.error(403, TEXT_FORBIDDEN);
        }
        try {
            return ApiResponse.success(configService.create(body), "创建成功");
        } catch (IllegalArgumentException e) {
            return ApiResponse.error(validationErrorCode(e), e.getMessage());
        }
    }

    @PutMapping("/{id}")
    @Operation(summary = "B-4 更新（env value 为空 = 保持原值；改命令/参数/目录后需重连）")
    public ApiResponse<AcpAgentDtos.AgentVO> update(@PathVariable Long id,
                                                    @RequestBody AcpAgentDtos.SaveRequest body,
                                                    HttpServletRequest request) {
        if (!isAdmin(request)) {
            return ApiResponse.error(403, TEXT_FORBIDDEN);
        }
        try {
            return ApiResponse.success(configService.update(id, body), "已保存");
        } catch (IllegalArgumentException e) {
            return ApiResponse.error(validationErrorCode(e), e.getMessage());
        }
    }

    @DeleteMapping("/{id}")
    @Operation(summary = "B-5 删除（先断开再删；正忙需 confirm=true）")
    public ApiResponse<Map<String, Object>> delete(@PathVariable Long id,
                                                   @RequestParam(value = "confirm", defaultValue = "false") boolean confirm,
                                                   HttpServletRequest request) {
        if (!isAdmin(request)) {
            return ApiResponse.error(403, TEXT_FORBIDDEN);
        }
        if (clientManager.busyOf(id) && !confirm) {
            return ApiResponse.error(409, "该外部智能体正在执行任务；确认删除请带 confirm=true（任务会被取消）");
        }
        try {
            clientManager.disconnect(id);
            configService.delete(id);
            return ApiResponse.success(Map.of("ok", true, "state", "DISABLED"), "已删除");
        } catch (IllegalArgumentException e) {
            return ApiResponse.error(404, e.getMessage());
        }
    }

    // ==================== B-6 启停 ====================

    @PostMapping("/{id}/enable")
    @Operation(summary = "B-6 启用")
    public ApiResponse<AcpAgentDtos.AgentVO> enable(@PathVariable Long id, HttpServletRequest request) {
        return changeEnabled(id, true, request);
    }

    @PostMapping("/{id}/disable")
    @Operation(summary = "B-6 停用（会断开连接，并从委托入口消失）")
    public ApiResponse<AcpAgentDtos.AgentVO> disable(@PathVariable Long id, HttpServletRequest request) {
        return changeEnabled(id, false, request);
    }

    private ApiResponse<AcpAgentDtos.AgentVO> changeEnabled(Long id, boolean enabled, HttpServletRequest request) {
        if (!isAdmin(request)) {
            return ApiResponse.error(403, TEXT_FORBIDDEN);
        }
        try {
            AcpAgentDtos.AgentVO vo;
            if (!enabled) {
                /*
                  BUG-05：**先置停用、再断开**。
                  反过来（先 disconnect 再 setEnabled）时，disconnect 读到的 enabled 还是 true →
                  内存态落 IDLE，页面六态徽标就停在「未连接」而不是「停用」。
                 */
                vo = configService.setEnabled(id, false);
                clientManager.disconnect(id);
            } else {
                vo = configService.setEnabled(id, true);
                if (vo.isAutoConnect()) {
                    clientManager.connect(id);
                }
            }
            return ApiResponse.success(vo, enabled ? "已启用" : "已停用");
        } catch (IllegalArgumentException e) {
            return ApiResponse.error(404, e.getMessage());
        }
    }

    // ==================== B-7 连接控制 ====================

    @PostMapping("/{id}/connect")
    @Operation(summary = "B-7 连接（停用态拒绝：400；配置不存在：404）")
    public ApiResponse<AcpAgentDtos.AgentVO> connect(@PathVariable Long id, HttpServletRequest request) {
        if (!isAdmin(request)) {
            return ApiResponse.error(403, TEXT_FORBIDDEN);
        }
        ApiResponse<AcpAgentDtos.AgentVO> rejected = rejectConnectIfDisabled(id);
        if (rejected != null) {
            return rejected;
        }
        clientManager.connect(id);
        return ApiResponse.success(safeDetail(id), "连接中");
    }

    @PostMapping("/{id}/disconnect")
    @Operation(summary = "B-7 断开")
    public ApiResponse<AcpAgentDtos.AgentVO> disconnect(@PathVariable Long id, HttpServletRequest request) {
        if (!isAdmin(request)) {
            return ApiResponse.error(403, TEXT_FORBIDDEN);
        }
        clientManager.disconnect(id);
        return ApiResponse.success(safeDetail(id), "已断开");
    }

    @PostMapping("/{id}/reconnect")
    @Operation(summary = "B-7 重新连接（停用态同样拒绝）")
    public ApiResponse<AcpAgentDtos.AgentVO> reconnect(@PathVariable Long id, HttpServletRequest request) {
        if (!isAdmin(request)) {
            return ApiResponse.error(403, TEXT_FORBIDDEN);
        }
        ApiResponse<AcpAgentDtos.AgentVO> rejected = rejectConnectIfDisabled(id);
        if (rejected != null) {
            return rejected;
        }
        clientManager.reconnect(id);
        return ApiResponse.success(safeDetail(id), "重新连接中");
    }

    /**
     * BUG-05：`connect` / `reconnect` 的前置闸门 —— 停用态直接 4xx，**不启动任何子进程**
     * （与 B-8「已连接时不能测试连接」同一套口径）。
     *
     * @return null 表示放行；否则就是应该直接返回给前端的错误响应
     */
    private ApiResponse<AcpAgentDtos.AgentVO> rejectConnectIfDisabled(Long id) {
        AcpAgentConfig cfg = configService.getEntity(id);
        if (cfg == null) {
            return ApiResponse.error(404, "外部 ACP Agent 配置不存在: " + id);
        }
        if (!Boolean.TRUE.equals(cfg.getEnabled())) {
            return ApiResponse.error(400, "该外部 ACP Agent 已停用：请先启用再连接");
        }
        return null;
    }

    // ==================== B-8 试连接 ====================

    @PostMapping("/{id}/test")
    @Operation(summary = "B-8 测试连接（真实连接尝试；不改状态 / 不写记录）")
    public ApiResponse<AcpAgentDtos.TestResultVO> test(@PathVariable Long id, HttpServletRequest request) {
        if (!isAdmin(request)) {
            return ApiResponse.error(403, TEXT_FORBIDDEN);
        }
        AcpAgentDtos.TestResultVO vo = clientManager.testConnection(id);
        if (!vo.isOk() && vo.getMessage() != null && vo.getMessage().startsWith("请先断开")) {
            return ApiResponse.error(400, vo.getMessage());
        }
        return ApiResponse.success(vo);
    }

    /**
     * 参数校验异常 → 业务码：**同名冲突归 409**（04 §8.2 B-3 约定，与 B-5「正忙需 confirm」同一套口径），
     * 其余参数校验仍为 400（BUG-04）。
     */
    static int validationErrorCode(IllegalArgumentException e) {
        String msg = e.getMessage() == null ? "" : e.getMessage();
        return msg.contains("名称已存在") ? 409 : 400;
    }

    private AcpAgentDtos.AgentVO safeDetail(Long id) {
        try {
            return configService.getDetail(id);
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    private static boolean isAdmin(HttpServletRequest request) {
        return request != null && "admin".equals(request.getAttribute("userRole"));
    }
}
