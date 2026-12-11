package com.example.agentdeepseek.agent.controller;

import com.example.agentdeepseek.common.response.ApiResponse;
import com.example.agentdeepseek.model.vo.AgentInvokeVO;
import com.example.agentdeepseek.service.agentinvoke.AgentInvokeService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.extern.slf4j.Slf4j;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestAttribute;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.ArrayList;
import java.util.List;

/**
 * 跨智能体委托记录（历史回看，只读）。
 *
 * <p>与 {@code GET /api/agent-activity} 的分工：活动快照只看「谁正在跑」（内存注册表，切走会话也可见），
 * 本接口看「以前委托过什么」（落库的 agent_invoke_log，按轮次固定到消息行）。
 * 两者数据源不同，不能互相替代。</p>
 */
@Slf4j
@RestController
@RequestMapping("/api/agent-invokes")
@Tag(name = "智能体委托记录", description = "跨智能体委托历史（只读）")
public class AgentInvokeController {

    private final AgentInvokeService agentInvokeService;

    public AgentInvokeController(AgentInvokeService agentInvokeService) {
        this.agentInvokeService = agentInvokeService;
    }

    /**
     * 查询委托历史（按发起方会话，可选轮次）。
     */
    @GetMapping
    @Operation(summary = "查询委托历史", description = "按发起方 A 的会话（可选 turnId）返回；归属校验失败返回空列表")
    public ApiResponse<List<AgentInvokeVO>> list(
            @RequestParam(required = false) Long conversationId,
            @RequestParam(required = false) String turnId,
            @RequestAttribute("userId") Long userId) {

        if (conversationId == null || conversationId <= 0) {
            return ApiResponse.success(new ArrayList<>());
        }
        return ApiResponse.success(agentInvokeService.listByConversation(conversationId, turnId, userId));
    }

    /**
     * 单条委托记录（详情页元信息）。
     */
    @GetMapping("/{callId}")
    @Operation(summary = "委托记录详情", description = "不存在或无权返回 404")
    public ApiResponse<AgentInvokeVO> detail(@PathVariable String callId,
                                             @RequestAttribute("userId") Long userId) {
        AgentInvokeVO vo = agentInvokeService.getByCallId(callId, userId);
        if (vo == null) {
            return ApiResponse.error(404, "委托记录不存在或无权访问：" + callId);
        }
        return ApiResponse.success(vo);
    }
}
