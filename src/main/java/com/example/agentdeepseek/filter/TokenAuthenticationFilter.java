package com.example.agentdeepseek.filter;

import lombok.extern.slf4j.Slf4j;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;

import jakarta.servlet.*;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.ArrayDeque;
import java.util.Arrays;
import java.util.Deque;
import java.util.List;

/**
 * Token认证过滤器
 * 验证用户token，放行登录和获取随机码接口
 */
@Component
@Order(1)
@Slf4j
public class TokenAuthenticationFilter implements Filter {

    private static final List<String> EXCLUDE_PATHS = Arrays.asList(
            "/api/user/random-code",
            "/api/user/login",
            "/swagger-ui",
            "/api-docs",
            "/v3/api-docs",
            // ⚠️ 2026-12-04 移除 "/api/skills"：该条目是 337b029（2026-05-09）为当时前端
            //    裸 fetch 漏带 token 打的补丁，不是匿名业务需求。前端 v3 已全部走带 token
            //    的统一封装，后端也无内部 HTTP 调用，技能接口恢复鉴权（含删除/导入/导出）。
            "/api/p2p/file/",  // 文件/图片获取通过 transferId 鉴权，无需 token
            "/api/avatar/file/",  // 头像图片读取免鉴权，供 <img> 标签直接引用（上传端点 /api/avatar 仍需 token）
            "/api/appearance/file/",  // 背景图读取免鉴权，供 CSS/img 引用（上传端点 /api/appearance/background 仍需 token）
            "/api/media/stream/",  // 生成视频流式播放：video 标签带不了鉴权头，凭短期票据访问（票据接口 /api/media/ticket 仍需 token）
            // 2026-12-17 新增：新手引导的两个匿名端点，**只允许加叶子路径**。
            // 切勿加 "/api/onboarding" 前缀 —— 本类按「精确命中 或 路径段前缀」匹配（见 isExcludedPath），
            // 加了前缀会把 /api/onboarding/complete（需管理员会话）一并放行。
            "/api/onboarding/status",
            "/api/onboarding/bootstrap-account"
    );


    private final TokenAuthenticator tokenAuthenticator;

    public TokenAuthenticationFilter(TokenAuthenticator tokenAuthenticator) {
        this.tokenAuthenticator = tokenAuthenticator;
    }

    @Override
    public void doFilter(ServletRequest request, ServletResponse response, FilterChain chain)
            throws IOException, ServletException {
        HttpServletRequest httpRequest = (HttpServletRequest) request;
        HttpServletResponse httpResponse = (HttpServletResponse) response;

        String requestURI = httpRequest.getRequestURI();

        // 只拦截 /api/ 路径，其他请求（静态资源、SPA路由）直接放行
        if (!requestURI.startsWith("/api/")) {
            chain.doFilter(request, response);
            return;
        }

        // 检查是否在排除路径中
        if (isExcludedPath(requestURI)) {
            chain.doFilter(request, response);
            return;
        }

        // 从请求头获取token
        String token = extractToken(httpRequest);
        if (token == null) {
            sendUnauthorizedError(httpResponse, "缺少访问令牌");
            return;
        }

        // 验证token
        Long userId = tokenAuthenticator.validateToken(token);
        if (userId == null) {
            sendUnauthorizedError(httpResponse, "访问令牌无效或已过期");
            return;
        }

        // 获取用户附加信息
        String username = tokenAuthenticator.getUsernameByToken(token);
        String role = tokenAuthenticator.getRoleByToken(token);

        // 将用户信息存储到请求属性中，供后续使用
        request.setAttribute("userId", userId);
        request.setAttribute("username", username);
        request.setAttribute("userRole", role);
        log.debug("Token验证通过: userId={}, username={}, role={}, uri={}", userId, username, role, requestURI);
        chain.doFilter(request, response);
    }

    /**
     * 白名单匹配：精确命中，或按「路径段前缀」命中。
     *
     * <p><b>为什么不用 contains</b>：子串匹配会把「路径里恰好包含白名单片段」的任意接口
     * 一起放行——2026-12 审查发现 {@code /api/skills} 白名单曾把技能管理的
     * 删除/导入/导出全部放行（子路径继承）。改为按路径段边界匹配后，
     * {@code /api/user/login} 只放行它本身，不会放行 {@code /api/user/login-logs}。</p>
     *
     * <p>路径先做规范化（去掉 {@code .} 与 {@code ..} 段），防止
     * {@code /api/user/login/../admin} 这类构造绕过白名单。</p>
     */
    static boolean isExcludedPath(String requestURI) {
        String uri = normalizePath(requestURI);
        for (String pattern : EXCLUDE_PATHS) {
            String p = normalizePath(pattern);
            if (uri.equals(p) || uri.startsWith(p + "/")) {
                return true;
            }
        }
        return false;
    }

    /** 去掉空段、{@code .} 与 {@code ..} 段（{@code ..} 回退上一段） */
    static String normalizePath(String path) {
        String[] segments = path.split("/");
        Deque<String> stack = new ArrayDeque<>();
        for (String segment : segments) {
            if (segment.isEmpty() || ".".equals(segment)) continue;
            if ("..".equals(segment)) {
                /*
                 * 无法回退的 ..（如 /../../api/user/login）不能静默丢弃：
                 * 丢弃后路径会被折叠成 /api/user/login，反而命中白名单放行。
                 * 返回原路径（仍含 ..），任何白名单条目都不会命中 —— 交给调用方判为不匹配。
                 * 2026-12-05 补：正常情况下 Tomcat 已先规范化 URI，这里是第二道防线。
                 */
                if (stack.isEmpty()) return path;
                stack.removeLast();
            } else {
                stack.addLast(segment);
            }
        }
        return "/" + String.join("/", stack);
    }

    private String extractToken(HttpServletRequest request) {
        String authHeader = request.getHeader("Authorization");
        if (authHeader != null && authHeader.startsWith("Bearer ")) {
            return authHeader.substring(7);
        }
        return null;
    }

    private void sendUnauthorizedError(HttpServletResponse response, String message) throws IOException {
        log.warn("Token验证失败: {}", message);
        response.setStatus(HttpServletResponse.SC_UNAUTHORIZED);
        response.setContentType("application/json;charset=UTF-8");
        String jsonResponse = String.format(
                "{\"code\":401,\"message\":\"%s\",\"data\":null,\"timestamp\":%d}",
                message, System.currentTimeMillis()
        );
        response.getWriter().write(jsonResponse);
    }

    @Override
    public void init(FilterConfig filterConfig) {
        log.info("TokenAuthenticationFilter初始化");
    }

    @Override
    public void destroy() {
        log.info("TokenAuthenticationFilter销毁");
    }
}