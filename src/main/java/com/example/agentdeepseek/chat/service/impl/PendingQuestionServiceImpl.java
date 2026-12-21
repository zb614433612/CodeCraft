package com.example.agentdeepseek.chat.service.impl;

import com.example.agentdeepseek.chat.model.dto.PendingQuestion;
import com.example.agentdeepseek.chat.service.AgentEventBus;
import com.example.agentdeepseek.chat.service.DeepSeekService;
import com.example.agentdeepseek.chat.service.PendingQuestionService;
import com.example.agentdeepseek.chat.service.PendingQuestionStore;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.util.Map;

/**
 * 「回答待处理问题」实现：逻辑逐行搬自原 {@code DeepSeekController#answerQuestion}（行为不变）。
 *
 * <p>{@code /api/deepseek/answer} 与 {@code /api/acp/bridge/permission/{uuid}/answer} 共用本实现。</p>
 */
@Slf4j
@Service
public class PendingQuestionServiceImpl implements PendingQuestionService {

    /** 与既有实现一致的动作前缀格式：{@code __ACTION__:actionType:userMessage} */
    private static final String ACTION_PREFIX = "__ACTION__:";

    private final PendingQuestionStore pendingQuestionStore;
    private final DeepSeekService deepSeekService;
    private final AgentEventBus agentEventBus;

    public PendingQuestionServiceImpl(PendingQuestionStore pendingQuestionStore,
                                      DeepSeekService deepSeekService,
                                      AgentEventBus agentEventBus) {
        this.pendingQuestionStore = pendingQuestionStore;
        this.deepSeekService = deepSeekService;
        this.agentEventBus = agentEventBus;
    }

    @Override
    public Map<String, Object> answer(String uuid, String action, String answer) {
        if (uuid == null || uuid.isEmpty() || answer == null) {
            return Map.of("success", false, "error", "缺少必要参数 uuid 或 answer");
        }

        PendingQuestion pq = pendingQuestionStore.get(uuid);
        if (pq == null) {
            log.warn("问题不存在或已超时: uuid={}", uuid);
            return Map.of("success", false, "error", "问题不存在或已超时，请重新发送消息");
        }

        // 默认 action 为 approve（兼容旧版本前端）
        String effectiveAction = (action == null || action.isEmpty()) ? "approve" : action;

        // 将 action 和 answer 组合后传递给等待的流
        String combined = ACTION_PREFIX + effectiveAction + ":" + answer;

        // 完成 CompletableFuture，唤醒等待的流
        boolean completed = pq.getFuture().complete(combined);
        if (!completed) {
            log.warn("问题已被回答: uuid={}", uuid);
            return Map.of("success", false, "error", "该问题已被回答过");
        }

        pendingQuestionStore.remove(uuid);
        // 同步清除 agent_task 表的待审批问题（防止重连时 checkActiveTask 返回过期 uuid 重复弹窗）
        Long conversationId = pq.getConversationId();
        if (conversationId != null) {
            deepSeekService.clearPendingQuestion(conversationId);
            /*
             * 2026-12-21：广播「这条 ask_user 已被答复」—— 聊天页据此把授权卡收掉。
             * 为什么：答复可能是桌宠「授权值守」自动提交的（POST /api/deepseek/answer），
             * 聊天页那张卡片不是用户点的，不会自己消失，会一直挂到整轮结束。
             */
            agentEventBus.emitAskUserAnswered(conversationId, uuid);
        }
        log.info("用户回答了问题: uuid={}, action={}, answer={}, conversationId={}",
                uuid, effectiveAction, answer, conversationId);
        return Map.of("success", true);
    }
}
