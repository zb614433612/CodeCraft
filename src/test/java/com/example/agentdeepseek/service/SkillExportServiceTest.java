package com.example.agentdeepseek.service;

import com.example.agentdeepseek.model.entity.Skill;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.dataformat.yaml.YAMLFactory;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Stream;

/**
 * 技能导出器（{@link SkillExportService}）单元测试。
 *
 * <p>风格与项目既有测试一致：main 方法式，无需 JUnit 容器。</p>
 *
 * <h3>这组测试在守什么</h3>
 * <p>导出的 SKILL.md 只有一个验收标准：<b>严格校验器要放行，别的工具要能用</b>。
 * 而严格校验器的判定非常死——只认标准 6 个顶层键、name 必须是规范 slug、
 * metadata 的值必须全是字符串。任意一条不满足，用户拿到的是一个「导出成功但别人打不开」
 * 的文件，而且他自己看不出问题出在哪。</p>
 *
 * <p>所以核心断言是「把生成的 frontmatter 解析回来，逐条比对」，而不是看文件里有没有某段文本。</p>
 *
 * <p>运行方式：</p>
 * <pre>
 * mvn test-compile -DskipTests
 * mvn exec:java "-Dexec.mainClass=com.example.agentdeepseek.service.SkillExportServiceTest" "-Dexec.classpathScope=test"
 * </pre>
 */
public class SkillExportServiceTest {

    private static int passed = 0;
    private static int failed = 0;

    /** 严格校验器允许的顶层键（多一个都不行） */
    private static final Set<String> ALLOWED_KEYS =
            Set.of("name", "description", "license", "compatibility", "metadata", "allowed-tools");

    private static final ObjectMapper YAML = new ObjectMapper(new YAMLFactory());

    public static void main(String[] args) throws Exception {
        System.out.println("=== SkillExportServiceTest 开始 ===");

        testSlugValidation();
        testFrontmatterOnlyStandardKeys();
        testNameEqualsDirName();
        testMetadataAllStrings();
        testDescriptionMergesTriggers();
        testDescriptionOverflowKeepsOriginal();
        testEmptyOptionalFieldsOmitted();
        testAllowedToolsSpaceSeparated();
        testRefuseWhenDirExists();
        testCopyAssets();
        testEmptyInstructionsNotFilled();
        testNoDoublePunctuation();
        testWarnWhenAssetsExceedImportLimit();

        System.out.println("=== 结束：passed=" + passed + ", failed=" + failed + " ===");
        if (failed > 0) {
            System.exit(1);
        }
    }

    // ==================== A 组：slug 校验 ====================

    /** A1：与严格校验器逐条对齐（差一条就会产出别人打不开的文件） */
    private static void testSlugValidation() {
        check("A1 code-review 合法", SkillExportService.validateSlug("code-review") == null,
                String.valueOf(SkillExportService.validateSlug("code-review")));
        check("A1 a1 合法", SkillExportService.validateSlug("a1") == null,
                String.valueOf(SkillExportService.validateSlug("a1")));
        check("A1 a-b-c 合法", SkillExportService.validateSlug("a-b-c") == null,
                String.valueOf(SkillExportService.validateSlug("a-b-c")));

        check("A1 大写被拒", SkillExportService.validateSlug("CodeReview") != null, "竟然通过");
        check("A1 下划线被拒", SkillExportService.validateSlug("code_review") != null, "竟然通过");
        check("A1 中文被拒", SkillExportService.validateSlug("代码审查") != null, "竟然通过");
        check("A1 开头连字符被拒", SkillExportService.validateSlug("-abc") != null, "竟然通过");
        check("A1 结尾连字符被拒", SkillExportService.validateSlug("abc-") != null, "竟然通过");
        check("A1 连续连字符被拒", SkillExportService.validateSlug("a--b") != null, "竟然通过");
        check("A1 空格被拒", SkillExportService.validateSlug("a b") != null, "竟然通过");
        check("A1 空串被拒", SkillExportService.validateSlug("") != null, "竟然通过");
        check("A1 超 64 字符被拒",
                SkillExportService.validateSlug("a".repeat(65)) != null, "竟然通过");
        check("A1 恰好 64 字符通过",
                SkillExportService.validateSlug("a".repeat(64)) == null, "被拒了");
    }

    // ==================== B 组：frontmatter 结构 ====================

