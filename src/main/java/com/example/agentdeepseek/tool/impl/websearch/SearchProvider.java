package com.example.agentdeepseek.tool.impl.websearch;

/**
 * 搜索通道统一契约。
 *
 * <p>各搜索引擎的差异（端点形式、解析规则、适用网络环境）全部封装在实现类内部，
 * 编排器只按顺序调用、收集结果，再由融合器统一处理。</p>
 *
 * <p>约定：</p>
 * <ul>
 *   <li>{@link #isApplicable} 只做前置判断，不发请求；</li>
 *   <li>{@link #search} 返回原始条目，<b>不要把解码后的跳转链当作真实地址</b>，
 *       解包工作统一由 {@link RedirectUnwrapper} 负责，避免每个通道重复实现；</li>
 *   <li>失败必须给出可读原因，最终会展示给使用者。</li>
 * </ul>
 */
public interface SearchProvider {

    /** 通道标识（配置里使用的 ID，如 bing-global / duckduckgo / baidu） */
    String id();

    /** 展示名（出现在输出与日志里） */
    String displayName();

    /**
     * 当前环境是否可用。
     *
     * @param proxyActive 本机是否检测到可用代理（部分引擎仅在国内直连时可用）
     */
    boolean isApplicable(boolean proxyActive);

    /**
     * 执行搜索。
     *
     * @param query      已编码前的原始关键词
     * @param maxResults 期望条数上限（通道可自行决定是否遵守）
     */
    ProviderOutcome search(String query, int maxResults);
}
