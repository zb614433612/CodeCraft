package com.example.agentdeepseek.knowledge.model.entity;

import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.LocalDateTime;

/**
 * 技能实体类
 * AI 自动管理的可复用工作流单元
 */
@Data
@NoArgsConstructor
@AllArgsConstructor
public class Skill {
    private Long id;
    private String name;
    private String description;
    private String toolNames;
    private String instructions;
    private String triggerWords;
    private Double confidence;
    private Integer usageCount;
    private Integer successCount;
    private Integer failCount;
    private Long userId;
    private String agentType;
    private Long agentConfigId;

    /*
      ===== Agent Skills 开放标准字段（2026-11 补齐）=====

      补齐这三项后，技能可以无损落成标准 SKILL.md，也能被其他支持该格式的工具读取。
      它们对「技能在本机怎么执行」没有直接影响，价值在于「可携带、可分享、可版本管理」——
      也就是把技能从「这台机器上的数据库记录」变成「能发给别人的文件」。
    */

    /** 许可证名称或 LICENSE 文件名（如 Apache-2.0）。标准里可选。 */
    private String license;

    /** 环境要求（所需系统包 / 网络 / 目标产品）。标准限制 ≤500 字符。 */
    private String compatibility;

    /** 附加元数据，JSON 对象字符串（任意 string→string 键值）。标准里用于放厂商自定义属性。 */
    private String metadata;

    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;

    public Skill(String name, String description, String toolNames, String instructions,
                 Long userId, String agentType) {
        this.name = name;
        this.description = description;
        this.toolNames = toolNames;
        this.instructions = instructions;
        this.confidence = 0.5;
        this.usageCount = 0;
        this.successCount = 0;
        this.failCount = 0;
        this.userId = userId;
        this.agentType = agentType;
    }

    public Skill(String name, String description, String toolNames, String instructions,
                 String triggerWords, Long userId, String agentType) {
        this(name, description, toolNames, instructions, userId, agentType);
        this.triggerWords = triggerWords;
    }
}
