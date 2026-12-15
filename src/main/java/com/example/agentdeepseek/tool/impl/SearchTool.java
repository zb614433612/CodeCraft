package com.example.agentdeepseek.tool.impl;

import com.example.agentdeepseek.config.NetworkToolConfig;
import com.example.agentdeepseek.config.ProxyResolver;
import com.example.agentdeepseek.llm.support.BailianToolsApiClient;
import com.example.agentdeepseek.llm.support.DeepSeekToolsApiClient;
import com.example.agentdeepseek.llm.support.MiniMaxCodingPlanClient;
import com.example.agentdeepseek.llm.support.VolcengineSearchApiClient;
import com.example.agentdeepseek.tool.Tool;
import com.example.agentdeepseek.tool.impl.websearch.BaiduProvider;
import com.example.agentdeepseek.tool.impl.websearch.BingRssProvider;
import com.example.agentdeepseek.tool.impl.websearch.DuckDuckGoProvider;
import com.example.agentdeepseek.tool.impl.websearch.ProviderOutcome;
import com.example.agentdeepseek.tool.impl.websearch.QueryRouter;
import com.example.agentdeepseek.tool.impl.websearch.ResultFuser;
import com.example.agentdeepseek.tool.impl.websearch.SearchHit;
import com.example.agentdeepseek.tool.impl.websearch.SearchProvider;
import com.example.agentdeepseek.tool.permission.OperationCategory;
import com.example.agentdeepseek.tool.permission.ToolPermission;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 互联网搜索工具（多源聚合 + 排名融合版）。
 *
 * <p><b>本次重构解决了什么</b>：旧版在没有官方搜索接口时，靠抓 Bing/百度的 HTML 结果页，
 * 再用「域名权威度加减分」重排——两条路都在伤害准确率：</p>
 * <ul>
 *   <li>HTML 结果页是反爬重点目标，一旦返回降级页，要么解析 0 条、要么把广告当结果；</li>
 *   <li>「权威域名 +3 分」会把排在原始结果第 10 位的内容顶到第 1 位前面，
 *       等于把搜索引擎算好的相关性排序整个推翻。</li>
 * </ul>
 *
 * <p><b>新版的两处根本改动</b>：</p>
 * <ol>
 *   <li><b>换抓取端点</b>：Bing 改用 RSS 机器可读端点（与 HTML 结果页同索引，但结构稳定、
 *       不触发验证页）；新增 DuckDuckGo 静态结果页作为独立第二源；百度保留为中文兜底。</li>
 *   <li><b>换排序算法</b>：改用倒数排名融合（RRF）——以「结果在原始引擎里排第几」为核心信号，
 *       多源命中同一结果则分数累加。域名权重从「加减分」改为「乘数」，只在同分区间微调。</li>
 * </ol>
 *
 * <p><b>官方接口仍保持最高优先级</b>：火山引擎联网搜索 → MiniMax → DeepSeek 官方，
 * 任一命中直接返回（结构化结果质量高于任何站点抓取），全部不可用才走上面的本地链路。</p>
 *
 * <p>新增搜索引擎时，实现 {@link SearchProvider} 并注册进通道表即可，无需改动本类逻辑。</p>
 */
@Slf4j
@Component
@ToolPermission(category = OperationCategory.NETWORK, description = "网络搜索")
public class SearchTool implements Tool {

    private final ObjectMapper objectMapper;
    private final NetworkToolConfig config;
    private final ProxyResolver proxyResolver;

    /** DeepSeek 官方网页搜索 API（当前 Provider 为 DeepSeek 官网时优先使用） */
    private final DeepSeekToolsApiClient deepSeekToolsApi;
    /** 火山引擎联网搜索 API（当前 Provider 为火山方舟且配置了联网搜索 Key 时优先使用） */
    private final VolcengineSearchApiClient volcengineSearchApi;
    /** MiniMax Coding Plan 搜索 API（当前 Provider 为 MiniMax 且有可用 Key 时优先使用） */
    private final MiniMaxCodingPlanClient miniMaxSearchApi;
    /** 阿里云百炼内置联网搜索（Responses API web_search；当前 Provider 为百炼时优先使用） */
    private final BailianToolsApiClient bailianToolsApi;

