package com.example.agentdeepseek.chat.support;

import com.example.agentdeepseek.knowledge.model.entity.Lesson;
import com.example.agentdeepseek.knowledge.service.lesson.FailureNormalizer;
import com.example.agentdeepseek.knowledge.service.lesson.LessonRecordService;
import com.example.agentdeepseek.knowledge.service.lesson.LessonSearchService;
import com.example.agentdeepseek.tool.ToolExecutor;
import com.fasterxml.jackson.databind.JsonNode;
import lombok.extern.slf4j.Slf4j;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 踩坑经验追踪子系统（批次 12d-3 从 DeepSeekServiceImpl 抽出）。
 *
 * <p>它管两张有状态的内存表，以及围绕它们的治理与自动验证：</p>
 * <ol>
 *   <li><b>注入去重表</b>：同一会话、同一条经验、同一提示类型只注入一次
 *       （key=conversationId:lessonId:type，带 1 小时 TTL 与容量兜底）；</li>
 *   <li><b>F3 注入追踪表</b>：解法注入成功后登记「错误签名 + 计数基线」；
 *       工具结果回填时查「同坑再犯 → 自动判无效」；会话结束清算「没再犯 → 自动判有效」；
 *       另有定时兜底清理异常中断的残留条目。</li>
 * </ol>
 *
 * <p><b>为什么单独成类</b>：这组状态只和知识域的检索/记录/归一化三个门面打交道，
 * 与会话消息、工具循环、SSE 推送都不耦合。从 6000+ 行的中枢搬出来后，
 * 追踪规则（「基线对比防双重计数」「按实例移除防误删」这些历史修复）可以独立单测。</p>
 *
 * <p>行为与搬出前逐行一致——只搬位置，不改逻辑；由 {@code LessonTrackerTest} 锁定。</p>
 */
@Slf4j
public class LessonTracker {

    /** 经验写入/反馈门面 */
    private final LessonRecordService lessonRecordService;
    /** 经验检索门面（领取 LLM 主动 search 的命中引用） */
    private final LessonSearchService lessonSearchService;
    /** 失败归一化器（再犯比对用的错误签名） */
    private final FailureNormalizer failureNormalizer;

    /** 踩坑经验注入去重表：key=conversationId:lessonId:type, value=注入时间戳（毫秒） */
    private final ConcurrentHashMap<String, Long> lessonHintInjected = new ConcurrentHashMap<>();
    /** 去重表容量上限，超过时清理过期条目（防内存膨胀） */
    private static final int LESSON_HINT_DEDUP_MAX = 2000;
    /** 去重条目有效期（1 小时，超时后可再次注入） */
    private static final long LESSON_HINT_DEDUP_TTL_MS = 60 * 60 * 1000L;

    // ===== F3 被动反馈：注入追踪表 =====
    // 记录「注入过解法经验」的会话与经验，工具循环结束时自动验证（baseline 对比防双重计数）

    /** 追踪条目：经验 ID + 错误签名 + 注入时计数基线 */
    private static class LessonTrackEntry {
        final Long lessonId;
        final String errorSignature;
        final int baselineSuccess;
        final int baselineFail;
        final long injectTime;

        LessonTrackEntry(Long lessonId, String errorSignature, int baselineSuccess, int baselineFail) {
            this.lessonId = lessonId;
            this.errorSignature = errorSignature;
            this.baselineSuccess = baselineSuccess;
            this.baselineFail = baselineFail;
            this.injectTime = System.currentTimeMillis();
        }
    }

    /** 追踪表：conversationId → (lessonId → 条目) */
    private final ConcurrentHashMap<Long, ConcurrentHashMap<Long, LessonTrackEntry>> lessonTrackTable =
            new ConcurrentHashMap<>();
    /** 追踪条目 TTL（30 分钟未清算强制清理，防内存膨胀；只用于后台定时清理，清算路径不受限） */
    private static final long LESSON_TRACK_TTL_MS = 30 * 60 * 1000L;
    /** 追踪表容量上限：总条目超过时按注入时间清最旧一半（P1-2 防内存膨胀） */
    private static final int LESSON_TRACK_MAX_ENTRIES = 2000;

    public LessonTracker(LessonRecordService lessonRecordService,
                         LessonSearchService lessonSearchService,
                         FailureNormalizer failureNormalizer) {
        this.lessonRecordService = lessonRecordService;
        this.lessonSearchService = lessonSearchService;
        this.failureNormalizer = failureNormalizer;
    }

