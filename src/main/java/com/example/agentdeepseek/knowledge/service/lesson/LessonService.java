package com.example.agentdeepseek.knowledge.service.lesson;

import com.example.agentdeepseek.knowledge.mapper.LessonMapper;
import com.example.agentdeepseek.knowledge.mapper.LessonRuleMapper;
import com.example.agentdeepseek.knowledge.model.entity.Lesson;
import com.example.agentdeepseek.knowledge.support.LessonMergeSelector;
import com.example.agentdeepseek.knowledge.support.LessonParams;
import com.example.agentdeepseek.knowledge.support.OsDetector;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.util.DigestUtils;

import java.nio.charset.StandardCharsets;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * 踩坑经验服务
 * 核心能力：
 * 1. 写入查重（error_signature 指纹去重，同坑不重复入库）
 * 2. 三级确定性检索漏斗（硬过滤 → 参数等值比对 → LIKE 兜底）
 * 3. 反馈闭环（成功转正 / 连续失败自动隐藏）
 *
 * 设计原则：踩坑经验是「确定性知识」，检索靠结构化字段精确匹配，
 * 不引入向量语义（参数差一个值就是两条不同的坑，向量反而分不清）。
 */
@Slf4j
@Service
public class LessonService {



    private final LessonMapper lessonMapper;
    private final FailureNormalizer normalizer;
    private final ObjectMapper objectMapper;
    /** P0：LLM 语义归一化兜底（指标：LLM 调用/缓存命中/回写次数） */
    private final LessonNormalizerService normalizerService;
    /** P2：规则自学习表（看板统计候选/转正数 + 惰性淘汰） */
    private final LessonRuleMapper ruleMapper;
    /** P0-1：检索排序器（相关度优先的加权总分；关闭时回退旧的环境兼容排序） */
    private final LessonRanker ranker;
    /** P0-2：查询侧同义扩展（中文描述 ↔ 英文报错的跨语言召回） */
    private final QueryAliasExpander aliasExpander;
    /** P2：规则表容量上限（超限时淘汰「候选+从未被提取命中」的最旧规则；替代时间淘汰） */
    @org.springframework.beans.factory.annotation.Value("${lesson.rule.max-size:10000}")
    private long ruleMaxSize;

    public LessonService(LessonMapper lessonMapper, FailureNormalizer normalizer, ObjectMapper objectMapper,
                         LessonNormalizerService normalizerService, LessonRuleMapper ruleMapper,
                         LessonRanker ranker, QueryAliasExpander aliasExpander) {
        this.lessonMapper = lessonMapper;
        this.normalizer = normalizer;
        this.objectMapper = objectMapper;
        this.normalizerService = normalizerService;
        this.ruleMapper = ruleMapper;
        this.ranker = ranker;
        this.aliasExpander = aliasExpander;
    }

    // ============================================================
    // 写入：指纹去重，同坑不重复入库
    // ============================================================

    /**
     * 记录结果：含入库经验、是否新增、是否发生解法合并（供调用方区分三种情况）
     */
    public static class RecordResult {
        public final Lesson lesson;
        /** true=本次新增入库；false=同坑已存在（hit_count+1 后返回已有记录） */
        public final boolean created;
        /** true=旧草稿无解法，已用新记录的解法/根因等补全（F2 解法合并） */
        public final boolean merged;

        public RecordResult(Lesson lesson, boolean created, boolean merged) {
            this.lesson = lesson;
            this.created = created;
            this.merged = merged;
        }
    }

    /**
     * 记录一条踩坑经验。
     * 同指纹（同项目+同工具+同错误码+同参数）已存在时：不新增行，命中次数 +1，返回已有记录。
     * 默认类型 FAILURE（失败经验）。
     *
     * @return 入库（或命中已有）的 lesson，含 id
     */
    public Lesson recordLesson(String projectKey, String toolName, String errorCategory, String errorCode,
                               String symptom, String rootCause, String solution,
                               String paramsJson, String applicableCond, String keywords,
                               String source) {
        return recordLessonWithResult(projectKey, toolName, errorCategory, errorCode,
                symptom, rootCause, solution, paramsJson, applicableCond, keywords, source,
                null, null).lesson;
    }

