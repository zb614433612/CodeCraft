package com.example.agentdeepseek.tool.impl.websearch;

import com.example.agentdeepseek.config.NetworkToolConfig;
import com.example.agentdeepseek.config.ProxyResolver;

import java.util.ArrayList;
import java.util.List;

/**
 * 查询路由器：决定「这次搜索按什么顺序尝试哪些通道」。
 *
 * <p>两条判据：</p>
 * <ol>
 *   <li><b>网络模式</b>——检测到代理时可用全球源（结果更完整）；走国内直连时只排国内可达源，
 *       避免每次搜索都被不可达的源白白拖一次超时；</li>
 *   <li><b>查询语言</b>——中文查询偏好中国区，英文/技术查询偏好全球区。
 *       语言选错会显著影响召回：英文技术词在中国区经常被过滤或降权。</li>
 * </ol>
 */
public class QueryRouter {

    /** 无代理时的兜底顺序 */
    private static final List<String> DEFAULT_NO_PROXY = List.of("bing-cn", "duckduckgo", "baidu");

    /** 有代理时的兜底顺序 */
    private static final List<String> DEFAULT_WITH_PROXY = List.of("bing-global", "duckduckgo", "bing-cn", "baidu");

    private final NetworkToolConfig config;
    private final ProxyResolver proxyResolver;

    public QueryRouter(NetworkToolConfig config, ProxyResolver proxyResolver) {
        this.config = config;
        this.proxyResolver = proxyResolver;
    }

    /**
     * 解析本次搜索的通道顺序。
     *
     * @param query 原始关键词
     * @return 通道 ID 列表（按优先级）
     */
    public List<String> resolveOrder(String query) {
        boolean proxyActive = proxyResolver.isProxyActive();
        List<String> configured = proxyActive
                ? config.getSearchEngines()
                : config.getSearchEnginesNoProxy();

        if (configured == null || configured.isEmpty()) {
            configured = proxyActive ? DEFAULT_WITH_PROXY : DEFAULT_NO_PROXY;
        }

        // 语言偏好：中文走中国区，其余走全球区
        String preferred = containsChinese(query) ? "bing-cn" : "bing-global";

        List<String> ordered = new ArrayList<>();
        if (configured.contains(preferred)) {
            ordered.add(preferred);
        }
        for (String engine : configured) {
            if (!ordered.contains(engine)) {
                ordered.add(engine);
            }
        }
        return ordered;
    }

    /** 是否含中日韩汉字（用于中英文检索策略分流） */
    public static boolean containsChinese(String text) {
        if (text == null) {
            return false;
        }
        for (int i = 0; i < text.length(); i++) {
            if (Character.UnicodeScript.of(text.charAt(i)) == Character.UnicodeScript.HAN) {
                return true;
            }
        }
        return false;
    }
}
