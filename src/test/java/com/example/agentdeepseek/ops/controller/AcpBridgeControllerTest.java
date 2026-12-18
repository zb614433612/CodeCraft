package com.example.agentdeepseek.ops.controller;

import com.example.agentdeepseek.chat.service.DeepSeekService;
import com.example.agentdeepseek.chat.service.PendingQuestionService;
import com.example.agentdeepseek.chat.service.PendingQuestionStore;
import com.example.agentdeepseek.common.response.ApiResponse;
import com.example.agentdeepseek.conversation.model.entity.Conversation;
import com.example.agentdeepseek.conversation.service.ConversationService;
import com.example.agentdeepseek.ops.model.entity.User;
import com.example.agentdeepseek.ops.acp.AcpProperties;
import com.example.agentdeepseek.ops.acp.bridge.AcpBridgeTokenStore;
import com.example.agentdeepseek.ops.acp.model.dto.AcpBridgeDtos;
import com.example.agentdeepseek.ops.acp.protocol.AcpMethods;
import com.example.agentdeepseek.ops.acp.protocol.JsonRpcMessage;
import com.example.agentdeepseek.ops.acp.server.AcpServerEventTranslator;
import com.example.agentdeepseek.ops.acp.service.AcpServerConfigService;
import com.example.agentdeepseek.ops.acp.service.AcpSessionRecordService;
import com.example.agentdeepseek.ops.acp.support.AcpPermissionLevels;
import com.example.agentdeepseek.ops.mapper.UserMapper;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.TextNode;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * 方向 A 桥端点（{@code /api/acp/bridge/**}）的护栏 —— 第 2 轮补齐（R-1 / D-01 / A-02）。
 *
 * <p>重点盯三条「写错了不会崩、只会静默放水」的语义：</p>
 * <ol>
 *   <li><b>R-1 / D-01</b>：{@code readonly} 档必须映射成既有的 {@code "read"} 字面量（并且与
 *       {@code ToolExecutionPipeline} 阶段 1.0 的判定逐字一致）；未知档位**抛异常**而不是悄悄降级；</li>
 *   <li><b>A-02</b>：ACP 侧不存在「会话级放行」—— C-3 传 {@code approve_all} 必须 400；</li>
 *   <li><b>A-02</b>：{@code session/request_permission} 的 options **恰为 2 项**（allow_once / reject_once）。</li>
 * </ol>
 */
class AcpBridgeControllerTest {

    private AcpProperties properties;
    private AcpBridgeTokenStore tokenStore;
    private AcpServerConfigService serverConfigService;
    private AcpSessionRecordService recordService;
    private ConversationService conversationService;
    private DeepSeekService deepSeekService;
    private PendingQuestionService pendingQuestionService;
    private PendingQuestionStore pendingQuestionStore;
    private UserMapper userMapper;
    private AcpBridgeController controller;

    @BeforeEach
    void setUp() {
        properties = new AcpProperties();
        properties.setBridgeEnabled(true);
        properties.setMaxActiveSessions(3);
        tokenStore = new AcpBridgeTokenStore();
        serverConfigService = mock(AcpServerConfigService.class);
        recordService = mock(AcpSessionRecordService.class);
        conversationService = mock(ConversationService.class);
        deepSeekService = mock(DeepSeekService.class);
        pendingQuestionService = mock(PendingQuestionService.class);
        pendingQuestionStore = new PendingQuestionStore();
        userMapper = mock(UserMapper.class);
        controller = new AcpBridgeController(properties, tokenStore, serverConfigService, recordService,
                conversationService, deepSeekService, pendingQuestionService, pendingQuestionStore, userMapper);
    }

    // ==================== R-1 / D-01：权限档位映射 ====================

    @Test
    @DisplayName("R-1：readonly → 既有的 \"read\" 字面量；manual → null；未知档位抛异常（不静默降级）")
    void permissionLevelMapping() {
        assertEquals("read", AcpPermissionLevels.toChatPermissionLevel("readonly"));
        assertEquals("read", AcpPermissionLevels.CHAT_PERMISSION_LEVEL_READ);
        assertNull(AcpPermissionLevels.toChatPermissionLevel("manual"));
        assertEquals("manual", AcpPermissionLevels.executionMode(), "方向 A 的执行模式固定 manual");

        // 拼错不许静默回到 manual（那会让 readonly 档失效而毫无报错）
        assertThrows(IllegalArgumentException.class, () -> AcpPermissionLevels.toChatPermissionLevel("auto"));
        assertThrows(IllegalArgumentException.class, () -> AcpPermissionLevels.toChatPermissionLevel("READ"));
    }

    @Test
    @DisplayName("R-1：映射出的 \"read\" 必须与 ToolExecutionPipeline 阶段 1.0 的判定逐字一致（源码扫描）")
    void permissionLevelMatchesPipelineLiteral() throws Exception {
        String src = Files.readString(
                Path.of("src/main/java/com/example/agentdeepseek/tool/permission/ToolExecutionPipeline.java"),
                StandardCharsets.UTF_8);
        assertTrue(src.contains("\"read\".equals(taskPermissionLevel)"),
                "阶段 1.0 的字面量若变了，AcpPermissionLevels.CHAT_PERMISSION_LEVEL_READ 必须同步");
    }

    // ==================== A-02：approve_all 必须被拒 ====================

    @Test
    @DisplayName("C-3：传 approve_all → 400，且不得调用 PendingQuestionService（ACP 侧没有会话级放行）")
    void approveAllIsRejected() {
        AcpBridgeDtos.Answer body = new AcpBridgeDtos.Answer();
        body.setAction("approve_all");
        body.setAnswer("全部同意");

        ApiResponse<Map<String, Object>> resp = controller.answerPermission("uuid-1", body);

        assertEquals(400, resp.getCode(), "approve_all 必须 400");
        verifyNoInteractions(pendingQuestionService);
    }

    @Test
    @DisplayName("C-3：approve / reject 正常委托同一实现（与 /api/deepseek/answer 共用）")
    void approveAndRejectDelegateToSameService() {
        AcpBridgeDtos.Answer allow = new AcpBridgeDtos.Answer();
        allow.setAction("approve");
        allow.setAnswer("允许一次");
        when(pendingQuestionService.answer(anyString(), anyString(), anyString()))
                .thenReturn(Map.of("success", true));

        ApiResponse<Map<String, Object>> resp = controller.answerPermission("uuid-1", allow);
        assertEquals(200, resp.getCode());
        verify(pendingQuestionService).answer("uuid-1", "approve", "允许一次");

        AcpBridgeDtos.Answer deny = new AcpBridgeDtos.Answer();
        deny.setAction("reject");
        controller.answerPermission("uuid-2", deny);
        verify(pendingQuestionService).answer("uuid-2", "reject", "");
    }

    // ==================== A-02：options 恰两项 ====================

    @Test
    @DisplayName("session/request_permission 的 options 恰为 allow_once / reject_once，无 allow_always")
    void permissionOptionsAreExactlyTwo() {
        AcpServerEventTranslator translator = new AcpServerEventTranslator();
        JsonRpcMessage req = translator.buildPermissionRequest(TextNode.valueOf("perm-1"), "s1",
                new AcpServerEventTranslator.PermissionAsk("uuid-1", "file_writer", "D:/w/a.txt", "需要确认"),
                "tool-1");

        assertEquals(AcpMethods.SESSION_REQUEST_PERMISSION, req.method());
        assertEquals(JsonRpcMessage.Kind.REQUEST, req.kind());

        JsonNode options = req.params().path("options");
        assertEquals(2, options.size(), "options 必须恰为两项");
        assertEquals(AcpMethods.OPTION_ALLOW_ONCE, options.get(0).path("optionId").asText());
        assertEquals(AcpMethods.OPTION_REJECT_ONCE, options.get(1).path("optionId").asText());
        for (JsonNode o : options) {
            assertEquals(o.path("optionId").asText(), o.path("kind").asText(), "kind 与 optionId 同名");
        }
        assertFalse(req.params().toString().contains("allow_always"),
                "协议里不得出现 allow_always（那等于会话级免检）");
    }

    // ==================== C-0 握手：两道闸门 ====================

    @Test
    @DisplayName("C-0：运行时开关为关 → enabled=false 且不发 token（桥进程据此可读退出）")
    void handshakeReportsDisabledWhenRuntimeSwitchOff() {
        when(serverConfigService.isEnabled()).thenReturn(false);

        ApiResponse<Map<String, Object>> resp = controller.handshake();

        assertEquals(Boolean.FALSE, resp.getData().get("enabled"));
        assertEquals("", resp.getData().get("token"), "未开启不得发令牌");
    }

    @Test
    @DisplayName("C-0：开关为开 → 发令牌 + 下发限额 / 超时（桥进程不读 yml）")
    void handshakeIssuesTokenAndLimits() {
        when(serverConfigService.isEnabled()).thenReturn(true);

        ApiResponse<Map<String, Object>> resp = controller.handshake();

        assertEquals(Boolean.TRUE, resp.getData().get("enabled"));
        String token = String.valueOf(resp.getData().get("token"));
        assertFalse(token.isEmpty());
        assertTrue(tokenStore.validate(token), "发出的令牌必须能通过校验");
        assertEquals(3, resp.getData().get("maxActiveSessions"));
        assertEquals(properties.getPermissionTimeoutSec(), resp.getData().get("permissionTimeoutSec"));
        assertEquals(properties.getHeartbeatTimeoutSec(), resp.getData().get("heartbeatTimeoutSec"));
    }

    // ==================== C-1 名额双保险 ====================

    @Test
    @DisplayName("C-1：活跃会话数已达上限 → 409，且不建会话、不写记录")
    void createSessionRejectedWhenLimitReached() {
        when(recordService.countActive()).thenReturn(3);
        AcpBridgeDtos.SessionCreate req = new AcpBridgeDtos.SessionCreate();
        req.setCwd("D:/work");

        ApiResponse<Map<String, Object>> resp = controller.createSession(req);

        assertEquals(409, resp.getCode());
        assertTrue(String.valueOf(resp.getMessage()).contains("3"), "上限文案必须带数值");
        verifyNoInteractions(conversationService);
    }

    @Test
    @DisplayName("C-1：缺少 cwd → 400")
    void createSessionRejectsBlankCwd() {
        AcpBridgeDtos.SessionCreate req = new AcpBridgeDtos.SessionCreate();
        ApiResponse<Map<String, Object>> resp = controller.createSession(req);
        assertEquals(400, resp.getCode());
        assertNotNull(resp.getMessage());
    }

    @Test
    @DisplayName("BUG-03：写会话记录失败 → 回滚刚建的内部会话行（不留孤儿 acp_session）")
    void createSessionRollsBackConversationWhenRecordFails() {
        User admin = new User();
        admin.setId(1L);
        when(userMapper.selectByUsername("admin")).thenReturn(Optional.of(admin));
        when(serverConfigService.getOrCreateBuiltinAgentConfigId()).thenReturn(77L);
        when(conversationService.createConversation(any(Conversation.class))).thenReturn(500L);
        // 故障注入：内部会话行已插入，但会话记录写失败
        doThrow(new IllegalStateException("acp_session_record unavailable"))
                .when(recordService).recordStart(anyString(), any(), any(), any(), any(), any());

        AcpBridgeDtos.SessionCreate req = new AcpBridgeDtos.SessionCreate();
        req.setCwd("D:/work");
        req.setClientName("mock-client");
        req.setClientVersion("1.0");
        req.setProtocolVersion("1");

        ApiResponse<Map<String, Object>> resp = controller.createSession(req);

        assertEquals(500, resp.getCode(), "记录写失败要明确报错");
        verify(conversationService).deleteConversation(500L);
    }
}