    /**
     * 标记某条经验已在某会话注入；返回 false 表示重复（应跳过）。
     * key 带 type 维度：同经验「补全引导」和「解法提示」互不干扰（补全后可注入解法）。
     * 容量治理：超过上限时清理过期（>1小时）条目；仍超限则清空最旧一半（保守兜底）。
     */
    public boolean markLessonHintInjected(Long conversationId, Long lessonId, String type) {
        if (conversationId == null || lessonId == null) {
            return true; // 无会话上下文时不启用去重
        }
        String key = conversationId + ":" + lessonId + ":" + (type == null ? "" : type);
        long now = System.currentTimeMillis();
        Long prev = lessonHintInjected.putIfAbsent(key, now);
        if (prev != null) {
            return false; // 已注入过同类型
        }
        // 容量治理：超过上限时清理过期条目
        if (lessonHintInjected.size() > LESSON_HINT_DEDUP_MAX) {
            long cutoff = now - LESSON_HINT_DEDUP_TTL_MS;
            lessonHintInjected.entrySet().removeIf(e -> e.getValue() < cutoff);
            // 仍超限（大量活跃会话）：清空最旧一半（最多丢失去重记录，不影响功能）
            if (lessonHintInjected.size() > LESSON_HINT_DEDUP_MAX) {
                List<Map.Entry<String, Long>> entries = new ArrayList<>(lessonHintInjected.entrySet());
                entries.sort(Map.Entry.comparingByValue());
                int removeCount = entries.size() / 2;
                for (int i = 0; i < removeCount; i++) {
                    lessonHintInjected.remove(entries.get(i).getKey());
                }
            }
        }
        return true;
    }

    /**
     * 从 tool_calls 数组中按 toolCallId 找到对应的 arguments 字符串
     */
    public static String findArgumentsForToolCall(JsonNode completeToolCalls, String toolCallId) {
        if (completeToolCalls == null || !completeToolCalls.isArray() || toolCallId == null) {
            return null;
        }
        for (JsonNode call : completeToolCalls) {
            if (toolCallId.equals(call.path("id").asText())) {
                return call.path("function").path("arguments").asText(null);
            }
        }
        return null;
    }

    // ===== F3 被动反馈：注入追踪与自动验证 =====

    /**
     * 登记追踪：SOLUTION 类型经验注入成功后，记录该会话该经验（含计数基线）。
     * 只有「解法」被注入才登记（引导≠应用，不自动验证）。
     */
    public void trackLessonInjected(Long conversationId, LessonSearchService.LessonHint hint) {
        if (conversationId == null || hint == null || hint.lessonId == null) {
            return;
        }
        // P1-2：登记前做容量治理（超上限清最旧一半），防异常中断残留导致内存膨胀
        enforceLessonTrackCapacity();
        lessonTrackTable
                .computeIfAbsent(conversationId, k -> new ConcurrentHashMap<>())
                .put(hint.lessonId, new LessonTrackEntry(hint.lessonId, hint.errorSignature,
                        hint.baselineSuccess, hint.baselineFail));
        log.debug("F3 追踪登记: conversationId={}, lessonId={}, signature={}",
                conversationId, hint.lessonId, hint.errorSignature);
    }

    /**
     * 追踪表容量治理（P1-2）：总条目超过上限时，按注入时间清掉最旧的一半。
     * 只清「仍在追踪中」的条目（会话早该结束却还挂着，最可能是异常中断残留）。
     * P3 优化：移除时直捣所属会话 map（避免对全部会话做无谓遍历），并顺手清理空壳会话。
     */
    private void enforceLessonTrackCapacity() {
        int total = countTrackEntries();
        if (total <= LESSON_TRACK_MAX_ENTRIES) {
            return;
        }
        // 收集所有条目（带所属会话 map），按注入时间排序
        List<TrackRef> refs = new ArrayList<>();
        for (ConcurrentHashMap<Long, LessonTrackEntry> m : lessonTrackTable.values()) {
            for (Map.Entry<Long, LessonTrackEntry> le : m.entrySet()) {
                refs.add(new TrackRef(m, le.getKey(), le.getValue()));
            }
        }
        refs.sort(Comparator.comparingLong(r -> r.entry.injectTime));
        int removeCount = refs.size() / 2;
        for (int i = 0; i < removeCount; i++) {
            TrackRef r = refs.get(i);
            r.sessionMap.remove(r.lessonId, r.entry); // 按实例移除，避免误删同 id 的新条目
        }
        // 清理空壳会话 Map（与定时清理一致，防空壳会话残留）
        lessonTrackTable.entrySet().removeIf(e -> e.getValue().isEmpty());
        log.warn("F3 追踪表超容量（{} > {}），已清理最旧 {} 条", total, LESSON_TRACK_MAX_ENTRIES, removeCount);
    }

