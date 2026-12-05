package com.example.agentdeepseek.mapper;

import com.example.agentdeepseek.model.entity.Skill;
import org.apache.ibatis.annotations.*;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.Optional;

/**
 * 技能数据访问接口
 */
@Mapper
@Repository
public interface SkillMapper {

    /**
     * 查询列清单。
     *
     * <p>抽成常量是因为本接口有 5 处 SELECT，加一个字段要同步改 5 行 SQL + 1 个 ResultMap ——
     * 靠人工逐处补，漏一处就是「某个入口读出来字段永远是 null」这种极难发现的 bug。
     * 接口常量是编译期常量，可以直接拼进注解值。</p>
     *
     * <p>末尾三项 {@code license / compatibility / metadata} 是 Agent Skills 开放标准字段。</p>
     */
    String COLS = "id, name, description, tool_names, instructions, trigger_words, confidence, "
            + "usage_count, success_count, fail_count, user_id, agent_type, agent_config_id, "
            + "license, compatibility, metadata, created_at, updated_at";

    /*
     * INSERT 专用列清单（不含 id）。
     * 2026-12-05 修复：@Insert 原先直接复用 COLS，而 COLS 含 id（供 SELECT 用），
     * VALUES 里却只有 17 个参数（id 由数据库自增生成），触发 H2 的
     * 「Column count does not match」——创建技能 100% 失败（18 列 vs 17 值）。
     * 自增主键不能出现在 INSERT 列清单里，故单独定义一份。
     */
    String INSERT_COLS = "name, description, tool_names, instructions, trigger_words, confidence, "
            + "usage_count, success_count, fail_count, user_id, agent_type, agent_config_id, "
            + "license, compatibility, metadata, created_at, updated_at";

    String INSERT_VALUES = "(#{name}, #{description}, #{toolNames}, #{instructions}, #{triggerWords}, #{confidence}, "
            + "#{usageCount}, #{successCount}, #{failCount}, #{userId}, #{agentType}, #{agentConfigId}, "
            + "#{license}, #{compatibility}, #{metadata}, #{createdAt}, #{updatedAt})";

    @Insert("INSERT INTO skill (" + INSERT_COLS + ") VALUES " + INSERT_VALUES)
    @Options(useGeneratedKeys = true, keyProperty = "id")
    int insert(Skill skill);

    @Select("SELECT " + COLS + " FROM skill WHERE id = #{id}")
    @Results(id = "skillResultMap", value = {
        @Result(property = "id", column = "id"),
        @Result(property = "name", column = "name"),
        @Result(property = "description", column = "description"),
        @Result(property = "toolNames", column = "tool_names"),
        @Result(property = "instructions", column = "instructions"),
        @Result(property = "triggerWords", column = "trigger_words"),
        @Result(property = "confidence", column = "confidence"),
        @Result(property = "usageCount", column = "usage_count"),
        @Result(property = "successCount", column = "success_count"),
        @Result(property = "failCount", column = "fail_count"),
        @Result(property = "userId", column = "user_id"),
        @Result(property = "agentType", column = "agent_type"),
        @Result(property = "agentConfigId", column = "agent_config_id"),
        @Result(property = "license", column = "license"),
        @Result(property = "compatibility", column = "compatibility"),
        @Result(property = "metadata", column = "metadata"),
        @Result(property = "createdAt", column = "created_at"),
        @Result(property = "updatedAt", column = "updated_at")
    })
    Optional<Skill> selectById(Long id);

    @Select("SELECT " + COLS + " FROM skill WHERE user_id = #{userId} AND agent_type = #{agentType} "
            + "ORDER BY confidence DESC, usage_count DESC")
    @ResultMap("skillResultMap")
    List<Skill> selectByUserAndAgent(@Param("userId") Long userId, @Param("agentType") String agentType);

    @Select("SELECT " + COLS + " FROM skill WHERE user_id = #{userId} AND agent_type = #{agentType} "
            + "AND confidence >= 0.1 ORDER BY confidence DESC, usage_count DESC")
    @ResultMap("skillResultMap")
    List<Skill> selectActiveByUserAndAgent(@Param("userId") Long userId, @Param("agentType") String agentType);

    @Select("SELECT " + COLS + " FROM skill WHERE user_id = #{userId} ORDER BY created_at DESC")
    @ResultMap("skillResultMap")
    List<Skill> selectByUserId(@Param("userId") Long userId);

    /**
     * 按 agentConfigId 查询活跃技能
     */
    @Select("SELECT " + COLS + " FROM skill "
            + "WHERE (agent_config_id = #{agentConfigId} OR agent_config_id IS NULL) AND confidence >= 0.1 "
            + "ORDER BY confidence DESC, usage_count DESC")
    @ResultMap("skillResultMap")
    List<Skill> selectActiveByAgentConfigId(@Param("agentConfigId") Long agentConfigId);

    /**
     * 更新技能的可编辑字段。
     *
     * <p>只覆盖「用户/模型能改的内容」，不动置信度与三组计数——那些由
     * {@link #atomicReportResult} 在 SQL 层原子维护，放进这里会造成并发覆盖。</p>
     */
    @Update("UPDATE skill SET name = #{name}, description = #{description}, "
            + "tool_names = #{toolNames}, instructions = #{instructions}, "
            + "trigger_words = #{triggerWords}, "
            + "license = #{license}, compatibility = #{compatibility}, metadata = #{metadata} "
            + "WHERE id = #{id}")
    int update(Skill skill);

    @Delete("DELETE FROM skill WHERE id = #{id}")
    int delete(Long id);

    /**
     * 原子化报告技能执行结果（无竞态）
     * 使用 SQL 层原子更新避免并发读写导致计数丢失
     * confidence 采用贝叶斯先验 Beta(1,1) Laplace 平滑：
     *   (成功数 + 1) / (总次数 + 2)，初始 0 使用时置信度为 0.5
     */
    @Update("UPDATE skill SET " +
            "usage_count = usage_count + 1, " +
            "success_count = success_count + #{successInc}, " +
            "fail_count = fail_count + #{failInc}, " +
            "confidence = ROUND((success_count + #{successInc} + 1.0) / (usage_count + 3.0), 4) " +
            "WHERE id = #{id}")
    int atomicReportResult(@Param("id") Long id,
                           @Param("successInc") int successInc,
                           @Param("failInc") int failInc);
}
