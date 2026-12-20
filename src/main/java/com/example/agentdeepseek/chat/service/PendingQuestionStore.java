package com.example.agentdeepseek.chat.service;

import com.example.agentdeepseek.chat.model.dto.PendingApprovalMeta;
import com.example.agentdeepseek.chat.model.dto.PendingApprovalView;
import com.example.agentdeepseek.chat.model.dto.PendingQuestion;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/**
 * 待处理问题存储
 * 管理所有正在等待用户回答的问题
 */
@Slf4j
@Component
public class PendingQuestionStore {

    private final ConcurrentHashMap<String, PendingQuestion> store = new ConcurrentHashMap<>();

    /**
     * 审批元数据**侧表**（待处理问题的工具名 / 类型 / 摘要）。
     * <p>不写进 {@link PendingQuestion} 的原因：它全字段 final 且持有 future，重建对象会换掉 future，
     * 让等待中的工具循环永远收不到答复。旁挂一张表最省，且不动既有语义。</p>
     */
    private final ConcurrentHashMap<String, PendingApprovalMeta> meta = new ConcurrentHashMap<>();

    /** 问题 TTL：5 分钟 */
    private static final long TTL_MS = 5 * 60 * 1000;

    /** 摘要最大长度（对外展示与审计同口径） */
    private static final int SUMMARY_MAX = 120;

    public void put(String uuid, PendingQuestion pendingQuestion) {
        store.put(uuid, pendingQuestion);
        meta.remove(uuid);   // 同 uuid 复用：清掉上一次的旧摘要，防串味
        log.debug("存储待处理问题: uuid={}, question={}", uuid, pendingQuestion.getQuestion());
    }

    /**
     * 创建并登记一条待处理问题（跨域调用方使用：无需依赖 PendingQuestion 类型）。
     */
    public void open(String uuid, String question, Long conversationId) {
        put(uuid, new PendingQuestion(uuid, question, conversationId));
    }

    /**
     * 登记审批元数据（{@code ask_user} 产生后立刻调；uuid 不在表里 → 忽略并 debug 日志，不抛）。
     *
     * <p><b>归一与截断就在这里做一次（唯一实现，避免三处各写一套）</b>：调用方直接传原始文本。</p>
     *
     * @param uuid     待处理问题 uuid
     * @param askType  <b>原样</b>写入（含 {@code acp_permission} / {@code acp_file} / {@code acp_terminal}，
     *                 不得改写成 {@code permission} —— 那会让值守代答 ACP 反向请求）
     * @param toolName 工具名，可为 null
     * @param summary  原始摘要（可多行、带 {@code • } 或 markdown 标记）
     */
    public void annotate(String uuid, String askType, String toolName, String summary) {
        if (uuid == null || uuid.isBlank()) {
            return;
        }
        if (!store.containsKey(uuid)) {
            // 已经不在表里（超时/已答复/已清理）：登记无意义，忽略即可，绝不能让登记失败影响审批主链路
            log.debug("annotate 忽略：uuid 不存在 uuid={}", uuid);
            return;
        }
        meta.put(uuid, new PendingApprovalMeta(askType, toolName, normalizeSummary(summary)));
    }

    /**
     * 待处理问题的只读快照（TTL 与 {@link #get(String)} 同口径：{@code now - createdAt > TTL_MS} 视为过期）。
     *
     * <p>⚠️ <b>它不知道 userId</b> —— 唯一允许的调用方是
     * {@code PetApprovalQueryServiceImpl.pending(userId)}，该调用方必须逐条做归属过滤
     * （{@code getOwnedConversation(cid, userId)}，null → 丢弃；红线 19 / check:pet ⑭-c）。</p>
     *
     * @return 不可变列表，按 createdAt 升序（最久的在前）；元素不含 future
     */
    public List<PendingApprovalView> listPending() {
        long now = System.currentTimeMillis();
        List<PendingApprovalView> out = new ArrayList<>();
        for (Map.Entry<String, PendingQuestion> e : store.entrySet()) {
            PendingQuestion pq = e.getValue();
            if (pq == null) {
                continue;
            }
            if (now - pq.getCreatedAt() > TTL_MS) {
                // 与 get() 同口径：过期即视为不存在（顺手清掉，避免列表里出现"僵尸待授权"）
                store.remove(e.getKey());
                meta.remove(e.getKey());
                log.warn("待处理问题已超时: uuid={}", e.getKey());
                continue;
            }
            PendingApprovalMeta m = meta.get(e.getKey());
            String askType = m != null ? m.getAskType() : "unknown";
            String toolName = m != null ? m.getToolName() : null;
            String summary = m != null && m.getSummary() != null && !m.getSummary().isBlank()
                    ? m.getSummary()
                    : normalizeSummary(pq.getQuestion());
            out.add(new PendingApprovalView(e.getKey(), pq.getConversationId(),
                    normalizeSummary(pq.getQuestion()), pq.getCreatedAt(), askType, toolName, summary));
        }
        out.sort(Comparator.comparingLong(PendingApprovalView::getCreatedAt));
        return List.copyOf(out);
    }

