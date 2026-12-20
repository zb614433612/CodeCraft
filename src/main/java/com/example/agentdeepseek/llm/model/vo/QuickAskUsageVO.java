package com.example.agentdeepseek.llm.model.vo;

import lombok.Data;

/**
 * llm 域的用量 / 计价快照 DTO（{@code QuickAskResultVO} 的一部分）。
 *
 * <p>为什么要单独一个同域 DTO：{@code ModuleDependencyMatrix} 的 llm 行只有 {@code ops + platform}，
 * 而 R6 按 import 全限定名的域前缀判、不区分子包 —— {@code llm} 的新类一旦 import
 * {@code cost.model.entity.LlmTokenUsage} 就会新增一条未豁免违规（严格模式 {@code mvn test} 直接红）。
 * 所以取字段这一步下沉到**已被 allowlist 豁免**的 {@code TokenUsageParser.toQuickAskUsage(...)}，
 * 本 DTO 只承载数值，llm 域不外泄 cost 域类型。</p>
 */
@Data
public class QuickAskUsageVO {

    private int promptTokens;
    private int completionTokens;
    private int totalTokens;
    private int cacheHitTokens;
    private int cacheMissTokens;
    private int reasoningTokens;

    /** 估算金额；null = 不可估算（未配单价 / 套餐制 / 本地免费） */
    private Double costEstimate;
    /** 计价时段：peak / off-peak / null（平台无峰谷） */
    private String pricingPeriod;
    /** 计价口径版本 */
    private String pricingVersion;
    /** 当时生效的三档单价快照（JSON，审计用） */
    private String unitPriceSnapshot;
}
