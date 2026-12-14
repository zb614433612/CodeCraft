package com.example.agentdeepseek.knowledge.service.lesson.impl;

import java.time.LocalDateTime;
import java.util.Comparator;
import java.util.LinkedHashSet;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.example.agentdeepseek.knowledge.mapper.LessonMapper;
import com.example.agentdeepseek.knowledge.model.entity.Lesson;
import com.example.agentdeepseek.knowledge.service.lesson.FailureNormalizer;
import com.example.agentdeepseek.knowledge.support.LessonParams;
import com.example.agentdeepseek.knowledge.service.lesson.LessonRanker;
import com.example.agentdeepseek.knowledge.service.lesson.LessonSearchService;
import com.example.agentdeepseek.knowledge.service.lesson.QueryAliasExpander;
import com.example.agentdeepseek.knowledge.support.KeywordSplitter;
import com.example.agentdeepseek.knowledge.support.OsDetector;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 经验检索实现（批次 6c-2 从 LessonService 拆出）。
 *
 * <p>只读链路：三级确定性漏斗（硬过滤 → 参数等值比对 → LIKE 兜底）+ 相关度排序 + 双通道被动提示。
 * 不参与写入闭环，所以可以和记录/反馈链路独立演进。</p>
 */
@Slf4j
@Service
public class LessonSearchServiceImpl implements LessonSearchService {

    private final LessonMapper lessonMapper;
    private final FailureNormalizer normalizer;
    private final ObjectMapper objectMapper;
    private final LessonRanker ranker;
    private final QueryAliasExpander aliasExpander;

    /** 待登记队列：conversationId（原始）→ 命中引用列表；工具线程写入，主循环 drain */
    private final Map<Long, List<SearchHitTrack>> pendingSearchTracks = new ConcurrentHashMap<>();

    public LessonSearchServiceImpl(LessonMapper lessonMapper, FailureNormalizer normalizer,
                                   ObjectMapper objectMapper, LessonRanker ranker,
                                   QueryAliasExpander aliasExpander) {
        this.lessonMapper = lessonMapper;
        this.normalizer = normalizer;
        this.objectMapper = objectMapper;
        this.ranker = ranker;
        this.aliasExpander = aliasExpander;
    }

    /**
     * 三级漏斗检索（P0/P1 增强版）：
     * ① 硬过滤（project_key 必填 + tool_name/error_code 精确匹配，错误码先归一化+别名对齐）
     * ② 参数等值比对（候选非空时过滤；宽松策略——不符不淘汰）
     * ③ 模糊兜底（多词拆解 OR + 大小写不敏感 + 词命中数精排）
     *
     * @param paramsJson 当前场景参数 [{name,value},...]，可为 null
     * @param type       经验类型过滤：Lesson.TYPE_DETOUR / Lesson.TYPE_FAILURE / null=全部（P1）
     * @return 格式化检索结果文本（供 LLM 直接阅读）
     */
    @Override
    public String searchLessons(String projectKey, String toolName, String errorCode,
                                String keyword, String paramsJson, String type) {
        return doSearch(projectKey, toolName, errorCode, keyword, paramsJson, type, false).text;
    }

    /**
     * P1-D：LLM 主动 search 专用入口——在结果文本之上附带「命中引用」（有解法的 Top 条目），
     * 供 LessonTool 经 ToolContext 会话通道投递、主循环并入 F3 追踪（检索采用后自动验证）。
     */
    @Override
    public SearchOutcome searchLessonsForTool(String projectKey, String toolName, String errorCode,
                                              String keyword, String paramsJson, String type) {
        return doSearch(projectKey, toolName, errorCode, keyword, paramsJson, type, true);
    }