    /**
     * 记录一条踩坑经验（返回是否新增/是否合并标志，供 LLM 工具区分「新建/合并/仅命中」）。
     * 并发安全：insert 时捕获唯一键冲突（两个线程同时先查后插的竞态），降级为查已有记录。
     * F2 解法合并：去重命中且「旧记录无解法、新记录有解法」时，用新内容补全旧草稿（只补空，不覆盖）。
     * <p>
     * P1 指纹分叉：type=DETOUR（弯路经验）时指纹 = md5(projectKey|detour|normalizedGoal)，
     * 与 FAILURE 的工具维度指纹分叉（goal 维度去重），互不影响。
     *
     * @param type 经验类型：Lesson.TYPE_FAILURE（默认）/ Lesson.TYPE_DETOUR；null/空白按 FAILURE
     * @param goal DETOUR 专用：任务目标（检索维度 + 指纹维度）；FAILURE 忽略
     */
    public RecordResult recordLessonWithResult(String projectKey, String toolName, String errorCategory, String errorCode,
                                               String symptom, String rootCause, String solution,
                                               String paramsJson, String applicableCond, String keywords,
                                               String source, String type, String goal) {
        if (projectKey == null || projectKey.isBlank()) projectKey = normalizer.extractProjectKey();
        if (toolName == null || toolName.isBlank()) toolName = "unknown";
        // P3-5：空解法统一写占位符（与 LessonRecorder 自动捕获通道一致），
        // 保证 hasUsableSolution()/newHasSolution 对「无解法记录」的判定口径统一
        if (solution == null || solution.isBlank()) solution = Lesson.PLACEHOLDER_SOLUTION;
        String category = errorCategory == null || errorCategory.isBlank() ? "OTHER" : errorCategory;
        // P1-B：错误码 canonical 化（同义码归一——如 CMD_ENCODING_MISMATCH → CMD_ENCODING；防同坑多码碎片）
        String code = normalizer.canonicalizeCode(errorCode == null || errorCode.isBlank() ? "UNKNOWN" : errorCode);
        // P1：类型归一化（null/空白 → FAILURE；未知值 → FAILURE 防污染）
        String effType = Lesson.TYPE_DETOUR.equals(type) ? Lesson.TYPE_DETOUR : Lesson.TYPE_FAILURE;

        // L2 修复：params 统一归一化（校验格式 + 按 name 排序 + value 截断），
        // 保证自动捕获（FailureNormalizer）与手动记录（LLM）跨通道指纹一致
        String normalizedParams = LessonParams.normalize(paramsJson, objectMapper);

        // 组装归一化结果用于指纹（FAILURE 走工具维度；DETOUR 走 goal 维度分叉）
        FailureNormalizer.NormalizedFailure nf = new FailureNormalizer.NormalizedFailure();
        nf.toolName = toolName;
        nf.errorCategory = category;
        nf.errorCode = code;
        nf.paramsJson = normalizedParams;
        String signature;
        if (Lesson.TYPE_DETOUR.equals(effType)) {
            signature = detourFingerprint(projectKey, goal);
        } else {
            signature = normalizer.fingerprint(projectKey, nf);
        }

        // 新记录内容（用于可能的合并）
        String newSolution = truncate(solution, 2048);
        String newRootCause = (rootCause == null || rootCause.isBlank()) ? null : truncate(rootCause, 1024);
        String newParams = "[]".equals(normalizedParams) ? null : normalizedParams;
        String newCond = (applicableCond == null || applicableCond.isBlank()) ? null : truncate(applicableCond, 512);
        String newKeywords = (keywords == null || keywords.isBlank()) ? null : truncate(keywords, 512);
        // L2：DETOUR 目标（检索维度，合并时补全空 goal 用）
        String newGoal = (goal == null || goal.isBlank()) ? null : truncate(goal, 256);
        boolean newHasSolution = newSolution != null && !newSolution.isBlank()
                && !Lesson.PLACEHOLDER_SOLUTION.equals(newSolution.trim());

        Optional<Lesson> existing = lessonMapper.selectBySignature(signature);
        if (existing.isPresent()) {
            Lesson hit = existing.get();
            lessonMapper.incrementHitCount(hit.getId(), LocalDateTime.now());
            // F2 解法合并：旧记录无可用解法、新记录有解法 → 用新内容补全旧草稿（只补空，不覆盖）
            // L2：DETOUR goal 补全（旧 goal 空、新 goal 非空）
            boolean merged = mergeIfDraft(hit, newHasSolution, newRootCause, newSolution, newParams,
                    newCond, newKeywords, newGoal, signature);
            if (merged) {
                hit = lessonMapper.selectById(hit.getId()).orElse(hit);
            }
            log.info("踩坑经验去重命中: id={}, signature={}, merged={}", hit.getId(), signature, merged);
            return new RecordResult(hit, false, merged);
        }

        LocalDateTime now = LocalDateTime.now();
        Lesson lesson = new Lesson();
        lesson.setProjectKey(projectKey);
        lesson.setToolName(toolName);
        lesson.setErrorCategory(category);
        lesson.setErrorCode(code);
        lesson.setErrorSignature(signature);
        lesson.setSymptom(symptom == null ? "" : truncate(symptom, 512));
        lesson.setRootCause(newRootCause == null ? "" : newRootCause);
        lesson.setSolution(newSolution);
        lesson.setParamsJson(normalizedParams);
        lesson.setApplicableCond(newCond == null ? "" : newCond);
        lesson.setKeywords(newKeywords == null ? "" : newKeywords);
        lesson.setStatus(Lesson.STATUS_DRAFT); // 自动捕获/新记录一律先入草稿，验证后转正
        lesson.setSource(source == null ? Lesson.SOURCE_AUTO : source);
        lesson.setHitCount(0);
        lesson.setSuccessCount(0);
        lesson.setFailCount(0);
        // P1：类型与目标（DETOUR 弯路经验维度）
        lesson.setType(effType);
        lesson.setGoal(Lesson.TYPE_DETOUR.equals(effType) ? (goal == null ? "" : truncate(goal, 256)) : null);
        // P2：环境参数（记录时自动附加当前 os，供检索异环境降权；env 不参与指纹）
        lesson.setEnvParams(buildEnvParams());
        lesson.setCreatedAt(now);
        lesson.setUpdatedAt(now);

        try {
            lessonMapper.insert(lesson);
            log.info("踩坑经验入库: id={}, project={}, tool={}, category={}, code={}",
                    lesson.getId(), projectKey, toolName, category, code);
            return new RecordResult(lesson, true, false);
        } catch (DuplicateKeyException e) {
            // M2 修复：并发竞态（两线程同时先查后插）→ 唯一键冲突，降级为查已有记录
            log.info("踩坑经验并发去重命中（DuplicateKey）: signature={}", signature);
            Optional<Lesson> concurrent = lessonMapper.selectBySignature(signature);
            if (concurrent.isPresent()) {
                Lesson hit = concurrent.get();
                lessonMapper.incrementHitCount(hit.getId(), LocalDateTime.now());
                boolean merged = mergeIfDraft(hit, newHasSolution, newRootCause, newSolution, newParams,
                        newCond, newKeywords, newGoal, signature);
                if (merged) {
                    hit = lessonMapper.selectById(hit.getId()).orElse(hit);
                }
                return new RecordResult(hit, false, merged);
            }
            throw e; // 理论不可达：冲突必然能查到已有记录
        }
    }

