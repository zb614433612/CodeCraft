package com.example.agentdeepseek.ops.acp.bridge;

import com.example.agentdeepseek.ops.acp.service.AcpServerConfigService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * 桥端点过滤器护栏（2026-12-18：「对外提供」开关改为唯一闸门，不再有配置文件开关）。
 *
 * <p>盯三件事：① 页面开关关闭时，除握手外的桥端点即使令牌有效也 403；② 握手仍放行到 controller
 * （由它返回 enabled=false，桥进程据此可读退出）；③ 非回环来源一律 403。</p>
 */
class AcpBridgeAuthFilterTest {

    private AcpBridgeTokenStore tokenStore;
    private AcpServerConfigService serverConfigService;
    private AcpBridgeAuthFilter filter;

    @BeforeEach
    void setUp() {
        tokenStore = new AcpBridgeTokenStore();
        serverConfigService = mock(AcpServerConfigService.class);
        filter = new AcpBridgeAuthFilter(tokenStore, serverConfigService);
    }

    private static MockHttpServletRequest req(String uri, String remote) {
        MockHttpServletRequest r = new MockHttpServletRequest("POST", uri);
        r.setRemoteAddr(remote);
        return r;
    }

    @Test
    @DisplayName("页面开关关闭：除握手外一律 403（令牌有效也拒），链路不往下走")
    void switchOffBlocksEverythingButHandshake() throws Exception {
        when(serverConfigService.isEnabled()).thenReturn(false);
        String token = tokenStore.issue();

        MockHttpServletRequest request = req("/api/acp/bridge/session", "127.0.0.1");
        request.addHeader(AcpBridgeAuthFilter.TOKEN_HEADER, token);
        MockHttpServletResponse response = new MockHttpServletResponse();
        AtomicBoolean called = new AtomicBoolean(false);

        filter.doFilter(request, response, (rq, rs) -> called.set(true));

        assertEquals(403, response.getStatus());
        assertFalse(called.get(), "开关关闭时不得进入后续处理");
        assertTrue(response.getContentAsString().contains("未开启"));
    }

    @Test
    @DisplayName("页面开关关闭：握手仍放行（由 controller 返回 enabled=false，桥进程据此可读退出）")
    void switchOffLetsHandshakeThrough() throws Exception {
        when(serverConfigService.isEnabled()).thenReturn(false);

        MockHttpServletRequest request = req("/api/acp/bridge/handshake", "127.0.0.1");
        MockHttpServletResponse response = new MockHttpServletResponse();
        AtomicBoolean called = new AtomicBoolean(false);

        filter.doFilter(request, response, (rq, rs) -> called.set(true));

        assertTrue(called.get());
        assertEquals(200, response.getStatus());
    }

    @Test
    @DisplayName("页面开关开启：无令牌 → 401；带有效令牌 → 放行")
    void switchOnStillRequiresToken() throws Exception {
        when(serverConfigService.isEnabled()).thenReturn(true);

        MockHttpServletRequest noToken = req("/api/acp/bridge/session", "127.0.0.1");
        MockHttpServletResponse resp1 = new MockHttpServletResponse();
        AtomicBoolean called1 = new AtomicBoolean(false);
        filter.doFilter(noToken, resp1, (rq, rs) -> called1.set(true));
        assertEquals(401, resp1.getStatus());
        assertFalse(called1.get());

        String token = tokenStore.issue();
        MockHttpServletRequest withToken = req("/api/acp/bridge/session", "127.0.0.1");
        withToken.addHeader(AcpBridgeAuthFilter.TOKEN_HEADER, token);
        MockHttpServletResponse resp2 = new MockHttpServletResponse();
        AtomicBoolean called2 = new AtomicBoolean(false);
        filter.doFilter(withToken, resp2, (rq, rs) -> called2.set(true));
        assertTrue(called2.get(), "开关开启 + 令牌有效应放行");
        assertEquals(200, resp2.getStatus());
    }

    @Test
    @DisplayName("非回环来源：即使开关开启、令牌有效也 403")
    void nonLoopbackRejected() throws Exception {
        when(serverConfigService.isEnabled()).thenReturn(true);
        String token = tokenStore.issue();

        MockHttpServletRequest request = req("/api/acp/bridge/session", "192.168.1.20");
        request.addHeader(AcpBridgeAuthFilter.TOKEN_HEADER, token);
        MockHttpServletResponse response = new MockHttpServletResponse();
        AtomicBoolean called = new AtomicBoolean(false);

        filter.doFilter(request, response, (rq, rs) -> called.set(true));

        assertEquals(403, response.getStatus());
        assertFalse(called.get());
    }
}