    private SearchOutcome doSearch(String projectKey, String toolName, String errorCode,
                                   String keyword, String paramsJson, String type, boolean collectHits) {
        if (projectKey == null || projectKey.isBlank()) projectKey = normalizer.extractProjectKey();
        String tool = (toolName == null || toolName.isBlank()) ? null : toolName;
        String rawCode = (errorCode == null || errorCode.isBlank()) ? null : errorCode;
        String kw = (keyword == null || keyword.isBlank()) ? null : keyword;
        // P1：type 归一化（未知值视为不过滤）
        String effType = Lesson.TYPE_DETOUR.equals(type) || Lesson.TYPE_FAILURE.equals(type) ? type : null;

        // P0-1：检索入口 error_code 归一化对齐（LLM 常传原始报错文本/异常类名，与库内归一化短码体系错位）：
        //  ① 先经归一化管线转换（"command not found" → CMD_NOT_FOUND，与入库端同一体系）
        //  ② 转换不出稳定短码时禁用精确码维度，原文交给模糊兜底
        String normalizedCode = rawCode == null ? null : normalizeQueryErrorCode(tool, rawCode);
        boolean codeUsable = normalizedCode != null && !"UNKNOWN".equalsIgnoreCase(normalizedCode);
        String exactCode = codeUsable ? normalizedCode : null;

        // 第一级：硬过滤
        // P2 修复：DETOUR 弯路经验的检索维度是 goal/keywords（无错误码维度），直接走模糊检索
        // P0-3 修复：不再用「整串 LIKE」（自然语言长句与 goal 短句必然失配），改走拆词 OR 匹配
        // M2 修复：DETOUR 检索忽略 tool 维度（DETOUR 记录 tool_name='detour'，
        // 传 tool_name 会被 selectFuzzy 的 AND tool_name 过滤掉导致恒空）
        List<Lesson> candidates;
        if (Lesson.TYPE_DETOUR.equals(effType)) {
            candidates = (kw != null)
                    ? fuzzySearch(projectKey, null, kw, effType, FUZZY_SEARCH_LIMIT)
                    : List.of();
        } else {
            candidates = exactCode != null
                    ? lessonMapper.selectByScope(projectKey, tool, null, exactCode, effType, SEARCH_LIMIT)
                    : List.of();
            // P0-1②：原文再试一次精确（覆盖「LLM 直接传库内短码——字典不识别短码字面」与大小写差异）
            if (candidates.isEmpty() && rawCode != null
                    && (exactCode == null || !rawCode.equals(exactCode))) {
                candidates = lessonMapper.selectByScope(projectKey, tool, null, rawCode, effType, SEARCH_LIMIT);
            }
        }

        // 第二级：参数等值比对（候选非空时执行；DETOUR 无参数维度，跳过）
        if (!candidates.isEmpty() && !Lesson.TYPE_DETOUR.equals(effType)) {
            List<Lesson> filtered = filterByParams(candidates, paramsJson);
            if (!filtered.isEmpty()) {
                candidates = filtered;
            }
            // 若参数过滤后为空：保留原候选展示（宽松策略——参数不符不淘汰，交由 LLM 结合「适用条件」判断）
        }

        // 第三级：模糊兜底 + 补足
        // P0：多词 OR；kw 为空时用原始 error_code 文本兜底，不再直接「未找到」
        // P1-1：精确码命中不足 Top-K 时也要补跑模糊——旧实现只在精确命中为 0 才补，
        //       导致「只命中 1 条」时结果集里永远排不出第 2、3 名备选（漏斗漏点）
        if (!Lesson.TYPE_DETOUR.equals(effType) && candidates.size() < RESULT_TOP_K) {
            String fuzzyKw = kw != null ? kw : rawCode;
            if (fuzzyKw != null) {
                candidates = mergeById(candidates,
                        fuzzySearch(projectKey, tool, fuzzyKw, effType, FUZZY_SEARCH_LIMIT));
            }
        }

        if (candidates.isEmpty()) {
            return new SearchOutcome("📭 未找到匹配的踩坑经验。可尝试：\n"
                    + "  1. 减少过滤条件（不传 tool_name / error_code，只传 keyword）\n"
                    + "  2. 用更通用的关键词（如错误码、异常类名、报错关键字）\n"
                    + "  3. 这是新坑的话，可用 lesson action=record 记录，后续遇到就能查到", List.of());
        }

        // P0-1：相关度优先的加权总分排序（环境兼容从「一票否决」降为轻量加分项）后截取 Top-K
        List<LessonRanker.RankedLesson> ranked = rankCandidates(candidates,
                buildRankContext(exactCode, rawCode, kw, paramsJson, projectKey));
        List<LessonRanker.RankedLesson> top = ranked.subList(0, Math.min(ranked.size(), RESULT_TOP_K));
        for (LessonRanker.RankedLesson item : top) {
            lessonMapper.incrementHitCount(item.lesson.getId(), LocalDateTime.now());
        }
        String text = buildResultText(top);
        if (!collectHits) {
            return new SearchOutcome(text, List.of());
        }
        // P1-D：收集命中引用（仅「有可用解法」条目——与 F3 SOLUTION 追踪语义一致）
        List<SearchHitTrack> hits = new ArrayList<>();
        for (LessonRanker.RankedLesson item : top) {
            Lesson l = item.lesson;
            if (l.hasUsableSolution()) {
                hits.add(new SearchHitTrack(l.getId(), crossProjectSignature(l),
                        nz(l.getSuccessCount()), nz(l.getFailCount())));
            }
        }
        return new SearchOutcome(text, hits);
    }

