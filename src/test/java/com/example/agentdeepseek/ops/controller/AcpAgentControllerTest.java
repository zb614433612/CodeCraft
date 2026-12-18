package com.example.agentdeepseek.ops.controller;

import com.example.agentdeepseek.common.response.ApiResponse;
import com.example.agentdeepseek.ops.acp.client.AcpClientManager;
import com.example.agentdeepseek.ops.acp.model.dto.AcpAgentDtos;
import com.example.agentdeepseek.ops.acp.model.entity.AcpAgentConfig;
import com.example.agentdeepseek.ops.acp.service.AcpAgentConfigService;
import jakarta.servlet.http.HttpServletRequest;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * 方向 B 控制器（{@code /api/acp/agents}，B-1~B-9）的鉴权与关键校验分支（2026-12-17 二期补测）。
 *
 * <p>盯三件事：① **非管理员一律 403**（每个端点都不漏）；② 删除正忙必须带 confirm（409）；
 * ③ 试连接冲突 → 400。业务逻辑本身在 {@code AcpAgentConfigServiceTest} 里覆盖。</p>
 */
class AcpAgentControllerTest {

    private AcpAgentConfigService configService;
    private AcpClientManager clientManager;
    private AcpAgentController controller;

    @BeforeEach
    void setUp() {
        configService = mock(AcpAgentConfigService.class);
        clientManager = mock(AcpClientManager.class);
        controller = new AcpAgentController(configService, clientManager);
    }

    private static HttpServletRequest asRole(String role) {
        HttpServletRequest req = mock(HttpServletRequest.class);
        when(req.getAttribute("userRole")).thenReturn(role);
        return req;
    }

    private static AcpAgentDtos.AgentVO vo(Long id) {
        AcpAgentDtos.AgentVO vo = new AcpAgentDtos.AgentVO();
        vo.setId(id);
        vo.setName("外部助手");
        vo.setAutoConnect(true);
        return vo;
    }

    // ==================== 鉴权：非管理员一律 403 ====================

    @Test
    @DisplayName("非管理员：B-1/B-2/B-9/B-3/B-4/B-5/B-6/B-7/B-8 全部 403，且不触达 service / manager")
    void nonAdminIsForbiddenEverywhere() {
        HttpServletRequest user = asRole("user");
        AcpAgentDtos.SaveRequest body = new AcpAgentDtos.SaveRequest();

        assertEquals(403, controller.list(user).getCode());
        assertEquals(403, controller.detail(1L, user).getCode());
        assertEquals(403, controller.delegatable(user).getCode());
        assertEquals(403, controller.create(body, user).getCode());
        assertEquals(403, controller.update(1L, body, user).getCode());
        assertEquals(403, controller.delete(1L, false, user).getCode());
        assertEquals(403, controller.enable(1L, user).getCode());
        assertEquals(403, controller.disable(1L, user).getCode());
        assertEquals(403, controller.connect(1L, user).getCode());
        assertEquals(403, controller.disconnect(1L, user).getCode());
        assertEquals(403, controller.reconnect(1L, user).getCode());
        assertEquals(403, controller.test(1L, user).getCode());

        verifyNoInteractions(configService);
        verifyNoInteractions(clientManager);
    }

    @Test
    @DisplayName("userRole 缺失（请求属性为 null）同样 403 —— 宁可多拦不可漏放")
    void missingRoleIsForbidden() {
        HttpServletRequest noRole = asRole(null);
        assertEquals(403, controller.list(noRole).getCode());
    }

    // ==================== 管理员：正常路径 ====================

    @Test
    @DisplayName("管理员：B-1 列表返回 service 的结果")
    void adminListReturnsData() {
        when(configService.listAll()).thenReturn(List.of(vo(1L)));
        ApiResponse<List<AcpAgentDtos.AgentVO>> resp = controller.list(asRole("admin"));
        assertEquals(200, resp.getCode());
        assertEquals(1, resp.getData().size());
        assertNotNull(resp.getData().get(0).getName());
    }

    @Test
    @DisplayName("管理员：B-2 配置不存在 → 404")
    void detailNotFoundIs404() {
        when(configService.getDetail(99L)).thenThrow(new IllegalArgumentException("不存在"));
        assertEquals(404, controller.detail(99L, asRole("admin")).getCode());
    }