    /** 站点搜索通道表（id → provider） */
    private final Map<String, SearchProvider> providers;

    private final QueryRouter queryRouter;
    private final ResultFuser resultFuser;

    /** 搜索结果短时缓存（key = 规范化 query + "|" + 期望条数） */
    private final Map<String, CacheEntry> searchCache = new ConcurrentHashMap<>();

    public SearchTool(ObjectMapper objectMapper,
                      NetworkToolConfig config,
                      ProxyResolver proxyResolver,
                      DeepSeekToolsApiClient deepSeekToolsApi,
                      VolcengineSearchApiClient volcengineSearchApi,
                      MiniMaxCodingPlanClient miniMaxSearchApi,
                      BailianToolsApiClient bailianToolsApi) {
        this.objectMapper = objectMapper;
        this.config = config;
        this.proxyResolver = proxyResolver;
        this.deepSeekToolsApi = deepSeekToolsApi;
        this.volcengineSearchApi = volcengineSearchApi;
        this.miniMaxSearchApi = miniMaxSearchApi;
        this.bailianToolsApi = bailianToolsApi;

        Map<String, SearchProvider> map = new LinkedHashMap<>();
        map.put("bing-global", new BingRssProvider("bing-global", "Bing全球", true, config, proxyResolver));
        map.put("bing-cn", new BingRssProvider("bing-cn", "Bing中国", false, config, proxyResolver));
        map.put("duckduckgo", new DuckDuckGoProvider(config, proxyResolver));
        map.put("baidu", new BaiduProvider(config, proxyResolver));
        this.providers = Map.copyOf(map);

        this.queryRouter = new QueryRouter(config, proxyResolver);
        this.resultFuser = new ResultFuser(config);
    }

    // ============================================================
    // Tool 接口
    // ============================================================

    @Override
    public String getName() {
        return "web_search";
    }

    @Override
    public String getDescription() {
        int cacheTtl = config.getSearchCacheTtlSeconds();
        String cacheNote = cacheTtl <= 0
                ? "缓存已禁用（重复同一 query 仍会真实发起搜索，白花一轮）"
                : "工具带 " + (cacheTtl % 60 == 0 ? (cacheTtl / 60) + " 分钟" : cacheTtl + " 秒")
                        + "缓存，短时间内重复会返回完全相同的结果，白花一轮";
        return "【适用场景】获取最新新闻、实时数据、百科知识、技术问题解决方案等需要搜索引擎聚合的信息。"
                + "【与 web_fetch 的区别】web_search 返回多个结果的标题+摘要+链接（概览），web_fetch 读取某一个 URL 的完整页面内容（深入）。"
                + "【使用建议】"
                + "1) 先用本工具搜索找到目标页面，再用 web_fetch 深入了解其中某个结果。"
                + "2) 调研**协议规范 / 官方文档 / API 参考**类资料时，**优先直接用 web_fetch 打开官方站点**（如 docs.*、github.com 仓库页），"
                + "搜索通道对这类内容的召回不稳定（可能受搜索引擎合规过滤影响）。"
                + "3) 关键词越简短精确越好：**核心术语（英文技术名词 + 版本号）** 效果最佳，冗长自然语言问句效果较差。"
                + "4) 支持基本算符：site:domain.com、\"精确短语\"。"
                + "5) 中文内容自动优先中国区，英文/技术内容自动优先全球区，无需手动指定。"
                + "6) 网络自适应：检测到本机代理则走代理，否则直连国内源兜底，无需手动配置。"
                + "7) 当前会话使用 DeepSeek 官方 API 时自动改用 DeepSeek 官方网页搜索接口；使用火山方舟并配置了联网搜索 Key 时改用火山联网搜索；"
                + "使用 MiniMax 并配置了 Coding Plan Key 时改用 MiniMax 官方搜索（均为结构化结果），失败会自动回退站点抓取，无需手动指定。"
                + "搜索源为 DeepSeek 官方搜索 / 火山联网搜索 / MiniMax 搜索 / Bing / DuckDuckGo / 百度（多源聚合 + 排名融合），无需额外配置。"
                + "【注意】结果不理想时请换关键词重搜，不要重复同一 query——" + cacheNote + "。";
    }