    /**
     * P0-1：构造排序入参（检索侧查询画像）。
     *
     * <p>code 候选集同时包含「归一化码」与「原始码」：LLM 有时直接传库内短码字面，
     * 归一化字典不认短码，两个形态都参与精确命中判定才不会漏掉强信号。
     * 长报错原文（&gt;80 字符）不参与比较——它永远不等于库内短码。</p>
     */
    private LessonRanker.RankContext buildRankContext(String exactCode, String rawCode, String keyword,
                                                      String paramsJson, String projectKey) {
        Set<String> codes = new LinkedHashSet<>();
        if (exactCode != null && !exactCode.isBlank()) {
            codes.add(exactCode);
        }
        if (rawCode != null && !rawCode.isBlank() && rawCode.length() <= 80) {
            codes.add(rawCode);
        }
        return new LessonRanker.RankContext(
                codes,
                queryWordsOf(keyword != null ? keyword : rawCode),
                parseParams(paramsJson),
                OsDetector.detect(),
                projectKey);
    }

    /**
     * P0-1：统一排序出口。
     *
     * <p>{@code lesson.ranker.enabled=false} 时回退旧的「环境兼容排序」，
     * 保证新排序出问题可以配置回滚，也方便做改前/改后 A/B 对比。</p>
     */
    private List<LessonRanker.RankedLesson> rankCandidates(List<Lesson> candidates, LessonRanker.RankContext ctx) {
        if (ranker != null && ranker.isEnabled()) {
            return ranker.rank(candidates, ctx);
        }
        sortByEnvCompat(candidates);
        List<LessonRanker.RankedLesson> fallback = new ArrayList<>(candidates.size());
        for (Lesson lesson : candidates) {
            fallback.add(new LessonRanker.RankedLesson(lesson, 0, 0, List.of()));
        }
        return fallback;
    }

    /** P1-1：按 id 合并去重（精确命中在前、模糊补充在后，保持先来顺序） */
    private List<Lesson> mergeById(List<Lesson> primary, List<Lesson> extra) {
        if (extra == null || extra.isEmpty()) {
            return primary;
        }
        if (primary == null || primary.isEmpty()) {
            return extra;
        }
        Set<Long> seen = new LinkedHashSet<>();
        List<Lesson> merged = new ArrayList<>(primary.size() + extra.size());
        for (Lesson lesson : primary) {
            if (lesson.getId() != null && seen.add(lesson.getId())) {
                merged.add(lesson);
            }
        }
        for (Lesson lesson : extra) {
            if (lesson.getId() != null && seen.add(lesson.getId())) {
                merged.add(lesson);
            }
        }
        return merged;
    }

    /**
     * 参数等值比对：对「两边都出现的参数名」，value 必须一致；
     * 只在一侧出现的参数不淘汰（未提供维度不参与判定）。
     */
    private List<Lesson> filterByParams(List<Lesson> lessons, String paramsJson) {
        Map<String, String> queryParams = parseParams(paramsJson);
        if (queryParams.isEmpty()) {
            return lessons; // 调用方没给参数维度，不做二级过滤
        }
        List<Lesson> kept = new ArrayList<>();
        for (Lesson lesson : lessons) {
            Map<String, String> lessonParams = parseParams(lesson.getParamsJson());
            boolean match = true;
            for (Map.Entry<String, String> entry : queryParams.entrySet()) {
                String lessonValue = lessonParams.get(entry.getKey());
                if (lessonValue != null && !lessonValue.equals(entry.getValue())) {
                    match = false; // 同名参数值不一致 → 淘汰（差一个参数就是两条不同的坑）
                    break;
                }
            }
            if (match) {
                kept.add(lesson);
            }
        }
        return kept;
    }

