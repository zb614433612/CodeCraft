package com.example.agentdeepseek.knowledge.service.skill;

import com.example.agentdeepseek.knowledge.model.entity.Skill;

import java.util.List;

/**
 * 技能服务接口
 */
public interface SkillService {

    Skill createSkill(String name, String description, String toolNames, String instructions,
                      String triggerWords, Long userId, String agentType);

    /**
     * 用完整对象创建技能（支持 Agent Skills 标准字段 license / compatibility / metadata）。
     *
     * <p>新增这个入口而不是给老方法加三个参数：老方法已经 7 个参数，再加就成 10 个，
     * 调用方一多必然出现「传错位置」的静默 bug（全字符串参数尤其危险）。</p>
     *
     * <p>置信度与三组计数由实现类兜底初始化，调用方不必填。</p>
     */
    Skill createSkill(Skill skill);

    Skill updateSkill(Long skillId, String name, String description, String toolNames,
                      String instructions, String triggerWords, Long userId);

    /**
     * 用「补丁对象」更新技能：<b>只覆盖非 null 字段</b>，null 表示保持原值。
     *
     * <p>这个语义很重要——UI 只改许可证时不会把执行步骤冲掉；
     * 老方法委托到这里时也靠它保证「没传的字段不被清空」。</p>
     *
     * @param patch 要覆盖的字段（name / description / toolNames / instructions / triggerWords /
     *              license / compatibility / metadata）
     */
    Skill updateSkill(Long skillId, Skill patch, Long userId);

    void deleteSkill(Long skillId, Long userId);

    List<Skill> listSkills(Long userId);

    List<Skill> listActiveSkills(Long userId, String agentType);

    /**
     * 根据Agent配置ID获取活跃技能列表
     */
    List<Skill> listActiveByAgentConfigId(Long agentConfigId);

    Skill getSkillById(Long skillId);

    Skill reportResult(Long skillId, boolean success);

    /**
     * 检查两个技能的相似度
     * @return 相似度 0.0-1.0
     */
    double calculateSimilarity(Skill a, Skill b);
}