    /** B1：只能出现标准 6 键——出现任何未知键，严格校验器整份拒绝 */
    private static void testFrontmatterOnlyStandardKeys() throws IOException {
        Path appData = newDir();
        String original = System.getProperty("app.userdata");
        try {
            System.setProperty("app.userdata", appData.toString());
            Skill skill = sampleSkill();
            Path out = newDir();

            SkillExportService.ExportResult result = service().export(skill, 1L, "code-review", out.toString());
            Map<String, Object> fm = readFrontmatter(Path.of(result.outputDir()));

            List<String> unknown = new ArrayList<>();
            for (String key : fm.keySet()) {
                if (!ALLOWED_KEYS.contains(key)) {
                    unknown.add(key);
                }
            }
            check("B1 无未知顶层键", unknown.isEmpty(), "出现了未知键: " + unknown);
            check("B1 含 name", "code-review".equals(fm.get("name")), String.valueOf(fm.get("name")));
            check("B1 含 description", fm.get("description") != null, "缺失");
        } finally {
            restoreProperty("app.userdata", original);
            deleteDir(appData);
        }
    }

    /** B2：name 必须等于目录名（标准硬要求，不是建议） */
    private static void testNameEqualsDirName() throws IOException {
        Path appData = newDir();
        String original = System.getProperty("app.userdata");
        try {
            System.setProperty("app.userdata", appData.toString());
            Path out = newDir();

            SkillExportService.ExportResult result =
                    service().export(sampleSkill(), 1L, "my-skill", out.toString());
            Path skillDir = Path.of(result.outputDir());
            Map<String, Object> fm = readFrontmatter(skillDir);

            check("B2 目录名 = slug", skillDir.getFileName().toString().equals("my-skill"),
                    "实际目录名=" + skillDir.getFileName());
            check("B2 name = 目录名", "my-skill".equals(fm.get("name")),
                    "name=" + fm.get("name"));
            check("B2 SKILL.md 存在", Files.isRegularFile(skillDir.resolve("SKILL.md")), "缺失");
        } finally {
            restoreProperty("app.userdata", original);
            deleteDir(appData);
        }
    }

    /** B3：metadata 的值必须全是字符串——严格校验器会明确拒绝非字符串值 */
    private static void testMetadataAllStrings() throws IOException {
        Path appData = newDir();
        String original = System.getProperty("app.userdata");
        try {
            System.setProperty("app.userdata", appData.toString());
            Skill skill = sampleSkill();
            // 用户自定义 metadata 里故意放非字符串值，导出时必须被转成字符串
            skill.setMetadata("{\"author\":\"me\",\"version\":2,\"stable\":true}");
            Path out = newDir();

            SkillExportService.ExportResult result = service().export(skill, 1L, "code-review", out.toString());
            Map<String, Object> fm = readFrontmatter(Path.of(result.outputDir()));

            Object metaObj = fm.get("metadata");
            check("B3 metadata 是 map", metaObj instanceof Map, String.valueOf(metaObj));
            if (metaObj instanceof Map<?, ?> meta) {
                boolean allStrings = meta.values().stream().allMatch(v -> v instanceof String);
                check("B3 metadata 值全是字符串", allStrings, "出现了非字符串值: " + meta);
                check("B3 保留了自定义键 author", meta.containsKey("author"), meta.keySet().toString());
                check("B3 含 codecraft.skill_id", meta.containsKey("codecraft.skill_id"),
                        meta.keySet().toString());
                check("B3 含 codecraft.trigger_words", meta.containsKey("codecraft.trigger_words"),
                        meta.keySet().toString());
            }
        } finally {
            restoreProperty("app.userdata", original);
            deleteDir(appData);
        }
    }

    // ==================== C 组：description 与可选字段 ====================

