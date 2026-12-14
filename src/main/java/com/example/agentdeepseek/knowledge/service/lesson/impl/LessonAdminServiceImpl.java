package com.example.agentdeepseek.knowledge.service.lesson.impl;

import com.example.agentdeepseek.knowledge.mapper.LessonMapper;
import com.example.agentdeepseek.knowledge.mapper.LessonRuleMapper;
import com.example.agentdeepseek.knowledge.model.entity.Lesson;
import com.example.agentdeepseek.knowledge.service.lesson.FailureNormalizer;
import com.example.agentdeepseek.knowledge.service.lesson.LessonAdminService;
import com.example.agentdeepseek.knowledge.service.lesson.LessonNormalizerService;
import com.example.agentdeepseek.knowledge.support.LessonMergeSelector;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Collectors;

/**
 * 经验库管理实现（批次 6c-1 从 LessonService 拆出）。
 *
 * <p>这批只搬「面向管理页面」的读写，不动检索与记录链路——那两条是经验库的核心，
 * 拆它们之前要先把护栏补齐。</p>
 */
@Slf4j
@Service
public class LessonAdminServiceImpl implements LessonAdminService {

    private final LessonMapper lessonMapper;
    private final FailureNormalizer normalizer;
    private final LessonNormalizerService normalizerService;
    private final LessonRuleMapper ruleMapper;

    /** 规则表容量上限（看板浏览时惰性淘汰「候选 + 从未被提取命中」的最旧规则） */
    @Value("${lesson.rule.max-size:10000}")
    private long ruleMaxSize;

    public LessonAdminServiceImpl(LessonMapper lessonMapper, FailureNormalizer normalizer,
                                  LessonNormalizerService normalizerService, LessonRuleMapper ruleMapper) {
        this.lessonMapper = lessonMapper;
        this.normalizer = normalizer;
        this.normalizerService = normalizerService;
        this.ruleMapper = ruleMapper;
    }

    @Override
    public String listLessons(String projectKey, int limit) {
        if (projectKey == null || projectKey.isBlank()) {
            projectKey = normalizer.extractProjectKey();
        }
        int capped = Math.max(1, Math.min(limit <= 0 ? 10 : limit, 20));
        List<Lesson> lessons = lessonMapper.selectRecent(projectKey, capped);
        if (lessons.isEmpty()) {
            return "📭 当前项目「" + projectKey + "」暂无踩坑经验。\n"
                    + "提示: 工具执行失败会自动捕获草稿经验，也可用 lesson action=record 主动记录。";
        }
        StringBuilder sb = new StringBuilder();
        sb.append("📚 当前项目「").append(projectKey).append("」经验库共 ").append(lessons.size())
                .append(" 条（按有效/命中排序）:\n");
        for (int i = 0; i < lessons.size(); i++) {
            Lesson l = lessons.get(i);
            String verified = l.getStatus() == Lesson.STATUS_ACTIVE
                    ? "✅已验证" : (l.getSuccessCount() + l.getFailCount() > 0 ? "⏳验证中" : "🆕新记录");
            sb.append("[").append(i + 1).append("] ID:").append(l.getId())
                    .append(" [").append(l.getErrorCategory()).append("/").append(l.getErrorCode()).append("] ")
                    .append(verified).append(", 命中").append(l.getHitCount())
                    .append("次, 有效").append(l.getSuccessCount()).append("/")
                    .append(l.getSuccessCount() + l.getFailCount()).append("\n");
            if (l.getSymptom() != null && !l.getSymptom().isBlank()) {
                String symptom = l.getSymptom();
                sb.append("  现象: ").append(symptom.length() > 100 ? symptom.substring(0, 100) + "…" : symptom).append("\n");
            }
            if (l.getSolution() != null && !l.getSolution().isBlank()) {
                String solution = l.getSolution();
                sb.append("  解法: ").append(solution.length() > 120 ? solution.substring(0, 120) + "…" : solution).append("\n");
            }
            sb.append("  工具: ").append(l.getToolName())
                    .append(" | 来源: ").append(l.getSource())
                    .append(" | 更新: ").append(l.getUpdatedAt()).append("\n");
        }
        sb.append("提示: 对某条经验可用 lesson action=search 查看完整内容，或 action=complete 补全草稿。");
        return sb.toString();
    }