    /** 追踪条目引用（容量治理排序用）：条目 + 所属会话 map + 条目 key */
    private static class TrackRef {
        final ConcurrentHashMap<Long, LessonTrackEntry> sessionMap;
        final Long lessonId;
        final LessonTrackEntry entry;

        TrackRef(ConcurrentHashMap<Long, LessonTrackEntry> sessionMap,
                 Long lessonId, LessonTrackEntry entry) {
            this.sessionMap = sessionMap;
            this.lessonId = lessonId;
            this.entry = entry;
        }
    }

    /**
     * 每轮工具结果检查（F3）：本轮失败项若与追踪中的经验「同错误签名」，判为经验无效 →
     * 自动 feedback(false) 并从追踪移除（客观事实，优先级最高，不依赖 baseline）。
     * 调用点：自动/手动路径的工具结果回填后（与注入逻辑并列）。
     */
    public void checkLessonTracking(Long conversationId,
                                    List<ToolExecutor.ToolCallResult> toolResults,
                                    JsonNode completeToolCalls) {
        if (conversationId == null || lessonRecordService == null || failureNormalizer == null) {
            return;
        }
        ConcurrentHashMap<Long, LessonTrackEntry> sessionTracks = lessonTrackTable.get(conversationId);
        if (sessionTracks == null || sessionTracks.isEmpty()) {
            return;
        }
        try {
            for (ToolExecutor.ToolCallResult result : toolResults) {
                if (result == null || !result.isError()) {
                    continue;
                }
                String argumentsJson = findArgumentsForToolCall(completeToolCalls, result.getToolCallId());
                FailureNormalizer.NormalizedFailure nf = failureNormalizer.normalize(
                        result.getToolName(), argumentsJson, result.getContent());
                // P1-1：改用「无项目签名」重算——与 LessonHint.errorSignature（crossProjectSignature）
                // 同算法，保证全局池经验（__global__ 前缀入库签名）也能命中「再次失败 → 判无效」
                String curSignature = failureNormalizer.fingerprintNoProject(nf);
                if (curSignature == null || curSignature.isBlank()) {
                    continue;
                }
                // 与追踪条目比对错误签名（无项目签名：tool|category|code|paramsHash）
                for (LessonTrackEntry entry : sessionTracks.values()) {
                    if (curSignature.equals(entry.errorSignature)) {
                        // 同坑再次失败 → 经验无效（客观事实，即使 LLM 之前反馈过也以再次失败为准）
                        lessonRecordService.feedbackLesson(entry.lessonId, false);
                        sessionTracks.remove(entry.lessonId);
                        log.info("F3 自动反馈(无效): conversationId={}, lessonId={}, signature={}",
                                conversationId, entry.lessonId, curSignature);
                    }
                }
            }
        } catch (Exception e) {
            log.warn("F3 每轮检查失败（不影响主流程）: {}", e.getMessage());
        }
    }

    /**
     * 工具循环结束清算（F3）：会话结束时对剩余追踪条目自动验证。
     * baseline 对比防冲突：LLM 已主动 feedback（success/fail 计数比基线变化）→ 跳过；
     * 计数无变化 → 默认有效 → 自动 feedback(true)。
     * 语义：注入解法后直到会话结束都没再犯同样的错 ≈ 经验有效。
     * P3-8：清算路径不再受 TTL 限制（会话正常结束就该立即清算），
     * TTL 只由后台定时任务兜底清理异常中断的残留条目。
     */
    public void settleLessonTracking(Long conversationId) {
        if (conversationId == null || lessonRecordService == null) {
            return;
        }
        ConcurrentHashMap<Long, LessonTrackEntry> sessionTracks = lessonTrackTable.remove(conversationId);
        if (sessionTracks == null || sessionTracks.isEmpty()) {
            return;
        }
        for (LessonTrackEntry entry : sessionTracks.values()) {
            try {
                Lesson current = lessonRecordService.getLesson(entry.lessonId).orElse(null);
                if (current == null) {
                    continue; // 经验已被删除
                }
                int curSuccess = current.getSuccessCount() == null ? 0 : current.getSuccessCount();
                int curFail = current.getFailCount() == null ? 0 : current.getFailCount();
                if (curSuccess != entry.baselineSuccess || curFail != entry.baselineFail) {
                    // LLM 已主动反馈过（计数变化）→ 不重复记账
                    log.debug("F3 清算跳过（LLM 已主动反馈）: lessonId={}", entry.lessonId);
                    continue;
                }
                lessonRecordService.feedbackLesson(entry.lessonId, true);
                log.info("F3 自动反馈(有效): conversationId={}, lessonId={}", conversationId, entry.lessonId);
            } catch (Exception e) {
                log.warn("F3 清算单条失败（不影响其余）: lessonId={}, err={}", entry.lessonId, e.getMessage());
            }
        }
    }

