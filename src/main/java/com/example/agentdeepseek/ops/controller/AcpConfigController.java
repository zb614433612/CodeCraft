package com.example.agentdeepseek.ops.controller;

import com.example.agentdeepseek.common.response.ApiResponse;
import com.example.agentdeepseek.ops.acp.model.dto.AcpServerConfigUpdateRequest;
import com.example.agentdeepseek.ops.acp.model.vo.AcpServerConfigVO;
import com.example.agentdeepseek.ops.acp.model.vo.AcpSessionRecordVO;
import com.example.agentdeepseek.ops.acp.model.vo.AcpToolVO;
import com.example.agentdeepseek.ops.acp.service.AcpServerConfigService;
import com.example.agentdeepseek.ops.acp.service.AcpSessionRecordService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import lombok.extern.slf4j.Slf4j;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Map;

/**
 * ACP 管理页（PG-1A，方向 A）控制器：对外提供配置 / 工具清单 / 会话记录。
 *
 * <p>全部端点<b>要求管理员</b>（与 {@code LLMProviderController} / {@code ProviderModelListController}
 * 同口径：读 {@code request.getAttribute("userRole")} 判 admin；前端 {@code menu.config.ts} 的
 * {@code adminOnly} 只是同一规则的前端镜像，不替代这里的服务端校验）。</p>
 */
@Slf4j
@RestController
@RequestMapping("/api/acp")
@Tag(name = "ACP 管理", description = "ACP 双向接入：方向 A（CodeCraft 作为 ACP Agent）配置与会话记录")
public class AcpConfigController {

    private static final String TEXT_FORBIDDEN = "权限不足，需要管理员权限";

    private final AcpServerConfigService serverConfigService;
    private final AcpSessionRecordService sessionRecordService;

    public AcpConfigController(AcpServerConfigService serverConfigService,
                               AcpSessionRecordService sessionRecordService) {
        this.serverConfigService = serverConfigService;
        this.sessionRecordService = sessionRecordService;
    }

    @GetMapping("/server/config")
    @Operation(summary = "A-1 读取方向 A 配置（含活跃会话数 / 上限 / 启动命令）")
    public ApiResponse<AcpServerConfigVO> getConfig(HttpServletRequest request) {
        if (!isAdmin(request)) {
            return ApiResponse.error(403, TEXT_FORBIDDEN);
        }
        AcpServerConfigVO vo = serverConfigService.getConfig();
        // 活跃会话数取库里 RUNNING 记录数：桥进程是独立 JVM，后端唯一可信的活跃态就在库
        vo.setActiveSessionCount(sessionRecordService.countActive());
        return ApiResponse.success(vo);
    }

    @PutMapping("/server/config")
    @Operation(summary = "A-2 保存方向 A 配置（开启 / 全部开放必须二次确认）")
    public ApiResponse<AcpServerConfigVO> updateConfig(@RequestBody AcpServerConfigUpdateRequest body,
                                                      HttpServletRequest request) {
        if (!isAdmin(request)) {
            return ApiResponse.error(403, TEXT_FORBIDDEN);
        }
        try {
            AcpServerConfigVO vo = serverConfigService.updateConfig(body);
            vo.setActiveSessionCount(sessionRecordService.countActive());
            return ApiResponse.success(vo, "已保存");
        } catch (IllegalArgumentException e) {
            log.warn("[ACP] 方向 A 配置校验失败: {}", e.getMessage());
            return ApiResponse.error(400, e.getMessage());
        }
    }

    @GetMapping("/tools")
    @Operation(summary = "A-3 可选工具清单（白名单多选的数据源）")
    public ApiResponse<List<AcpToolVO>> listTools(HttpServletRequest request) {
        if (!isAdmin(request)) {
            return ApiResponse.error(403, TEXT_FORBIDDEN);
        }
        return ApiResponse.success(serverConfigService.listTools());
    }

    @GetMapping("/server/sessions")
    @Operation(summary = "A-4 最近 ACP 会话记录")
    public ApiResponse<List<AcpSessionRecordVO>> listSessions(
            @RequestParam(value = "limit", defaultValue = "50") int limit,
            HttpServletRequest request) {
        if (!isAdmin(request)) {
            return ApiResponse.error(403, TEXT_FORBIDDEN);
        }
        return ApiResponse.success(sessionRecordService.listRecent(limit));
    }

    @DeleteMapping("/server/sessions")
    @Operation(summary = "A-5 清空 ACP 会话记录（不影响正在进行的会话）")
    public ApiResponse<Map<String, Object>> clearSessions(HttpServletRequest request) {
        if (!isAdmin(request)) {
            return ApiResponse.error(403, TEXT_FORBIDDEN);
        }
        int deleted = sessionRecordService.clearAll();
        return ApiResponse.success(Map.of("deleted", deleted), "已清空");
    }

    /** 与 LLMProviderController / ProviderModelListController 同口径的管理员判定 */
    private static boolean isAdmin(HttpServletRequest request) {
        return request != null && "admin".equals(request.getAttribute("userRole"));
    }
}