    @Override
    public JsonNode getParameters() {
        ObjectNode parameters = objectMapper.createObjectNode();
        parameters.put("type", "object");
        parameters.put("description", "搜索互联网信息");

        ObjectNode properties = objectMapper.createObjectNode();
        ObjectNode queryProperty = objectMapper.createObjectNode();
        queryProperty.put("type", "string");
        queryProperty.put("description", "【必填】搜索关键词。用简短精确的术语、多个词用空格分隔（如：Java 21 虚拟线程 最佳实践）；"
                + "支持基本算符（site:domain.com、\"精确短语\"）；避免整句自然语言问句（召回质量较差）。");
        properties.set("query", queryProperty);

        ObjectNode count = objectMapper.createObjectNode();
        count.put("type", "integer");
        count.put("description", "【可选】期望返回的结果条数，默认 " + config.getSearchMaxResults()
                + "，上限 " + config.getSearchMaxResults() + "（传更大值按上限截断）。一般用默认值即可；"
                + "结果不够相关时应换关键词，而不是调大本参数。");
        properties.set("count", count);

        parameters.set("properties", properties);
        parameters.putArray("required").add("query");
        return parameters;
    }

    @Override
    public String execute(JsonNode arguments) {
        String query = arguments.path("query").asText("").trim();
        if (query.isEmpty()) {
            return "【参数错误】query 参数不能为空。请提供搜索关键词，例如：{\"query\": \"Spring Boot 3 配置指南\"}";
        }

        int maxResults = arguments.path("count").asInt(config.getSearchMaxResults());
        maxResults = Math.max(1, Math.min(maxResults, config.getSearchMaxResults()));

        String cacheKey = query + "|" + maxResults;
        String cached = getFromCache(cacheKey);
        if (cached != null) {
            log.info("网络搜索命中缓存: {}", query);
            return cached;
        }

        // ---- 第一优先级：服务商官方搜索接口（结构化结果，质量最高）----
        String official = tryOfficialApis(query, maxResults, cacheKey);
        if (official != null) {
            return official;
        }

        // ---- 第二优先级：多源站点抓取 + RRF 融合 ----
        return searchByProviders(query, maxResults, cacheKey);
    }

    // ============================================================
    // 官方接口链路
    // ============================================================

