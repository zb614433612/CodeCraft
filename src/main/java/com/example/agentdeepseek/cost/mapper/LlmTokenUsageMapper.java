package com.example.agentdeepseek.cost.mapper;

import com.example.agentdeepseek.cost.model.entity.LlmTokenUsage;
import com.example.agentdeepseek.cost.model.vo.TokenUsageGroupVO;
import com.example.agentdeepseek.cost.model.vo.TokenUsagePeriodBreakdownVO;
import com.example.agentdeepseek.cost.model.vo.TokenUsageSummaryVO;
import com.example.agentdeepseek.cost.model.vo.TokenUsageTurnVO;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.springframework.stereotype.Repository;

import java.time.LocalDateTime;
import java.util.List;

/**
 * LLM 调用用量数据访问接口（成本可观测）。
 *
 * <p><b>批次 2 起 SQL 全部外置到 XML</b>：{@code src/main/resources/mapper/cost/LlmTokenUsageMapper.xml}。
 * 本接口只保留方法声明与非 SQL 注解，禁止再写 {@code @Select} / {@code @Insert} / {@code @Update} / {@code @Delete}。</p>
 *
 * <p>设计要点：</p>
 * <ul>
 *   <li>每轮 API 请求一条记录，不做「会话级预聚合」——否则看不到工具循环的轮次膨胀；</li>
 *   <li>命中/未命中分开存：两者单价相差约 120 倍，混算会得出完全错误的成本结论；</li>
 *   <li>聚合 SQL 使用下划线别名，依赖全局 {@code map-underscore-to-camel-case} 映射到 VO 驼峰字段。</li>
 * </ul>
 */
@Mapper
@Repository
public interface LlmTokenUsageMapper {

    /** 插入一条用量记录（useGeneratedKeys 回填 id，见 XML） */
    int insert(LlmTokenUsage usage);

    /**
     * 插入一条用量记录（不含 turn_id）。
     *
     * <p>兜底用：老库若因方言差异没能迁移出 {@code turn_id} 列，带该列的 insert 会整条失败，
     * 导致成本记账彻底断掉。降级用这条语句写入，代价只是「本轮无法按轮展示」，
     * 但会话/时间维度汇总（成本看板）仍然完整。</p>
     */
    int insertWithoutTurn(LlmTokenUsage usage);

    /** 会话维度汇总 */
    TokenUsageSummaryVO summarizeByConversation(@Param("conversationId") Long conversationId);

    /**
     * 查询会话「最近一次」请求的用量记录（用于向前端透传真实上下文大小）。
     *
     * <p>按 {@code id DESC} 排序而不是 {@code created_at}：同一次工具循环可能在同一毫秒
     * 落多条记录，id 严格递增，顺序稳定。</p>
     *
     * @param conversationId 会话 ID
     * @return 最近一条用量记录；从未请求过返回 {@code null}
     */
    LlmTokenUsage selectLatestUsage(@Param("conversationId") Long conversationId);

    /** 时间范围汇总（from 含，to 不含） */
    TokenUsageSummaryVO summarizeByTimeRange(@Param("from") LocalDateTime from,
                                             @Param("to") LocalDateTime to);

    /**
     * 统计时间范围内出现过的 Provider 编码（去重）。
     *
     * <p>成本看板要判定「这批数据能不能估算金额」，依据是计费模式（套餐制 Provider 不能按单价算），
     * 而汇总 VO 里没有 provider 维度，因此必须单独查一次。返回 {@code null} 的元素由服务层忽略。</p>
     */
    List<String> selectDistinctProviders(@Param("from") LocalDateTime from,
                                         @Param("to") LocalDateTime to);

    /** 按模型分组统计（时间范围内，按费用倒序） */
    List<TokenUsageGroupVO> summarizeByModel(@Param("from") LocalDateTime from);

    /** 按会话分组统计（时间范围内，按费用倒序取前 N） */
    List<TokenUsageGroupVO> summarizeTopConversations(@Param("from") LocalDateTime from,
                                                      @Param("limit") int limit);

    /** 按「模型 + 计价时段」分组的 token 汇总（费用结构拆分专用，会话维度） */
    List<TokenUsagePeriodBreakdownVO> summarizeBreakdownByConversation(
            @Param("conversationId") Long conversationId);

    /** 按「模型 + 计价时段」分组的 token 汇总（时间范围维度） */
    List<TokenUsagePeriodBreakdownVO> summarizeBreakdownByRange(@Param("from") LocalDateTime from,
                                                                @Param("to") LocalDateTime to);

    /** 会话内明细（按 id 正序，便于观察轮次演进） */
    List<LlmTokenUsage> selectByConversationId(@Param("conversationId") Long conversationId);

    /**
     * 会话内按「轮次」聚合（一次用户提问 = 一轮，含工具循环内的多次请求）。
     *
     * <p>只统计 turn_id 非空的记录：存量数据没有 turn_id，硬塞进某一轮会造成「某轮成本虚高」。
     * 排序用 MIN(id) 而非 turn_id：turn_id 是「时间戳-随机串」，按字符串排序在跨天时不可靠。</p>
     */
    List<TokenUsageTurnVO> summarizeByTurn(@Param("conversationId") Long conversationId);

    /**
     * 会话内「轮次 → 响应实际模型」明细（只取 turn_id / response_model / id 三列）。
     *
     * <p>用于聊天页展示 auto 本轮到底被平台路由到了哪些模型。刻意不做 SQL 聚合：
     * {@code GROUP_CONCAT} / {@code LISTAGG} 在 H2、MySQL、PostgreSQL 写法不一致，
     * 而本表要同时跑三种库，取明细后在 service 层组装更稳。</p>
     */
    List<LlmTokenUsage> selectTurnResponseModels(@Param("conversationId") Long conversationId);

    /** 会话内最近 N 条明细（倒序） */
    List<LlmTokenUsage> selectRecentByConversationId(@Param("conversationId") Long conversationId,
                                                     @Param("limit") int limit);

    /** 清理指定时间之前的记录（保留期外数据） */
    int deleteBefore(@Param("before") LocalDateTime before);

    /**
     * 删除某个会话的全部用量记录（会话删除时级联清理）。
     *
     * <p>用量记录带 conversation_id 但没有外键，会话删掉后这些行会变成孤儿数据 ——
     * 成本看板里会出现「会话#42（已删除）」的幽灵分组。时间维度汇总不受影响，它只关心已发生的花费。</p>
     */
    int deleteByConversationId(@Param("conversationId") Long conversationId);
}