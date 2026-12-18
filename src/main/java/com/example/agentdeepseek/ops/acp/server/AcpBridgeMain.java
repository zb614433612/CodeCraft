package com.example.agentdeepseek.ops.acp.server;

import com.example.agentdeepseek.ops.acp.protocol.AcpErrorCodes;
import com.example.agentdeepseek.ops.acp.protocol.AcpProtocolVersion;

/**
 * ACP 桥进程入口（{@code java -jar <codecraft.jar> --acp-stdio [--port=8084]}）。
 *
 * <p><b>本类不启容器</b>：由 {@code AgentDeepseekApplication.main} 在 {@code SpringApplicationBuilder.run}
 * <b>之前</b>命中 {@code --acp-stdio} 后直接调用 {@link #run(String[])}，因此不会建 Spring 上下文、
 * 不建 Tomcat、不连 H2（不碰文件锁）。整个 {@code ops/acp/server} 包也不引用容器框架
 * （守卫 {@code NoSpringImportTest}）。</p>
 *
 * <p>{@link #DEFAULT_PORT} 只用于「手动裸跑」兜底；桌面端拉起时应带
 * {@code --port=<server.port>}（{@code GET /api/acp/server/config} 的 {@code launchCommand} 已带）。</p>
 */
public final class AcpBridgeMain {

    /** 手动裸跑兜底端口（与 application.yml server.port 默认一致；不作为握手入口的唯一来源） */
    public static final int DEFAULT_PORT = 8084;

    private static final String LOG = "[acp-bridge] ";

    private AcpBridgeMain() {
    }

    /** 命令行参数里是否带 {@code --acp-stdio}（只认等值写法，不做 =true 之类的变体） */
    public static boolean isBridgeInvocation(String[] args) {
        if (args == null) {
            return false;
        }
        for (String a : args) {
            if ("--acp-stdio".equals(a)) {
                return true;
            }
        }
        return false;
    }

    /** 解析 {@code --port=N}；缺省 {@link #DEFAULT_PORT} */
    public static int parsePort(String[] args) {
        if (args == null) {
            return DEFAULT_PORT;
        }
        for (String a : args) {
            if (a != null && a.startsWith("--port=")) {
                try {
                    int p = Integer.parseInt(a.substring("--port=".length()).trim());
                    if (p > 0 && p < 65536) {
                        return p;
                    }
                } catch (NumberFormatException e) {
                    System.err.println(LOG + "--port 参数非法，使用默认端口 " + DEFAULT_PORT);
                }
            }
        }
        return DEFAULT_PORT;
    }

    /**
     * 桥进程主流程。
     *
     * @return 进程退出码：0 = 正常退出；1 = 后端未运行 / 开关关闭 / 协议版本不支持
     */
    public static int run(String[] args) {
        int port = parsePort(args);
        AcpBridgeClient client = new AcpBridgeClient("http://127.0.0.1:" + port);

        AcpBridgeClient.HandshakeInfo handshake;
        try {
            handshake = client.handshake();
        } catch (Exception e) {
            // 桌面端未运行：明确报错并退出（不挂起、不静默 —— FA1 / RA-1）
            // 注：JDK 的 ConnectException 常带 null message，这里退回异常类名，别打印成「详情: null」
            String detail = e.getMessage() == null || e.getMessage().isBlank()
                    ? e.getClass().getSimpleName() : e.getMessage();
            System.err.println(LOG + AcpErrorCodes.TEXT_BRIDGE_UNAVAILABLE + " 详情: " + detail);
            return 1;
        }
        if (!handshake.enabled()) {
            System.err.println(LOG + AcpErrorCodes.TEXT_ENTRY_DISABLED);
            return 1;
        }
        if (handshake.protocolVersion() > 0 && handshake.protocolVersion() != AcpProtocolVersion.CURRENT) {
            System.err.println(LOG + "后端桥协议版本不一致（后端 " + handshake.protocolVersion()
                    + " / 桥 " + AcpProtocolVersion.CURRENT + "），请升级 CodeCraft 到同一版本");
            return 1;
        }
        client.setToken(handshake.token());

        AcpAgentEndpoint endpoint = new AcpAgentEndpoint(client, handshake);
        Runtime.getRuntime().addShutdownHook(new Thread(endpoint::shutdown, "acp-bridge-shutdown"));
        System.err.println(LOG + "ready: port=" + port
                + ", maxActiveSessions=" + handshake.maxActiveSessions()
                + ", permissionTimeoutSec=" + handshake.permissionTimeoutSec());
        endpoint.serve();
        return 0;
    }
}