    /**
     * 依次尝试三条官方搜索接口，任一命中即返回。
     *
     * <p>官方结果<b>不参与 RRF 融合</b>：它们本身就是按相关性/权威性排好序的结构化结果，
     * 再融合一次只会引入噪声。这里只做「保序去重 + 截断」。</p>
     *
     * @return 格式化后的结果；全部不可用或全部无结果时返回 null
     */
    private String tryOfficialApis(String query, int maxResults, String cacheKey) {
        if (volcengineSearchApi != null && volcengineSearchApi.isAvailable()) {
            try {
                List<VolcengineSearchApiClient.WebHit> hits = volcengineSearchApi.search(query, maxResults);
                String formatted = formatOfficial(hits, maxResults, "火山引擎联网搜索 API", cacheKey,
                        hit -> new SearchHit[]{new SearchHit(
                                hit.title() == null ? "" : hit.title(),
                                hit.url() == null ? "" : hit.url(),
                                hit.bestDescription() == null ? "" : hit.bestDescription(),
                                "official-volcengine", 0,
                                SearchHit.extractDomain(hit.url()))});
                if (formatted != null) {
                    return formatted;
                }
                log.info("火山引擎联网搜索无结果，回退站点抓取: {}", query);
            } catch (Exception e) {
                log.warn("火山引擎联网搜索失败，回退站点抓取: query={}, error={}", query, e.getMessage());
            }
        }

        if (miniMaxSearchApi != null && miniMaxSearchApi.isAvailable()) {
            try {
                List<MiniMaxCodingPlanClient.WebHit> hits = miniMaxSearchApi.search(query, maxResults);
                String formatted = formatOfficial(hits, maxResults, "MiniMax 联网搜索 API", cacheKey,
                        hit -> new SearchHit[]{new SearchHit(
                                hit.title() == null ? "" : hit.title(),
                                hit.url() == null ? "" : hit.url(),
                                hit.bestDescription() == null ? "" : hit.bestDescription(),
                                "official-minimax", 0,
                                SearchHit.extractDomain(hit.url()))});
                if (formatted != null) {
                    return formatted;
                }
                log.info("MiniMax 联网搜索无结果，回退站点抓取: {}", query);
            } catch (Exception e) {
                log.warn("MiniMax 联网搜索失败，回退站点抓取: query={}, error={}", query, e.getMessage());
            }
        }

        if (deepSeekToolsApi != null && deepSeekToolsApi.isOfficialProvider()) {
            try {
                List<DeepSeekToolsApiClient.SearchHit> hits = deepSeekToolsApi.search(query, maxResults);
                String formatted = formatOfficial(hits, maxResults, "DeepSeek 官方网页搜索 API", cacheKey,
                        hit -> new SearchHit[]{new SearchHit(
                                hit.title() == null ? "" : hit.title(),
                                hit.url() == null ? "" : hit.url(),
                                hit.bestDescription() == null ? "" : hit.bestDescription(),
                                "official-deepseek", 0,
                                SearchHit.extractDomain(hit.url()))});
                if (formatted != null) {
                    return formatted;
                }
                log.info("DeepSeek 官方搜索无结果，回退站点抓取: {}", query);
            } catch (Exception e) {
                log.warn("DeepSeek 官方搜索失败，回退站点抓取: query={}, error={}", query, e.getMessage());
            }
        }

        if (bailianToolsApi != null && bailianToolsApi.isAvailable()) {
            try {
                List<BailianToolsApiClient.SearchHit> hits = bailianToolsApi.search(query, maxResults);
                String formatted = formatOfficial(hits, maxResults, "阿里百炼内置联网搜索（Responses API）", cacheKey,
                        hit -> new SearchHit[]{new SearchHit(
                                hit.title() == null ? "" : hit.title(),
                                hit.url() == null ? "" : hit.url(),
                                hit.bestDescription() == null ? "" : hit.bestDescription(),
                                "official-bailian", 0,
                                SearchHit.extractDomain(hit.url()))});
                if (formatted != null) {
                    return formatted;
                }
                log.info("阿里百炼内置搜索无结果，回退站点抓取: {}", query);
            } catch (Exception e) {
                log.warn("阿里百炼内置搜索失败，回退站点抓取: query={}, error={}", query, e.getMessage());
            }
        }
        return null;
    }

    /** 官方结果的统一处理：保序去重 → 截断 → 格式化 → 写缓存 */
    private <T> String formatOfficial(List<T> rawHits, int maxResults, String sourceLabel,
                                      String cacheKey, java.util.function.Function<T, SearchHit[]> mapper) {
        if (rawHits == null || rawHits.isEmpty()) {
            return null;
        }
        List<SearchHit> hits = new ArrayList<>(rawHits.size());
        for (T raw : rawHits) {
            for (SearchHit hit : mapper.apply(raw)) {
                if (hit != null && hit.isValid()) {
                    hits.add(hit);
                }
            }
        }
        List<SearchHit> limited = dedupKeepOrder(hits, maxResults);
        if (limited.isEmpty()) {
            return null;
        }
        String text = formatResults(limited, List.of(sourceLabel));
        putCache(cacheKey, text);
        return text;
    }

    /** 保序去重：保留第一次出现，按顺序截断 */
    private List<SearchHit> dedupKeepOrder(List<SearchHit> hits, int maxResults) {
        Map<String, SearchHit> seen = new LinkedHashMap<>();
        for (SearchHit hit : hits) {
            String key = ResultFuser.canonicalKey(hit.url(), hit.title());
            seen.putIfAbsent(key, hit);
            if (seen.size() >= maxResults) {
                break;
            }
        }
        return new ArrayList<>(seen.values());
    }

    // ============================================================
    // 站点抓取链路
    // ============================================================

