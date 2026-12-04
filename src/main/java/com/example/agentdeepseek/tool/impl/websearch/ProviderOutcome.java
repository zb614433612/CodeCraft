package com.example.agentdeepseek.tool.impl.websearch;

import java.util.List;

/**
 * 单个搜索通道的执行结果。
 *
 * <p>与 web_fetch 的通道结果模型思路一致：通道只负责「拿到原始条目」，
 * 不参与排序与去重。这样新增搜索引擎时不需要改动融合逻辑，
 * 调整排序算法时也不会触碰任何通道实现。</p>
 *
 * <p>{@code message} 会原样出现在最终输出的「检索源状态」里——
 * 失败时必须说清楚是超时、反爬、还是解析 0 条，否则使用者无法判断该换网络还是该换关键词。</p>
 */
public record ProviderOutcome(
        Status status,
        String providerId,
        String displayName,
        List<SearchHit> hits,
        String message,
        long costMs
) {

    public enum Status {
        /** 拿到结果 */
        SUCCESS,
        /** 请求成功但没有解析出结果（可能是真无结果，也可能是解析失效） */
        EMPTY,
        /** 请求失败（超时、反爬、异常） */
        FAILED
    }

    public static ProviderOutcome success(String id, String displayName, List<SearchHit> hits, long costMs) {
        return new ProviderOutcome(Status.SUCCESS, id, displayName, hits,
                displayName + "：解析 " + hits.size() + " 条", costMs);
    }

    public static ProviderOutcome empty(String id, String displayName, String reason, long costMs) {
        return new ProviderOutcome(Status.EMPTY, id, displayName, List.of(),
                displayName + "：" + reason, costMs);
    }

    public static ProviderOutcome failed(String id, String displayName, String reason, long costMs) {
        return new ProviderOutcome(Status.FAILED, id, displayName, List.of(),
                displayName + "：" + reason, costMs);
    }

    public boolean hasHits() {
        return status == Status.SUCCESS && hits != null && !hits.isEmpty();
    }
}