    /** C1：触发词必须拼进 description——别的工具做自动匹配只读这个字段，不读 metadata */
    private static void testDescriptionMergesTriggers() throws IOException {
        Path appData = newDir();
        String original = System.getProperty("app.userdata");
        try {
            System.setProperty("app.userdata", appData.toString());
            Skill skill = sampleSkill();
            skill.setDescription("审查代码质量，找出潜在缺陷。");
            skill.setTriggerWords("[\"审查代码\",\"CR\",\"代码检查\"]");
            Path out = newDir();

            SkillExportService.ExportResult result = service().export(skill, 1L, "code-review", out.toString());
            Map<String, Object> fm = readFrontmatter(Path.of(result.outputDir()));
            String desc = String.valueOf(fm.get("description"));

            check("C1 描述含原文", desc.contains("审查代码质量"), desc);
            check("C1 描述含触发词", desc.contains("审查代码") && desc.contains("CR"), desc);
            check("C1 描述含 Use when 语义", desc.contains("Use when"), desc);
            check("C1 描述未重复句号", !desc.contains("。。"), desc);
        } finally {
            restoreProperty("app.userdata", original);
            deleteDir(appData);
        }
    }

    /** C2：description 超 1024 时优先保原描述（「做什么」比「何时用」更不可省） */
    private static void testDescriptionOverflowKeepsOriginal() throws IOException {
        Path appData = newDir();
        String original = System.getProperty("app.userdata");
        try {
            System.setProperty("app.userdata", appData.toString());
            Skill skill = sampleSkill();
            // 原描述 1000 字符 + 触发词 200 字符 → 超过 1024
            skill.setDescription("描".repeat(1000));
            skill.setTriggerWords("[\"" + "词".repeat(200) + "\"]");
            Path out = newDir();

            SkillExportService.ExportResult result = service().export(skill, 1L, "code-review", out.toString());
            Map<String, Object> fm = readFrontmatter(Path.of(result.outputDir()));
            String desc = String.valueOf(fm.get("description"));

            check("C2 描述未超 1024", desc.length() <= 1024, "实际长度=" + desc.length());
            check("C2 保留了原描述", desc.startsWith("描描"), desc.substring(0, Math.min(10, desc.length())));
            check("C2 有降级提示", result.warnings().stream().anyMatch(w -> w.contains("1024")),
                    result.warnings().toString());
        } finally {
            restoreProperty("app.userdata", original);
            deleteDir(appData);
        }
    }

    /** C3：空的可选字段直接省略，不写 `license: ""` 这种半空状态 */
    private static void testEmptyOptionalFieldsOmitted() throws IOException {
        Path appData = newDir();
        String original = System.getProperty("app.userdata");
        try {
            System.setProperty("app.userdata", appData.toString());
            Skill skill = sampleSkill();
            skill.setLicense("");
            skill.setCompatibility("   ");
            Path out = newDir();

            SkillExportService.ExportResult result = service().export(skill, 1L, "code-review", out.toString());
            Map<String, Object> fm = readFrontmatter(Path.of(result.outputDir()));

            check("C3 空 license 不写入", !fm.containsKey("license"), "竟然写入了");
            check("C3 空 compatibility 不写入", !fm.containsKey("compatibility"), "竟然写入了");

            // 有值时正常写入
            skill.setLicense("Apache-2.0");
            skill.setCompatibility("需要 git");
            Path out2 = newDir();
            SkillExportService.ExportResult r2 = service().export(skill, 1L, "code-review-2", out2.toString());
            Map<String, Object> fm2 = readFrontmatter(Path.of(r2.outputDir()));
            check("C3 有值 license 写入", "Apache-2.0".equals(fm2.get("license")), String.valueOf(fm2.get("license")));
            check("C3 有值 compatibility 写入", "需要 git".equals(fm2.get("compatibility")),
                    String.valueOf(fm2.get("compatibility")));
        } finally {
            restoreProperty("app.userdata", original);
            deleteDir(appData);
        }
    }

    /** C4：allowed-tools 要求空格分隔字符串，项目里存的是 JSON 数组 */
    private static void testAllowedToolsSpaceSeparated() throws IOException {
        Path appData = newDir();
        String original = System.getProperty("app.userdata");
        try {
            System.setProperty("app.userdata", appData.toString());
            Skill skill = sampleSkill();
            skill.setToolNames("[\"file_explorer\",\"file_writer\",\"command\"]");
            Path out = newDir();

            SkillExportService.ExportResult result = service().export(skill, 1L, "code-review", out.toString());
            Map<String, Object> fm = readFrontmatter(Path.of(result.outputDir()));

            Object tools = fm.get("allowed-tools");
            check("C4 allowed-tools 是字符串", tools instanceof String, String.valueOf(tools));
            check("C4 空格分隔", "file_explorer file_writer command".equals(String.valueOf(tools)),
                    String.valueOf(tools));
        } finally {
            restoreProperty("app.userdata", original);
            deleteDir(appData);
        }
    }

