package com.example.agentdeepseek.knowledge.service.skill;

import com.example.agentdeepseek.knowledge.model.entity.Skill;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.dataformat.yaml.YAMLFactory;
import com.fasterxml.jackson.dataformat.yaml.YAMLGenerator;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * 技能导出器：把一个数据库里的技能落成标准 Agent Skills 目录（SKILL.md + 附件）。
 *
 * <h3>为什么要「严格」</h3>
 * <p>SKILL.md 的 frontmatter 有三档消费方：</p>
 * <ul>
 *   <li><b>严格校验器</b>（按官方 {@code skills-ref} 移植的检查、{@code package_skill.py}、
 *       {@code chainctl skills validate}）：<b>只认标准 6 个键</b>，出现任何未知键直接拒绝，
 *       报错形如 {@code unknown key(s): triggerWords}；</li>
 *   <li><b>宽松运行时</b>（大多数读取工具）：未知键静默忽略 —— 但「忽略」意味着数据丢了，
 *       比报错更难察觉；</li>
 *   <li><b>本项目自己</b>：需要把触发词、中文原名这些带回来。</li>
 * </ul>
 *
 * <p>所以导出只有一条正确路线：<b>顶层键严格只用标准那 6 个，本项目特有的东西全部塞进
 * {@code metadata}</b>。{@code metadata} 是标准明文规定的扩展位
 * （"Clients can use this to store additional properties not defined by the spec"），
 * 但有个硬约束：<b>它的值必须全是字符串</b>——数组、数字、布尔都会被严格校验器拒绝。</p>
 *
 * <h3>三个关键取舍</h3>
 * <ol>
 *   <li><b>frontmatter 用 Jackson YAML 序列化，绝不手拼字符串</b>。
 *       description 里出现一个冒号、引号或换行，手拼就会产出坏 YAML（本项目历史上
 *       有过一批未加引号的标量被 YAML 误解析的事故）。</li>
 *   <li><b>目录名必须等于 {@code name}</b>。标准明确要求 name "must match the parent
 *       directory name exactly"，所以导出目录名不能用时间戳之类的后缀。</li>
 *   <li><b>目标目录已存在就拒绝，不覆盖</b>。覆盖会把用户自己放进那个目录的东西删掉，
 *       而导出是低频操作，让用户改个名字的成本远低于误删。</li>
 * </ol>
 */
@Slf4j
@Service
public class SkillExportService {

    /**
     * slug 规则，与严格校验器完全一致：
     * 小写字母数字，段间单个连字符，不能以连字符开头/结尾，不能有连续连字符。
     */
    private static final Pattern SLUG_PATTERN = Pattern.compile("^[a-z0-9]+(?:-[a-z0-9]+)*$");

    /** 标准对 name 的长度上限 */
    private static final int MAX_NAME_LEN = 64;

    /** 标准对 description 的长度上限 */
    private static final int MAX_DESC_LEN = 1024;

    /** 标准对 compatibility 的长度上限 */
    private static final int MAX_COMPAT_LEN = 500;

    /** 标准允许的顶层键（严格校验器的白名单，多一个都不行） */
    private static final String KEY_NAME = "name";
    private static final String KEY_DESCRIPTION = "description";
    private static final String KEY_LICENSE = "license";
    private static final String KEY_COMPATIBILITY = "compatibility";
    private static final String KEY_METADATA = "metadata";
    private static final String KEY_ALLOWED_TOOLS = "allowed-tools";

    private static final String SKILL_FILE = "SKILL.md";

    private final SkillService skillService;
    private final SkillAssetService skillAssetService;
    private final ObjectMapper jsonMapper = new ObjectMapper();
    /**
     * 专用于 frontmatter 的 YAML 序列化器。
     *
     * <p><b>必须关掉 {@code WRITE_DOC_START_MARKER}</b>：Jackson YAML 默认会在输出最前面
     * 自己写一行 {@code ---}（YAML 文档起始标记），而外层 {@link #buildSkillMarkdown} 还要补
     * frontmatter 的开闭分隔线。两者叠在一起就是「文件第 1、2 行各一个 {@code ---}」——
     * 标准解析器（第一个 {@code ---} 到下一个 {@code ---} 之间的内容才算 frontmatter）会读到
     * <b>空 frontmatter</b>，随后判定缺少 name/description 直接拒绝，技能看起来「导出了」却打不开。</p>
     */
    private final ObjectMapper yamlMapper = new ObjectMapper(
            YAMLFactory.builder()
                    .disable(YAMLGenerator.Feature.WRITE_DOC_START_MARKER)
                    .build());

