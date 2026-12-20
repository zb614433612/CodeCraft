package com.example.agentdeepseek.chat.service.impl;

import com.example.agentdeepseek.agent.model.vo.AgentActivitySnapshotVO;
import com.example.agentdeepseek.agent.model.vo.AgentActivityVO;
import com.example.agentdeepseek.agent.service.AgentActivityService;
import com.example.agentdeepseek.chat.model.dto.PendingApprovalView;
import com.example.agentdeepseek.chat.model.vo.PetPendingApprovalListVO;
import com.example.agentdeepseek.chat.model.vo.PetPendingApprovalVO;
import com.example.agentdeepseek.chat.model.vo.PetWatchScopeVO;
import com.example.agentdeepseek.chat.service.PendingQuestionStore;
import com.example.agentdeepseek.chat.service.PetApprovalQueryService;
import com.example.agentdeepseek.conversation.model.entity.Conversation;
import com.example.agentdeepseek.conversation.service.ConversationService;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/**
 * 待处理授权查询实现（BLK-1 的代码落点）。
 *
 * <p><b>归属不变式（不得绕过，红线 19）</b>：</p>
 * <ul>
 *   <li>{@code PendingQuestionStore.listPending()} 不知道 userId，**全后端唯一调用点就是本类**；</li>
 *   <li>逐条 {@code ConversationService.getOwnedConversation(cid, userId)}：<b>返回 null → 丢弃</b>
 *       （「不存在」与「不属本人」合并判，不泄露存在性）；</li>
 *   <li>{@code conversationId == null} → 丢弃；{@code userId == null} → 整份空列表；</li>
 *   <li><b>不得改用 getById</b> —— 那个方法不做归属校验（ConversationService:129-140 的注释自己写着）；</li>
 *   <li>⇒ 不变式：<b>uuid 只对本人可见</b>。</li>
 * </ul>
 */
@Slf4j
@Service
public class PetApprovalQueryServiceImpl implements PetApprovalQueryService {

    /** 摘要是展示字段，再兜一层截断（store 侧已截 120） */
    private static final int TEXT_MAX = 120;
    /** 只有这个 askType 才允许被值守代答（fail-closed；acp_* 一律不代答） */
    private static final String ANSWERABLE_ASK_TYPE = "permission";

    private final PendingQuestionStore pendingQuestionStore;
    private final ConversationService conversationService;
    private final AgentActivityService agentActivityService;

    public PetApprovalQueryServiceImpl(PendingQuestionStore pendingQuestionStore,
                                       ConversationService conversationService,
                                       AgentActivityService agentActivityService) {
        this.pendingQuestionStore = pendingQuestionStore;
        this.conversationService = conversationService;
        this.agentActivityService = agentActivityService;
    }

    @Override
    public PetPendingApprovalListVO pending(Long userId) {
        long now = System.currentTimeMillis();
        if (userId == null) {
            // fail-closed：没有登录用户就不列任何东西
            return new PetPendingApprovalListVO(0, now, new ArrayList<>());
        }
        List<PetPendingApprovalVO> out = new ArrayList<>();
        for (PendingApprovalView v : pendingQuestionStore.listPending()) {   // ← 全后端唯一调用点
            if (v == null || v.getConversationId() == null) {
                continue;   // 无归属会话 → 丢弃
            }
            Conversation conversation = conversationService.getOwnedConversation(v.getConversationId(), userId);
            if (conversation == null) {
                continue;   // 不存在 / 不属本人 → 丢弃（不标灰、不占位、不下发 uuid）
            }
            out.add(toVO(v, conversation, now));
        }
        return new PetPendingApprovalListVO(out.size(), now, out);
    }

    @Override
    public List<PetWatchScopeVO> watchScopes(Long userId) {
        if (userId == null) {
            return List.of();
        }
        AgentActivitySnapshotVO snap = agentActivityService.snapshot(userId, false);
        if (snap == null || snap.getActivities() == null) {
            return List.of();
        }
        List<AgentActivityVO> running = new ArrayList<>();
        for (AgentActivityVO a : snap.getActivities()) {
            if (a == null || a.getConversationId() == null) {
                continue;
            }
            if (!"SESSION".equals(a.getKind()) || !"RUNNING".equals(a.getStatus())) {
                continue;
            }
            running.add(a);
        }
        // 最近活跃在前（updatedAt 是 "yyyy-MM-dd HH:mm:ss" 字符串，可直接字典序比较）
        running.sort(Comparator.comparing(
                (AgentActivityVO a) -> a.getUpdatedAt() == null ? "" : a.getUpdatedAt(),
                Comparator.reverseOrder()));
        List<PetWatchScopeVO> out = new ArrayList<>(running.size());
        for (AgentActivityVO a : running) {
            out.add(new PetWatchScopeVO(a.getConversationId(),
                    a.getConversationName() == null ? "会话 #" + a.getConversationId() : a.getConversationName(),
                    a.getElapsedSec() == null ? 0L : a.getElapsedSec()));
        }
        return out;
    }

    /** 同一次 getOwnedConversation 调用同时完成「归属过滤 + 取标题」 */
    private PetPendingApprovalVO toVO(PendingApprovalView v, Conversation conversation, long now) {
        PetPendingApprovalVO vo = new PetPendingApprovalVO();
        vo.setUuid(v.getUuid());
        vo.setConversationId(v.getConversationId());
        String title = conversation.getName();
        vo.setConversationTitle(title == null || title.isBlank()
                ? "会话 #" + v.getConversationId() : title);
        String askType = v.getAskType() == null ? "unknown" : v.getAskType();
        vo.setAskType(askType);
        vo.setToolName(v.getToolName());
        vo.setSummary(clip(v.getSummary()));
        vo.setQuestion(clip(v.getQuestion()));
        vo.setCreatedAt(OffsetDateTime.ofInstant(Instant.ofEpochMilli(v.getCreatedAt()),
                ZoneId.systemDefault()).toString());
        vo.setWaitedSeconds(Math.max(0L, (now - v.getCreatedAt()) / 1000L));
        // ★ 只有 permission 才可代答：acp_permission / acp_file / acp_terminal / clarification / unknown 一律 false
        vo.setAnswerable(ANSWERABLE_ASK_TYPE.equals(askType));
        return vo;
    }

    private static String clip(String s) {
        if (s == null) {
            return "";
        }
        return s.length() > TEXT_MAX ? s.substring(0, TEXT_MAX) + "…" : s;
    }
}
