package com.example.agentdeepseek.tool.impl.websearch;

import com.example.agentdeepseek.config.NetworkToolConfig;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Deque;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * 搜索结果融合器：倒数排名融合（RRF）+ 去重 + 域多样性。
 *
 * <p><b>为什么换掉旧的「权威域加分」方案</b></p>
 *
 * <p>旧实现给命中权威域名清单的结果加 3 分、低质域减 5 分，然后按分数降序。
 * 问题在于：一条在搜索引擎里排第 10 位的结果，只要域名命中清单就会被提到第 1 位前面——
 * <b>等于把搜索引擎算好的相关性排序整个推翻</b>。而且清单用的是子串匹配（含 {@code docs.} 这种），
 * 会让大量不在清单意图内的站点被误提权。</p>
 *
 * <p><b>RRF 的思路</b></p>
 *
 * <p>不看域名权威度，而是看「这条结果在各引擎里排第几」：</p>
 * <pre>
 *   score = Σ 引擎权重 / (k + 原始排名)
 * </pre>
 * <p>多个引擎都把它排得靠前 → 分数自然高；只在某一个引擎出现且排得靠后 → 分数低。
 * 这正是元搜索（SearXNG 等）的标准做法。</p>
 *
 * <p><b>k 值为什么取 20 而不是论文里的 60</b>：60 是论文在「上千候选」场景下调出来的；
 * 搜索引擎单页只有约 10~30 条结果，取 60 会让第 1 名与第 30 名的差距压缩到 1.48 倍，
 * 相关性信号被抹平，排序退化成「引擎原始顺序」。</p>
 *
 * <p><b>文本相关性作为辅助分量</b>：把「查询词在标题/摘要中的命中程度」单独排一次序，
 * 再用同样的 RRF 公式融合进去。权重可配置，默认 0.5——它是辅助，不能盖过引擎排名。</p>
 */
public class ResultFuser {

    private final NetworkToolConfig config;

    public ResultFuser(NetworkToolConfig config) {
        this.config = config;
    }

    /**
     * 融合多通道结果。
     *
     * @param outcomes   各通道的执行结果（只取有命中的）
     * @param query      原始查询（用于文本相关性分量）
     * @param maxResults 期望条数
     */
    public List<SearchHit> fuse(List<ProviderOutcome> outcomes, String query, int maxResults) {
        if (outcomes == null || outcomes.isEmpty() || maxResults <= 0) {
            return List.of();
        }

        // ---- 1. 按规范化地址归并（同一结果可能在多个引擎出现，排名要累加）----
        Map<String, FusedHit> merged = new LinkedHashMap<>();
        for (ProviderOutcome outcome : outcomes) {
            if (outcome == null || !outcome.hasHits()) {
                continue;
            }
            for (SearchHit hit : outcome.hits()) {
                if (hit == null || !hit.isValid()) {
                    continue;
                }
                String key = canonicalKey(hit.url(), hit.title());
                FusedHit fused = merged.get(key);
                if (fused == null) {
                    fused = new FusedHit(hit);
                    merged.put(key, fused);
                }
                fused.addSource(hit);
            }
        }
        if (merged.isEmpty()) {
            return List.of();
        }

        List<FusedHit> candidates = new ArrayList<>(merged.values());

        // ---- 2. 引擎排名 RRF ----
        int k = Math.max(1, config.getSearchRrfK());
        for (FusedHit candidate : candidates) {
            double score = 0d;
            for (SearchHit source : candidate.sources) {
                double engineWeight = engineWeightOf(source.engine());
                score += engineWeight / (k + Math.max(1, source.rank()));
            }
            candidate.score = score * domainMultiplier(candidate.representative.domain());
        }

        // ---- 3. 文本相关性分量（按文本得分再排一次序，用同样的 RRF 公式融合）----
        // 注意：若所有结果都没命中查询词（最大文本分为 0），必须跳过这一步——
        // 否则等于按「原有顺序」无条件加分，凭空制造出虚假的相关性信号
        double textWeight = config.getSearchTextRelevanceWeight();
        if (textWeight > 0 && query != null && !query.isBlank()) {
            List<String> terms = tokenize(query);
            if (!terms.isEmpty()) {
                double maxTextScore = 0d;
                for (FusedHit candidate : candidates) {
                    candidate.textScore = rawTextScore(terms, candidate.representative);
                    if (candidate.textScore > maxTextScore) {
                        maxTextScore = candidate.textScore;
                    }
                }
                if (maxTextScore > 0) {
                    List<FusedHit> byText = new ArrayList<>(candidates);
                    byText.sort(Comparator.comparingDouble((FusedHit f) -> f.textScore).reversed());
                    for (int i = 0; i < byText.size(); i++) {
                        byText.get(i).score += textWeight / (k + (i + 1));
                    }
                }
            }
        }

        // ---- 4. 按融合分降序 ----
        candidates.sort(Comparator.comparingDouble((FusedHit f) -> f.score).reversed());

        // ---- 5. 域多样性软限制：只在结果充足时才压制同域刷屏 ----
        int maxPerDomain = config.getSearchMaxPerDomain();
        List<FusedHit> chosen = new ArrayList<>();
        Deque<FusedHit> overflow = new ArrayDeque<>();
        Map<String, Integer> domainCount = new LinkedHashMap<>();

        for (FusedHit candidate : candidates) {
            String domain = candidate.representative.domain();
            if (domain.isEmpty()) {
                domain = "(unknown)";
            }
            int used = domainCount.getOrDefault(domain, 0);
            if (maxPerDomain <= 0 || used < maxPerDomain) {
                domainCount.put(domain, used + 1);
                chosen.add(candidate);
                if (chosen.size() >= maxResults) {
                    break;
                }
            } else {
                overflow.add(candidate);
            }
        }
        // 结果不足时用超额项补齐——宁可给同域的更多真实结果，也不拿不相关的凑数
        for (FusedHit candidate : overflow) {
            if (chosen.size() >= maxResults) {
                break;
            }
            chosen.add(candidate);
        }

        List<SearchHit> result = new ArrayList<>(chosen.size());
        for (FusedHit candidate : chosen) {
            result.add(candidate.toOutput());
        }
        return result;
    }