    @Override
    public Map<String, Object> pageQuery(String projectKey, Integer status, String toolName,
                                         String errorCode, String type, Boolean zeroHit, int page, int size) {
        // 管理页面：projectKey 留空 = 查询全部项目（避免页面默认值与 LLM 记录用的项目名不一致而查不到）
        if (projectKey != null && projectKey.isBlank()) {
            projectKey = null;
        }
        int safePage = Math.max(page, 1);
        int safeSize = Math.max(1, Math.min(size <= 0 ? 10 : size, 100));
        int offset = (safePage - 1) * safeSize;

        List<Lesson> items = lessonMapper.selectPage(projectKey, status,
                (toolName == null || toolName.isBlank()) ? null : toolName,
                (errorCode == null || errorCode.isBlank()) ? null : errorCode,
                type, zeroHit, offset, safeSize);
        long total = lessonMapper.countByFilter(projectKey, status,
                (toolName == null || toolName.isBlank()) ? null : toolName,
                (errorCode == null || errorCode.isBlank()) ? null : errorCode,
                type, zeroHit);

        Map<String, Object> result = new HashMap<>();
        result.put("items", items);
        result.put("total", total);
        result.put("page", safePage);
        result.put("size", safeSize);
        return result;
    }

    @Override
    public Map<String, Object> getStats(String projectKey) {
        // 管理页面：projectKey 留空 = 统计全部项目（与 pageQuery 的查全部口径一致）
        if (projectKey != null && projectKey.isBlank()) {
            projectKey = null;
        }
        Map<String, Object> raw = lessonMapper.selectStats(projectKey, LocalDateTime.now().minusDays(7));

        long total = toLong(raw.get("total"));
        long totalSuccess = toLong(raw.get("total_success"));
        long totalFail = toLong(raw.get("total_fail"));
        long verified = totalSuccess + totalFail;

        Map<String, Object> stats = new HashMap<>();
        stats.put("projectKey", projectKey == null ? "all" : projectKey);
        stats.put("total", total);
        stats.put("draftCount", toLong(raw.get("draft_count")));
        stats.put("activeCount", toLong(raw.get("active_count")));
        stats.put("hiddenCount", toLong(raw.get("hidden_count")));
        stats.put("totalHits", toLong(raw.get("total_hits")));
        stats.put("totalSuccess", totalSuccess);
        stats.put("totalFail", totalFail);
        // 验证成功率（贝叶斯平滑，防除零）：已验证 ≥1 次的经验中有效的比例
        stats.put("successRate", verified == 0 ? 0.0 : Math.round(totalSuccess * 1000.0 / verified) / 10.0);
        stats.put("autoCount", toLong(raw.get("auto_count")));
        stats.put("llmCount", toLong(raw.get("llm_count")));
        stats.put("manualCount", toLong(raw.get("manual_count")));
        stats.put("recent7d", toLong(raw.get("recent_count")));
        // 归一化管线指标（规则通道增强 + LLM 兜底效果）
        stats.put("ruleMatchCount", normalizer.getRuleMatchCount());
        stats.put("normLlmCallCount", normalizerService.getLlmCallCount());
        stats.put("normCacheHitCount", normalizerService.getCacheHitCount());
        stats.put("normBackfillCount", normalizerService.getBackfillCount());
        // 规则自学习闭环（容量检查 + 候选/转正/使用度统计；使用度替代时间淘汰）
        try {
            long ruleTotal = ruleMapper.count();
            if (ruleTotal > ruleMaxSize) {
                int removed = ruleMapper.deleteUnusedCandidates((int) (ruleTotal - ruleMaxSize));
                if (removed > 0) {
                    log.info("看板触发规则容量淘汰未使用候选: {} 条", removed);
                }
            }
            stats.put("ruleTotalCount", ruleMapper.count());
            stats.put("ruleCandidateCount", ruleMapper.countCandidates());
            stats.put("ruleActiveCount", ruleMapper.countActive());
            stats.put("ruleMatchHitTotal", ruleMapper.sumMatchHits());
        } catch (Exception e) {
            log.debug("规则统计失败（不影响看板）: {}", e.getMessage());
            stats.put("ruleTotalCount", 0L);
            stats.put("ruleCandidateCount", 0L);
            stats.put("ruleActiveCount", 0L);
            stats.put("ruleMatchHitTotal", 0L);
        }
        return stats;
    }

