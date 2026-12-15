package com.example.agentdeepseek.agent.service.impl;

import com.example.agentdeepseek.agent.service.SubAgentQueryService;
import com.example.agentdeepseek.agent.service.subagent.SubAgentContext;
import com.example.agentdeepseek.agent.service.subagent.AgentForkManager;
import com.example.agentdeepseek.conversation.service.ConversationService;
import com.example.agentdeepseek.agent.mapper.SubAgentLogMapper;
import com.example.agentdeepseek.conversation.model.entity.Conversation;
import com.example.agentdeepseek.agent.model.entity.SubAgentLog;
import com.example.agentdeepseek.agent.model.vo.SubAgentMessageVO;
import com.example.agentdeepseek.agent.model.vo.SubAgentMessagesVO;
import com.example.agentdeepseek.agent.model.vo.SubAgentVO;
import com.fasterxml.jackson.databind.JsonNode;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import com.fasterxml.jackson.databind.ObjectMapper;

import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * 子Agent执行记录查询服务实现。
 *
 * <p>VO 组装与 JSON 列解析都在本类完成（从控制器下沉，见接口注释）。
 * 列表查询走轻量 SQL（不取 {@code full_messages}），单条明细留给 P1 的详情接口。</p>
 */
@Slf4j
@Service
public class SubAgentQueryServiceImpl implements SubAgentQueryService {

    /** 服务端统一格式化时间，避免前端各自处理 LocalDateTime 的序列化差异 */
    private static final DateTimeFormatter TS = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");

    /** 单个子Agent的文件清单最多返回多少条（面板只做概览，全量在 inspect / diff 里看） */
    private static final int FILE_LIMIT = 60;

    /** 单次消息接口最多返回多少条（尾部优先；更早的内容不返回，用 hasMore 标记） */
    private static final int MAX_MESSAGES = 200;

    /** 单条消息正文的最大字符数（思考/正文共用） */
    private static final int MESSAGE_CONTENT_LIMIT = 8000;

    /** 单条工具调用的参数最大字符数 */
    private static final int TOOL_ARGS_LIMIT = 4000;

    private final SubAgentLogMapper subAgentLogMapper;
    private final ObjectMapper objectMapper;
    /** 运行中快照来源（同域服务：AgentForkManager 不反向依赖本服务，无循环） */
    private final AgentForkManager agentForkManager;
    /** 归属校验（只读）：子Agent记录必须属于当前用户的会话，禁止凭 agentId 越权读取 */
    private final ConversationService conversationService;

    public SubAgentQueryServiceImpl(SubAgentLogMapper subAgentLogMapper, ObjectMapper objectMapper,
                                    AgentForkManager agentForkManager, ConversationService conversationService) {
        this.subAgentLogMapper = subAgentLogMapper;
        this.objectMapper = objectMapper;
        this.agentForkManager = agentForkManager;
        this.conversationService = conversationService;
    }

    @Override
    public List<SubAgentVO> listByConversation(Long conversationId, String turnId, Long userId) {
        if (conversationId == null || conversationId <= 0) {
            return new ArrayList<>();
        }
        if (!ownsConversation(conversationId, userId)) {
            // 无权访问：返回空列表而不是 403，避免泄露「该会话存在」
            return new ArrayList<>();
        }

        List<SubAgentLog> rows;
        try {
            // 轻量查询：不取 full_messages（单条可达数十 KB，面板用不上）
            rows = subAgentLogMapper.selectMetaByConversationId(conversationId);
        } catch (Exception e) {
            // 列表查询失败属可降级场景（面板显示空态），不把整页聊天带崩
            log.warn("[SubAgent] 查询子Agent列表失败: conversationId={}, err={}", conversationId, e.getMessage());
            return new ArrayList<>();
        }

        List<SubAgentVO> result = new ArrayList<>();
        if (rows == null || rows.isEmpty()) {
            return result;
        }
        boolean filterByTurn = turnId != null && !turnId.isBlank();
        for (SubAgentLog row : rows) {
            if (row == null) continue;
            if (filterByTurn && !turnId.equals(row.getParentTurnId())) continue;
            result.add(toVO(row));
        }
        return result;
    }