    /**
     * F2 解法合并（P2-3 提取，正常命中与 DuplicateKey 竞态命中共用）：
     * 旧记录无可用解法、新记录有解法 → 用新内容补全旧草稿（只补空，不覆盖）。
     * L2：DETOUR 检索维度精化——旧 goal 为空、新 goal 非空 → 补全（只补空不覆盖）。
     *
     * @return true=已用新内容补全旧草稿
     */
    private boolean mergeIfDraft(Lesson hit, boolean newHasSolution,
                                 String newRootCause, String newSolution, String newParams,
                                 String newCond, String newKeywords, String newGoal, String signature) {
        boolean updated = false;
        // F2：旧无可用解法、新有解法 → 补全
        if (!hit.hasUsableSolution() && newHasSolution) {
            lessonMapper.updateContent(hit.getId(), newRootCause, newSolution, newParams,
                    newCond, newKeywords, newGoal, LocalDateTime.now());
            log.info("踩坑经验解法合并: id={}, signature={}", hit.getId(), signature);
            updated = true;
        } else if (newGoal != null && (hit.getGoal() == null || hit.getGoal().isBlank())) {
            // L2：DETOUR 目标补全（旧 goal 空、新 goal 非空；F2 已合并解法时 goal 随 updateContent 一起补）
            lessonMapper.updateContent(hit.getId(), null, null, null, null, null,
                    newGoal, LocalDateTime.now());
            log.info("DETOUR goal 补全: id={}, goal={}", hit.getId(), newGoal);
            updated = true;
        }
        return updated;
    }