    // ==================== D 组：文件系统行为 ====================

    /** D1：目标目录已存在 → 拒绝（覆盖会删掉用户自己放进去的东西） */
    private static void testRefuseWhenDirExists() throws IOException {
        Path appData = newDir();
        String original = System.getProperty("app.userdata");
        try {
            System.setProperty("app.userdata", appData.toString());
            Path out = newDir();
            Files.createDirectories(out.resolve("code-review"));

            String message = null;
            try {
                service().export(sampleSkill(), 1L, "code-review", out.toString());
            } catch (IllegalArgumentException e) {
                message = e.getMessage();
            }
            check("D1 目录已存在时抛错", message != null, "竟然成功了");
            check("D1 错误信息说清了原因", message != null && message.contains("已存在"),
                    String.valueOf(message));
        } finally {
            restoreProperty("app.userdata", original);
            deleteDir(appData);
        }
    }

    /** D2：附件要一并复制过去（否则导出的技能等于丢了脚本和参考文档） */
    private static void testCopyAssets() throws IOException {
        Path appData = newDir();
        String original = System.getProperty("app.userdata");
        try {
            System.setProperty("app.userdata", appData.toString());
            SkillAssetService assetService = new SkillAssetService();
            Skill skill = sampleSkill();

            // 在技能目录里造三类附件
            Path skillDir = assetService.skillDir(skill.getId());
            write(skillDir.resolve("scripts/rotate.py"), "print(1)");
            write(skillDir.resolve("references/api.md"), "# API");
            write(skillDir.resolve("assets/tpl.json"), "{}");
            // 隐藏文件不该被复制
            write(skillDir.resolve(".gitkeep"), "");

            Path out = newDir();
            SkillExportService.ExportResult result =
                    new SkillExportService(null, assetService).export(skill, 1L, "code-review", out.toString());
            Path exported = Path.of(result.outputDir());

            check("D2 脚本被复制", Files.isRegularFile(exported.resolve("scripts/rotate.py")), "缺失");
            check("D2 参考文档被复制", Files.isRegularFile(exported.resolve("references/api.md")), "缺失");
            check("D2 素材被复制", Files.isRegularFile(exported.resolve("assets/tpl.json")), "缺失");
            check("D2 隐藏文件未复制", !Files.exists(exported.resolve(".gitkeep")), "被复制了");
            check("D2 附件计数正确", result.assetCount() == 3, "实际=" + result.assetCount());
        } finally {
            restoreProperty("app.userdata", original);
            deleteDir(appData);
        }
    }

    // ==================== E 组：往返保真 ====================

    /**
     * E1：instructions 为空时正文留空，<b>不拿 description 顶替</b>。
     *
     * <p>顶替的后果是「导出→导入」之后 instructions 凭空多出一段内容，
     * 而且对方工具会把描述当成执行步骤。</p>
     */
    private static void testEmptyInstructionsNotFilled() throws IOException {
        Path appData = newDir();
        String original = System.getProperty("app.userdata");
        try {
            System.setProperty("app.userdata", appData.toString());
            Skill skill = sampleSkill();
            skill.setInstructions(null);
            skill.setDescription("只是一个描述");
            Path out = newDir();

            SkillExportService.ExportResult result = service().export(skill, 1L, "no-body", out.toString());
            String content = Files.readString(Path.of(result.outputDir()).resolve("SKILL.md"),
                    StandardCharsets.UTF_8);
            String body = content.substring(content.indexOf("\n---", 4) + 4).strip();

            check("E1 正文留空", body.isEmpty(), body);
            check("E1 提示补步骤",
                    result.warnings().stream().anyMatch(w -> w.contains("执行步骤")),
                    result.warnings().toString());
            check("E1 frontmatter 仍完整", content.contains("no-body"), "name 丢失");
        } finally {
            restoreProperty("app.userdata", original);
            deleteDir(appData);
        }
    }