    /**
     * 以回答完成指定问题的等待（跨域调用方使用）。
     *
     * @return true=本次确实完成了等待；false=问题不存在、已超时或已被回答
     */
    public boolean answer(String uuid, String answer) {
        PendingQuestion pq = get(uuid);
        if (pq == null) {
            return false;
        }
        return pq.getFuture().complete(answer);
    }

    /**
     * 阻塞等待指定问题的回答（跨域调用方使用）。
     *
     * @throws InterruptedException 等待线程被中断
     * @throws ExecutionException   Future 异常完成
     * @throws TimeoutException     等待超时
     */
    public String awaitAnswer(String uuid, long timeout, TimeUnit unit)
            throws InterruptedException, ExecutionException, TimeoutException {
        PendingQuestion pq = get(uuid);
        if (pq == null) {
            throw new IllegalStateException("待处理问题不存在或已超时: " + uuid);
        }
        return pq.getFuture().get(timeout, unit);
    }

    public PendingQuestion get(String uuid) {
        PendingQuestion pq = store.get(uuid);
        if (pq == null) return null;
        if (System.currentTimeMillis() - pq.getCreatedAt() > TTL_MS) {
            store.remove(uuid);
            meta.remove(uuid);
            log.warn("待处理问题已超时: uuid={}", uuid);
            return null;
        }
        return pq;
    }

    public void remove(String uuid) {
        store.remove(uuid);
        meta.remove(uuid);
    }

    /**
     * 移除某会话的全部待处理问题（任务被取消时调用，2026-12-07 补）。
     *
     * <p>不清理的话，已取消的任务仍会阻塞在等待 future 上；用户之后点「批准」，
     * 该任务会在取消检查点之外继续执行受限工具（取消形同虚设）。</p>
     *
     * @return 被移除的问题数
     */
    public int removeByConversation(Long conversationId) {
        if (conversationId == null) {
            return 0;
        }
        int before = store.size();
        store.values().removeIf(pq -> conversationId.equals(pq.getConversationId()));
        meta.keySet().retainAll(store.keySet());   // 侧表跟着收敛，防泄漏
        return before - store.size();
    }

    /** 清理所有超时问题 */
    public void cleanup() {
        long now = System.currentTimeMillis();
        store.values().removeIf(pq -> now - pq.getCreatedAt() > TTL_MS);
        // 既有实现是 values().removeIf（拿不到 key）→ 用 keySet 收敛来清侧表，不改既有 removeIf 语义
        meta.keySet().retainAll(store.keySet());
    }

    // ==================== 内部：摘要归一 ====================

    /**
     * 摘要归一（唯一实现）：去行首标记 → 折叠空白 → 截 120 字 → 空则 "(无摘要)"。
     *
     * <p>行首标记覆盖 {@code # }、{@code > }、{@code - }、{@code • }（U+2022，子 Agent 审批清单的前缀）
     * 与 {@code **} / 反引号；多行文本折叠成单行（列表里一行显示得下）。</p>
     */
    static String normalizeSummary(String raw) {
        if (raw == null) {
            return "(无摘要)";
        }
        String s = raw.replace("\r\n", "\n").replace('\r', '\n');
        StringBuilder sb = new StringBuilder(s.length());
        for (String line : s.split("\n")) {
            String t = line.trim();
            boolean stripped = true;
            while (stripped) {
                stripped = false;
                if (t.startsWith("#") || t.startsWith(">")) {
                    t = t.substring(1).trim();
                    stripped = true;
                } else if (t.startsWith("- ") || t.startsWith("* ") || t.startsWith("• ")) {
                    t = t.substring(2).trim();
                    stripped = true;
                } else if (t.startsWith("•")) {
                    t = t.substring(1).trim();
                    stripped = true;
                }
            }
            t = t.replace("**", "").replace("`", "");
            if (!t.isEmpty()) {
                if (sb.length() > 0) {
                    sb.append(' ');
                }
                sb.append(t);
            }
        }
        String out = sb.toString().replaceAll("\\s+", " ").trim();
        if (out.isEmpty()) {
            return "(无摘要)";
        }
        return out.length() > SUMMARY_MAX ? out.substring(0, SUMMARY_MAX) + "…" : out;
    }
}