    // ============================================================
    // 检索：三级确定性漏斗
    // ============================================================












    // ============================================================
    // P0 检索增强：入口错误码归一化对齐 + 多词拆解模糊检索
    // ============================================================






    // ============================================================
    // P1-C：入库前浅查重（review 通道降压——相似合并优先于新建）
    // ============================================================

    /**
     * P1-C：同坑浅查重——同 project+tool+category+code 已有「项目内」条目时，
     * 把新提炼内容「补空合并」进既有条目（只补空不覆盖），返回合并目标；
     * 无既有条目返回 null（调用方走正常新建/签名去重）。
     * 用于高产的复盘通道：经验库中已有同类坑时不再新建条目，防碎片累积。
     */
    public Lesson mergeIntoExisting(String projectKey, String toolName, String category, String code,
                                    String rootCause, String solution, String paramsJson,
                                    String applicableCond, String keywords) {
        if (projectKey == null || projectKey.isBlank()) projectKey = normalizer.extractProjectKey();
        String pKey = projectKey;
        List<Lesson> existing = lessonMapper.selectByScope(pKey, toolName, category, code,
                        Lesson.TYPE_FAILURE, 5).stream()
                .filter(l -> pKey.equals(l.getProjectKey())) // 只合并项目内条目（不污染全局池）
                .collect(java.util.stream.Collectors.toList());
        if (existing.isEmpty()) {
            return null;
        }
        // 选合并目标：有可用解法优先 → 命中高 → id 小（P2：与 mergeGroup 共用 pickMergeTarget）
        Lesson target = LessonMergeSelector.pick(existing);
        // 只补空（不覆盖既有内容）
        String newRc = isBlankText(target.getRootCause()) && !isBlankText(rootCause) ? truncate(rootCause, 1024) : null;
        String newSol = !target.hasUsableSolution() && !isBlankText(solution)
                && !Lesson.PLACEHOLDER_SOLUTION.equals(solution.trim()) ? truncate(solution, 2048) : null;
        String newCond = isBlankText(target.getApplicableCond()) && !isBlankText(applicableCond)
                ? truncate(applicableCond, 512) : null;
        String newKw = isBlankText(target.getKeywords()) && !isBlankText(keywords) ? truncate(keywords, 512) : null;
        String normParams = LessonParams.normalize(paramsJson, objectMapper);
        String newParams = (isBlankText(target.getParamsJson()) || "[]".equals(target.getParamsJson()))
                && !"[]".equals(normParams) ? normParams : null;
        if (newRc != null || newSol != null || newCond != null || newKw != null || newParams != null) {
            lessonMapper.updateContent(target.getId(), newRc, newSol, newParams, newCond, newKw,
                    null, LocalDateTime.now());
            log.info("经验入库浅查重合并（补空）: targetId={}, tool={}, code={}", target.getId(), toolName, code);
            return lessonMapper.selectById(target.getId()).orElse(target);
        }
        log.info("经验入库浅查重命中（既有条目已完整，不新建）: targetId={}, tool={}, code={}",
                target.getId(), toolName, code);
        return target;
    }

    /** 空串/null 判定（浅查重补空用） */
    private boolean isBlankText(String s) {
        return s == null || s.isBlank();
    }

    // ============================================================
    // P1-D：LLM 主动 search 命中追踪（工具线程投递 → 主循环登记 F3）
    // ============================================================





