package com.example.agentdeepseek.knowledge.service.skill.impl;

import com.example.agentdeepseek.knowledge.mapper.SkillMapper;
import com.example.agentdeepseek.knowledge.model.entity.Skill;
import com.example.agentdeepseek.knowledge.service.skill.SkillService;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * 技能服务实现
 */
@Slf4j
@Service
public class SkillServiceImpl implements SkillService {

    private final SkillMapper skillMapper;
    private final ObjectMapper objectMapper;
    private final org.springframework.jdbc.core.JdbcTemplate jdbcTemplate;

    public SkillServiceImpl(SkillMapper skillMapper, ObjectMapper objectMapper,
                            org.springframework.jdbc.core.JdbcTemplate jdbcTemplate) {
        this.skillMapper = skillMapper;
        this.objectMapper = objectMapper;
        this.jdbcTemplate = jdbcTemplate;
    }

    /**
     * 兼容旧库：补齐 Agent Skills 标准字段（license / compatibility / metadata）。
     *
     * <p><b>为什么还需要这段代码</b>：schema.sql 里的 {@code CREATE TABLE IF NOT EXISTS} 只对新库生效，
     * 已经存在的 H2 文件库不会重新建表。升级上来的用户必须靠 ALTER 补列，
     * 否则新字段一读就报「列不存在」，整个技能列表直接打不开。</p>
     *
     * <p>逐列 try-catch 而不是先查 information_schema：H2 在 MODE=MySQL 下元数据查询的行为
     * 不完全一致，而「执行失败即说明列已存在」这个判断零成本且足够准确，
     * 与项目里其他表的迁移写法保持一致。</p>
     */
    @jakarta.annotation.PostConstruct
    public void migrateStandardFields() {
        String[] alters = {
                "ALTER TABLE skill ADD COLUMN license VARCHAR(100)",
                "ALTER TABLE skill ADD COLUMN compatibility VARCHAR(500)",
                "ALTER TABLE skill ADD COLUMN metadata CLOB"
        };
        for (String sql : alters) {
            try {
                jdbcTemplate.execute(sql);
                log.info("技能表已补齐标准字段: {}", sql);
            } catch (Exception ignored) {
                // 列已存在——这是每次正常启动都会走到的分支，不必打日志
            }
        }
    }

    @Override
    public Skill createSkill(String name, String description, String toolNames, String instructions,
                             String triggerWords, Long userId, String agentType) {
        return createSkill(new Skill(name, description, toolNames, instructions, triggerWords, userId, agentType));
    }

    @Override
    public Skill createSkill(Skill skill) {
        // 兜底初始化：调用方只负责业务字段，运行期字段必须在这里保证有初值。
        // 否则 insert 进去是 NULL，后面 confidence 参与排序、计数参与统计时就会踩空指针。
        if (skill.getConfidence() == null) skill.setConfidence(0.5);
        if (skill.getUsageCount() == null) skill.setUsageCount(0);
        if (skill.getSuccessCount() == null) skill.setSuccessCount(0);
        if (skill.getFailCount() == null) skill.setFailCount(0);
        // agent_type 是 NOT NULL 列，缺省时用 "custom"（与 skill 工具创建路径一致）
        if (skill.getAgentType() == null || skill.getAgentType().isBlank()) {
            skill.setAgentType("custom");
        }
        LocalDateTime now = LocalDateTime.now();
        skill.setCreatedAt(now);
        skill.setUpdatedAt(now);
        skillMapper.insert(skill);
        log.info("用户 {} 创建技能: {} (ID={}), 关联工具: {}, 触发词: {}, 许可证: {}",
                skill.getUserId(), skill.getName(), skill.getId(), skill.getToolNames(),
                skill.getTriggerWords(), skill.getLicense());
        return skill;
    }

    @Override
    public Skill updateSkill(Long skillId, String name, String description, String toolNames,
                             String instructions, String triggerWords, Long userId) {
        // 委托给「补丁对象」重载：新字段留 null → 保持原值，不会被这条老路径清空。
        // 这样老调用点一行都不用改，新字段也不会被它们误伤。
        Skill patch = new Skill();
        patch.setName(name);
        patch.setDescription(description);
        patch.setToolNames(toolNames);
        patch.setInstructions(instructions);
        patch.setTriggerWords(triggerWords);
        return updateSkill(skillId, patch, userId);
    }

