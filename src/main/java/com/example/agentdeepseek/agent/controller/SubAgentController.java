package com.example.agentdeepseek.agent.controller;

import com.example.agentdeepseek.common.response.ApiResponse;
import com.example.agentdeepseek.agent.model.vo.SubAgentMessagesVO;
import com.example.agentdeepseek.agent.model.vo.SubAgentVO;
import com.example.agentdeepseek.agent.service.SubAgentQueryService;
import com.example.agentdeepseek.agent.service.subagent.SubAgentStreamHub;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestAttribute;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;
import reactor.core.publisher.Flux;

import java.util.ArrayList;
import java.util.List;

/**
 * 子Agent执行记录查询（只读）。
 *
 * <p><b>为什么是「读库」而不是「收事件」</b>：后端 {@code AgentEventBus} 只发
 * {@code ask_user} / {@code tool_call_start} / {@code task_error}，
 * {@code AgentInvokeServiceImpl} 另发 {@code delegate_progress}（跨智能体委托），
 * 而 {@code AgentForkManager}（fork 子Agent）<b>从不发任何 SSE 事件</b> ——
 * 它的产出是以纯文本写进主Agent思考流的。所以原先前端解析器里那条
 * {@code agent_event} 分支永远是死代码（旧版 {@code AgentPanel.vue} 因此一直空着）。</p>
 *
 * <p>本接口直接读 {@code sub_agent_log}：fork 时 INSERT（status=running），
 * 执行结束 UPDATE（completed/failed/timeout + 摘要 + 文件变更）。
 * 前端在「流式期间轮询 + 会话切回时拉一次」即可同时覆盖实时与历史回放，且不虚构任何数据。</p>
 *
 * <p>2026-12-08 架构规整：查询与 VO 组装已下沉到 {@link SubAgentQueryService}，
 * 控制器不再直接依赖 Mapper（原实现违反「controller → service → mapper」的依赖方向）。</p>
 */
@Slf4j
@RestController
@RequestMapping("/api/sub-agents")
@Tag(name = "子Agent", description = "子Agent执行记录查询（只读）")
public class SubAgentController {

    private final SubAgentQueryService subAgentQueryService;
    private final SubAgentStreamHub streamHub;

    public SubAgentController(SubAgentQueryService subAgentQueryService, SubAgentStreamHub streamHub) {
        this.subAgentQueryService = subAgentQueryService;
        this.streamHub = streamHub;
    }

    /**
     * 查询某个会话下创建过的全部子Agent（按创建时间升序）。
     *
     * @param conversationId 主Agent会话 ID（必填）
     * @param turnId         可选：只返回某一轮（用户消息 turnId）创建的子Agent
     */
    @GetMapping
    @Operation(summary = "查询会话的子Agent列表", description = "读 sub_agent_log，按创建时间升序返回；running 记录即为后台仍在执行的子Agent")
    public ApiResponse<List<SubAgentVO>> list(
            @RequestParam(required = false) Long conversationId,
            @RequestParam(required = false) String turnId,
            @RequestAttribute("userId") Long userId) {

        if (conversationId == null || conversationId <= 0) {
            return ApiResponse.success(new ArrayList<>());
        }
        return ApiResponse.success(subAgentQueryService.listByConversation(conversationId, turnId, userId));
    }

    /**
     * 子Agent详情（元信息）。
     */
    @GetMapping("/{agentId}/detail")
    @Operation(summary = "子Agent详情", description = "按 agentId 查询元信息（运行中读内存，结束后读库）；不存在或无权返回 404")
    public ApiResponse<SubAgentVO> detail(@PathVariable String agentId,
                                          @RequestAttribute("userId") Long userId) {
        SubAgentVO vo = subAgentQueryService.detail(agentId, userId);
        if (vo == null) {
            return ApiResponse.error(404, "子Agent不存在或无权访问：" + agentId);
        }
        return ApiResponse.success(vo);
    }

    /**
     * 子Agent消息列表（详情页渲染用）。
     */
    @GetMapping("/{agentId}/messages")
    @Operation(summary = "子Agent消息列表", description = "运行中读内存快照，结束后读库；过滤 system，单次最多 200 条（尾部优先）")
    public ApiResponse<SubAgentMessagesVO> messages(@PathVariable String agentId,
                                                    @RequestAttribute("userId") Long userId) {
        SubAgentMessagesVO vo = subAgentQueryService.messages(agentId, userId);
        if (vo == null) {
            return ApiResponse.error(404, "子Agent不存在或无权访问：" + agentId);
        }
        return ApiResponse.success(vo);
    }

    /**
     * 子Agent实时消息流（2026-12-08，P3）。
     *
     * <p>运行中推送正文/思考增量（SSE data 为 JSON：{channel, text}）；
     * Agent 结束后流自动完成，前端改读 /messages 拿最终结果。
     * 晚订阅者会先收到最近 200 条（replay 缓冲），再收实时增量。</p>
     */
    @GetMapping(value = "/{agentId}/stream", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    @Operation(summary = "子Agent实时消息流", description = "SSE：运行中推送正文/思考增量；结束后自动完成（前端改读 /messages）")
    public Flux<org.springframework.http.codec.ServerSentEvent<String>> stream(
            @PathVariable String agentId,
            @RequestAttribute("userId") Long userId) {
        if (!subAgentQueryService.canAccess(agentId, userId)) {
            return Flux.error(new ResponseStatusException(HttpStatus.NOT_FOUND, "子Agent不存在或无权访问"));
        }
        return streamHub.stream(agentId).asFlux()
                .map(payload -> org.springframework.http.codec.ServerSentEvent.<String>builder()
                        .data(payload)
                        .build());
    }
}
