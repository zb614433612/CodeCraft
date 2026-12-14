package com.example.agentdeepseek.knowledge.service.skill;

import com.example.agentdeepseek.knowledge.model.entity.Skill;

import java.util.List;
import java.util.regex.Pattern;

/**
 * 技能导出：把数据库里的技能写成符合 Agent Skills 标准的三层目录。
 *
 * <h3>三个关键取舍（实现必须遵守）</h3>
 * <ol>
 *   <li><b>frontmatter 用 Jackson YAML 序列化，绝不手拼字符串</b>。
 *       description 里出现一个冒号、引号或换行，手拼就会产出坏 YAML（本项目历史上
 *       有过一批未加引号的标量被 YAML 误解析的事故）。</li>
 *   <li><b>目录名必须等于 {@code name}</b>。标准明确要求 name "must match the parent
 *       directory name exactly"，所以导出目录名不能用时间戳之类的后缀。</li>
 *   <li><b>目标目录已存在就拒绝，不覆盖</b>。覆盖会把用户自己放进那个目录的东西删掉，
 *       而导出是低频操作，让用户改个名字的成本远低于误删。</li>
 * </ol>
 *
 * <p>{@link #validateSlug} 与 {@link #SLUG_PATTERN} 放在接口上，是因为导出器内部、
 * 控制器与测试都要用同一份校验口径 —— 校验放宽一点，就变成「导出成功但别人打不开」的静默故障。</p>
 */
public interface SkillExportService {

    /**
     * slug 规则，与严格校验器完全一致：
     * 小写字母数字，段间单个连字符，不能以连字符开头/结尾，不能有连续连字符。
     */
    Pattern SLUG_PATTERN = Pattern.compile("^[a-z0-9]+(?:-[a-z0-9]+)*$");

    /** 标准对 name 的长度上限 */
    int MAX_NAME_LEN = 64;

    /**
     * 把一个技能导出成标准目录。
     *
     * @param skillId   技能 ID
     * @param userId    当前用户（校验归属）
     * @param slug      目标目录名 = frontmatter 的 name（由用户填写，必须合规）
     * @param targetDir 用户选择的父目录
     * @throws IllegalArgumentException 参数或状态不合法（调用方直接把消息返回给用户）
     */
    ExportResult export(long skillId, Long userId, String slug, String targetDir);

    /**
     * 直接对技能对象导出（单元测试与将来的批量导出用）。
     *
     * <p>把「查技能」与「导出技能」拆开，是为了让核心逻辑不依赖数据库 ——
     * 导出的正确性全在 frontmatter 生成与文件复制上，那部分必须能被纯单元测试覆盖。</p>
     */
    ExportResult export(Skill skill, Long userId, String slug, String targetDir);

    /**
     * 校验 slug，返回错误信息（{@code null} 表示通过）。
     *
     * <p>规则与严格校验器逐条对齐 —— 这里放过去的任何不合规，都会变成用户
     * 「导出成功但别人打不开」的静默故障。</p>
     */
    static String validateSlug(String slug) {
        if (slug == null || slug.isBlank()) {
            return "名字不能为空";
        }
        if (slug.length() > MAX_NAME_LEN) {
            return "名字不能超过 " + MAX_NAME_LEN + " 个字符";
        }
        if (!SLUG_PATTERN.matcher(slug).matches()) {
            return "名字只能用小写字母、数字和单个连字符（不能以连字符开头或结尾，不能有连续连字符），"
                    + "例如 code-review";
        }
        return null;
    }

    /**
     * 导出结果。
     *
     * @param outputDir  最终写出的技能目录（绝对路径，正斜杠）
     * @param assetCount 复制过去的附件文件数
     * @param warnings   需要告诉用户的降级说明（描述截断、metadata 非法等）
     */
    record ExportResult(String outputDir, int assetCount, List<String> warnings) {
    }
}