    private Map<String, String> parseParams(String paramsJson) {
        // P0-1：解析实现下沉到 LessonParams，与检索排序器共用同一口径
        // （参数过滤判「淘汰」，排序打分判「一致」，两处必须是同一份解析结果）
        return LessonParams.parse(paramsJson, objectMapper);
    }


    /**
     * L1 修复：转义 LIKE 通配符（% _ \），配合 Mapper 的 ESCAPE '\' 子句，
     * 防止用户输入 "100%" 之类关键词被当通配符全表匹配。
     */
    private String escapeLikeKeyword(String keyword) {
        if (keyword == null) return null;
        return keyword.replace("\\", "\\\\")
                .replace("%", "\\%")
                .replace("_", "\\_");
    }

    /**
     * P0-1：检索入口错误码归一化——LLM 传入的文本（原始报错/异常类名）经归一化管线
     * （规则表 → 字典 → 正则，与入库端同一体系）转为库内稳定短码。
     * 返回 "UNKNOWN"/null 表示无法转换（调用方禁用精确码维度，改用模糊兜底）。
     */
    private String normalizeQueryErrorCode(String toolName, String rawCode) {
        // P1-B：先走别名映射（LLM 可能直接传别名形态的码，如 HTTP_404_NOT_FOUND → HTTP_404）
        String canonical = normalizer.canonicalizeCode(rawCode);
        if (canonical != null && !canonical.equals(rawCode)) {
            return canonical;
        }
        try {
            FailureNormalizer.NormalizedFailure nf = normalizer.normalize(
                    toolName == null ? "" : toolName, null, rawCode);
            return nf == null ? null : nf.errorCode;
        } catch (Exception e) {
            log.debug("检索入口错误码归一化失败，按原文处理: {}", e.getMessage());
            return null;
        }
    }

    /**
     * P0-2：模糊检索封装——拆词 → 多词 OR 查询 → 按命中词数稳定排序。
     * 全链路大小写不敏感（SQL LOWER + 此处小写比对）；词内通配符已转义。
     */
    private List<Lesson> fuzzySearch(String projectKey, String toolName, String rawText, String type, int limit) {
        List<String> words = queryWordsOf(rawText);
        if (words.isEmpty()) {
            return List.of();
        }
        List<String> escaped = new ArrayList<>(words.size());
        for (String w : words) {
            escaped.add(escapeLikeKeyword(w));
        }
        List<Lesson> hits = lessonMapper.selectFuzzy(projectKey, toolName, escaped, type, limit);
        if (hits.size() > 1) {
            // 稳定排序：命中词数多者优先（同词数保持 SQL 排序：项目内 → 有效 → 命中数）
            hits.sort(Comparator.comparingInt((Lesson l) -> -countMatchedWords(l, words)));
        }
        return hits;
    }

    /**
     * P0-2：检索词 = 拆词 + 同义扩展（两层都在 SQL 之前完成）。
     * 拆词解决「长句整串 LIKE 必然失配」，扩展解决「中英术语不重合导致完全查不到」。
     */
    private List<String> queryWordsOf(String rawText) {
        List<String> base = KeywordSplitter.split(rawText);
        return aliasExpander == null ? base : aliasExpander.expand(base, rawText);
    }

    /** P0-2：统计经验文本（五字段）命中的查询词数（小写比对，与 SQL LOWER 语义一致；供相关度排序） */
    private int countMatchedWords(Lesson lesson, List<String> words) {
        String text = ((lesson.getSymptom() == null ? "" : lesson.getSymptom()) + "\n"
                + (lesson.getRootCause() == null ? "" : lesson.getRootCause()) + "\n"
                + (lesson.getSolution() == null ? "" : lesson.getSolution()) + "\n"
                + (lesson.getKeywords() == null ? "" : lesson.getKeywords()) + "\n"
                + (lesson.getGoal() == null ? "" : lesson.getGoal())).toLowerCase(Locale.ROOT);
        int count = 0;
        for (String w : words) {
            if (!w.isEmpty() && text.contains(w.toLowerCase(Locale.ROOT))) {
                count++;
            }
        }
        return count;
    }