    @Test
    @DisplayName("BUG-04：B-3 重名 → 409（04 §8.2 约定，与 B-5 同一套口径），且透传可读原因")
    void createDuplicateNameIs409() {
        AcpAgentDtos.SaveRequest body = new AcpAgentDtos.SaveRequest();
        when(configService.create(any())).thenThrow(new IllegalArgumentException("名称已存在：e2e-agent-1"));
        ApiResponse<AcpAgentDtos.AgentVO> resp = controller.create(body, asRole("admin"));
        assertEquals(409, resp.getCode());
        assertTrue(resp.getMessage().contains("名称已存在"));
    }

    @Test
    @DisplayName("B-4 重名（改名改到别人的名字）→ 409")
    void updateDuplicateNameIs409() {
        AcpAgentDtos.SaveRequest body = new AcpAgentDtos.SaveRequest();
        when(configService.update(eq(8L), any()))
                .thenThrow(new IllegalArgumentException("名称已存在：外部助手A"));
        assertEquals(409, controller.update(8L, body, asRole("admin")).getCode());
    }

    @Test
    @DisplayName("其余参数校验仍 400（工作目录/超时/风险确认等）—— 不得被 409 吃掉")
    void createValidationErrorIs400() {
        AcpAgentDtos.SaveRequest body = new AcpAgentDtos.SaveRequest();
        when(configService.create(any()))
                .thenThrow(new IllegalArgumentException("工作目录不存在或不是目录：/x"));
        ApiResponse<AcpAgentDtos.AgentVO> resp = controller.create(body, asRole("admin"));
        assertEquals(400, resp.getCode());
        assertTrue(resp.getMessage().contains("工作目录"));
    }

    @Test
    @DisplayName("validationErrorCode：只有「名称已存在」归 409")
    void validationErrorCodeMapping() {
        assertEquals(409, AcpAgentController.validationErrorCode(
                new IllegalArgumentException("名称已存在：x")));
        assertEquals(400, AcpAgentController.validationErrorCode(
                new IllegalArgumentException("连接超时需在 5~300 秒之间")));
        assertEquals(400, AcpAgentController.validationErrorCode(
                new IllegalArgumentException("保存启动命令需要一次性风险确认（riskAcknowledged=true）")));
        assertEquals(400, AcpAgentController.validationErrorCode(new IllegalArgumentException()));
    }

    // ==================== 关键校验分支 ====================

    @Test
    @DisplayName("B-5：正忙且未带 confirm → 409，且既不 disconnect 也不 delete")
    void deleteBusyWithoutConfirmIs409() {
        when(clientManager.busyOf(5L)).thenReturn(true);
        ApiResponse<Map<String, Object>> resp = controller.delete(5L, false, asRole("admin"));
        assertEquals(409, resp.getCode());
        verify(clientManager, never()).disconnect(5L);
        verify(configService, never()).delete(5L);
    }

    @Test
    @DisplayName("B-5：正忙但带 confirm=true → 先断开再删")
    void deleteBusyWithConfirmDisconnectsThenDeletes() {
        when(clientManager.busyOf(5L)).thenReturn(true);
        when(configService.delete(5L)).thenReturn(new com.example.agentdeepseek.ops.acp.model.entity.AcpAgentConfig());
        ApiResponse<Map<String, Object>> resp = controller.delete(5L, true, asRole("admin"));
        assertEquals(200, resp.getCode());
        verify(clientManager).disconnect(5L);
        verify(configService).delete(5L);
    }

    @Test
    @DisplayName("B-8：试连接冲突（已连接 / 测试中）→ 400，不返回 ok=true")
    void testConnectionConflictIs400() {
        AcpAgentDtos.TestResultVO conflict = new AcpAgentDtos.TestResultVO();
        conflict.setOk(false);
        conflict.setMessage("请先断开连接（或在任务结束后）再测试连接");
        when(clientManager.testConnection(3L)).thenReturn(conflict);
        assertEquals(400, controller.test(3L, asRole("admin")).getCode());
    }

