package com.example.agentdeepseek.knowledge.service.skill;

import com.example.agentdeepseek.knowledge.model.entity.Skill;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.dataformat.yaml.YAMLFactory;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Stream;

/**
 * 技能导入器：把一个标准 Agent Skills 目录（{@code SKILL.md} + 附件）读成本项目的技能记录。
 *
 * <h3>四个已定策略（都有对应测试）</h3>
 * <ol>
 *   <li><b>技能名</b>：优先 {@code metadata.codecraft.original_name}，没有才用 frontmatter 的 {@code name}。
 *       这样「代码审查」导出再导入还是「代码审查」，而不是变成 {@code code-review}。</li>
 *   <li><b>重名</b>：自动加 {@code (2)}、{@code (3)} 后缀，导入不中断。项目表上没有唯一约束，
 *       不处理的话导入两次就会出现两个同名技能，后面按名字匹配的逻辑全乱。</li>
 *   <li><b>触发词</b>：{@code metadata.codecraft.trigger_words} 优先，其次从 description 里
 *       反向解析 {@code Use when 用户提到：…}（导出时特意拼进去的那段）。只读 metadata 的话，
 *       别人给的技能触发词全空，等于导进来一个「哑」技能。</li>
 *   <li><b>置信度</b>：{@code metadata.codecraft.confidence} 有值就原样还原——置信度是技能在
 *       本机长期积累的训练结果，往返一次清零等于把历史丢了；没有这个键才用 0.5 起步
 *       （用户主动导入就是想用，给低了他还得手动启用）。</li>
 * </ol>
 *
 * <h3>两个安全边界</h3>
 * <ul>
 *   <li><b>只复制标准位置</b>：三个标准子目录（scripts / references / assets）+ 技能根目录下的普通文件。
 *       <b>不递归复制根目录下的其他子目录</b>——用户如果误选了某个项目目录，
 *       递归会去抄 {@code node_modules}。</li>
 *   <li><b>跳过隐藏文件</b>：{@code .env}、{@code .npmrc}、私钥这类东西不该跟着技能走。</li>
 * </ul>
 */
@Slf4j
@Service
public class SkillImportService {

    /** 标准文件名（大小写两种都认，Windows / macOS 上的用户目录不区分大小写） */
    private static final String[] SKILL_FILE_NAMES = {"SKILL.md", "skill.md"};

    /** 导出时拼进 description 的触发词标记，导入时据此反向解析 */
    private static final String TRIGGER_MARKER = "Use when 用户提到：";

    /**
     * description 列宽，同时也是 Agent Skills 标准上限。
     *
     * <p>取 1024 而不是更小，是为了让「导出 → 导入」往返不丢内容：导出按标准写满 1024，
     * 导入若只收 500 就会砍掉一半。数据库列已同步扩到 VARCHAR(1024)（见 schema.sql 末尾迁移）。</p>
     */
    private static final int MAX_DESCRIPTION_LEN = 1024;

    /** name 列 VARCHAR(100) */
    private static final int MAX_NAME_LEN = 100;

    /** license 列 VARCHAR(100) —— 外部技能可能把它写成整段许可说明，超长会让插入直接失败 */
    private static final int MAX_LICENSE_LEN = 100;

    /** compatibility 列 VARCHAR(500)，与标准上限一致 */
    private static final int MAX_COMPAT_LEN = 500;

    /**
     * SKILL.md 读取上限。
     *
     * <p>正常技能文件几 KB 到几十 KB；设一个「不可能是正常技能」的上限，是为了避免
     * 用户误选目录、或文件被拼成几百 MB 时 {@code readString} 直接把内存读爆——
     * 那会让整个后端进程 OOM，而不是「这一次导入失败」。</p>
     */
    private static final long MAX_SKILL_FILE_BYTES = 5L * 1024 * 1024;

    /** TEXT 列上限 64KB，留余量防溢出 */
    private static final int MAX_INSTRUCTIONS_LEN = 64000;

    /** 单个附件上限：与导出侧共用同一份取值，两边调整时不会漏改一处 */
    private static final long MAX_ASSET_BYTES = SkillAssetService.IMPORT_MAX_FILE_BYTES;

    /** 附件总数上限：同上 */
    private static final int MAX_ASSET_COUNT = SkillAssetService.IMPORT_MAX_FILE_COUNT;

    /** 本项目的扩展键前缀，导入时要剥离（它们会被映射到独立字段） */
    private static final String CODECRAFT_PREFIX = "codecraft.";