    public SkillExportService(SkillService skillService, SkillAssetService skillAssetService) {
        this.skillService = skillService;
        this.skillAssetService = skillAssetService;
    }

    /**
     * 导出结果。
     *
     * @param outputDir  最终写出的技能目录（绝对路径，正斜杠）
     * @param assetCount 复制过去的附件文件数
     * @param warnings   需要告诉用户的降级说明（描述截断、metadata 非法等）
     */
    public record ExportResult(String outputDir, int assetCount, List<String> warnings) {
    }

    /**
     * 把一个技能导出成标准目录。
     *
     * @param skillId   技能 ID
     * @param userId    当前用户（校验归属）
     * @param slug      目标目录名 = frontmatter 的 name（由用户填写，必须合规）
     * @param targetDir 用户选择的父目录
     * @throws IllegalArgumentException 参数或状态不合法（调用方直接把消息返回给用户）
     */
    public ExportResult export(long skillId, Long userId, String slug, String targetDir) {
        return export(skillService.getSkillById(skillId), userId, slug, targetDir);
    }

    /**
     * 直接对技能对象导出（单元测试与将来的批量导出用）。
     *
     * <p>把「查技能」与「导出技能」拆开，是为了让核心逻辑不依赖数据库——
     * 导出的正确性全在 frontmatter 生成与文件复制上，那部分必须能被纯单元测试覆盖。</p>
     */
    public ExportResult export(Skill skill, Long userId, String slug, String targetDir) {
        if (skill == null) {
            throw new IllegalArgumentException("技能不存在");
        }
        // 1) 归属校验
        if (skill.getUserId() != null && !skill.getUserId().equals(userId)) {
            throw new IllegalArgumentException("无权导出其他用户的技能");
        }

        // 2) slug 校验：这条不通过，导出的文件严格校验器一定拒绝，所以必须在写盘前拦住
        String normalizedSlug = slug == null ? "" : slug.trim();
        String slugError = validateSlug(normalizedSlug);
        if (slugError != null) {
            throw new IllegalArgumentException(slugError);
        }

        // 3) 目标父目录
        if (targetDir == null || targetDir.isBlank()) {
            throw new IllegalArgumentException("未指定导出目录");
        }
        Path parent;
        try {
            parent = Paths.get(targetDir).toAbsolutePath().normalize();
        } catch (RuntimeException e) {
            throw new IllegalArgumentException("导出目录不合法: " + targetDir);
        }
        if (!Files.isDirectory(parent)) {
            throw new IllegalArgumentException("导出目录不存在或不是目录: " + parent);
        }

        // 4) 目标技能目录：名字必须等于 slug（标准要求 name 与父目录名完全一致）
        Path outputDir = parent.resolve(normalizedSlug).normalize();
        if (!outputDir.startsWith(parent)) {
            // slug 已校验过不含路径分隔符，这里是双保险
            throw new IllegalArgumentException("导出路径越界");
        }
        if (Files.exists(outputDir)) {
            throw new IllegalArgumentException(
                    "目标目录已存在：" + outputDir + "。请换个名字，或先手动删除该目录再导出。");
        }

        List<String> warnings = new ArrayList<>();

        try {
            Files.createDirectories(outputDir);

            // 5) 写 SKILL.md
            String content = buildSkillMarkdown(skill, normalizedSlug, warnings);
            Files.write(outputDir.resolve(SKILL_FILE), content.getBytes(StandardCharsets.UTF_8));

            // 6) 复制附件（整个技能目录递归，排除隐藏文件）
            int assetCount = copyAssets(skill.getId(), outputDir, warnings);

            log.info("技能导出完成: skillId={}, slug={}, output={}, assets={}",
                    skill.getId(), normalizedSlug, outputDir, assetCount);
            return new ExportResult(displayPath(outputDir), assetCount, warnings);
        } catch (IOException e) {
            log.warn("技能导出失败: skillId={} - {}", skill.getId(), e.getMessage());
            // 写了一半的目录不留下，否则用户下次同名导出会被「已存在」挡住
            cleanupQuietly(outputDir);
            throw new IllegalArgumentException("导出失败：" + e.getMessage());
        }
    }