    @Override
    public boolean deleteLesson(Long id) {
        if (id == null) {
            return false;
        }
        return lessonMapper.deleteById(id) > 0;
    }

    @Override
    public List<Map<String, Object>> listClusters(String projectKey, int limit) {
        if (projectKey != null && projectKey.isBlank()) {
            projectKey = null;
        }
        int capped = Math.max(1, Math.min(limit <= 0 ? 50 : limit, 200));
        return lessonMapper.selectClusterGroups(projectKey, capped);
    }

    @Override
    public String mergeGroup(String projectKey, String toolName, String errorCategory, String errorCode) {
        if (projectKey == null || projectKey.isBlank()
                || toolName == null || toolName.isBlank()
                || errorCategory == null || errorCategory.isBlank()
                || errorCode == null || errorCode.isBlank()) {
            return "参数不足：需要 projectKey / toolName / errorCategory / errorCode";
        }
        List<Lesson> group = lessonMapper.selectByScope(projectKey, toolName, errorCategory, errorCode,
                        null, 100).stream()
                .filter(l -> projectKey.equals(l.getProjectKey()))
                .collect(Collectors.toList());
        if (group.size() < 2) {
            return "无需合并：组内仅 " + group.size() + " 条";
        }
        Lesson main = LessonMergeSelector.pick(group);
        int sumHit = 0, sumSuccess = 0, sumFail = 0;
        for (Lesson l : group) {
            sumHit += nz(l.getHitCount());
            sumSuccess += nz(l.getSuccessCount());
            sumFail += nz(l.getFailCount());
        }
        // 先删非主（避免主记录更新签名时撞唯一索引）
        int removed = 0;
        for (Lesson l : group) {
            if (!l.getId().equals(main.getId())) {
                removed += lessonMapper.deleteById(l.getId());
            }
        }
        // 主记录：canonical 码 + 新指纹（与代码现行规则一致）+ 计数汇聚
        String canonCode = normalizer.canonicalizeCode(errorCode);
        FailureNormalizer.NormalizedFailure nf = new FailureNormalizer.NormalizedFailure();
        nf.toolName = toolName;
        nf.errorCategory = errorCategory;
        nf.errorCode = canonCode;
        nf.paramsJson = main.getParamsJson();
        String newSig = normalizer.fingerprint(projectKey, nf);
        lessonMapper.updateMerged(main.getId(), sumHit, sumSuccess, sumFail, canonCode, newSig, LocalDateTime.now());
        log.info("经验归并完成: project={}, tool={}, code={} → 保留 id={}, 合并 {} 条, hit {}→{}",
                projectKey, toolName, canonCode, main.getId(), removed, nz(main.getHitCount()), sumHit);
        return "已归并 " + group.size() + " 条 → 保留 ID:" + main.getId()
                + "（删除 " + removed + " 条，命中汇聚为 " + sumHit + "）";
    }

    @Override
    public Optional<Lesson> getLesson(Long id) {
        return id == null ? Optional.empty() : lessonMapper.selectById(id);
    }

    // ==================== 内部辅助 ====================

    private int nz(Integer v) {
        return v == null ? 0 : v;
    }

    private long toLong(Object value) {
        if (value == null) {
            return 0L;
        }
        if (value instanceof Number number) {
            return number.longValue();
        }
        try {
            return Long.parseLong(value.toString());
        } catch (NumberFormatException e) {
            return 0L;
        }
    }
}