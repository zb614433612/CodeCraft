package com.example.agentdeepseek.chat.controller;

import com.example.agentdeepseek.chat.model.dto.PetChatRequest;
import com.example.agentdeepseek.chat.model.vo.PetChatResponseVO;
import com.example.agentdeepseek.chat.model.vo.PetPendingApprovalListVO;
import com.example.agentdeepseek.chat.model.vo.PetWatchScopeVO;
import com.example.agentdeepseek.chat.service.PetApprovalQueryService;
import com.example.agentdeepseek.chat.service.PetChatService;
import com.example.agentdeepseek.common.response.ApiResponse;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import lombok.extern.slf4j.Slf4j;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * 桌宠专用端点（桌宠第二版）：说话 / 待处理授权全局查询 / 值守范围候选。
 *
 * <p><b>鉴权</b>：{@code /api/**} 已有全局 {@code TokenAuthenticationFilter}（Bearer），不额外加权限点。
 * {@code userId} 由过滤器写入 request attribute；为空时一律 fail-closed
 * （对话返 401，两个查询返空结果）。</p>
 *
 * <p><b>注意</b>：本组端点的 HTTP 调用方只有 Electron 主进程（{@code electron/pet-api.js}），
 * 前端渲染进程零 HTTP（走 IPC）；所以 {@code check:api} 会把这三条算进「B 类提示」，
 * 属预期，不是缺陷。</p>
 */
@Slf4j
@RestController
@RequestMapping("/api/pet")
@Tag(name = "桌宠", description = "桌宠对话 / 待处理授权查询 / 值守范围（只读）")
public class PetController {

    /** 用户输入上限（与前端输入框 maxlength=200 一致） */
    private static final int TEXT_MAX = 200;

    private final PetChatService petChatService;
    private final PetApprovalQueryService petApprovalQueryService;

    public PetController(PetChatService petChatService, PetApprovalQueryService petApprovalQueryService) {
        this.petChatService = petChatService;
        this.petApprovalQueryService = petApprovalQueryService;
    }

    /**
     * 桌宠说话 / 主动短句。降级也返 HTTP 200（业务失败在 body 的 degraded/reason 里）。
     */
    @PostMapping("/chat")
    @Operation(summary = "桌宠说话", description = "一次性短文本补全；任何失败都降级为 degraded=true（HTTP 200）")
    public ApiResponse<PetChatResponseVO> chat(@RequestBody(required = false) PetChatRequest body,
                                               HttpServletRequest request) {
        Long userId = (Long) request.getAttribute("userId");
        if (userId == null) {
            return ApiResponse.error(401, "未登录");
        }
        String text = body == null || body.getText() == null ? "" : body.getText().trim();
        if (text.isEmpty()) {
            return ApiResponse.error(400, "说点什么吧");
        }
        if (text.length() > TEXT_MAX) {
            return ApiResponse.error(400, "最多 " + TEXT_MAX + " 字");
        }
        return ApiResponse.success(petChatService.chat(body));
    }

    /**
     * 当前用户的全部待处理授权（全局，不依赖 SSE / 不依赖会话页）。
     * <p>逐条按 userId 归属过滤 → uuid 只对本人可见；userId 为空返回空列表。</p>
     */
    @GetMapping("/approvals/pending")
    @Operation(summary = "待处理授权（全局）", description = "按 userId 归属过滤，只返回本人名下会话的待授权")
    public ApiResponse<PetPendingApprovalListVO> pending(HttpServletRequest request) {
        Long userId = (Long) request.getAttribute("userId");
        return ApiResponse.success(petApprovalQueryService.pending(userId));
    }

    /**
     * 值守范围候选（运行中会话）—— 同时是 pet:watchStart.scope 的归属白名单。
     */
    @GetMapping("/watch-scopes")
    @Operation(summary = "值守范围候选", description = "当前用户运行中的会话（按最近活跃降序）")
    public ApiResponse<List<PetWatchScopeVO>> watchScopes(HttpServletRequest request) {
        Long userId = (Long) request.getAttribute("userId");
        return ApiResponse.success(petApprovalQueryService.watchScopes(userId));
    }
}