    private String searchByProviders(String query, int maxResults, String cacheKey) {
        List<String> order = queryRouter.resolveOrder(query);
        boolean proxyActive = proxyResolver.isProxyActive();
        log.info("网络搜索: query=\"{}\", 网络模式={}, 通道顺序={}",
                query, proxyResolver.describe(), order);

        List<ProviderOutcome> outcomes = new ArrayList<>();
        List<SearchHit> collected = new ArrayList<>();
        int tried = 0;

        for (String id : order) {
            SearchProvider provider = providers.get(id);
            if (provider == null) {
                outcomes.add(ProviderOutcome.failed(id, id, "未知搜索源（配置项可能拼写错误）", 0L));
                continue;
            }
            if (!provider.isApplicable(proxyActive)) {
                continue;
            }

            ProviderOutcome outcome = provider.search(query, maxResults);
            outcomes.add(outcome);
            tried++;
            if (outcome.hasHits()) {
                collected.addAll(outcome.hits());
            }

            // 多源融合才有意义：至少试过两个源，且结果已足够时停止，兼顾质量与延迟
            if (tried >= 2 && collected.size() >= maxResults) {
                break;
            }
        }

        List<String> summaries = new ArrayList<>(outcomes.size());
        for (ProviderOutcome outcome : outcomes) {
            summaries.add(outcome.message());
        }

        if (collected.isEmpty()) {
            return buildNoResultMessage(query, summaries);
        }

        List<SearchHit> ranked = resultFuser.fuse(outcomes, query, maxResults);
        if (ranked.isEmpty()) {
            return buildNoResultMessage(query, summaries);
        }

        String text = formatResults(ranked, summaries);
        putCache(cacheKey, text);
        return text;
    }

    // ============================================================
    // 格式化
    // ============================================================

    private String formatResults(List<SearchHit> results, List<String> outcomes) {
        StringBuilder builder = new StringBuilder();
        builder.append("--- 搜索结果 ---\n\n");
        int index = 1;
        for (SearchHit hit : results) {
            builder.append(index++).append(". ").append(hit.title()).append("\n");
            if (!hit.snippet().isEmpty()) {
                builder.append("   ").append(hit.snippet()).append("\n");
            }
            if (!hit.url().isEmpty()) {
                builder.append("   链接: ").append(hit.url()).append("\n");
            }
            if (!hit.domain().isEmpty()) {
                builder.append("   来源: ").append(hit.domain()).append("\n");
            }
            builder.append("\n");
        }
        if (outcomes != null && !outcomes.isEmpty()) {
            builder.append("（检索源状态：").append(String.join("；", outcomes)).append("）\n");
        }
        return builder.toString();
    }

    /** 无结果时的透明化提示：附各源状态 + 可操作建议 */
    private String buildNoResultMessage(String query, List<String> outcomes) {
        StringBuilder builder = new StringBuilder();
        builder.append("【无结果】未获取到与「").append(query).append("」相关的搜索结果。\n");
        builder.append("当前网络模式：").append(proxyResolver.describe()).append("\n");
        if (outcomes != null && !outcomes.isEmpty()) {
            builder.append("检索源状态：").append(String.join("；", outcomes)).append("\n");
        }
        builder.append("建议：1) 精简关键词，用核心术语（去掉整句描述）2) 尝试精确的英文关键词 3) "
                + "调研协议/规范/官方文档时，直接用 web_fetch 打开官网，不依赖搜索 4) "
                + "若提示超时/反爬，可先用 check_network 排查网络连通性");
        return builder.toString();
    }

    // ============================================================
    // 缓存
    // ============================================================

    private String getFromCache(String key) {
        if (config.getSearchCacheTtlSeconds() <= 0) {
            return null;
        }
        CacheEntry entry = searchCache.get(key);
        if (entry == null) {
            return null;
        }
        if (System.currentTimeMillis() > entry.expireAt) {
            searchCache.remove(key);
            return null;
        }
        return entry.text;
    }

    private void putCache(String key, String text) {
        if (config.getSearchCacheTtlSeconds() <= 0) {
            return;
        }
        if (searchCache.size() >= config.getSearchCacheMaxEntries()) {
            long now = System.currentTimeMillis();
            searchCache.entrySet().removeIf(entry -> entry.getValue().expireAt < now);
            if (searchCache.size() >= config.getSearchCacheMaxEntries()) {
                searchCache.clear();
            }
        }
        long ttl = config.getSearchCacheTtlSeconds() * 1000L;
        searchCache.put(key, new CacheEntry(text, System.currentTimeMillis() + ttl));
    }

    /** 缓存条目 */
    private static class CacheEntry {
        final String text;
        final long expireAt;

        CacheEntry(String text, long expireAt) {
            this.text = text;
            this.expireAt = expireAt;
        }
    }
}
