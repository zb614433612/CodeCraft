package com.example.agentdeepseek.cost.model.entity;

import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.LocalDateTime;

/**
 * LLM 调用用量记录实体
 * <p>
 * 每次向模型发起一次请求（含工具循环内的每一轮）落一条，用于成本可观测：
 * <ul>
 *   <li><b>真实用量</b>：直接取 Provider 响应 usage 字段，不做估算</li>
 *   <li><b>缓存明细</b>：命中/未命中分别记账（DeepSeek 两者单价相差约 120 倍，
 *       只看总量会严重误判成本结构）</li>
 *   <li><b>思考链</b>：reasoning token 按输出计价，且下一轮会作为未命中输入再次计费
 *       （双重计费），必须单独可见</li>
 * </ul>
 * </p>
 */
@Data
@NoArgsConstructor
@AllArgsConstructor
public class LlmTokenUsage {

    /** 主键 ID */
    private Long id;

    /** 会话 ID（可空：后台任务/定时任务无归属会话时为空） */
    private Long conversationId;

    /**
     * 轮次 ID（前端生成，一次用户提问一个）。
     * <p>
     * 工具循环会把同一次提问拆成多次 API 请求（每次一个 {@code iteration}），
     * 只有靠 turnId 才能把它们归并成「这一轮对话花了多少钱／命中率多少」。
     * 后台任务、定时任务无 turnId（可空），它们只参与会话/时间维度汇总。
     * </p>
     */
    private String turnId;

    /** 关联的 assistant 消息 ID（可空：落库时尚未生成消息 ID） */
    private Long messageId;

    /** 工具循环迭代轮次（0=非工具循环或未知） */
    private int iteration;

    /** Provider 编码，如 deepseek / openai / anthropic */
    private String provider;

    /** 模型名，如 deepseek-v4-pro（<b>请求下发</b>的模型） */
    private String model;

    /**
     * 响应返回的<b>实际</b>模型名（2026-12-30 新增）。
     *
     * <p>与 {@link #model} 不同即说明平台换了后端档位——百炼 Token Plan 的 {@code auto}
     * 由平台按任务复杂度自动选档，而官方文档明确「缓存数据存在模型间隔离，不会共享」，
     * 换档那一发整段前缀按未命中重新 prefill。没有这个字段，「换池」与「前缀被改写」
     * 在日志里长得一模一样，无法归因。</p>
     *
     * <p>可空：Provider 未回 model、或本条走的是 usage 帧丢失的兜底通道。</p>
     */
    private String responseModel;

    /** 输入 token 总数（命中 + 未命中） */
    private int promptTokens;

    /**
     * 该次请求发出前的上下文 raw 计数（messages + tools，未乘比率）。
     *
     * <p>与 {@link #promptTokens} 成对构成「上下文锥点」（2026-12-17）：上下文 token 估算 =
     * 锥点真实值 + 同口径 raw 增量。落库目的是进程重启后能把锥点找回来（否则退化为
     * raw×比率的兵底口径）。历史数据为 null（无锥点，不影响使用）。</p>
     */
    private Integer promptRawTokens;

    /**
     * 同一次请求的「可持久化表面」raw（剔除 latest_reminder 行与图片/文件块）。
     *
     * <p>展示端从 DB 只能重建这部分，所以与 {@link #promptRawTokens} 成对落库，
     * 供锥点重建时把展示口径的基准一并接回来（缺省 null 时退回用完整 raw 当基准）。</p>
     */
    private Integer promptBaseRawTokens;

    /**
     * 该次请求的 envelope 指纹（provider | model | tools 定义的 SHA-256）。
     *
     * <p>对齐 deepseek-harness：「提供方用量只在规范请求头完全相同时才可复用」。
     * 换模型/换工具集/改配置后旧锥点作废，退回固定启发式估算；重启后重建锥点时用它校验。</p>
     */
    private String promptEnvelopeDigest;

    /** 输出 token 总数（含思考链） */
    private int completionTokens;

    /** 输入 + 输出总 token */
    private int totalTokens;

    /** 缓存命中输入 token（prompt_cache_hit_tokens） */
    private int cacheHitTokens;

    /** 缓存未命中输入 token（prompt_cache_miss_tokens） */
    private int cacheMissTokens;

    /** 思考链 token（completion_tokens_details.reasoning_tokens） */
    private int reasoningTokens;

    /**
     * 估算费用（元），按<b>该模型配置的单价</b>计算。
     * <p>
     * <b>null 的语义是「该模型没有配置单价，本端不估算」，不是「花了 0 元」。</b>
     * 前端据此隐藏金额、只显示 token 与缓存命中率——把未知成本显示成 ¥0
     * 会让用户误以为这个 Provider 免费。
     * </p>
     */
    private Double costEstimate;

    // ==================== 计价快照（峰谷计价，2026-11-18 新增） ====================

    /**
     * 计价时段：{@code peak} / {@code off-peak} / {@code null}。
     *
     * <p>{@code null} 有两种含义：① 该平台/模型没有启用峰谷（这个概念不适用）；
     * ② 历史数据（本字段上线前的记录）。前端展示时据此隐藏时段标签。</p>
     */
    private String pricingPeriod;

    /**
     * 计价口径版本（如 {@code 2026-11-18-peak-v1}）。
     *
     * <p>历史数据<b>一律不回算</b>——改了就等于篡改当时的账。需要区分
     * 「旧价算的记录」与「峰谷价算的记录」时，看这个字段即可。</p>
     */
    private String pricingVersion;

    /**
     * 当时生效的三档单价快照（紧凑 JSON，审计用）。
     * <p>示例：{@code {"period":"peak","hit":0.04,"miss":2.0,"output":8.0}}</p>
     */
    private String unitPriceSnapshot;

    /** 创建时间 */
    private LocalDateTime createdAt;

    /**
     * 缓存命中率（0~1）
     * <p>hit / (hit + miss)；两者都为 0（Provider 未返回缓存字段）时返回 -1 表示"无数据"。</p>
     */
    public double getCacheHitRate() {
        int denom = cacheHitTokens + cacheMissTokens;
        if (denom <= 0) {
            return -1d;
        }
        return (double) cacheHitTokens / denom;
    }

    /**
     * 该条记录是否有效（Provider 确实返回了 usage）
     */
    public boolean isValid() {
        return totalTokens > 0 || promptTokens > 0 || completionTokens > 0;
    }
}
