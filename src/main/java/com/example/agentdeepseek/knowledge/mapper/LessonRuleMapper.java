package com.example.agentdeepseek.knowledge.mapper;

import com.example.agentdeepseek.knowledge.model.entity.LessonRule;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.springframework.stereotype.Repository;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

/**
 * 归一化规则数据访问接口。
 *
 * <p><b>批次 6a 起 SQL 全部外置</b>：{@code src/main/resources/mapper/knowledge/LessonRuleMapper.xml}。</p>
 *
 * <p>淘汰策略是「使用度替代时间」：只淘汰候选（status=0）+ 从未被提取命中（match_hit_count=0）
 * + 非人工的规则；转正规则与被使用过的候选永不因容量淘汰。</p>
 */
@Mapper
@Repository
public interface LessonRuleMapper {

    /** 全量规则（数据量小，Service 内存 contains 匹配） */
    List<LessonRule> selectAll();

    /** 按文本片段精确查重 */
    Optional<LessonRule> selectByPattern(@Param("textPattern") String textPattern);

    /** 插入候选规则（match_hit_count 初始 0，status 初始 0） */
    int insert(LessonRule rule);

    /** 同 pattern 再次沉淀：hit_count+1，≥2 次自动转正，并用非空 category/code 覆盖旧值 */
    int incrementHit(@Param("id") Long id,
                     @Param("errorCategory") String errorCategory,
                     @Param("errorCode") String errorCode,
                     @Param("updatedAt") LocalDateTime updatedAt);

    /** 使用度追踪：提取时实际命中该规则 → match_hit_count+1 */
    int incrementMatchHit(@Param("id") Long id, @Param("updatedAt") LocalDateTime updatedAt);

    /** 容量淘汰：只清「候选 + 从未命中 + 非人工 + 最旧」的规则 */
    int deleteUnusedCandidates(@Param("n") int n);

    /** 规则总数（候选 + 转正） */
    long count();

    /** 转正规则数 */
    long countActive();

    /** 候选规则数（不含人工规则，与容量淘汰语义一致） */
    long countCandidates();

    /** 提取命中总次数（规则使用度） */
    long sumMatchHits();

    /** 物理删除（管理操作/验证清理） */
    int deleteById(@Param("id") Long id);
}