    /**
     * P1：DETOUR 弯路经验指纹 = md5(projectKey|detour|normalizedGoal)。
     * goal 维度去重（同一目标的弯路经验只保留一条，方案迭代时 hit+1 合并）。
     * normalizedGoal：去标点/空白、转小写（M6 修复：不做长度截断——
     * 两个不同长目标若共享前 N 字符会被误合并（误合并丢信息比不合并更危险），完整哈希保准）。
     */
    private String detourFingerprint(String projectKey, String goal) {
        String normalizedGoal = normalizeGoal(goal);
        String raw = projectKey + "|detour|" + normalizedGoal;
        return DigestUtils.md5DigestAsHex(raw.getBytes(StandardCharsets.UTF_8));
    }

    /** 归一化 goal：去空白 + ASCII/全角/中文标点、转小写（M6 修复：不截断，完整哈希防误合并） */
    private String normalizeGoal(String goal) {
        if (goal == null) {
            return "";
        }
        // \p{Punct} 只覆盖 ASCII 标点，需补全角（\uFF00-\uFFEF：！＂等）与 CJK 标点（\u3000-\u303F：。、【】等）
        return goal.trim().toLowerCase()
                .replaceAll("[\\s\\p{Punct}\\u3000-\\u303F\\uFF00-\\uFFEF]+", "");
    }

    // ============================================================
    // P2 环境参数（记录时自动附加 os；检索异环境降权不淘汰，避免误杀通用经验）
    // ============================================================


    /** 构建环境参数 JSON（当前 os） */
    private String buildEnvParams() {
        try {
            ObjectNode node = objectMapper.createObjectNode();
            node.put("os", OsDetector.detect());
            return objectMapper.writeValueAsString(node);
        } catch (Exception e) {
            return "{\"os\":\"unknown\"}";
        }
    }




    // ============================================================
    // 反馈闭环
    // ============================================================

    /**
     * 反馈经验应用结果：
     * effective=true → success_count+1，草稿且成功≥2 次自动转正
     * effective=false → fail_count+1，连续失败≥5 次自动隐藏
     */
    public String feedbackLesson(Long id, boolean effective) {
        Optional<Lesson> exist = lessonMapper.selectById(id);
        if (exist.isEmpty()) {
            return "错误: 经验 ID=" + id + " 不存在，无法反馈。";
        }
        LocalDateTime now = LocalDateTime.now();
        Lesson lesson = exist.get();
        if (effective) {
            lessonMapper.feedbackSuccess(id, now);
        } else {
            lessonMapper.feedbackFail(id, now);
        }
        Lesson updated = lessonMapper.selectById(id).orElse(lesson);
        String outcome = effective
                ? "✅ 验证有效，成功次数 +1（累计 " + updated.getSuccessCount() + "）"
                : "❌ 验证无效，失败次数 +1（累计 " + updated.getFailCount() + "，连续失败 5 次自动隐藏）";
        String statusText;
        if (updated.getStatus() == Lesson.STATUS_ACTIVE) {
            statusText = "经验已转正为【有效】，后续检索将优先展示";
        } else if (updated.getStatus() == Lesson.STATUS_HIDDEN) {
            statusText = "经验已自动【隐藏】，不再参与检索";
        } else {
            int need = 2 - updated.getSuccessCount();
            statusText = "经验仍为【草稿】，再验证有效 " + Math.max(need, 0) + " 次即可转正";
        }
        return "经验 (ID:" + id + ") 反馈完成: " + outcome + "。" + statusText;
    }

    // ============================================================
    // 补全（LLM 模板提炼）：把自动捕获的草稿完善成「模板+变量」
    // ============================================================