    /**
     * P0-4：中断出口清理（只清理不判账）——会话异常/中断时移除该会话的注入追踪，
     * 不自动判有效（避免「未完成即判有效」的假阳性），也不留残留到 TTL 兜底前
     * 被后续失败误判为「再犯」（防误伤）。
     */
    public void clearLessonTracking(Long storageConversationId) {
        if (storageConversationId != null) {
            lessonTrackTable.remove(storageConversationId);
        }
    }

    /**
     * P1-D：把本会话「LLM 主动 search 命中」并入 F3 追踪表（工具线程经会话队列投递；
     * 已追踪过的条目保留原有基线，不覆盖）。登记后由既有「再犯检查/结束清算」自动验证。
     */
    public void drainSearchHitsToTrack(Long conversationId, Long storageConversationId) {
        if (conversationId == null || storageConversationId == null || lessonRecordService == null) {
            return;
        }
        List<LessonSearchService.SearchHitTrack> hits = lessonSearchService.drainSearchHits(conversationId);
        if (hits.isEmpty()) {
            return;
        }
        ConcurrentHashMap<Long, LessonTrackEntry> sessionTracks =
                lessonTrackTable.computeIfAbsent(storageConversationId, k -> new ConcurrentHashMap<>());
        for (LessonSearchService.SearchHitTrack h : hits) {
            if (h.lessonId == null || h.errorSignature == null || h.errorSignature.isBlank()) {
                continue;
            }
            sessionTracks.putIfAbsent(h.lessonId,
                    new LessonTrackEntry(h.lessonId, h.errorSignature, h.baselineSuccess, h.baselineFail));
            log.info("search 命中并入 F3 追踪: conversationId={}, lessonId={}", storageConversationId, h.lessonId);
        }
    }

    /**
     * F3 后台兜底清理（P1-2）：定时扫描追踪表，清除超过 TTL 的残留条目。
     * 会话正常结束由 {@link #settleLessonTracking(Long)} 即时清算，本任务只兜底异常中断
     * （服务崩溃、流中断、会话未正常结束）留下的过期条目，防内存膨胀。
     * 每 5 分钟执行一次（调度点保留在中枢的 @Scheduled 方法上）；全程 try-catch，失败不影响主流程。
     */
    public void cleanExpiredLessonTracks() {
        try {
            long cutoff = System.currentTimeMillis() - LESSON_TRACK_TTL_MS;
            int removed = 0;
            for (ConcurrentHashMap<Long, LessonTrackEntry> m : lessonTrackTable.values()) {
                java.util.Iterator<LessonTrackEntry> it = m.values().iterator();
                while (it.hasNext()) {
                    LessonTrackEntry e = it.next();
                    if (e.injectTime < cutoff) {
                        it.remove();
                        removed++;
                    }
                }
            }
            // 清理空的会话 Map，避免空壳会话残留
            lessonTrackTable.entrySet().removeIf(e -> e.getValue().isEmpty());
            if (removed > 0) {
                log.info("F3 定时清理过期追踪: 清理 {} 条, 剩余会话数={}, 剩余条目数={}",
                        removed, lessonTrackTable.size(), countTrackEntries());
            }
        } catch (Exception e) {
            log.warn("F3 定时清理失败（不影响主流程）: {}", e.getMessage());
        }
    }

    /** 统计追踪表总条目数（供日志/容量治理使用） */
    private int countTrackEntries() {
        int total = 0;
        for (ConcurrentHashMap<Long, LessonTrackEntry> m : lessonTrackTable.values()) {
            total += m.size();
        }
        return total;
    }
}