    /** P1-D：工具线程投递 search 命中（LessonTool 经 ToolContext 取 conversationId 调用；best-effort，容量超限整体清理防泄漏） */
    @Override
    public void registerSearchHits(Long conversationId, List<SearchHitTrack> hits) {
        if (conversationId == null || hits == null || hits.isEmpty()) {
            return;
        }
        if (pendingSearchTracks.size() > 500) {
            pendingSearchTracks.clear();
        }
        pendingSearchTracks.computeIfAbsent(conversationId, k -> new ArrayList<>()).addAll(hits);
    }

    /** P1-D：主循环领取并清空（drain）本会话的 search 命中引用 */
    @Override
    public List<SearchHitTrack> drainSearchHits(Long conversationId) {
        if (conversationId == null) {
            return List.of();
        }
        List<SearchHitTrack> hits = pendingSearchTracks.remove(conversationId);
        return hits == null ? List.of() : hits;
    }

    /** 环境兼容排序：通用经验（无 env）> 同 os 经验 > 异环境经验（P2，在截取 Top-K 前调用） */
    private void sortByEnvCompat(List<Lesson> lessons) {
        String currentOs = OsDetector.detect();
        lessons.sort((a, b) -> envScore(b, currentOs) - envScore(a, currentOs));
    }

    /** 环境兼容分：通用=1 / 同环境=2 / 异环境=0 */
    private int envScore(Lesson lesson, String currentOs) {
        String env = lesson.getEnvParams();
        if (env == null || env.isBlank()) {
            return 1;
        }
        if (env.contains("\"os\":\"" + currentOs + "\"")) {
            return 2;
        }
        return 0;
    }

    private String buildResultText(List<LessonRanker.RankedLesson> rankedLessons) {
        StringBuilder sb = new StringBuilder();
        sb.append("📚 踩坑经验命中 ").append(rankedLessons.size()).append(" 条（来自经验库，供参考）:\n");
        for (int i = 0; i < rankedLessons.size(); i++) {
            LessonRanker.RankedLesson item = rankedLessons.get(i);
            Lesson l = item.lesson;
            int success = nz(l.getSuccessCount());
            int total = success + nz(l.getFailCount());
            Integer status = l.getStatus();
            String verified = status != null && status == Lesson.STATUS_ACTIVE
                    ? "✅已验证" : (total > 0 ? "⏳验证中" : "🆕新记录");
            sb.append("━━━━━━━━━━━━━━━━━━━━━━\n");
            sb.append("[").append(i + 1).append("] [").append(l.getErrorCategory()).append("] ")
                    .append(l.getErrorCode()).append(" (ID:").append(l.getId()).append(", ")
                    .append(verified).append(", 命中").append(l.getHitCount())
                    .append("次, 有效").append(success).append("/").append(total).append(")\n");
            // P1-2：命中原因透出——让模型知道「为什么这条排在这个位置」，
            // 避免把「仅靠 2-gram 弱相关」或「异环境」的经验当成适用解法照抄
            if (!item.reasons.isEmpty()) {
                sb.append("  为何召回: ").append(String.join(" | ", item.reasons)).append("\n");
            }
            if (l.getSymptom() != null && !l.getSymptom().isBlank()) {
                sb.append("  现象: ").append(l.getSymptom()).append("\n");
            }
            if (l.getRootCause() != null && !l.getRootCause().isBlank()) {
                sb.append("  根因: ").append(l.getRootCause()).append("\n");
            }
            sb.append("  解法: ").append(l.getSolution()).append("\n");
            if (l.getApplicableCond() != null && !l.getApplicableCond().isBlank()) {
                sb.append("  适用: ").append(l.getApplicableCond()).append("\n");
            }
            if (l.getParamsJson() != null && !l.getParamsJson().isBlank() && !"[]".equals(l.getParamsJson())) {
                sb.append("  关键参数: ").append(l.getParamsJson()).append("\n");
            }
            sb.append("  验证: 应用后请调用 lesson action=feedback lesson_id=").append(l.getId())
                    .append(" effective=true/false 反馈结果\n");
        }
        sb.append("━━━━━━━━━━━━━━━━━━━━━━\n");
        sb.append("提示: 经验仅供参考，请结合当前项目实际情况判断是否适用（注意适用条件与关键参数）。");
        return sb.toString();
    }