    /**
     * 校验 slug，返回错误信息（{@code null} 表示通过）。
     *
     * <p>规则与严格校验器逐条对齐——这里放过去的任何不合规，都会变成用户
     * 「导出成功但别人打不开」的静默故障。</p>
     */
    public static String validateSlug(String slug) {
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

    // ==================== SKILL.md 生成 ====================

    /**
     * 生成完整的 SKILL.md 文本（YAML frontmatter + Markdown 正文）。
     */
    String buildSkillMarkdown(Skill skill, String slug, List<String> warnings) {
        Map<String, Object> frontmatter = new LinkedHashMap<>();

        // ① name（必须 = 目录名）
        frontmatter.put(KEY_NAME, slug);

        // ② description：原描述 + 触发词。
        //    触发词必须拼进 description —— 别的工具做自动匹配只读这个字段，
        //    不读 metadata。不拼进去，技能在那边就是个「哑」技能。
        frontmatter.put(KEY_DESCRIPTION, buildDescription(skill, warnings));

        // ③ license / compatibility：有才写（空字符串会让严格校验器判定为「不是合法字符串内容」之外
        //    的歧义状态，直接省略最干净）
        putIfNotBlank(frontmatter, KEY_LICENSE, truncate(skill.getLicense(), 100));
        putIfNotBlank(frontmatter, KEY_COMPATIBILITY,
                truncate(skill.getCompatibility(), MAX_COMPAT_LEN, warnings, "环境要求"));

        // ④ metadata：本项目的扩展数据。标准要求「值必须全是字符串」。
        Map<String, String> metadata = buildMetadata(skill, warnings);
        if (!metadata.isEmpty()) {
            frontmatter.put(KEY_METADATA, metadata);
        }

        // ⑤ allowed-tools：标准要求空格分隔的字符串（项目里存的是 JSON 数组）
        String tools = toSpaceSeparated(skill.getToolNames());
        putIfNotBlank(frontmatter, KEY_ALLOWED_TOOLS, tools);

        StringBuilder sb = new StringBuilder(1024);
        sb.append("---\n");
        try {
            // Jackson 会把 YAML 转义处理干净（冒号、引号、换行、中文都不用手工兜）
            sb.append(yamlMapper.writeValueAsString(frontmatter));
        } catch (IOException e) {
            throw new IllegalArgumentException("生成 frontmatter 失败：" + e.getMessage());
        }
        sb.append("---\n\n");

        // 正文：执行步骤。为空就留空，<b>不拿描述顶替</b>。
        // 描述是「这个技能干什么」、正文是「怎么做」，别的工具会分别消费这两块；
        // 用描述顶替会让对方以为那就是步骤，而且导出→导入往返后 instructions 会凭空多出内容。
        String body = skill.getInstructions();
        if (body == null || body.isBlank()) {
            body = "";
            warnings.add("该技能没有执行步骤（instructions 为空），导出的 SKILL.md 只有元信息，"
                    + "建议先补上步骤再分享");
        }
        sb.append(body.strip()).append("\n");
        return sb.toString();
    }

    /** 句末是否已有标点（中英文都算） */
    private boolean endsWithPunctuation(String text) {
        if (text == null || text.isEmpty()) {
            return false;
        }
        char last = text.charAt(text.length() - 1);
        return "。.；;！!？?…".indexOf(last) >= 0;
    }

    /**
     * 拼出符合标准的 description：原描述 + 「Use when 用户提到：…」。
     *
     * <p>标准要求 description 同时说明「做什么」和「何时用」，项目里后者存在 triggerWords 中，
     * 所以这里合并。超 1024 字符时优先保原描述（它是「做什么」，更不可省）。</p>
     */
    private String buildDescription(Skill skill, List<String> warnings) {
        String base = skill.getDescription() == null ? "" : skill.getDescription().strip();
        String triggers = parseTriggerWords(skill.getTriggerWords());

        if (base.isEmpty()) {
            base = skill.getName() == null ? "" : skill.getName();
            warnings.add("该技能没有描述，description 已用名称兜底");
        }

        String combined = base;
        if (!triggers.isBlank()) {
            String sentence = "Use when 用户提到：" + triggers;
            // 句末已有标点时不补句号，否则会出现「很好！。Use when…」这种双标点。
            // 标点集合要覆盖中英文的句号/分号/叹号/问号/省略号——只判 。.； 会漏掉一半。
            String joiner = endsWithPunctuation(base) ? "" : "。";
            combined = base + joiner + sentence;
        }

        if (combined.length() <= MAX_DESC_LEN) {
            return combined;
        }
        // 超长：先尝试只保留原描述
        if (base.length() <= MAX_DESC_LEN) {
            warnings.add("描述加上触发词后超过 " + MAX_DESC_LEN
                    + " 字符，description 只写入原描述；触发词已存入 metadata 供本项目导入时还原");
            return base;
        }
        warnings.add("描述本身已超过 " + MAX_DESC_LEN + " 字符，已截断");
        return truncate(base, MAX_DESC_LEN);
    }

    /**
     * 组装 metadata（值全部字符串化 —— 严格校验器会检查这一条）。
     *
     * <p>顺序上先放用户自定义键、后放 {@code codecraft.*} 系统键，
     * 保证系统键不会被用户的自定义键意外覆盖。</p>
     */
    private Map<String, String> buildMetadata(Skill skill, List<String> warnings) {
        Map<String, String> metadata = new LinkedHashMap<>();

        // 用户自己填的 metadata（JSON 对象字符串）
        String raw = skill.getMetadata();
        if (raw != null && !raw.isBlank()) {
            try {
                JsonNode node = jsonMapper.readTree(raw);
                if (node.isObject()) {
                    node.fields().forEachRemaining(e -> {
                        JsonNode v = e.getValue();
                        // 非字符串值转成 JSON 文本：标准只接受 string 值
                        metadata.put(e.getKey(), v.isTextual() ? v.asText() : v.toString());
                    });
                } else {
                    warnings.add("自定义 metadata 不是 JSON 对象，已忽略");
                }
            } catch (Exception e) {
                warnings.add("自定义 metadata 不是合法 JSON，已忽略");
            }
        }

        // 系统键：让本项目把技能导回来时能还原原始信息
        metadata.put("codecraft.skill_id", String.valueOf(skill.getId()));
        if (skill.getName() != null && !skill.getName().isBlank()) {
            metadata.put("codecraft.original_name", skill.getName());
        }
        String triggers = parseTriggerWords(skill.getTriggerWords());
        if (!triggers.isBlank()) {
            metadata.put("codecraft.trigger_words", triggers);
        }
        if (skill.getConfidence() != null) {
            metadata.put("codecraft.confidence", String.valueOf(skill.getConfidence()));
        }
        return metadata;
    }

    // ==================== 附件复制 ====================

    /**
     * 复制技能目录下的全部文件到导出目录（含 scripts / references / assets 及用户自放的文件）。
     *
     * <p>跳过隐藏文件（{@code .gitkeep} 之类）与隐藏目录：它们对本项目的扫描逻辑不可见，
     * 复制过去只会让导出结果看着更乱。</p>
     *
     * @return 复制的文件数
     */
    private int copyAssets(long skillId, Path outputDir, List<String> warnings) throws IOException {
        Path sourceDir = skillAssetService.skillDir(skillId);
        if (!Files.isDirectory(sourceDir)) {
            return 0;   // 没有附件是常态
        }
        int[] count = {0};
        int[] oversized = {0};
        try (Stream<Path> walk = Files.walk(sourceDir)) {
            List<Path> files = walk
                    .filter(Files::isRegularFile)
                    .filter(p -> !isHidden(sourceDir.relativize(p)))
                    // 源目录里如果被用户放了一份 SKILL.md，绝不能复制过去 ——
                    // copyAssets 用 REPLACE_EXISTING 写盘，会直接覆盖第 5 步刚生成的标准版本，
                    // 导出的就成了用户那份来路不明的原文件（frontmatter 合规性完全没保证）。
                    // 导入侧对 SKILL.md 也是跳过的，两边规则必须对称。
                    .filter(p -> !isSkillMarkdown(sourceDir.relativize(p)))
                    .toList();
            for (Path file : files) {
                Path relative = sourceDir.relativize(file);
                Path target = outputDir.resolve(relative.toString());
                Files.createDirectories(target.getParent());
                Files.copy(file, target, StandardCopyOption.REPLACE_EXISTING);
                count[0]++;
                if (Files.size(file) > SkillAssetService.IMPORT_MAX_FILE_BYTES) {
                    oversized[0]++;
                }
            }
        }

        // 导出侧是全量的：不因为「对方导入有上限」就少给用户东西（那才是真的丢数据）。
        // 但要把这个不对称提前讲清楚，否则用户会以为 80 个附件能原样搬到对面。
        if (count[0] > SkillAssetService.IMPORT_MAX_FILE_COUNT) {
            warnings.add("附件共 " + count[0] + " 个，超过导入上限 "
                    + SkillAssetService.IMPORT_MAX_FILE_COUNT + " 个；对方用本工具导入时只会取前 "
                    + SkillAssetService.IMPORT_MAX_FILE_COUNT + " 个");
        }
        if (oversized[0] > 0) {
            warnings.add("其中 " + oversized[0] + " 个文件超过 "
                    + SkillAssetService.humanSize(SkillAssetService.IMPORT_MAX_FILE_BYTES)
                    + "，对方用本工具导入时会跳过它们");
        }
        if (count[0] > 0) {
            warnings.add("已复制 " + count[0] + " 个附件文件");
        }
        return count[0];
    }

    /** 相对路径里任何一段以点开头即视为隐藏 */
    private boolean isHidden(Path relative) {
        for (Path segment : relative) {
            String name = segment.toString();
            if (name.startsWith(".")) {
                return true;
            }
        }
        return false;
    }

    /**
     * 是否是技能根目录下的 SKILL.md（大小写不敏感，与导入侧的兼容范围一致）。
     *
     * <p>只认根目录那一层：{@code references/SKILL.md} 是普通参考资料，
     * 该跟着复制过去。</p>
     */
    private boolean isSkillMarkdown(Path relative) {
        Path fileName = relative.getFileName();
        return relative.getNameCount() == 1 && fileName != null
                && SKILL_FILE.equalsIgnoreCase(fileName.toString());
    }

    private void cleanupQuietly(Path dir) {
        try (Stream<Path> walk = Files.walk(dir)) {
            walk.sorted((a, b) -> b.getNameCount() - a.getNameCount()).forEach(p -> {
                try {
                    Files.deleteIfExists(p);
                } catch (IOException ignore) {
                    // 清理失败不影响主流程：下次同名导出会被「已存在」挡住，用户手动删即可
                }
            });
        } catch (IOException ignore) {
            // 同上
        }
    }

    // ==================== 小工具 ====================

    /** triggerWords 存的是 JSON 数组字符串（或数组），统一转成「a、b、c」 */
    private String parseTriggerWords(String raw) {
        if (raw == null || raw.isBlank()) {
            return "";
        }
        String text = raw.trim();
        if (text.startsWith("[")) {
            try {
                JsonNode node = jsonMapper.readTree(text);
                if (node.isArray()) {
                    List<String> items = new ArrayList<>();
                    node.forEach(n -> {
                        String s = n.asText("");
                        if (!s.isBlank()) {
                            items.add(s.trim());
                        }
                    });
                    return String.join("、", items);
                }
            } catch (Exception e) {
                // 解析失败当作普通文本处理（历史数据可能存的是逗号串）
            }
        }
        return text;
    }

    /** toolNames（JSON 数组）→ allowed-tools 要求的空格分隔字符串 */
    private String toSpaceSeparated(String toolNames) {
        if (toolNames == null || toolNames.isBlank()) {
            return "";
        }
        String text = toolNames.trim();
        if (text.startsWith("[")) {
            try {
                JsonNode node = jsonMapper.readTree(text);
                if (node.isArray()) {
                    List<String> items = new ArrayList<>();
                    node.forEach(n -> {
                        String s = n.asText("");
                        if (!s.isBlank()) {
                            items.add(s.trim());
                        }
                    });
                    return String.join(" ", items);
                }
            } catch (Exception e) {
                // 落回原文
            }
        }
        return text;
    }

    private void putIfNotBlank(Map<String, Object> map, String key, String value) {
        if (value != null && !value.isBlank()) {
            map.put(key, value);
        }
    }

    private String truncate(String value, int max) {
        if (value == null) {
            return null;
        }
        String text = value.strip();
        return text.length() <= max ? text : text.substring(0, max);
    }

    private String truncate(String value, int max, List<String> warnings, String fieldLabel) {
        if (value == null) {
            return null;
        }
        String text = value.strip();
        if (text.length() <= max) {
            return text;
        }
        warnings.add(fieldLabel + "超过标准上限 " + max + " 字符，已截断");
        return text.substring(0, max);
    }

    private String displayPath(Path path) {
        return path.toString().replace('\\', '/');
    }
}
