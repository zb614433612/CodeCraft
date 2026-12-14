package com.example.agentdeepseek.knowledge.mapper;

import com.example.agentdeepseek.knowledge.model.entity.Skill;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.Optional;

/**
 * 技能数据访问接口。
 *
 * <p><b>批次 6a 起 SQL 全部外置</b>：{@code src/main/resources/mapper/knowledge/SkillMapper.xml}。</p>
 *
 * <p>列清单在 XML 里分两份（含 id / 不含 id），因为 INSERT 不能带自增主键 ——
 * 历史上曾复用同一份列清单导致「Column count does not match」，创建技能 100% 失败。</p>
 */
@Mapper
@Repository
public interface SkillMapper {

    /** 新增技能（自增主键回填） */
    int insert(Skill skill);

    /** 按 id 查 */
    Optional<Skill> selectById(Long id);

    /** 某用户在某智能体类型下的全部技能 */
    List<Skill> selectByUserAndAgent(@Param("userId") Long userId, @Param("agentType") String agentType);

    /** 某用户在某智能体类型下的活跃技能（confidence ≥ 0.1） */
    List<Skill> selectActiveByUserAndAgent(@Param("userId") Long userId, @Param("agentType") String agentType);

    /** 某用户的全部技能 */
    List<Skill> selectByUserId(@Param("userId") Long userId);

    /** 按 agentConfigId 查询活跃技能（含未绑定配置的通用技能） */
    List<Skill> selectActiveByAgentConfigId(@Param("agentConfigId") Long agentConfigId);

    /** 更新可编辑字段（不动置信度与计数，那些由 atomicReportResult 维护） */
    int update(Skill skill);

    /** 删除 */
    int delete(Long id);

    /** 原子化报告执行结果（SQL 层原子更新，避免并发计数丢失） */
    int atomicReportResult(@Param("id") Long id,
                           @Param("successInc") int successInc,
                           @Param("failInc") int failInc);
}