    /**
     * 检索被动提示（F1 修正版双通道）：
     * 从候选中提取两条提示 ——
     *   ① SOLUTION：第一条「有可用解法」的经验（指导 LLM 解决问题）
     *   ② HINT：第一条「无解法草稿」（告知 LLM 该坑被记录过，引导 complete 补全）
     * 返回 List 可为空；两条 hint 的 lessonId 不同（同一经验不可能同时有/无解法）。
     *
     * 检索路径与 searchLessons 一致：scope 硬过滤 → 参数等值比对 → LIKE 兜底
     *
     * @param symptom 失败现象/错误消息原文，用于 LIKE 兜底的关键词来源（可 null）
     */
    @Override
    public List<LessonHint> retrieveLessonHints(String projectKey, String toolName, String errorCode,
                                                String paramsJson, String symptom) {
        if (projectKey == null || projectKey.isBlank()) projectKey = normalizer.extractProjectKey();
        String tool = (toolName == null || toolName.isBlank()) ? null : toolName;
        String code = (errorCode == null || errorCode.isBlank()) ? null : errorCode;

        // ① 硬过滤（P1：被动注入面向工具失败场景，只查 FAILURE 类型；DETOUR 由任务规划时主动 search 命中）
        List<Lesson> candidates = lessonMapper.selectByScope(projectKey, tool, null, code, Lesson.TYPE_FAILURE, SEARCH_LIMIT);
        // ② 参数等值比对
        if (!candidates.isEmpty()) {
            List<Lesson> filtered = filterByParams(candidates, paramsJson);
            if (!filtered.isEmpty()) {
                candidates = filtered;
            }
        }
        // ③ 模糊兜底（P0-2：失败现象交拆词器处理——多词 OR + 大小写不敏感，
        //    覆盖「错误码归一化不一致」与「整串 LIKE 失配」两类缺口）
        if (candidates.isEmpty() && symptom != null && !symptom.isBlank()) {
            List<Lesson> fuzzy = fuzzySearch(projectKey, tool, symptom, Lesson.TYPE_FAILURE, FUZZY_SEARCH_LIMIT);
            if (!fuzzy.isEmpty()) {
                candidates = fuzzy;
            }
        }
        if (candidates.isEmpty()) {
            return List.of();
        }
        // P0-1：与主动检索走同一套排序（相关度优先，环境兼容只作加分项）。
        // 旧实现按环境兼容排序取首条，会把「同环境的弱相关条目」推到「异环境的同一个坑」之前，
        // 被动提示场景下这个错误代价更高——模型会照着不相关的经验去修。
        List<LessonRanker.RankedLesson> ranked = rankCandidates(candidates,
                buildRankContext(null, code, symptom, paramsJson, projectKey));

        // F1 双通道：解法提示 + 补全引导（两者互斥取不同记录）
        Lesson solutionHint = null;
        Lesson draftHint = null;
        for (LessonRanker.RankedLesson item : ranked) {
            Lesson l = item.lesson;
            if (solutionHint == null && l.hasUsableSolution()) {
                solutionHint = l;
            } else if (draftHint == null && !l.hasUsableSolution()) {
                draftHint = l;
            }
            if (solutionHint != null && draftHint != null) {
                break;
            }
        }

        List<LessonHint> hints = new ArrayList<>();
        LocalDateTime now = LocalDateTime.now();
        if (solutionHint != null) {
            lessonMapper.incrementHitCount(solutionHint.getId(), now);
            // P1-1：追踪签名改用「无项目签名」——全局经验（__global__）入库签名含项目前缀，
            // 与当前项目失败重算的含项目签名必然不等，会导致 F3「再次失败判无效」对全局经验永不触发
            hints.add(new LessonHint(solutionHint.getId(), buildHintText(solutionHint),
                    HINT_TYPE_SOLUTION, crossProjectSignature(solutionHint),
                    nz(solutionHint.getSuccessCount()), nz(solutionHint.getFailCount())));
        }
        if (draftHint != null) {
            // P0-4：草稿补全引导不计 hit_count——hit 语义收窄为「有解法的经验被展示/复用」，
            // 避免草稿提示灌水导致命中统计失真（原实现此处同样 incrementHitCount）
            hints.add(new LessonHint(draftHint.getId(), buildDraftHintText(draftHint),
                    HINT_TYPE_DRAFT, crossProjectSignature(draftHint),
                    nz(draftHint.getSuccessCount()), nz(draftHint.getFailCount())));
        }
        return hints;
    }

