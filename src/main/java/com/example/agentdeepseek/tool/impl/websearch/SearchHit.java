package com.example.agentdeepseek.tool.impl.websearch;

import java.net.URI;
import java.util.Locale;

/**
 * 单条搜索结果。
 *
 * <p><b>为什么要记录 {@code engine} 与 {@code rank}</b>：这是本次重构的核心数据设计。
 * 旧实现把所有引擎的结果丢进一个大列表后按「域名权威度加减分」重排，
 * 等于把搜索引擎算好的相关性排序整个扔掉了。这里保留「这条结果来自哪个引擎、
 * 在该引擎里排第几」，融合器才能用倒数排名融合（RRF）正确利用这个最强信号。</p>
 *
 * @param title   标题
 * @param url     真实地址（跳转链应已在构造前解包）
 * @param snippet 摘要
 * @param engine  来源引擎标识（bing-rss / duckduckgo / baidu …）
 * @param rank    在该引擎结果中的原始位置（从 1 开始）
 * @param domain  域名（去 www，用于去重与域多样性控制）
 */
public record SearchHit(String title, String url, String snippet, String engine, int rank, String domain) {

    /** 从原始字段构造，自动提取域名 */
    public static SearchHit of(String title, String url, String snippet, String engine, int rank) {
        String cleanTitle = title == null ? "" : title.trim();
        String cleanUrl = url == null ? "" : url.trim();
        String cleanSnippet = snippet == null ? "" : snippet.trim();
        return new SearchHit(cleanTitle, cleanUrl, cleanSnippet, engine, rank, extractDomain(cleanUrl));
    }

    /** 至少要有地址或标题，否则是无意义条目 */
    public boolean isValid() {
        return !url.isBlank() || !title.isBlank();
    }

    /** 提取域名（去 www、转小写）；解析失败返回空串 */
    public static String extractDomain(String url) {
        if (url == null || url.isBlank()) {
            return "";
        }
        try {
            String host = URI.create(url).getHost();
            if (host == null) {
                return "";
            }
            String lower = host.toLowerCase(Locale.ROOT);
            return lower.startsWith("www.") ? lower.substring(4) : lower;
        } catch (Exception e) {
            return "";
        }
    }
}
