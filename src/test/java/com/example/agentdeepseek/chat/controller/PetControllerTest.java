package com.example.agentdeepseek.chat.controller;

import com.example.agentdeepseek.chat.model.dto.PetChatRequest;
import com.example.agentdeepseek.chat.model.vo.PetChatResponseVO;
import com.example.agentdeepseek.chat.model.vo.PetPendingApprovalListVO;
import com.example.agentdeepseek.chat.service.PetApprovalQueryService;
import com.example.agentdeepseek.chat.service.PetChatService;
import com.example.agentdeepseek.common.response.ApiResponse;
import jakarta.servlet.http.HttpServletRequest;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * {@code PetController} 单测（05 §10.1 第 4 个新类 / V5-08）：只验参数校验与 fail-closed，不启 Spring 上下文。
 */
class PetControllerTest {

    private PetChatService petChatService;
    private PetApprovalQueryService petApprovalQueryService;
    private PetController controller;

    @BeforeEach
    void setUp() {
        petChatService = mock(PetChatService.class);
        petApprovalQueryService = mock(PetApprovalQueryService.class);
        controller = new PetController(petChatService, petApprovalQueryService);
    }

    private HttpServletRequest req(Long userId) {
        HttpServletRequest r = mock(HttpServletRequest.class);
        when(r.getAttribute("userId")).thenReturn(userId);
        return r;
    }

    private PetChatRequest body(String text, String scene) {
        PetChatRequest b = new PetChatRequest();
        b.setText(text);
        b.setScene(scene);
        return b;
    }

    @Test
    @DisplayName("text 为空 → ApiResponse.code=400，且不调用服务")
    void emptyText400() {
        ApiResponse<PetChatResponseVO> res = controller.chat(body("   ", "chat"), req(1L));
        assertEquals(400, res.getCode());
        assertNull(res.getData());
        verify(petChatService, never()).chat(any());
    }

    @Test
    @DisplayName("text 超 200 字 → code=400")
    void tooLong400() {
        ApiResponse<PetChatResponseVO> res = controller.chat(body("字".repeat(201), "chat"), req(1L));
        assertEquals(400, res.getCode());
        verify(petChatService, never()).chat(any());
    }

    @Test
    @DisplayName("userId 为 null → 401（fail-closed）")
    void notLogin401() {
        ApiResponse<PetChatResponseVO> res = controller.chat(body("在吗", "chat"), req(null));
        assertEquals(401, res.getCode());
        verify(petChatService, never()).chat(any());
    }

    @Test
    @DisplayName("scene 非法 → 不报错，原样交给服务层（由服务层回落 chat）")
    void illegalScenePassesThrough() {
        PetChatResponseVO vo = new PetChatResponseVO();
        vo.setReply("好");
        when(petChatService.chat(any())).thenReturn(vo);

        PetChatRequest b = body("在吗", "whatever");
        ApiResponse<PetChatResponseVO> res = controller.chat(b, req(1L));

        assertEquals(200, res.getCode());
        assertNotNull(res.getData());
        assertEquals("whatever", b.getScene(), "Controller 不改 scene（回落逻辑在服务层）");
        assertEquals("好", res.getData().getReply());
    }

    @Test
    @DisplayName("body 为 null → code=400")
    void nullBody400() {
        assertEquals(400, controller.chat(null, req(1L)).getCode());
    }

    @Test
    @DisplayName("userId 为 null → 待处理列表走 fail-closed（服务层收到 null，返回空列表）")
    void pendingNullUser() {
        when(petApprovalQueryService.pending(null))
                .thenReturn(new PetPendingApprovalListVO(0, System.currentTimeMillis(), new ArrayList<>()));

        ApiResponse<PetPendingApprovalListVO> res = controller.pending(req(null));

        assertEquals(200, res.getCode());
        assertEquals(0, res.getData().getCount());
        verify(petApprovalQueryService).pending(null);
    }

    @Test
    @DisplayName("watch-scopes：userId 为 null 也返回 200 + 空列表（不泄露、不报错）")
    void watchScopesNullUser() {
        when(petApprovalQueryService.watchScopes(null)).thenReturn(List.of());
        ApiResponse<List<com.example.agentdeepseek.chat.model.vo.PetWatchScopeVO>> res =
                controller.watchScopes(req(null));
        assertEquals(200, res.getCode());
        assertTrue(res.getData().isEmpty());
    }
}
