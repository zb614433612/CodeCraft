package com.example.agentdeepseek.knowledge.service.skill;

import java.util.List;

/**
 * 技能导入：把标准 Agent Skills 目录读成数据库里的技能 + 附件。
 *
 * <p>与导出器对称：导出的三个取舍（YAML 序列化、目录名等于 name、不覆盖）反过来就是
 * 导入的前置校验。导入必须容忍「别人写的、不完美的」技能目录，所以不该因为
 * 某个附件超大或某个 metadata 值非法就整个失败 —— 能收的收，收不了的进 warnings。</p>
 */
public interface SkillImportService {

    /**
     * 从目录导入一个技能。
     *
     * @param sourceDir 包含 SKILL.md 的目录（绝对路径）
     * @param userId    归属用户
     * @throws IllegalArgumentException 目录/文件/内容不合法（消息直接回给用户）
     */
    ImportResult importFromDir(String sourceDir, Long userId);

    /**
     * 导入结果。
     *
     * @param skillId       新建的技能 ID
     * @param name          最终落库的名字（可能带了 (2) 后缀）
     * @param description   落库的描述
     * @param assetCount    复制过去的附件数
     * @param skippedAssets 被跳过的附件数（隐藏 / 超大 / 超数量 / 写失败）
     * @param warnings      需要告诉用户的说明
     */
    record ImportResult(long skillId, String name, String description,
                        int assetCount, int skippedAssets, List<String> warnings) {
    }
}