    /**
     * 补全草稿经验内容。
     * 只更新非空字段，status 保持草稿（转正仍由反馈闭环驱动）。
     *
     * @return 补全结果提示文本
     */
    public String completeLesson(Long id, String rootCause, String solution,
                                 String paramsJson, String applicableCond, String keywords) {
        Optional<Lesson> exist = lessonMapper.selectById(id);
        if (exist.isEmpty()) {
            return "错误: 经验 ID=" + id + " 不存在，无法补全。";
        }
        Lesson lesson = exist.get();
        if ((rootCause == null || rootCause.isBlank())
                && (solution == null || solution.isBlank())
                && (paramsJson == null || paramsJson.isBlank())
                && (applicableCond == null || applicableCond.isBlank())
                && (keywords == null || keywords.isBlank())) {
            return "参数不足: complete 至少需要提供 root_cause / solution / params / applicable_cond / keywords 中的一项。";
        }
        // 空字符串视为不更新，null 也视为不更新（由调用方决定传什么）
        String effRootCause = (rootCause == null || rootCause.isBlank()) ? null : truncate(rootCause, 1024);
        String effSolution = (solution == null || solution.isBlank()) ? null : truncate(solution, 2048);
        // L2 修复：补全的 params 同样归一化，保证与自动捕获格式一致
        String effParams = (paramsJson == null || paramsJson.isBlank()) ? null : LessonParams.normalize(paramsJson, objectMapper);
        String effCond = (applicableCond == null || applicableCond.isBlank()) ? null : truncate(applicableCond, 512);
        String effKeywords = (keywords == null || keywords.isBlank()) ? null : truncate(keywords, 512);

        lessonMapper.updateContent(id, effRootCause, effSolution, effParams, effCond, effKeywords,
                null, LocalDateTime.now());
        Lesson updated = lessonMapper.selectById(id).orElse(lesson);

        StringBuilder sb = new StringBuilder();
        sb.append("✅ 经验 (ID:").append(id).append(") 已补全:\n");
        sb.append("  项目: ").append(updated.getProjectKey())
                .append(" | 工具: ").append(updated.getToolName())
                .append(" | [").append(updated.getErrorCategory()).append("] ")
                .append(updated.getErrorCode()).append("\n");
        if (updated.getRootCause() != null && !updated.getRootCause().isBlank()) {
            sb.append("  根因: ").append(updated.getRootCause()).append("\n");
        }
        if (updated.getSolution() != null && !updated.getSolution().isBlank()) {
            sb.append("  解法: ").append(updated.getSolution()).append("\n");
        }
        if (updated.getParamsJson() != null && !updated.getParamsJson().isBlank() && !"[]".equals(updated.getParamsJson())) {
            sb.append("  关键参数: ").append(updated.getParamsJson()).append("\n");
        }
        if (updated.getApplicableCond() != null && !updated.getApplicableCond().isBlank()) {
            sb.append("  适用条件: ").append(updated.getApplicableCond()).append("\n");
        }
        if (updated.getKeywords() != null && !updated.getKeywords().isBlank()) {
            sb.append("  关键词: ").append(updated.getKeywords()).append("\n");
        }
        sb.append("  状态: ").append(updated.getStatus() == Lesson.STATUS_ACTIVE ? "有效"
                : updated.getStatus() == Lesson.STATUS_HIDDEN ? "隐藏" : "草稿")
                .append("（补全不改变状态，转正仍靠 feedback 验证）");
        return sb.toString();
    }

    // ============================================================
    // 被动提示（供工具循环失败时自动注入，零常驻成本）
    // ============================================================







    private int nz(Integer v) {
        return v == null ? 0 : v;
    }

    // ============================================================
    // 列表（巡检/管理）
    // ============================================================


    // ============================================================
    // Phase 3：管理 API（分页 / 统计 / 删除）
    // ============================================================




    // ============================================================
    // P2：聚类查询 + 归并执行（管理页人工治理入口）
    // ============================================================






    // ============================================================
    // 工具方法
    // ============================================================

    /**
     * 查询单条经验详情。
     *
     * <p><b>与 {@link LessonAdminService#getLesson} 是同源实现</b>：对话引擎（反馈流程）已持有本服务，
     * 为一个 3 行查询去改那个 400KB 量级类的构造器不划算，所以这里保留一份。
     * 改动查询口径时两处必须同步。</p>
     */
    public Optional<Lesson> getLesson(Long id) {
        return id == null ? Optional.empty() : lessonMapper.selectById(id);
    }

    private String truncate(String s, int maxLen) {
        if (s == null) return "";
        return s.length() <= maxLen ? s : s.substring(0, maxLen);
    }
}
