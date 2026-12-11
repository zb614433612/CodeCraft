package com.example.agentdeepseek.agent.controller;

import com.example.agentdeepseek.common.response.ApiResponse;
import com.example.agentdeepseek.model.vo.AgentActivitySnapshotVO;
import com.example.agentdeepseek.service.agentactivity.AgentActivityService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import lombok.extern.slf4j.Slf4j;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 智能体全局活动快照（只读）。
 * <p>
 * 前端「谁在跑」面板轮询本接口：聚合会话任务（agent_task running）与跨智能体委托
 * （agent_invoke 内存注册表），以 conversationId 去重，状态真相以 agent_task.status 为准。
 * </p>
 * <p>
 * 鉴权：userId 由 {@code TokenAuthenticationFilter} 写入 request attribute；
 * 为空时服务层返回空快照（fail-closed，绝不返回全量）。
 * </p>
 * <p>
 * ⚠️ 与 fork 子 Agent（sub_agent_log / AgentForkManager）无关，本接口不返回该模块数据。
 * </p>
 */
@Slf4j
@RestController
@RequestMapping("/api/agent-activity")
@Tag(name = "智能体活动", description = "全局智能体活动快照（只读）")
public class AgentActivityController {

    private final AgentActivityService agentActivityService;

    public AgentActivityController(AgentActivityService agentActivityService) {
        this.agentActivityService = agentActivityService;
    }

    /**
     * 全局智能体活动快照。
     *
     * @param request       请求（取 userId）
     * @param includeRecent 是否包含最近 60 秒内已终态的委托（默认 false）
     */
    @GetMapping
    @Operation(summary = "全局智能体活动快照", description = "聚合运行中会话任务与跨智能体委托，按会话去重；userId 为空返回空快照")
    public ApiResponse<AgentActivitySnapshotVO> snapshot(HttpServletRequest request,
                                                        @RequestParam(defaultValue = "false") boolean includeRecent) {
        Long userId = (Long) request.getAttribute("userId");
        return ApiResponse.success(agentActivityService.snapshot(userId, includeRecent));
    }
}
