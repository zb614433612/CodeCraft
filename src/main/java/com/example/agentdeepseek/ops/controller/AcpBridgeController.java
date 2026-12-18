package com.example.agentdeepseek.ops.controller;

import com.example.agentdeepseek.chat.model.dto.ChatRequest;
import com.example.agentdeepseek.chat.service.DeepSeekService;
import com.example.agentdeepseek.chat.service.PendingQuestionService;
import com.example.agentdeepseek.chat.service.PendingQuestionStore;
import com.example.agentdeepseek.common.response.ApiResponse;
import com.example.agentdeepseek.conversation.model.entity.Conversation;
import com.example.agentdeepseek.conversation.service.ConversationService;
import com.example.agentdeepseek.ops.acp.AcpProperties;
import com.example.agentdeepseek.ops.acp.bridge.AcpBridgeTokenStore;
import com.example.agentdeepseek.ops.acp.model.dto.AcpBridgeDtos;
import com.example.agentdeepseek.ops.acp.protocol.AcpErrorCodes;
import com.example.agentdeepseek.ops.acp.protocol.AcpProtocolVersion;
import com.example.agentdeepseek.ops.acp.service.AcpServerConfigService;
import com.example.agentdeepseek.ops.acp.service.AcpSessionRecordService;
import com.example.agentdeepseek.ops.acp.support.AcpPermissionLevels;
import com.example.agentdeepseek.ops.mapper.UserMapper;
import com.example.agentdeepseek.ops.model.entity.User;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.codec.ServerSentEvent;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;
import reactor.core.publisher.Flux;