    @Override
    public int deleteByParentTurnId(String turnId) {
        if (turnId == null || turnId.isBlank()) return 0;
        return subAgentLogMapper.deleteByParentTurnId(turnId);
    }

    @Override
    public int deleteByConversationId(Long conversationId) {
        if (conversationId == null) return 0;
        return subAgentLogMapper.deleteByConversationId(conversationId);
    }

    @Override
    public SubAgentVO detail(String agentId, Long userId) {
        if (agentId == null || agentId.isBlank()) return null;
        Optional<SubAgentLog> rowOpt = subAgentLogMapper.selectMetaByAgentId(agentId);
        SubAgentContext live = agentForkManager.getLiveContext(agentId);
        if (rowOpt.isEmpty() && live == null) return null;
        Long conversationId = rowOpt.map(SubAgentLog::getParentConversationId)
                .orElseGet(() -> live != null ? live.getConversationId() : null);
        if (!ownsConversation(conversationId, userId)) return null;

        SubAgentVO vo = rowOpt.map(this::toVO).orElseGet(SubAgentVO::new);
        if (vo.getAgentId() == null) vo.setAgentId(agentId);
        // 运行中：状态与迭代数以内存为准（库里仍是 fork 时写的 running/0）
        if (live != null) {
            if (live.getStatus() != null) vo.setStatus(normalizeStatus(live.getStatus()));
            if (live.getLiveIteration() > 0) vo.setIterationsUsed(live.getLiveIteration());
            if (vo.getName() == null) vo.setName(live.getName());
        }
        return vo;
    }

    @Override
    public boolean canAccess(String agentId, Long userId) {
        if (agentId == null || agentId.isBlank() || userId == null) {
            return false;
        }
        Optional<SubAgentLog> rowOpt = subAgentLogMapper.selectMetaByAgentId(agentId);
        SubAgentContext live = agentForkManager.getLiveContext(agentId);
        if (rowOpt.isEmpty() && live == null) {
            return false;
        }
        Long conversationId = rowOpt.map(SubAgentLog::getParentConversationId)
                .orElseGet(() -> live != null ? live.getConversationId() : null);
        return ownsConversation(conversationId, userId);
    }

    @Override
    public SubAgentMessagesVO messages(String agentId, Long userId) {
        if (agentId == null || agentId.isBlank()) return null;

        List<SubAgentMessageVO> converted;
        String status;
        int iteration;

        SubAgentContext live = agentForkManager.getLiveContext(agentId);
        List<Map<String, Object>> liveMessages = live != null ? live.getLiveMessages() : null;
        if (liveMessages != null) {
            if (!ownsConversation(live.getConversationId(), userId)) return null;
            // 运行中：内存快照（已按 40 条/4000 字裁剪过）
            converted = convertMessages(objectMapper.valueToTree(liveMessages));
            status = normalizeStatus(live.getStatus());
            iteration = live.getLiveIteration();
        } else {
            Optional<SubAgentLog> rowOpt = subAgentLogMapper.selectByAgentId(agentId);
            if (rowOpt.isEmpty()) return null;
            SubAgentLog row = rowOpt.get();
            if (!ownsConversation(row.getParentConversationId(), userId)) return null;
            converted = convertMessages(parseFullMessages(row.getFullMessages()));
            status = normalizeStatus(row.getStatus());
            iteration = row.getIterationsUsed() != null ? row.getIterationsUsed() : 0;
        }

        // 尾部优先截断：详情页先看最近的执行过程，更早的内容不返回
        boolean hasMore = false;
        int total = converted.size();
        if (total > MAX_MESSAGES) {
            converted = new ArrayList<>(converted.subList(total - MAX_MESSAGES, total));
            hasMore = true;
        }

        SubAgentMessagesVO vo = new SubAgentMessagesVO();
        vo.setAgentId(agentId);
        vo.setStatus(status);
        vo.setIteration(iteration);
        vo.setHasMore(hasMore);
        vo.setMessages(converted);
        return vo;
    }