    @Test
    @DisplayName("B-8：试连接失败（如命令不存在）→ 200 + ok=false + 失败分类（前端按 6 类枚举展示）")
    void testConnectionFailureReturns200WithKind() {
        AcpAgentDtos.TestResultVO failed = new AcpAgentDtos.TestResultVO();
        failed.setOk(false);
        failed.setFailureKind("COMMAND_NOT_FOUND");
        failed.setMessage("未找到启动命令 · 请确认已安装并填写绝对路径");
        when(clientManager.testConnection(4L)).thenReturn(failed);
        ApiResponse<AcpAgentDtos.TestResultVO> resp = controller.test(4L, asRole("admin"));
        assertEquals(200, resp.getCode());
        assertEquals("COMMAND_NOT_FOUND", resp.getData().getFailureKind());
    }

    @Test
    @DisplayName("B-6：启用且 autoConnect=true → setEnabled(true) 后触发 connect")
    void enableTriggersConnectWhenAutoConnect() {
        when(configService.setEnabled(6L, true)).thenReturn(vo(6L));
        ApiResponse<AcpAgentDtos.AgentVO> resp = controller.enable(6L, asRole("admin"));
        assertEquals(200, resp.getCode());
        verify(configService).setEnabled(6L, true);
        verify(clientManager).connect(6L);
    }

    // ==================== BUG-05：停用态连接被拒 ====================

    private static AcpAgentConfig cfg(Long id, boolean enabled) {
        AcpAgentConfig c = new AcpAgentConfig();
        c.setId(id);
        c.setEnabled(enabled);
        return c;
    }

    @Test
    @DisplayName("BUG-05：停用态 connect 被拒（400 + 可读原因），且**不启动任何连接**")
    void connectRejectedWhenDisabled() {
        when(configService.getEntity(20L)).thenReturn(cfg(20L, false));
        ApiResponse<AcpAgentDtos.AgentVO> resp = controller.connect(20L, asRole("admin"));
        assertEquals(400, resp.getCode());
        assertTrue(resp.getMessage().contains("已停用"));
        verify(clientManager, never()).connect(20L);
    }

    @Test
    @DisplayName("BUG-05：停用态 reconnect 同样被拒；启用态 connect 正常放行")
    void reconnectRejectedWhenDisabledConnectAllowedWhenEnabled() {
        when(configService.getEntity(21L)).thenReturn(cfg(21L, false));
        assertEquals(400, controller.reconnect(21L, asRole("admin")).getCode());
        verify(clientManager, never()).reconnect(21L);

        when(configService.getEntity(22L)).thenReturn(cfg(22L, true));
        when(configService.getDetail(22L)).thenReturn(vo(22L));
        assertEquals(200, controller.connect(22L, asRole("admin")).getCode());
        verify(clientManager).connect(22L);
    }

    @Test
    @DisplayName("BUG-05：connect 配置不存在 → 404（不调 manager）")
    void connectNotFoundIs404() {
        when(configService.getEntity(99L)).thenReturn(null);
        assertEquals(404, controller.connect(99L, asRole("admin")).getCode());
        verify(clientManager, never()).connect(99L);
    }

    @Test
    @DisplayName("BUG-05：停用顺序是「先置停用再断开」——反过来内存态会停在 IDLE")
    void disableSetsEnabledBeforeDisconnect() {
        AcpAgentDtos.AgentVO disabledVo = vo(23L);
        disabledVo.setEnabled(false);
        when(configService.setEnabled(23L, false)).thenReturn(disabledVo);
        assertEquals(200, controller.disable(23L, asRole("admin")).getCode());
        org.mockito.InOrder order = inOrder(configService, clientManager);
        order.verify(configService).setEnabled(23L, false);
        order.verify(clientManager).disconnect(23L);
    }

    @Test
    @DisplayName("B-6：停用 → 置停用 + 断开（两个动作都要发生）")
    void disableDisconnectsFirst() {
        AcpAgentDtos.AgentVO disabled = vo(7L);
        disabled.setEnabled(false);
        when(configService.setEnabled(7L, false)).thenReturn(disabled);
        assertEquals(200, controller.disable(7L, asRole("admin")).getCode());
        verify(clientManager).disconnect(7L);
        verify(configService).setEnabled(eq(7L), eq(false));
    }
}
