package com.example.agentdeepseek.ops.acp.bridge;

import com.example.agentdeepseek.ops.acp.service.AcpServerConfigService;
import jakarta.servlet.Filter;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.ServletRequest;
import jakarta.servlet.ServletResponse;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.core.Ordered;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.util.List;

/**
 * 桥端点（{@code /api/acp/bridge/**}）的双重限制：① 只接受<b>回环来源</b>；② 除 {@code handshake}
 * 外必须带 {@code X-Acp-Bridge-Token}（一次性握手令牌）。
 *
 * <p>形态照 {@code McpAuthFilter}（同为 {@code ops} 域的平台入口过滤器）。本过滤器与
 * {@code AcpBridgeController} <b>常驻注册</b>（是否启用不再由配置文件决定）；是否对外提供接入
 * 由 ACP 管理页的「对外提供」开关（{@code sys_config.acp.server.enabled}）决定：开关关闭时
 * 握手不发令牌，除握手外的桥端点一律 403 / 401 —— 关闭态等同「不对外」。</p>
 */
@Slf4j
@Component
public class AcpBridgeAuthFilter implements Filter {

    /** 与桥进程（AcpBridgeClient）约定的请求头 */
    public static final String TOKEN_HEADER = "X-Acp-Bridge-Token";

    /** 唯一免令牌端点：握手（它本身就是发令牌的） */
    private static final String HANDSHAKE_SUFFIX = "/api/acp/bridge/handshake";

    private final AcpBridgeTokenStore tokenStore;
    private final AcpServerConfigService serverConfigService;

    public AcpBridgeAuthFilter(AcpBridgeTokenStore tokenStore, AcpServerConfigService serverConfigService) {
        this.tokenStore = tokenStore;
        this.serverConfigService = serverConfigService;
    }

    @Override
    public void doFilter(ServletRequest servletRequest, ServletResponse servletResponse, FilterChain chain)
            throws IOException, ServletException {
        HttpServletRequest request = (HttpServletRequest) servletRequest;
        HttpServletResponse response = (HttpServletResponse) servletResponse;

        String remote = request.getRemoteAddr();
        if (!isLoopback(remote)) {
            log.warn("[ACP] 桥端点收到非回环来源请求，已拒绝: remote={}, path={}", remote, request.getRequestURI());
            reject(response, HttpServletResponse.SC_FORBIDDEN, "Forbidden: ACP 桥端点仅允许本机访问");
            return;
        }
        String uri = request.getRequestURI();
        if (uri != null && uri.endsWith(HANDSHAKE_SUFFIX)) {
            chain.doFilter(servletRequest, servletResponse);
            return;
        }
        // 开关唯一真源 = ACP 管理页的「对外提供」（sys_config.acp.server.enabled）：
        // 关闭态下即使手里还有未过期的握手令牌（关开关前 5 分钟内发出的），除握手外一律拒绝。
        if (!serverConfigService.isEnabled()) {
            log.warn("[ACP] 「对外提供」开关未开启，拒绝桥端点请求: path={}", uri);
            reject(response, HttpServletResponse.SC_FORBIDDEN,
                    "Forbidden: ACP「对外提供」未开启（请在 ACP 管理页打开开关）");
            return;
        }
        if (!tokenStore.validate(request.getHeader(TOKEN_HEADER))) {
            log.warn("[ACP] 桥端点令牌校验失败: remote={}, path={}", remote, uri);
            reject(response, HttpServletResponse.SC_UNAUTHORIZED,
                    "Unauthorized: 缺少或无效的 X-Acp-Bridge-Token（请重新握手）");
            return;
        }
        chain.doFilter(servletRequest, servletResponse);
    }

    private static void reject(HttpServletResponse response, int status, String message) throws IOException {
        response.setStatus(status);
        response.setContentType("application/json;charset=UTF-8");
        response.getWriter().write("{\"success\":false,\"code\":" + status + ",\"message\":\"" + message + "\"}");
    }

    /** 回环判定（覆盖 IPv4 回环段与 IPv6 两种写法；判不了一律按非本机） */
    private static boolean isLoopback(String remoteAddr) {
        if (remoteAddr == null || remoteAddr.isEmpty()) {
            return false;
        }
        String addr = remoteAddr.toLowerCase();
        return "0:0:0:0:0:0:0:1".equals(addr)
                || "::1".equals(addr)
                || addr.startsWith("127.")
                || addr.startsWith("::ffff:127.");
    }

    /** 注册过滤器（仅拦桥端点路径；必须开 asyncSupported —— 流式返回用得上） */
    @Bean
    public FilterRegistrationBean<AcpBridgeAuthFilter> acpBridgeAuthFilterRegistration() {
        FilterRegistrationBean<AcpBridgeAuthFilter> registration = new FilterRegistrationBean<>(this);
        registration.setName("acpBridgeAuthFilter");
        registration.setUrlPatterns(List.of("/api/acp/bridge/*"));
        registration.setOrder(Ordered.HIGHEST_PRECEDENCE);
        registration.setAsyncSupported(true);
        return registration;
    }
}
