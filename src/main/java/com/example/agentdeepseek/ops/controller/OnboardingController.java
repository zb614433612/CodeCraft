package com.example.agentdeepseek.ops.controller;

import com.example.agentdeepseek.common.response.ApiResponse;
import com.example.agentdeepseek.ops.model.vo.BootstrapAccountVO;
import com.example.agentdeepseek.ops.model.vo.OnboardingStatusVO;
import com.example.agentdeepseek.ops.service.OnboardingService;
import com.example.agentdeepseek.ops.support.BizException;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

/**
 * 新手引导接口（引导状态 + 初始管理员账号）—— **只有两个端点**。
 *
 * <p>{@code POST /api/onboarding/complete} 已<b>删除</b>（返工轮 v5）：引导完成态落<b>本机安装标记</b>
 * （Electron {@code onboarding-pending} 存在性 / 浏览器 {@code cc-onboarding-seen}），后端不再保存引导状态。</p>
 *
 * <p><b>鉴权约定</b>（白名单只加两条叶子路径，禁止加 {@code /api/onboarding} 前缀 ——
 * 前缀规则会把已下线的 {@code /api/onboarding/complete} 一起放行）：</p>
 * <ul>
 *   <li>{@code GET /api/onboarding/status} —— 匿名，**纯读**（不再写 {@code sys_config}；ST-4 一次性推断已废）。</li>
 *   <li>{@code POST /api/onboarding/bootstrap-account} —— 匿名，{@code multipart/form-data}。
 *       {@code password} 为<b>明文入参</b>（后端 MD5 存库，沿用 {@code UserServiceImpl.createUser}
 *       既有口径），仅用于本机引导窗口期；日志只记 username 与是否带头像，<b>不记 password</b>。</li>
 * </ul>
 *
 * <p><b>错误码</b>：业务拒绝统一返回 {@code ApiResponse.error(code, message)}（HTTP 200）——
 * {@code 40901} 本机已存在管理员 / {@code 40902} 用户名已被占用 / {@code 40001} 用户名或密码不符合规则 /
 * {@code 40002} 头像文件不合规。</p>
 */
@Slf4j
@RestController
@RequestMapping("/api/onboarding")
@Tag(name = "新手引导", description = "引导状态、初始管理员账号")
public class OnboardingController {

    private final OnboardingService onboardingService;

    public OnboardingController(OnboardingService onboardingService) {
        this.onboardingService = onboardingService;
    }

    /**
     * 聚合引导状态（匿名）。
     *
     * <p>白名单命中的请求<b>不带</b> {@code userId/userRole} request attribute
     * （过滤器提前放行），因此这里必须自己从 {@code Authorization} 头取 token。</p>
     */
    @GetMapping("/status")
    @Operation(summary = "引导聚合状态", description = "只返 6 字段：accountReady / modelReady / adminSession / loggedIn / accountUnavailableReason / sessionSteps；匿名可调，纯读不写库")
    public ApiResponse<OnboardingStatusVO> status(HttpServletRequest request) {
        return ApiResponse.success(onboardingService.getStatus(extractBearer(request)));
    }

    /**
     * 引导期建号（匿名，multipart）。
     */
    @PostMapping(value = "/bootstrap-account", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    @Operation(summary = "引导期建号", description = "创建本机第一个管理员账号（匿名、仅本机引导窗口期可用）；响应不含 token 与 password")
    public ApiResponse<BootstrapAccountVO> bootstrapAccount(
            @RequestParam("username") String username,
            @RequestParam("password") String password,
            @RequestParam(value = "avatar", required = false) MultipartFile avatar) {
        // 只记 username + 是否带头像，不记 password
        log.info("[onboarding] bootstrap-account 请求: username={}, hasAvatar={}",
                username, avatar != null && !avatar.isEmpty());
        return ApiResponse.success(onboardingService.bootstrapAccount(username, password, avatar));
    }

    /**
     * 业务码异常 → {@code ApiResponse.error(code, msg)}。
     *
     * <p>只作用于本控制器（先例 {@code FileAssetController}），不动全局异常处理器
     * （{@code GlobalExceptionHandler} 只管上传超限，动它会改全站 500 文案）。</p>
     */
    @ExceptionHandler(BizException.class)
    public ApiResponse<Void> handleBizException(BizException e) {
        log.warn("[onboarding] 业务拒绝: code={}, message={}", e.getCode(), e.getMessage());
        return ApiResponse.error(e.getCode(), e.getMessage());
    }

    /** 从 {@code Authorization: Bearer <token>} 取 token；没有则返回 null */
    private static String extractBearer(HttpServletRequest request) {
        String header = request.getHeader("Authorization");
        if (header == null || !header.startsWith("Bearer ")) {
            return null;
        }
        String token = header.substring(7).trim();
        return token.isEmpty() ? null : token;
    }
}