    // ==================== 内部转换 ====================

    /** 归属校验：子Agent所属父会话必须属于当前用户（userId 为空一律拒绝，fail-closed） */
    private boolean ownsConversation(Long conversationId, Long userId) {
        if (conversationId == null || userId == null) return false;
        try {
            Conversation conv = conversationService.getById(conversationId);
            return conv != null && userId.equals(conv.getUserId());
        } catch (Exception e) {
            log.warn("[SubAgent] 归属校验失败: conversationId={}, err={}", conversationId, e.getMessage());
            return false;
        }
    }

    /** 解析 full_messages JSON；空/坏数据返回空数组（详情页显示空态，不报错） */
    private JsonNode parseFullMessages(String json) {
        if (json == null || json.isBlank()) return objectMapper.createArrayNode();
        try {
            JsonNode node = objectMapper.readTree(json);
            return node != null && node.isArray() ? node : objectMapper.createArrayNode();
        } catch (Exception e) {
            log.warn("[SubAgent] 解析 full_messages 失败: {}", e.getMessage());
            return objectMapper.createArrayNode();
        }
    }

    /**
     * LLM 消息数组 → 前端可渲染消息。
     *
     * <p>过滤 system（含项目说明书，给用户看没有意义）；正文/思考/工具参数按上限截断；
     * tool_calls 拍平成列表，前端按 toolCallId 与 tool 消息配对。</p>
     */
    private List<SubAgentMessageVO> convertMessages(JsonNode array) {
        List<SubAgentMessageVO> list = new ArrayList<>();
        if (array == null || !array.isArray()) return list;
        for (JsonNode item : array) {
            String role = item.path("role").asText("");
            if (role.isBlank() || "system".equals(role)) continue;

            SubAgentMessageVO vo = new SubAgentMessageVO();
            vo.setRole(role);
            vo.setContent(clip(item.path("content").asText(""), MESSAGE_CONTENT_LIMIT));
            vo.setReasoning(clip(item.path("reasoning_content").asText(""), MESSAGE_CONTENT_LIMIT));

            JsonNode toolCalls = item.path("tool_calls");
            if (toolCalls.isArray() && !toolCalls.isEmpty()) {
                List<SubAgentMessageVO.ToolCall> calls = new ArrayList<>();
                for (JsonNode callNode : toolCalls) {
                    SubAgentMessageVO.ToolCall call = new SubAgentMessageVO.ToolCall();
                    call.setId(callNode.path("id").asText(""));
                    call.setName(callNode.path("function").path("name").asText(""));
                    call.setArguments(clip(callNode.path("function").path("arguments").asText(""), TOOL_ARGS_LIMIT));
                    calls.add(call);
                }
                vo.setToolCalls(calls);
            }

            if ("tool".equals(role)) {
                vo.setToolCallId(item.path("tool_call_id").asText(""));
                vo.setStatus(inferToolStatus(vo.getContent()));
            }
            list.add(vo);
        }
        return list;
    }

    /** 工具结果状态推断：只认「明显的错误前缀」，避免正文里出现「失败」二字就被误判 */
    private String inferToolStatus(String content) {
        if (content == null || content.isBlank()) return "unknown";
        String head = content.trim();
        if (head.startsWith("错误") || head.startsWith("❌") || head.contains("工具执行异常")) {
            return "error";
        }
        return "success";
    }

    /** 按上限截断字符串（null 安全） */
    private String clip(String text, int limit) {
        if (text == null) return null;
        if (text.length() <= limit) return text;
        return text.substring(0, limit) + "\n…（已截断）";
    }

