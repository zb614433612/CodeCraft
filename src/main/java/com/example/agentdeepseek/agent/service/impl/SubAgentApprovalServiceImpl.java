package com.example.agentdeepseek.agent.service.impl;

import com.example.agentdeepseek.agent.service.SubAgentApprovalService;
import com.example.agentdeepseek.chat.model.dto.PendingQuestion;
import com.example.agentdeepseek.chat.service.AgentEventBus;
import com.example.agentdeepseek.chat.service.PendingQuestionStore;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

/**
 * 审批薄门面的实现：复用既有 {@code PendingQuestionStore} + {@code AgentEventBus.emitAskUser}
 * （与桌面端审批卡同一个通道），**不阻塞**调用线程。
 *
 * <p>超时 = 拒绝（EX-28）；不改任何会话级批准（方向 B 的「本次任务内始终允许」由
 * {@code AcpPermissionGate} 按 callId 自己缓存，任务终态清除）。</p>
 */
@Slf4j
@Service
public class SubAgentApprovalServiceImpl implements SubAgentApprovalService {

    private static final String TIMEOUT_MARK = "__ACP_APPROVAL_TIMEOUT__";

    private final PendingQuestionStore pendingQuestionStore;
    private final AgentEventBus agentEventBus;

    public SubAgentApprovalServiceImpl(PendingQuestionStore pendingQuestionStore, AgentEventBus agentEventBus) {
        this.pendingQuestionStore = pendingQuestionStore;
        this.agentEventBus = agentEventBus;
    }

    @Override
    public CompletableFuture<Boolean> await(Long callerConversationId, String callId, String kind,
                                            String title, String detail, boolean allowAlwaysInTask,
                                            int timeoutSec) {
        CompletableFuture<Boolean> out = new CompletableFuture<>();
        if (callerConversationId == null) {
            out.complete(Boolean.FALSE);
            return out;
        }
        String uuid = UUID.randomUUID().toString();
        String question = buildQuestion(title, detail);
        pendingQuestionStore.open(uuid, question, callerConversationId);
        PendingQuestion pq = pendingQuestionStore.get(uuid);
        if (pq == null) {
            out.complete(Boolean.FALSE);
            return out;
        }
        // 2026-12-17：askType 带 acp_ 前缀 —— 前端 ChatApproval 据此走「默认闭锁」的外部审批卡
        // （acp_permission / acp_file / acp_terminal）；既有内部授权不带前缀，行为完全不变
        String askType = "acp_" + (kind == null || kind.isBlank() ? "permission" : kind.trim().toLowerCase());
        boolean emitted = agentEventBus.emitAskUser(callerConversationId, uuid, question, askType);
        if (!emitted) {
            // 发起会话没有 SSE 通道：没人能回答 → 直接判拒绝（不白等满超时）
            pendingQuestionStore.remove(uuid);
            log.info("[ACP] 审批卡发不出去（无 SSE 通道），判拒绝: callId={}, kind={}", callId, kind);
            out.complete(Boolean.FALSE);
            return out;
        }
        // 审批元数据登记（侧表）：askType 原样写入（acp_permission / acp_file / acp_terminal）——
        // 不得改写成 "permission"，否则 /pet 的 answerable 会变 true，值守会代答 ACP 反向请求。
        pendingQuestionStore.annotate(uuid, askType, null, title + " " + detail);
        int sec = timeoutSec <= 0 ? 120 : timeoutSec;
        pq.getFuture().completeOnTimeout(TIMEOUT_MARK, sec, TimeUnit.SECONDS);
        pq.getFuture().whenComplete((answer, err) -> {
            try {
                pendingQuestionStore.remove(uuid);
            } catch (Exception ignored) {
                // 清理失败不影响结果
            }
            if (err != null || answer == null || TIMEOUT_MARK.equals(answer)) {
                out.complete(Boolean.FALSE);
                return;
            }
            out.complete(isApproved(answer));
        });
        log.info("[ACP] 已发审批卡: callId={}, kind={}, allowAlwaysInTask={}, timeout={}s",
                callId, kind, allowAlwaysInTask, sec);
        return out;
    }

    private static String buildQuestion(String title, String detail) {
        String t = title == null || title.isBlank() ? "需要您的确认" : title;
        String d = detail == null ? "" : detail;
        return "【外部 ACP Agent】" + t + "\n" + d + "\n\n回复「批准」继续，或点「拒绝」。";
    }

    /** 回答文本 → 是否批准（无论 approve 还是 approve_all 都算「允许」；会话级语义由 gate 自己管） */
    private static boolean isApproved(String answer) {
        String a = answer.trim();
        if (a.startsWith("__ACTION__:approve")) {
            return true;
        }
        return a.contains("批准") || "approve".equalsIgnoreCase(a);
    }
}