    /**
     * 从经验实体组装「无项目同坑签名」（P1-1，F3 追踪比对专用）：
     * 与 FailureNormalizer.fingerprintNoProject 算法一致（不含 projectKey），
     * 保证当前项目失败重算的签名与注入经验（无论项目内还是全局池）可命中。
     */
    private String crossProjectSignature(Lesson lesson) {
        try {
            FailureNormalizer.NormalizedFailure nf = new FailureNormalizer.NormalizedFailure();
            nf.toolName = lesson.getToolName();
            nf.errorCategory = lesson.getErrorCategory();
            nf.errorCode = lesson.getErrorCode();
            nf.paramsJson = lesson.getParamsJson();
            return normalizer.fingerprintNoProject(nf);
        } catch (Exception e) {
            log.warn("组装无项目签名失败，退回库内签名: lessonId={}, err={}", lesson.getId(), e.getMessage());
            return lesson.getErrorSignature();
        }
    }

    /**
     * 构建解法提示（≤200字）：状态徽章（F4）+ 现象/解法 + 适用条件
     */
    private String buildHintText(Lesson lesson) {
        StringBuilder sb = new StringBuilder();
        // F4 状态徽章：✅已验证×N / ⏳验证中 / 🆕未验证
        String badge;
        if (lesson.getStatus() != null && lesson.getStatus() == Lesson.STATUS_ACTIVE) {
            badge = "✅已验证×" + nz(lesson.getSuccessCount());
        } else if (nz(lesson.getSuccessCount()) + nz(lesson.getFailCount()) > 0) {
            badge = "⏳验证中(有效" + nz(lesson.getSuccessCount()) + "/失败" + nz(lesson.getFailCount()) + ")";
        } else {
            badge = "🆕未验证";
        }
        sb.append("📚 踩坑经验参考 (ID:").append(lesson.getId())
                .append(", ").append(lesson.getErrorCategory()).append("/").append(lesson.getErrorCode())
                .append(") [").append(badge).append("]: ");
        String solution = lesson.getSolution();
        if (solution != null && !solution.isBlank()) {
            sb.append(solution);
        }
        if (lesson.getApplicableCond() != null && !lesson.getApplicableCond().isBlank()) {
            sb.append(" [适用条件: ").append(lesson.getApplicableCond()).append("]");
        }
        String text = sb.toString();
        return text.length() > 200 ? text.substring(0, 200) + "…" : text;
    }

    /**
     * 构建补全引导（固定短模板 ≤80字）：告知草稿存在 + 引导 complete
     */
    private String buildDraftHintText(Lesson lesson) {
        return "⚠️ 同坑已有草稿经验 (ID:" + lesson.getId() + ", " + lesson.getErrorCategory() + "/"
                + lesson.getErrorCode() + ") 但解法未沉淀；若你本次成功解决，请调用 lesson action=complete lesson_id="
                + lesson.getId() + " 补全解法，后续可自动复用。";
    }

    // ==================== 内部工具 ====================

    private boolean isBlankText(String s) {
        return s == null || s.isBlank();
    }

    private int nz(Integer v) {
        return v == null ? 0 : v;
    }

    private String truncate(String s, int maxLen) {
        if (s == null) return "";
        return s.length() <= maxLen ? s : s.substring(0, maxLen);
    }
}