    @Override
    public Skill updateSkill(Long skillId, Skill patch, Long userId) {
        Skill skill = skillMapper.selectById(skillId).orElse(null);
        if (skill == null) {
            throw new IllegalArgumentException("技能不存在: " + skillId);
        }
        if (skill.getUserId() != null && !skill.getUserId().equals(userId)) {
            throw new SecurityException("无权修改其他用户的技能");
        }
        // 逐字段判空 = 「只覆盖调用方明确给出的字段」，null 一律保持原值
        if (patch.getName() != null) skill.setName(patch.getName());
        if (patch.getDescription() != null) skill.setDescription(patch.getDescription());
        if (patch.getToolNames() != null) skill.setToolNames(patch.getToolNames());
        if (patch.getInstructions() != null) skill.setInstructions(patch.getInstructions());
        if (patch.getTriggerWords() != null) skill.setTriggerWords(patch.getTriggerWords());
        if (patch.getLicense() != null) skill.setLicense(patch.getLicense());
        if (patch.getCompatibility() != null) skill.setCompatibility(patch.getCompatibility());
        if (patch.getMetadata() != null) skill.setMetadata(patch.getMetadata());
        skill.setUpdatedAt(LocalDateTime.now());
        skillMapper.update(skill);
        log.info("用户 {} 更新技能: {} (ID={})", userId, skill.getName(), skillId);
        return skill;
    }

    @Override
    public void deleteSkill(Long skillId, Long userId) {
        Skill skill = skillMapper.selectById(skillId).orElse(null);
        if (skill == null) {
            throw new IllegalArgumentException("技能不存在: " + skillId);
        }
        if (!skill.getUserId().equals(userId)) {
            throw new SecurityException("无权删除其他用户的技能");
        }
        skillMapper.delete(skillId);
        log.info("用户 {} 删除技能: {} (ID={})", userId, skill.getName(), skillId);
    }

    @Override
    public List<Skill> listSkills(Long userId) {
        return skillMapper.selectByUserId(userId);
    }

    @Override
    public List<Skill> listActiveSkills(Long userId, String agentType) {
        return skillMapper.selectActiveByUserAndAgent(userId, agentType);
    }

    @Override
    public List<Skill> listActiveByAgentConfigId(Long agentConfigId) {
        return skillMapper.selectActiveByAgentConfigId(agentConfigId);
    }

    @Override
    public Skill getSkillById(Long skillId) {
        return skillMapper.selectById(skillId)
                .orElseThrow(() -> new IllegalArgumentException("技能不存在: " + skillId));
    }

    @Override
    public Skill reportResult(Long skillId, boolean success) {
        int successInc = success ? 1 : 0;
        int failInc = success ? 0 : 1;
        skillMapper.atomicReportResult(skillId, successInc, failInc);
        Skill skill = getSkillById(skillId);
        log.debug("技能 {} 执行结果: success={}, 置信度={}", skillId, success, skill.getConfidence());
        return skill;
    }

    @Override
    public double calculateSimilarity(Skill a, Skill b) {
        String textA = (a.getName() + " " + a.getDescription()).toLowerCase();
        String textB = (b.getName() + " " + b.getDescription()).toLowerCase();
        double textSimilarity = jaccardSimilarity(textA, textB);
        double toolOverlap = calculateToolOverlap(a.getToolNames(), b.getToolNames());
        // 文本相似度占 70%，工具重叠占 30%
        return Math.min(1.0, textSimilarity * 0.7 + toolOverlap * 0.3);
    }

    /**
     * 字符级二元组 Jaccard 相似度
     */
    private double jaccardSimilarity(String s1, String s2) {
        Set<String> bigrams1 = getBigrams(s1);
        Set<String> bigrams2 = getBigrams(s2);
        if (bigrams1.isEmpty() && bigrams2.isEmpty()) return 1.0;
        Set<String> intersection = new HashSet<>(bigrams1);
        intersection.retainAll(bigrams2);
        Set<String> union = new HashSet<>(bigrams1);
        union.addAll(bigrams2);
        return (double) intersection.size() / union.size();
    }

    private double calculateToolOverlap(String toolNamesA, String toolNamesB) {
        try {
            Set<String> toolsA = objectMapper.readValue(toolNamesA, Set.class);
            Set<String> toolsB = objectMapper.readValue(toolNamesB, Set.class);
            if (toolsA.isEmpty() && toolsB.isEmpty()) return 0;
            Set<String> intersection = new HashSet<>(toolsA);
            intersection.retainAll(toolsB);
            Set<String> union = new HashSet<>(toolsA);
            union.addAll(toolsB);
            return (double) intersection.size() / union.size();
        } catch (Exception e) {
            return 0;
        }
    }

    private Set<String> getBigrams(String s) {
        Set<String> bigrams = new HashSet<>();
        if (s == null || s.isEmpty()) return bigrams;
        for (int i = 0; i < s.length() - 1; i++) {
            bigrams.add(s.substring(i, i + 2));
        }
        return bigrams;
    }
}