    // ==================== 打分辅助 ====================

    private double engineWeightOf(String engineId) {
        Map<String, Double> weights = config.getSearchEngineWeights();
        if (weights != null && engineId != null) {
            Double weight = weights.get(engineId);
            if (weight != null && weight > 0) {
                return weight;
            }
        }
        return 1.0d;
    }

    /**
     * 域名权重乘数：大于 1 提权、小于 1 降权、0 直接沉底。
     *
     * <p>与旧的「加减分」区别：乘数作用于融合分，不会把一条排名靠后的结果顶到第一，
     * 只是同分区间内做微调。</p>
     */
    private double domainMultiplier(String domain) {
        if (domain == null || domain.isBlank()) {
            return 1.0d;
        }
        String lower = domain.toLowerCase(Locale.ROOT);

        Map<String, Double> boosts = config.getSearchDomainMultipliers();
        if (boosts != null) {
            for (Map.Entry<String, Double> entry : boosts.entrySet()) {
                String pattern = entry.getKey();
                Double multiplier = entry.getValue();
                if (pattern == null || pattern.isBlank() || multiplier == null) {
                    continue;
                }
                if (lower.contains(pattern.toLowerCase(Locale.ROOT).trim())) {
                    return Math.max(0d, multiplier);
                }
            }
        }

        // 兼容旧配置：低质域名清单按 0.3 降权（而非原先的减分）
        List<String> lowQuality = config.getSearchLowQualityDomains();
        if (lowQuality != null) {
            for (String low : lowQuality) {
                if (low != null && !low.isBlank() && lower.contains(low.toLowerCase(Locale.ROOT).trim())) {
                    return 0.3d;
                }
            }
        }
        return 1.0d;
    }

    /** 文本相关性原始分：标题命中权重 2，摘要命中权重 1 */
    static double rawTextScore(List<String> terms, SearchHit hit) {
        if (hit == null) {
            return 0d;
        }
        String title = hit.title() == null ? "" : hit.title().toLowerCase(Locale.ROOT);
        String snippet = hit.snippet() == null ? "" : hit.snippet().toLowerCase(Locale.ROOT);
        double score = 0d;
        for (String term : terms) {
            if (title.contains(term)) {
                score += 2d;
            }
            if (snippet.contains(term)) {
                score += 1d;
            }
        }
        return score;
    }

