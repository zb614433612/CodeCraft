package com.example.agentdeepseek.cost.service;

import com.example.agentdeepseek.cost.model.entity.LlmTokenUsage;
import com.example.agentdeepseek.cost.model.vo.TokenPricingContextVO;
import com.example.agentdeepseek.cost.model.vo.TokenUsageGroupVO;
import com.example.agentdeepseek.cost.model.vo.TokenUsageSummaryVO;
import com.example.agentdeepseek.cost.model.vo.TokenUsageTurnVO;

import java.util.List;

/**
 * LLM 成本统计服务（cost 域对外门面，批次 2 新增）。
 *
 * <p>为什么要把原来的实现类拆成「接口 + impl」：依赖守卫需要按包路径区分
 * 「可被其他域引用的门面」与「禁止引用的实现类」。同包时两者路径一致，
 * 规则无法机械校验，跨域调用就会悄悄穿透到实现细节。</p>
 *
 * <p>本接口即 cost 域的对外契约：其他域（chat / conversation / llm）需要读写成本数据时，
 * 只能经由这里，不得直接访问 cost 域的 Mapper。</p>
 */
public interface TokenUsageService {

    /**
     * 汇总统计。
     *
     * @param range          时间范围：today / 7d / 30d / all（conversationId 非空时忽略）
     * @param conversationId 指定会话（可为空）
     */
    TokenUsageSummaryVO summary(String range, Long conversationId);

    /** 按模型聚合 */
    List<TokenUsageGroupVO> groupByModel(String range);

    /** 按会话聚合（Top N） */
    List<TokenUsageGroupVO> groupByConversation(String range, Integer limit);

    /** 某会话的用量明细 */
    List<LlmTokenUsage> detailByConversation(Long conversationId);

    /** 某会话按「轮」归并的用量（一次提问在工具循环里会拆成多次请求） */
    List<TokenUsageTurnVO> turnUsage(Long conversationId);

    /** 指定平台的计价上下文（单价、峰谷、计价模式） */
    TokenPricingContextVO pricingContext(String provider);

    // ==================== 写入与清理（供其他域经门面调用）====================

    /*
      为什么这四个方法必须在这里：chat 域（用量落库）与 conversation 域（透传上下文大小、
      删会话级联清理）原先直接注入本域的 Mapper，跨域穿透到数据访问层。
      收口到门面后，其他域只能看到「记一笔 / 取最近一笔 / 删一批」三个语义动作，
      不再知道底层是哪张表、哪个 Mapper。
    */

    /** 记录一条用量（带 turn_id 的通道） */
    void recordUsage(LlmTokenUsage usage);

    /** 记录一条用量（不含 turn_id）：老库缺列的降级通道 */
    void recordUsageWithoutTurn(LlmTokenUsage usage);

    /** 某会话最近一次请求的用量（用于向前端透传真实上下文大小） */
    LlmTokenUsage latestUsage(Long conversationId);

    /** 删除某会话的全部用量记录（会话删除时级联清理），返回删除条数 */
    int deleteByConversationId(Long conversationId);
}