    /**
     * 默认助手类型，与 {@code SkillController.DEFAULT_AGENT_TYPE} 保持一致。
     *
     * <p>这里刻意复制常量而不是去引 Controller（Service 不该依赖 Controller），
     * 两处取值必须相同——它同时是技能查询的筛选条件。</p>
     */
    private static final String DEFAULT_AGENT_TYPE = "code_assistant";

    private final SkillService skillService;
    private final SkillAssetService skillAssetService;
    private final ObjectMapper jsonMapper = new ObjectMapper();
    private final ObjectMapper yamlMapper = new ObjectMapper(new YAMLFactory());

    public SkillImportService(SkillService skillService, SkillAssetService skillAssetService) {
        this.skillService = skillService;
        this.skillAssetService = skillAssetService;
    }

    /**
     * 导入结果。
     *
     * @param skillId     新技能 ID
     * @param name        最终落库的名字（可能带了 (2) 后缀）
     * @param assetCount  复制过去的附件数
     * @param skippedAssets 被跳过的附件数（隐藏 / 超大 / 超数量 / 写失败）
     * @param warnings    需要告诉用户的说明
     */
    public record ImportResult(long skillId, String name, String description,
                               int assetCount, int skippedAssets, List<String> warnings) {
    }

    /** 解析出来的中间结果 */
    private record ParsedSkill(String name, String description, String instructions,
                               String toolNames, String triggerWords,
                               String license, String compatibility, String metadata,
                               double confidence) {
    }

    /** 复制统计（可变，跨递归传递） */
    private static final class CopyStats {
        int copied;
        int skipped;
    }

    // ==================== 主流程 ====================

    /**
     * 从目录导入一个技能。
     *
     * @param sourceDir 包含 SKILL.md 的目录（绝对路径）
     * @param userId    归属用户
     * @throws IllegalArgumentException 目录/文件/内容不合法（消息直接回给用户）
     */
    public ImportResult importFromDir(String sourceDir, Long userId) {
        Path dir = resolveSourceDir(sourceDir);
        Path skillFile = locateSkillFile(dir);

        List<String> warnings = new ArrayList<>();
        ParsedSkill parsed = parse(readText(skillFile), warnings);

        Skill skill = new Skill();
        skill.setName(uniqueName(truncate(parsed.name(), MAX_NAME_LEN), userId));
        skill.setDescription(truncate(resolveDescription(parsed, warnings), MAX_DESCRIPTION_LEN));
        skill.setInstructions(truncate(parsed.instructions(), MAX_INSTRUCTIONS_LEN));
        // tool_names 是 NOT NULL 列：没有工具时存空数组字面量，任何解析器都不会炸
        skill.setToolNames(parsed.toolNames() == null ? "[]" : parsed.toolNames());
        skill.setTriggerWords(parsed.triggerWords());
        skill.setLicense(parsed.license());
        skill.setCompatibility(parsed.compatibility());
        skill.setMetadata(parsed.metadata());
        // 有 codecraft.confidence 就还原（导出时写进去的），没有才用 0.5 初始值。
        // 置信度是这个技能在本机长期积累的训练结果，往返一次清零等于把历史丢了。
        skill.setConfidence(parsed.confidence());
        skill.setUserId(userId);
        // 与「技能管理页手动创建」保持一致（SkillController.DEFAULT_AGENT_TYPE）。
        // 不能用 SkillServiceImpl 内部的 "custom" 兜底值：agent_type 是技能查询的筛选条件
        // （SkillMapper.selectActiveByUserAndAgent 严格按它匹配），写成 custom 后，
        // 一旦走到按 agentType 过滤的路径（未绑定 Agent 配置的会话），导入的技能就查不到了。
        skill.setAgentType(DEFAULT_AGENT_TYPE);

        // 先落库拿 ID —— 附件目录是按技能 ID 命名的，没 ID 无处可写
        Skill saved = skillService.createSkill(skill);

        CopyStats stats;
        try {
            stats = copyAssets(dir, saved.getId(), warnings);
        } catch (Exception e) {
            // 附件阶段失败不回滚技能：技能主体已经可用，丢几个文件比「导入失败但库里多了一条」
            // 更好处理（用户能自己传附件，也能删技能重导）
            log.warn("导入附件失败: skillId={} - {}", saved.getId(), e.getMessage());
            warnings.add("附件复制过程出错：" + e.getMessage());
            stats = new CopyStats();
        }

        log.info("技能导入完成: skillId={}, name={}, assets={}, skipped={}",
                saved.getId(), saved.getName(), stats.copied, stats.skipped);
        return new ImportResult(saved.getId(), saved.getName(), saved.getDescription(),
                stats.copied, stats.skipped, warnings);
    }