import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * 方向 A 的「桥端点」：只被本机桥进程调用（{@code AcpBridgeAuthFilter} 做回环 + 令牌校验）。
 *
 * <p><b>唯一注入点（A-04 / D-01）</b>：本轮 prompt 的 {@link ChatRequest} 在这里构造 ——
 * {@code agentConfigId} = 内置 ACP 智能体（其 tools 即白名单）、{@code permissionLevel} =
 * {@link AcpPermissionLevels#toChatPermissionLevel(String)}（常量映射，不写裸字符串）、
 * {@code executionMode} 固定 manual。</p>
 */
@Slf4j
@RestController
@RequestMapping("/api/acp/bridge")
@ConditionalOnProperty(name = "codecraft.acp.bridge-enabled", havingValue = "true")
@Tag(name = "ACP 桥端点", description = "仅桥进程调用：方向 A 的会话 / prompt / 权限回答 / 取消 / 关闭")
public class AcpBridgeController {

    private static final String AGENT_TYPE_ACP = "acp_session";

    private final AcpProperties properties;
    private final AcpBridgeTokenStore tokenStore;
    private final AcpServerConfigService serverConfigService;
    private final AcpSessionRecordService sessionRecordService;
    private final ConversationService conversationService;
    private final DeepSeekService deepSeekService;
    private final PendingQuestionService pendingQuestionService;
    private final PendingQuestionStore pendingQuestionStore;
    private final UserMapper userMapper;

    /** 桥会话的内存索引（桥会话只活在一次进程里；跨进程的真实态在 acp_session_record） */
    private final Map<String, BridgeSession> sessions = new ConcurrentHashMap<>();

    public AcpBridgeController(AcpProperties properties,
                               AcpBridgeTokenStore tokenStore,
                               AcpServerConfigService serverConfigService,
                               AcpSessionRecordService sessionRecordService,
                               ConversationService conversationService,
                               DeepSeekService deepSeekService,
                               PendingQuestionService pendingQuestionService,
                               PendingQuestionStore pendingQuestionStore,
                               UserMapper userMapper) {
        this.properties = properties;
        this.tokenStore = tokenStore;
        this.serverConfigService = serverConfigService;
        this.sessionRecordService = sessionRecordService;
        this.conversationService = conversationService;
        this.deepSeekService = deepSeekService;
        this.pendingQuestionService = pendingQuestionService;
        this.pendingQuestionStore = pendingQuestionStore;
        this.userMapper = userMapper;
    }

    /** 单条桥会话的内存态 */
    private static final class BridgeSession {
        final long conversationId;
        final String cwd;
        final long userId;
        final AtomicBoolean busy = new AtomicBoolean(false);

        BridgeSession(long conversationId, String cwd, long userId) {
            this.conversationId = conversationId;
            this.cwd = cwd;
            this.userId = userId;
        }
    }

    // ==================== C-0 握手 ====================

    @PostMapping("/handshake")
    @Operation(summary = "C-0 握手：开关关闭时返回 enabled=false（桥进程据此可读退出）")
    public ApiResponse<Map<String, Object>> handshake() {
        boolean enabled = properties.isBridgeEnabled() && serverConfigService.isEnabled();
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("enabled", enabled);
        data.put("protocolVersion", AcpProtocolVersion.CURRENT);
        if (!enabled) {
            data.put("token", "");
            log.warn("[ACP] 桥进程握手被拒：{}", AcpErrorCodes.TEXT_ENTRY_DISABLED);
            return ApiResponse.success(data);
        }
        data.put("token", tokenStore.issue());
        data.put("maxActiveSessions", properties.getMaxActiveSessions());
        data.put("permissionTimeoutSec", properties.getPermissionTimeoutSec());
        data.put("heartbeatTimeoutSec", properties.getHeartbeatTimeoutSec());
        data.put("agentConfigId", serverConfigService.getBuiltinAgentConfigId());
        return ApiResponse.success(data);
    }

    // ==================== C-1 建会话 ====================

    @PostMapping("/session")
    @Operation(summary = "C-1 建内部会话（agent_type=acp_session）+ 插一行会话记录")
    public ApiResponse<Map<String, Object>> createSession(@RequestBody AcpBridgeDtos.SessionCreate req) {
        String cwd = req == null ? null : req.getCwd();
        if (cwd == null || cwd.isBlank()) {
            return ApiResponse.error(400, "缺少 cwd");
        }
        int active = sessionRecordService.countActive();
        if (active >= properties.getMaxActiveSessions()) {
            return ApiResponse.error(409, AcpErrorCodes.sessionLimitText(properties.getMaxActiveSessions()));
        }
        Long userId = resolveOwnerUserId();
        if (userId == null) {
            return ApiResponse.error(500, "未找到可归属用户，ACP 接入被拒");
        }
        Long agentConfigId = serverConfigService.getOrCreateBuiltinAgentConfigId();

        Conversation conv = new Conversation();
        conv.setName("ACP 会话 · " + (req.getClientName() == null ? "外部客户端" : req.getClientName()));
        conv.setUserId(userId);
        conv.setAgentType(AGENT_TYPE_ACP);
        conv.setAgentConfigId(agentConfigId);
        conv.setWorkDir(cwd);
        conv.setCreatedAt(LocalDateTime.now());
        conv.setUpdatedAt(LocalDateTime.now());
        Long conversationId = conversationService.createConversation(conv);

        String sessionKey = "acp-" + UUID.randomUUID();
        try {
            sessionRecordService.recordStart(sessionKey, req.getClientName(), req.getClientVersion(),
                    req.getProtocolVersion(), cwd, conversationId);
        } catch (Exception e) {
            /*
              记录写失败 → 回滚刚建的内部会话行（BUG-03 / S-07）。
              不删会留下一条「没有对应 acp_session_record」的孤儿 acp_session 会话行：
              界面看不见（已被对话历史 SQL 排除），但库里长期累积、且让「会话数 vs 记录数」口径对不上。
              走 conversation 域门面 deleteConversation（跨域只引 service 接口，不直连 mapper）；
              该会话是刚建的空会话，级联清理没有副作用。回滚失败只告警，不掩盖原始错误。
             */
            log.error("[ACP] 写会话记录失败，回滚内部会话: sessionKey={}, conversationId={}, err={}",
                    sessionKey, conversationId, e.getMessage());
            try {
                boolean rolledBack = conversationService.deleteConversation(conversationId);
                if (!rolledBack) {
                    log.warn("[ACP] 回滚内部会话未成功（返回 false）: conversationId={}", conversationId);
                }
            } catch (Exception rollbackErr) {
                log.warn("[ACP] 回滚内部会话异常: conversationId={}, err={}",
                        conversationId, rollbackErr.getMessage());
            }
            return ApiResponse.error(500, "写 ACP 会话记录失败");
        }
        sessions.put(sessionKey, new BridgeSession(conversationId, cwd, userId));
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("sessionKey", sessionKey);
        data.put("conversationId", conversationId);
        log.info("[ACP] 新建 ACP 会话: sessionKey={}, client={}, cwd={}",
                sessionKey, req.getClientName(), cwd);
        return ApiResponse.success(data);
    }

    // ==================== C-2 一轮 prompt（SSE 直通） ====================

    @PostMapping(value = "/session/{key}/prompt", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    @Operation(summary = "C-2 一轮 prompt：直通 DeepSeekService.streamChat 的 SSE（不做批量聚合）")
    public Flux<ServerSentEvent<String>> prompt(@PathVariable("key") String key,
                                               @RequestBody AcpBridgeDtos.Prompt req) {
        BridgeSession s = sessions.get(key);
        if (s == null) {
            return Flux.error(new ResponseStatusException(HttpStatus.NOT_FOUND, AcpErrorCodes.TEXT_SESSION_NOT_FOUND));
        }
        String text = req == null || req.getText() == null ? "" : req.getText().trim();
        if (text.isEmpty()) {
            return Flux.error(new ResponseStatusException(HttpStatus.BAD_REQUEST, "提示内容为空"));
        }
        if (!s.busy.compareAndSet(false, true)) {
            return Flux.error(new ResponseStatusException(HttpStatus.CONFLICT, AcpErrorCodes.TEXT_SESSION_BUSY));
        }
        ChatRequest chatRequest = buildChatRequest(s, text);
        return deepSeekService.streamChat(chatRequest)
                .map(chunk -> ServerSentEvent.builder(chunk).build())
                .doFinally(signal -> s.busy.set(false));
    }

    /**
     * 构造本轮 {@link ChatRequest}（A-04 注入点，字段名以实读为准）。
     *
     * <p>⚠️ 注意：{@code SseBatchUtil} 不参与本路径 —— 桥进程自己解析单帧事件。</p>
     */
    private ChatRequest buildChatRequest(BridgeSession s, String text) {
        ChatRequest cr = new ChatRequest();
        cr.setMessage(text);
        cr.setSessionId(s.conversationId);
        cr.setUserId(s.userId);
        cr.setProjectRoot(s.cwd);
        // 白名单：内置 ACP 智能体的 tools（由 AcpServerConfigService 同步）
        cr.setAgentConfigId(serverConfigService.getOrCreateBuiltinAgentConfigId());
        // 权限档位：readonly → "read"（阶段 1.0 拒改数据/高危）；manual → null（不设档位）
        cr.setPermissionLevel(AcpPermissionLevels.toChatPermissionLevel(serverConfigService.getPermissionMode()));
        // 执行模式固定 manual：阶段 1.1 / 1.2 的生效前提
        cr.setExecutionMode(AcpPermissionLevels.executionMode());
        return cr;
    }

    // ==================== C-3 权限回答 ====================

    @PostMapping("/permission/{uuid}/answer")
    @Operation(summary = "C-3 回答权限请求（只允许 approve / reject）")
    public ApiResponse<Map<String, Object>> answerPermission(@PathVariable("uuid") String uuid,
                                                            @RequestBody AcpBridgeDtos.Answer req) {
        String action = req == null ? null : req.getAction();
        if (!"approve".equals(action) && !"reject".equals(action)) {
            // 方向 A 不存在会话级放行：approve_all 会让工具执行管道阶段 0 跳过三层检查（拆掉 RA-3）
            log.warn("[ACP] 拒绝非法的权限回答动作: action={}（ACP 侧只允许 approve / reject）", action);
            return ApiResponse.error(400, "ACP 侧只允许 approve / reject（不存在会话级 / 始终允许）");
        }
        String answer = req.getAnswer() == null ? "" : req.getAnswer();
        Map<String, Object> result = pendingQuestionService.answer(uuid, action, answer);
        return ApiResponse.success(result);
    }

    // ==================== C-4 取消 ====================

    @PostMapping("/session/{key}/cancel")
    @Operation(summary = "C-4 取消本轮（清掉该会话挂起的待审批问题）")
    public ApiResponse<Map<String, Object>> cancel(@PathVariable("key") String key) {
        BridgeSession s = sessions.get(key);
        if (s != null) {
            try {
                pendingQuestionStore.removeByConversation(s.conversationId);
            } catch (Exception e) {
                log.warn("[ACP] 取消时清理待处理问题失败: conversationId={}, err={}",
                        s.conversationId, e.getMessage());
            }
        }
        return ApiResponse.success(Map.of("ok", true));
    }

    // ==================== C-5 关闭会话 ====================

    @DeleteMapping("/session/{key}")
    @Operation(summary = "C-5 关闭会话：落终态 + ended_at（名额由桥进程释放）")
    public ApiResponse<Map<String, Object>> closeSession(@PathVariable("key") String key,
                                                         @RequestBody(required = false) AcpBridgeDtos.Close req) {
        BridgeSession s = sessions.remove(key);
        String status = req == null || req.getResultStatus() == null ? "COMPLETED" : req.getResultStatus();
        String reason = req == null ? null : req.getResultReason();
        Integer msgCount = req == null ? null : req.getMessageCount();
        Integer toolCount = req == null ? null : req.getToolCallCount();
        sessionRecordService.recordEnd(key, status, reason, msgCount, toolCount);
        if (s != null) {
            s.busy.set(false);
        }
        return ApiResponse.success(Map.of("ok", true));
    }

    // ==================== 内部 ====================

    /** 会话归属用户（A-2）：admin → 任意启用用户 → null */
    private Long resolveOwnerUserId() {
        try {
            Optional<User> admin = userMapper.selectByUsername("admin");
            if (admin.isPresent() && admin.get().getId() != null) {
                return admin.get().getId();
            }
        } catch (Exception e) {
            log.warn("[ACP] 查询 admin 用户失败: {}", e.getMessage());
        }
        return null;
    }
}