    /** E2：描述以 ！ / ？ 结尾时不补句号（否则出现「很好！。Use when…」） */
    private static void testNoDoublePunctuation() throws IOException {
        Path appData = newDir();
        String original = System.getProperty("app.userdata");
        try {
            System.setProperty("app.userdata", appData.toString());
            Skill skill = sampleSkill();
            skill.setDescription("这个技能很好用！");
            skill.setTriggerWords("[\"试试\"]");
            Path out = newDir();

            SkillExportService.ExportResult result = service().export(skill, 1L, "punct-test", out.toString());
            Map<String, Object> fm = readFrontmatter(Path.of(result.outputDir()));
            String desc = String.valueOf(fm.get("description"));

            check("E2 叹号后不补句号", !desc.contains("！。"), desc);
            check("E2 触发词仍拼接", desc.contains("Use when"), desc);
        } finally {
            restoreProperty("app.userdata", original);
            deleteDir(appData);
        }
    }

    /**
     * E3：附件数超过导入上限时提前告知。
     *
     * <p>导出本身仍是全量的（少给用户东西才是真丢数据），但要把「对方导入有上限」
     * 这个不对称讲清楚，否则用户会以为 51 个附件能原样搬到对面。</p>
     */
    private static void testWarnWhenAssetsExceedImportLimit() throws IOException {
        Path appData = newDir();
        String original = System.getProperty("app.userdata");
        try {
            System.setProperty("app.userdata", appData.toString());
            SkillAssetService assetService = new SkillAssetService();
            Skill skill = sampleSkill();
            Path skillDir = assetService.skillDir(skill.getId());
            int total = SkillAssetService.IMPORT_MAX_FILE_COUNT + 1;
            for (int i = 0; i < total; i++) {
                write(skillDir.resolve("assets/f" + i + ".txt"), "x");
            }
            Path out = newDir();

            SkillExportService.ExportResult result =
                    new SkillExportService(null, assetService).export(skill, 1L, "many-assets", out.toString());

            check("E3 全量导出（一个都不少）", result.assetCount() == total,
                    "实际=" + result.assetCount() + "，期望=" + total);
            check("E3 提示超过导入上限",
                    result.warnings().stream().anyMatch(w -> w.contains("超过导入上限")),
                    result.warnings().toString());
        } finally {
            restoreProperty("app.userdata", original);
            deleteDir(appData);
        }
    }

    // ==================== 辅助 ====================

    private static SkillExportService service() {
        return new SkillExportService(null, new SkillAssetService());
    }

    /** 构造一个用于导出的样例技能 */
    private static Skill sampleSkill() {
        Skill skill = new Skill("代码审查", "审查代码质量，找出潜在缺陷。",
                "[\"file_explorer\",\"file_writer\"]",
                "# 步骤\n1. 读文件\n2. 找问题",
                "[\"审查代码\",\"CR\"]", 1L, "custom");
        skill.setId(12L);
        skill.setConfidence(0.65);
        return skill;
    }

    /** 读 SKILL.md 的 frontmatter 并解析成 Map */
    @SuppressWarnings("unchecked")
    private static Map<String, Object> readFrontmatter(Path skillDir) throws IOException {
        String content = Files.readString(skillDir.resolve("SKILL.md"), StandardCharsets.UTF_8);
        int start = content.indexOf("---\n");
        int end = content.indexOf("\n---", start + 4);
        if (start < 0 || end < 0) {
            throw new IOException("SKILL.md 缺少 frontmatter 分隔线:\n" + content);
        }
        String yaml = content.substring(start + 4, end);
        return YAML.readValue(yaml, Map.class);
    }

    private static void write(Path path, String content) throws IOException {
        Files.createDirectories(path.getParent());
        Files.write(path, content.getBytes(StandardCharsets.UTF_8));
    }

    private static void restoreProperty(String key, String original) {
        if (original == null) {
            System.clearProperty(key);
        } else {
            System.setProperty(key, original);
        }
    }

    private static Path newDir() throws IOException {
        return Files.createTempDirectory("skill-export-test");
    }

    private static void deleteDir(Path dir) {
        try (Stream<Path> walk = Files.walk(dir)) {
            walk.sorted(Comparator.reverseOrder()).forEach(p -> {
                try {
                    Files.deleteIfExists(p);
                } catch (IOException ignore) {
                    // 清理失败不影响结论
                }
            });
        } catch (IOException ignore) {
            // 同上
        }
    }

    private static void check(String name, boolean ok, String detail) {
        if (ok) {
            passed++;
            System.out.println("  OK  " + name);
        } else {
            failed++;
            System.out.println("  NG  " + name + " —— " + detail);
        }
    }
}