    // ==================== 目录与文件定位 ====================

    private Path resolveSourceDir(String sourceDir) {
        if (sourceDir == null || sourceDir.isBlank()) {
            throw new IllegalArgumentException("未指定导入目录");
        }
        Path dir;
        try {
            dir = Paths.get(sourceDir).toAbsolutePath().normalize();
        } catch (RuntimeException e) {
            throw new IllegalArgumentException("导入目录不合法：" + sourceDir);
        }
        if (!Files.isDirectory(dir)) {
            throw new IllegalArgumentException("目录不存在：" + dir);
        }
        return dir;
    }

    /** 找 SKILL.md（大小写两种都试），都没有就明确报错，不做猜测性兜底 */
    private Path locateSkillFile(Path dir) {
        for (String fileName : SKILL_FILE_NAMES) {
            Path candidate = dir.resolve(fileName);
            if (Files.isRegularFile(candidate)) {
                return candidate;
            }
        }
        throw new IllegalArgumentException(
                "这个目录里没有 SKILL.md，不是标准的技能目录（请选择包含 SKILL.md 的那一层）");
    }

    private String readText(Path file) {
        try {
            // 先卡大小，再读内容：外部文件的体积不可控，读进内存前拦截最省事
            long size = Files.size(file);
            if (size > MAX_SKILL_FILE_BYTES) {
                throw new IllegalArgumentException("SKILL.md 过大（"
                        + SkillAssetService.humanSize(size) + "），上限 "
                        + SkillAssetService.humanSize(MAX_SKILL_FILE_BYTES)
                        + "。请确认选的是技能目录而不是别的文件");
            }
            // 标准要求 UTF-8；这里显式指定，避免依赖平台默认编码（Windows 中文环境是 GBK）
            return Files.readString(file, StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new IllegalArgumentException("读取 SKILL.md 失败：" + e.getMessage());
        }
    }

    // ==================== 解析 ====================

    /**
     * 解析 SKILL.md：拆 frontmatter 与正文，映射成技能字段。
     *
     * <p>这里所有「容错」都是刻意的：BOM、CRLF、只有 frontmatter 没有正文、
     * description 里混着触发词段——真实文件里这些情况全都出现过。</p>
     */
    private ParsedSkill parse(String raw, List<String> warnings) {
        String text = normalize(raw);

        if (!text.startsWith("---\n")) {
            throw new IllegalArgumentException(
                    "SKILL.md 缺少 frontmatter（文件必须以 --- 开头，后面跟 YAML 元信息）");
        }
        int close = text.indexOf("\n---", 4);
        if (close < 0) {
            throw new IllegalArgumentException("SKILL.md 的 frontmatter 没有闭合的 ---");
        }
        String yaml = text.substring(4, close);
        String body = text.substring(close + 4);
        if (body.startsWith("\n")) {
            body = body.substring(1);
        }
        body = body.strip();

        Map<String, Object> fm;
        try {
            fm = yamlMapper.readValue(yaml, Map.class);
        } catch (Exception e) {
            throw new IllegalArgumentException(
                    "frontmatter 不是合法 YAML：" + e.getMessage()
                            + "（常见原因：值里含冒号或井号却没加引号）");
        }
        if (fm == null || fm.isEmpty()) {
            throw new IllegalArgumentException("frontmatter 是空的");
        }

        // ---- name：original_name 优先（决策 1） ----
        String standardName = str(fm.get("name"));
        if (standardName.isBlank()) {
            throw new IllegalArgumentException("frontmatter 缺少 name 字段");
        }
        Map<String, String> meta = readMetadata(fm.get("metadata"));
        String originalName = meta.get(CODECRAFT_PREFIX + "original_name");
        String finalName = (originalName != null && !originalName.isBlank())
                ? originalName.strip() : standardName.strip();

        // ---- description：剥掉触发词段，纯描述入库 ----
        String rawDesc = str(fm.get("description"));
        String pureDesc = rawDesc;
        String descTriggers = "";
        int markerIdx = rawDesc.indexOf(TRIGGER_MARKER);
        if (markerIdx >= 0) {
            // 不剥句末标点：那一个标点分不清是「用户原文」还是「导出时补的」。
            // 剥掉的话，原文本来有句号的描述在往返后会丢标点；不剥最多是原文没句号时多出一个，
            // 而中文描述以句号结尾本来就是常态，多一个比丢一个自然得多。
            pureDesc = rawDesc.substring(0, markerIdx).strip();
            descTriggers = rawDesc.substring(markerIdx + TRIGGER_MARKER.length()).strip();
            // 剥完变空说明整个 description 只有触发词，那就保留原文（总比空着强）
            if (pureDesc.isBlank()) {
                pureDesc = rawDesc;
            }
        }
        if (pureDesc.isBlank()) {
            pureDesc = finalName;
            warnings.add("技能没有描述，已用名称兜底");
        }

        // ---- 触发词：metadata 优先，其次 description（决策 3） ----
        String metaTriggers = meta.get(CODECRAFT_PREFIX + "trigger_words");
        String triggerSource = (metaTriggers != null && !metaTriggers.isBlank())
                ? metaTriggers : descTriggers;
        String triggerJson = toTriggerJson(triggerSource);

        // ---- 工具：空格分隔 → JSON 数组 ----
        String toolNamesJson = toToolJson(str(fm.get("allowed-tools")));

        // ---- metadata：剥离 codecraft.* 后剩下的自定义键 ----
        String customMetadataJson = buildCustomMetadata(meta);

        // ---- 置信度：metadata 有就还原（导出时写进去的），没有才用初始值 ----
        double confidence = parseConfidence(meta.get(CODECRAFT_PREFIX + "confidence"), warnings);

        if (body.isBlank()) {
            warnings.add("技能没有正文（执行步骤），导入后需要补上");
        }

        return new ParsedSkill(
                finalName,
                pureDesc,
                body.isEmpty() ? null : body,
                toolNamesJson,
                triggerJson,
                truncateOrNull(str(fm.get("license")), MAX_LICENSE_LEN, warnings, "license"),
                truncateOrNull(str(fm.get("compatibility")), MAX_COMPAT_LEN, warnings, "compatibility"),
                customMetadataJson,
                confidence
        );
    }

    /** 去掉 BOM、统一换行——Windows 上手写的 SKILL.md 这两样几乎必占一样 */
    private String normalize(String raw) {
        String text = raw == null ? "" : raw;
        if (!text.isEmpty() && text.charAt(0) == '\uFEFF') {
            text = text.substring(1);
        }
        return text.replace("\r\n", "\n").replace("\r", "\n");
    }

    /** metadata 的值统一转字符串（YAML 里 2 / true 会被解析成数字与布尔） */
    private Map<String, String> readMetadata(Object raw) {
        Map<String, String> out = new LinkedHashMap<>();
        if (raw instanceof Map<?, ?> map) {
            map.forEach((k, v) -> out.put(String.valueOf(k), toMetadataValue(v)));
        }
        return out;
    }

    /**
     * 把单个 metadata 值转成字符串。
     *
     * <p>标量直接转；Map / List 走 JSON 序列化，<b>不能用 {@code String.valueOf}</b> ——
     * 那会得到 Java 的 {@code {b=1}}，既不是合法 JSON 也不可读，写回去就是脏数据。</p>
     */
    private String toMetadataValue(Object value) {
        if (value == null) {
            return "";
        }
        if (value instanceof Map || value instanceof List) {
            try {
                return jsonMapper.writeValueAsString(value);
            } catch (Exception e) {
                return String.valueOf(value);
            }
        }
        return String.valueOf(value);
    }

    /** 把 "a、b、c" 或 "a,b,c" 转成 JSON 数组；解析不出东西返回 null（列可空） */
    private String toTriggerJson(String text) {
        if (text == null || text.isBlank()) {
            return null;
        }
        List<String> items = Arrays.stream(text.split("[、,，]"))
                .map(String::trim)
                .filter(s -> !s.isEmpty())
                .toList();
        if (items.isEmpty()) {
            return null;
        }
        try {
            return jsonMapper.writeValueAsString(items);
        } catch (Exception e) {
            return null;
        }
    }

    /** allowed-tools 是空格分隔字符串，项目里存 JSON 数组 */
    private String toToolJson(String text) {
        if (text == null || text.isBlank()) {
            return null;
        }
        List<String> tools = Arrays.stream(text.trim().split("\\s+"))
                .filter(s -> !s.isBlank())
                .toList();
        if (tools.isEmpty()) {
            return null;
        }
        try {
            return jsonMapper.writeValueAsString(tools);
        } catch (Exception e) {
            return null;
        }
    }

    /** 剥离 codecraft.* 后剩下的自定义 metadata；为空返回 null（表示这项没内容） */
    private String buildCustomMetadata(Map<String, String> meta) {
        Map<String, String> custom = new LinkedHashMap<>(meta);
        custom.keySet().removeIf(k -> k.startsWith(CODECRAFT_PREFIX));
        if (custom.isEmpty()) {
            return null;
        }
        try {
            return jsonMapper.writeValueAsString(custom);
        } catch (Exception e) {
            return null;
        }
    }

    /**
     * 从 metadata 还原置信度（导出时写入的 {@code codecraft.confidence}）。
     *
     * <p>没有这个键 → 0.5：用户主动导入就是想用，给低了他还得手动启用。
     * 有键 → 原样还原：置信度是技能在本机长期累积的训练结果，往返一次清零等于把历史丢了。
     * 非法值（非数字 / 超出 0~1 / NaN / Infinity）回落 0.5 并提示，不让一条脏数据卡住导入。</p>
     */
    private double parseConfidence(String raw, List<String> warnings) {
        if (raw == null || raw.isBlank()) {
            return 0.5;
        }
        try {
            double value = Double.parseDouble(raw.strip());
            if (!Double.isFinite(value) || value < 0 || value > 1) {
                warnings.add("metadata.codecraft.confidence 不在 0~1 之间，已按 0.5 处理");
                return 0.5;
            }
            return value;
        } catch (NumberFormatException e) {
            warnings.add("metadata.codecraft.confidence 不是数字，已按 0.5 处理");
            return 0.5;
        }
    }

    // ==================== 重名与兜底 ====================

    /**
     * 重名时加 (2)、(3) 后缀（决策 2）。
     *
     * <p>项目表上没有唯一约束，不处理就会导入出两个同名技能，
     * 之后「按名字匹配技能」的逻辑会随机命中其中一个。</p>
     */
    private String uniqueName(String base, Long userId) {
        String name = (base == null || base.isBlank()) ? "未命名技能" : base;
        List<Skill> existing = skillService.listSkills(userId);
        Set<String> names = new HashSet<>();
        if (existing != null) {
            for (Skill s : existing) {
                if (s != null && s.getName() != null) {
                    names.add(s.getName());
                }
            }
        }
        if (!names.contains(name)) {
            return name;
        }
        for (int i = 2; i <= 500; i++) {
            String candidate = withSuffix(name, " (" + i + ")");
            if (!names.contains(candidate)) {
                return candidate;
            }
        }
        // 极端情况（同名 500 个）：退回时间戳，保证一定不冲突
        return withSuffix(name, " (" + System.currentTimeMillis() + ")");
    }

    /**
     * 加后缀时把 base 截到「总长不超过 name 列宽度」。
     *
     * <p>调用方已经先把名字截到 100 字符，若此时正好重名、直接拼 {@code " (2)"}
     * 就会变成 104 字符，插入时报 {@code Value too long for column}——
     * 一个纯名字长度的边界，却会让整次导入失败。</p>
     */
    private String withSuffix(String base, String suffix) {
        int maxBase = Math.max(1, MAX_NAME_LEN - suffix.length());
        String trimmed = base.length() > maxBase ? base.substring(0, maxBase) : base;
        return trimmed + suffix;
    }

    private String resolveDescription(ParsedSkill parsed, List<String> warnings) {
        String desc = parsed.description();
        if (desc != null && desc.length() > MAX_DESCRIPTION_LEN) {
            warnings.add("描述超过 " + MAX_DESCRIPTION_LEN + " 字符，已截断");
        }
        return desc;
    }

    // ==================== 附件复制 ====================

    /**
     * 复制附件：三个标准子目录递归 + 技能根目录下的普通文件。
     *
     * <p>根目录下的<b>其他子目录不递归</b>——这是安全边界。用户误选了某个项目目录时，
     * 递归会去抄 {@code node_modules}，那不是「导入技能」，是灾难。</p>
     */
    private CopyStats copyAssets(Path sourceDir, long skillId, List<String> warnings) throws IOException {
        CopyStats stats = new CopyStats();
        skillAssetService.ensureDir(skillId);

        // ① 三个标准子目录：递归
        for (String category : SkillAssetService.CATEGORIES) {
            Path categoryDir = sourceDir.resolve(category);
            if (!Files.isDirectory(categoryDir)) {
                continue;
            }
            try (Stream<Path> walk = Files.walk(categoryDir)) {
                for (Path file : walk.filter(Files::isRegularFile).toList()) {
                    if (isHidden(sourceDir.relativize(file))) {
                        stats.skipped++;
                        continue;
                    }
                    copyOne(sourceDir, file, skillId, stats, warnings);
                }
            }
        }

        // ② 根目录下的普通文件（README.md、LICENSE 之类）+ 统计被忽略的子目录
        List<String> ignoredDirs = new ArrayList<>();
        try (Stream<Path> top = Files.list(sourceDir)) {
            for (Path entry : top.toList()) {
                String fileName = entry.getFileName().toString();
                if (Files.isDirectory(entry)) {
                    // 三个标准子目录在上面已经递归处理；其余子目录不复制（安全边界）。
                    // 但必须计数并告知 —— 否则用户看到「跳过 0 个」，会以为整个目录都导进来了。
                    if (!SkillAssetService.CATEGORIES.contains(fileName) && !fileName.startsWith(".")) {
                        ignoredDirs.add(fileName);
                    }
                    continue;
                }
                if (fileName.equalsIgnoreCase("SKILL.md")) {
                    // 它的内容已经解析进数据库了，不是「被跳过」，不该计入统计
                    continue;
                }
                if (fileName.startsWith(".")) {
                    // 根目录的隐藏文件（.env / .npmrc / 私钥）同样要计入跳过数，
                    // 否则用户看到的数字与子目录规则不一致，会以为全都导进来了
                    stats.skipped++;
                    continue;
                }
                copyOne(sourceDir, entry, skillId, stats, warnings);
            }
        }
        if (!ignoredDirs.isEmpty()) {
            warnings.add("未复制子目录：" + String.join("、", ignoredDirs)
                    + "（只认 scripts / references / assets，避免误选项目目录时拖入 node_modules）");
        }

        if (stats.skipped > 0) {
            warnings.add("已跳过 " + stats.skipped + " 个文件（隐藏文件 / 超大文件 / 超出数量上限）");
        }
        return stats;
    }

    private void copyOne(Path sourceRoot, Path file, long skillId, CopyStats stats, List<String> warnings) {
        if (stats.copied >= MAX_ASSET_COUNT) {
            stats.skipped++;
            return;
        }
        String relative = sourceRoot.relativize(file).toString().replace('\\', '/');
        try {
            long size = Files.size(file);
            if (size > MAX_ASSET_BYTES) {
                stats.skipped++;
                warnings.add("附件过大已跳过：" + relative + "（" + SkillAssetService.humanSize(size) + "）");
                return;
            }
            if (skillAssetService.writeAsset(skillId, relative, Files.readAllBytes(file))) {
                stats.copied++;
            } else {
                stats.skipped++;
                warnings.add("附件写入失败：" + relative);
            }
        } catch (IOException e) {
            stats.skipped++;
            warnings.add("附件复制失败：" + relative + "（" + e.getMessage() + "）");
        }
    }

    /** 相对路径里任何一段以点开头即视为隐藏 */
    private boolean isHidden(Path relative) {
        for (Path segment : relative) {
            if (segment.toString().startsWith(".")) {
                return true;
            }
        }
        return false;
    }

    // ==================== 小工具 ====================

    private String str(Object value) {
        return value == null ? "" : String.valueOf(value).strip();
    }

    /**
     * 超长截断并提示；空值返回 null（列可空）。
     *
     * <p>外部技能不保证遵守标准上限，而数据库列宽是硬约束：不截断的话，
     * 一个 200 字符的 license 就会让整次导入以「Value too long for column」失败，
     * 用户看到的还是一条看不懂的 SQL 报错。</p>
     */
    private String truncateOrNull(String value, int max, List<String> warnings, String label) {
        if (value == null || value.isBlank()) {
            return null;
        }
        String text = value.strip();
        if (text.length() <= max) {
            return text;
        }
        warnings.add(label + " 超过 " + max + " 字符，已截断");
        return text.substring(0, max);
    }

    private String truncate(String value, int max) {
        if (value == null) {
            return null;
        }
        return value.length() <= max ? value : value.substring(0, max);
    }
}
