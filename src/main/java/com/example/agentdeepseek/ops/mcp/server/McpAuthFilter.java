package com.example.agentdeepseek.ops.mcp.server;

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
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Collections;

/**
 * MCP Server 认证过滤器（可选）
 * 当配置了 codecraft.mcp.server.auth-token 时，所有访问 MCP 端点的请求
 * 必须携带 X-API-Key 请求头且值匹配，否则返回 401。
 * 未配置 token 时全部放行（本地内网场景）。
 */
@Slf4j
@Component
public class McpAuthFilter implements Filter {

    /** 认证请求头名称 */
    private static final String AUTH_HEADER = "X-API-Key";

    private final McpServerProperties props;

    public McpAuthFilter(McpServerProperties props) {
        this.props = props;
    }

    @Override
    public void doFilter(ServletRequest servletRequest, ServletResponse servletResponse, FilterChain chain)
            throws IOException, ServletException {
        HttpServletRequest request = (HttpServletRequest) servletRequest;
        HttpServletResponse response = (HttpServletResponse) servletResponse;

        // 未配置 token → 仅允许本机（回环）访问
        String expectedToken = props.getAuthToken();
        if (expectedToken == null || expectedToken.isEmpty()) {
            /*
              未配置 token 时不能「全部放行」（2026-12-06）。

              <p>默认 server.address 是 127.0.0.1，外部本来就到不了；但只要有人为了局域网
              调试把它改成 0.0.0.0（或通过代理转发进来），MCP 端点就变成「无认证 + 可暴露
              command 等写工具」的敞开入口。所以把「不配 token」的隐含前提显式化：
              仅回环来源放行，其余一律拒绝并提示去配置。</p>

              <p>本地 MCP 客户端（Claude Desktop / Cursor 等）连的都是 localhost，不受影响。</p>
             */
            if (isLoopback(request.getRemoteAddr())) {
                chain.doFilter(servletRequest, servletResponse);
                return;
            }
            log.warn("MCP 请求来自非回环地址 {} 且未配置 auth-token，已拒绝；" +
                    "如需远程访问请设置 codecraft.mcp.server.auth-token", request.getRemoteAddr());
            response.setStatus(HttpServletResponse.SC_FORBIDDEN);
            response.setContentType("application/json;charset=UTF-8");
            response.getWriter().write(
                    "{\"error\":\"Forbidden: 未配置 codecraft.mcp.server.auth-token 时，MCP 端点仅允许本机访问\"}");
            return;
        }

        // 校验 X-API-Key
        String providedToken = request.getHeader(AUTH_HEADER);
        // 恒定时间比较（MessageDigest.isEqual），避免时序侧信道逐字符猜测 token
        byte[] expectedBytes = expectedToken.getBytes(StandardCharsets.UTF_8);
        byte[] providedBytes = providedToken == null ? new byte[0] : providedToken.getBytes(StandardCharsets.UTF_8);
        if (MessageDigest.isEqual(expectedBytes, providedBytes)) {
            chain.doFilter(servletRequest, servletResponse);
            return;
        }

        // 认证失败
        log.warn("MCP 认证失败: 来自 {} 的请求未通过 X-API-Key 校验", request.getRemoteAddr());
        response.setStatus(HttpServletResponse.SC_UNAUTHORIZED);
        response.setContentType("application/json;charset=UTF-8");
        response.getWriter().write("{\"error\":\"Unauthorized: invalid or missing X-API-Key header\"}");
    }

    /**
     * 回环地址判定（未配置 token 时的访问边界）。
     *
     * <p>覆盖 IPv4 回环段（127.0.0.0/8）与 IPv6 回环的两种写法。
     * 判断不了（null / 空）一律按非本机处理 —— 宁可多拦，不可漏放。</p>
     */
    private static boolean isLoopback(String remoteAddr) {
        if (remoteAddr == null || remoteAddr.isEmpty()) return false;
        String addr = remoteAddr.toLowerCase();
        return "0:0:0:0:0:0:0:1".equals(addr)
                || "::1".equals(addr)
                || addr.startsWith("127.")
                // 双栈 socket 下，本机 IPv4 连接可能以 ::ffff:127.0.0.1 的形式出现
                || addr.startsWith("::ffff:127.");
    }

    /**
     * 注册过滤器，仅拦截 MCP 端点路径
     * ⚠️ 必须开启 asyncSupported：MCP Streamable HTTP 使用 SSE 异步流，链上过滤器不支持异步会报错
     */
    @Bean
    public FilterRegistrationBean<McpAuthFilter> mcpAuthFilterRegistration() {
        FilterRegistrationBean<McpAuthFilter> registration = new FilterRegistrationBean<>(this);
        registration.setName("mcpAuthFilter");
        registration.setUrlPatterns(Collections.singletonList(props.getPath()));
        registration.setOrder(Ordered.HIGHEST_PRECEDENCE);
        registration.setAsyncSupported(true);
        // 未启用 MCP 时不注册：端点本身就不存在，过滤器没必要参与每次 /mcp 请求
        registration.setEnabled(props.isEnabled());
        return registration;
    }
}
