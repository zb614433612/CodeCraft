package com.example.agentdeepseek.filter;

/**
 * Token 校验端口（依赖倒置，批次 19）。
 *
 * <p>鉴权过滤器属于平台基础层（{@code filter} 不依赖业务域），而 Token 存储与用户信息
 * 归 ops 域；因此由 filter 定义端口接口、ops 域的 {@code UserServiceImpl} 提供实现。
 * 这样 filter 不再直接 import ops 域的服务接口，平台层保持零业务依赖。</p>
 */
public interface TokenAuthenticator {

    /** 校验 Token 并返回用户 ID；无效/过期返回 {@code null} */
    Long validateToken(String token);

    /** 按 Token 取用户名（用户附加信息，仅用于请求属性透传） */
    String getUsernameByToken(String token);

    /** 按 Token 取角色编码（如 admin / user） */
    String getRoleByToken(String token);
}