    /**
     * 查询分词。
     *
     * <p>中文没有空格分隔，因此用「整串 + 相邻二字组合」近似切分——够用且零依赖；
     * 英文按空格与标点切分，过滤单字符。</p>
     */
    static List<String> tokenize(String query) {
        List<String> terms = new ArrayList<>();
        if (query == null || query.isBlank()) {
            return terms;
        }
        String lower = query.toLowerCase(Locale.ROOT).trim();

        if (QueryRouter.containsChinese(lower)) {
            String compact = lower.replaceAll("\\s+", "");
            if (compact.length() >= 2 && compact.length() <= 30) {
                terms.add(compact);
            }
            for (int i = 0; i + 2 <= compact.length() && terms.size() < 12; i++) {
                terms.add(compact.substring(i, i + 2));
            }
        } else {
            for (String token : lower.split("[\\s\\p{Punct}]+")) {
                if (token.length() >= 2 && terms.size() < 12) {
                    terms.add(token);
                }
            }
        }
        return terms;
    }

    /**
     * 去重键：去掉协议、www、查询参数、锚点与末尾斜杠。
     * 地址为空时退化为按标题去重（避免同一篇文章因地址缺失重复出现）。
     */
    public static String canonicalKey(String url, String title) {
        String value = url == null ? "" : url.trim();
        int queryIdx = value.indexOf('?');
        if (queryIdx >= 0) {
            value = value.substring(0, queryIdx);
        }
        int hashIdx = value.indexOf('#');
        if (hashIdx >= 0) {
            value = value.substring(0, hashIdx);
        }
        value = value.replaceFirst("^https?://", "").replaceFirst("^www\\.", "");
        if (value.endsWith("/")) {
            value = value.substring(0, value.length() - 1);
        }
        if (!value.isEmpty()) {
            return value.toLowerCase(Locale.ROOT);
        }
        return "title:" + (title == null ? "" : title.toLowerCase(Locale.ROOT).trim());
    }

    // ==================== 内部结构 ====================

    /** 归并后的候选结果：同一地址可能来自多个引擎 */
    private static final class FusedHit {
        /** 代表条目：标题/地址/域名以首次命中为准 */
        final SearchHit representative;
        /** 摘要取各次命中最长的那条（信息量最大） */
        String bestSnippet;
        final List<SearchHit> sources = new ArrayList<>();
        double score;
        double textScore;

        FusedHit(SearchHit first) {
            this.representative = first;
            this.bestSnippet = first.snippet();
            this.sources.add(first);
        }

        void addSource(SearchHit hit) {
            if (hit.snippet().length() > bestSnippet.length()) {
                bestSnippet = hit.snippet();
            }
            // 用索引循环而非 for-each：需要在遍历中替换元素，
            // for-each 里做结构性修改会抛 ConcurrentModificationException
            for (int i = 0; i < sources.size(); i++) {
                SearchHit existing = sources.get(i);
                if (existing.engine().equals(hit.engine())) {
                    // 同一引擎重复命中时只保留排名更靠前的那次，避免人为抬高分数
                    if (hit.rank() < existing.rank()) {
                        sources.set(i, hit);
                    }
                    return;
                }
            }
            sources.add(hit);
        }

        /** 输出用条目：摘要取最长的一次命中 */
        SearchHit toOutput() {
            if (bestSnippet.equals(representative.snippet())) {
                return representative;
            }
            return new SearchHit(representative.title(), representative.url(), bestSnippet,
                    representative.engine(), representative.rank(), representative.domain());
        }
    }

    /** 供测试断言去重键集合（不作为业务使用） */
    static Set<String> canonicalKeysOf(List<SearchHit> hits) {
        Set<String> keys = new HashSet<>();
        for (SearchHit hit : hits) {
            keys.add(canonicalKey(hit.url(), hit.title()));
        }
        return keys;
    }
}
