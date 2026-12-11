package com.example.agentdeepseek.cost.model.vo;

import lombok.Data;

/**
 * LLM 用量汇总 VO（会话维度 / 时间维度通用）
 * <p>
 * 直接由 SQL 聚合返回（下划线别名自动映射驼峰），派生字段由服务层按单价表填充。
 * </p>
 */
@Data
public class TokenUsageSummaryVO {

    /** 有 usage 的请求次数（未返回 usage 的请求不计入） */
    private long requestCount;

    /** 输入 token 总数（命中 + 未命中） */
    private long promptTokens;

    /** 输出 token 总数（含思考链） */
    private long completionTokens;

    /** 输入 + 输出总 token */
    private long totalTokens;

    /** 缓存命中输入 token */
    private long cacheHitTokens;

    /** 缓存未命中输入 token */
    private long cacheMissTokens;

    /** 思考链 token（已包含在 completionTokens 内） */
    private long reasoningTokens;

    /** 估算费用（元，SQL 侧已按记录内的 cost_estimate 累加；无单价记录不计入） */
    private double costEstimate;

    /**
     * 「有单价、可估算成本」的请求条数。
     * <p>
     * 用它区分「真的花了 0 元」和「不知道多少钱」：
     * <ul>
     *   <li>{@code pricedRequestCount == 0 && requestCount > 0} → 金额不可用，前端显示「—」</li>
     *   <li>{@code pricedRequestCount < requestCount} → 部分请求未配置单价，金额是下限</li>
     * </ul>
     * </p>
     */
    private long pricedRequestCount;

    // ==================== 派生字段（服务层计算） ====================

    /** 缓存命中率（0~1）；-1 表示 Provider 未返回缓存字段，无数据 */
    private double cacheHitRate;

    /** 命中部分估算费用（元） */
    private double cacheHitCost;

    /** 未命中部分估算费用（元） */
    private double cacheMissCost;

    /** 输出部分估算费用（元） */
    private double outputCost;

    /**
     * 三段费用拆分是否可用。
     * <p>
     * 为 {@code false} 时（统计范围内没有任何模型配置单价）三段费用恒为 0，
     * 前端应隐藏「费用结构」图，避免显示一条全 0 的假结构。
     * </p>
     */
    private boolean breakdownAvailable;

    // ==================== 峰谷计价（2026-11-18 新增） ====================

    /**
     * 是否启用峰谷计价。
     * <p>为 {@code true} 时，前端应展示「当前时段」与「高峰/空闲分别花了多少」；
     * 为 {@code false} 时这些字段一律无意义（平台全天一个价）。</p>
     */
    private boolean peakPricingEnabled;

    /** 当前（此刻）所处时段：{@code peak} / {@code off-peak} / {@code null}；供看板提示「现在按高峰价计费」 */
    private String currentPeriod;

    /** 高峰时段记录的费用合计（元）—— 用于让用户直观看到「高峰比空闲贵多少」 */
    private double peakCostEstimate;

    /** 空闲时段记录的费用合计（元） */
    private double offPeakCostEstimate;

    /**
     * 本次统计范围内生效的<b>计费模式</b>：{@code TOKEN} / {@code QUOTA} / {@code FREE}。
     *
     * <p><b>为什么需要把它透传给前端</b>：金额不可用有两种完全不同的原因，用户看到的文案必须能区分 ——</p>
     * <ul>
     *   <li>{@code TOKEN} 且金额为空 → 「该模型未配置单价」（可以补配置）</li>
     *   <li>{@code QUOTA} → 「套餐 / 次数制，不按 token 计价」（<b>本来就不该有金额</b>，
     *       如火山 Coding Plan 200 元 / 9 万次）；说成「未配置单价」会误导用户去配一个不存在的单价</li>
     *   <li>{@code FREE} → 「本地模型，无费用」（如 Ollama）</li>
     * </ul>
     *
     * <p>判定来源是 {@code ProviderRegistry} 的档案（含 baseUrl 区分同 Provider 的两种形态），
     * 不是前端猜测。</p>
     */
    private String pricingMode = "TOKEN";
}