    private SubAgentVO toVO(SubAgentLog row) {
        SubAgentVO vo = new SubAgentVO();
        vo.setId(row.getId());
        vo.setAgentId(row.getAgentId());
        vo.setName(row.getName());
        vo.setStatus(normalizeStatus(row.getStatus()));
        vo.setInstructions(row.getInstructions());
        vo.setContextMode(row.getContextMode());
        vo.setTools(parseJsonArray(row.getTools()));
        vo.setSkills(parseJsonArray(row.getSkills()));
        vo.setSummary(row.getSummary());
        vo.setCompileResult(row.getCompileResult());
        vo.setIterationsUsed(row.getIterationsUsed() != null ? row.getIterationsUsed() : 0);
        vo.setMaxIterations(row.getMaxIterations() != null ? row.getMaxIterations() : 0);
        vo.setErrorMessage(row.getErrorMessage());
        vo.setParentTurnId(row.getParentTurnId());
        fillFileChanges(vo, row.getFileChanges());
        vo.setCreatedAt(format(row.getCreatedAt()));
        vo.setCompletedAt(format(row.getCompletedAt()));
        // 兜底：老记录可能没有 completedAt 但状态已终态，用 updatedAt 近似「结束时间」
        if (vo.getCompletedAt() == null && !"running".equals(vo.getStatus())) {
            vo.setCompletedAt(format(row.getUpdatedAt()));
        }
        return vo;
    }

    /** 状态归一：库里的值来自 SubAgentResult，未知值统一落 running（面板据此显示进行中） */
    private String normalizeStatus(String status) {
        if (status == null || status.isBlank()) return "running";
        String s = status.trim().toLowerCase();
        if (s.equals("completed") || s.equals("failed") || s.equals("timeout") || s.equals("running")) {
            return s;
        }
        return s;
    }

    /**
     * 解析工具/技能列（库中为 JSON 数组字符串，如 {@code ["file_writer","command"]}）。
     * 解析不出就当空列表 —— 面板少展示一行，但不会因此报错。
     */
    private List<String> parseJsonArray(String json) {
        List<String> list = new ArrayList<>();
        if (json == null || json.isBlank() || "null".equals(json)) return list;
        try {
            JsonNode node = objectMapper.readTree(json);
            if (node.isArray()) {
                for (JsonNode item : node) {
                    String text = item.asText("");
                    if (!text.isBlank()) list.add(text);
                }
            }
        } catch (Exception e) {
            log.debug("[SubAgent] 解析 JSON 数组失败（忽略）: {}", e.getMessage());
        }
        return list;
    }

    /**
     * 解析文件变更列：{@code {"created":[],"modified":[],"deleted":[]}}（见 AgentForkManager#updateLogResult）。
     * running 期间该列为空 —— 保持三个空列表，前端据此不渲染「文件变更」区块。
     */
    private void fillFileChanges(SubAgentVO vo, String json) {
        vo.setCreatedFiles(new ArrayList<>());
        vo.setModifiedFiles(new ArrayList<>());
        vo.setDeletedFiles(new ArrayList<>());
        if (json == null || json.isBlank() || "{}".equals(json)) return;
        try {
            JsonNode root = objectMapper.readTree(json);
            if (root == null || !root.isObject()) return;
            vo.setCreatedFiles(textList(root.path("created")));
            vo.setModifiedFiles(textList(root.path("modified")));
            vo.setDeletedFiles(textList(root.path("deleted")));
        } catch (Exception e) {
            log.debug("[SubAgent] 解析文件变更失败（忽略）: {}", e.getMessage());
        }
    }

    private List<String> textList(JsonNode node) {
        List<String> list = new ArrayList<>();
        if (node == null || !node.isArray()) return list;
        for (JsonNode item : node) {
            if (list.size() >= FILE_LIMIT) break;
            String text = item.asText("");
            if (!text.isBlank()) list.add(text);
        }
        return list;
    }

    private String format(LocalDateTime time) {
        return time == null ? null : TS.format(time);
    }
}
