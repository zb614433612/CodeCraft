package com.example.agentdeepseek.ops.acp;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

/**
 * ACP 双向接入配置（{@code codecraft.acp.*}，基础设施常量，<b>重启生效</b>）。
 *
 * <p><b>仅后端侧使用</b>：桥进程（{@code --acp-stdio}，不启容器）不加载本类，
 * 它需要的限额 / 超时全部由 {@code POST /api/acp/bridge/handshake} 的响应下发。</p>
 *
 * <p>本类只做配置绑定：<b>不建线程池、不注册过滤器、不启监听</b>。是否对外提供 ACP 接入由
 * ACP 管理页的「对外提供」开关（{@code sys_config.acp.server.enabled}）决定，不在本类里。</p>
 */
@Data
@Component
@ConfigurationProperties(prefix = "codecraft.acp")
public class AcpProperties {

    /** 方向 A 同时活跃会话上限（RA-7 = 3） */
    private int maxActiveSessions = 3;

    /** 每会话等外部客户端回答权限请求的超时（秒） */
    private int permissionTimeoutSec = 120;

    /** 桥进程 ↔ 后端 SSE 断连判定（秒） */
    private int heartbeatTimeoutSec = 30;

    /** 方向 B（二期）：外部 agent 常驻连接上限 */
    private int maxConnections = 8;

    /** 方向 B（二期）：读线程池大小 */
    private int clientIoThreads = 8;

    /** 方向 B（二期）：写队列长度 */
    private int clientWriteQueue = 256;

    /** 方向 B（二期）：反向请求等用户审批超时（秒） */
    private int reverseRequestTimeoutSec = 120;
}
