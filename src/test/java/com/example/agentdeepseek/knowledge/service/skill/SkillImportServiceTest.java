package com.example.agentdeepseek.knowledge.service.skill;

import com.example.agentdeepseek.knowledge.service.skill.impl.SkillAssetServiceImpl;

import com.example.agentdeepseek.knowledge.service.skill.impl.SkillImportServiceImpl;

import com.example.agentdeepseek.knowledge.model.entity.Skill;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;
import java.util.stream.Stream;

/**
 * 技能导入器（{@link SkillImportService}）单元测试。
 *
 * <p>风格与项目既有测试一致：main 方法式，无需 JUnit 容器。</p>
 *
 * <h3>这组测试在守什么</h3>
 * <p>导入面对的是<b>别人写的文件</b>，不是我们自己生成的。所以真正的风险不是「逻辑写错」，
 * 而是「真实世界里那些脏文件」：Windows 记事本存出来的 BOM + CRLF、description 里
 * 没加引号的冒号、只有 frontmatter 没有正文、目录里混着 .env 和 node_modules。
 * 每个用例都对准其中一种。</p>
 *
 * <p>运行方式：</p>
 * <pre>
 * mvn test-compile -DskipTests
 * mvn exec:java "-Dexec.mainClass=com.example.agentdeepseek.service.SkillImportServiceTest" "-Dexec.classpathScope=test"
 * </pre>
 */
public class SkillImportServiceTest {

    private static int passed = 0;
    private static int failed = 0;

    /** 全局递增的技能 ID：保证每个用例的附件目录互不干扰 */
    private static final AtomicLong ID_SEQ = new AtomicLong(1000);

    public static void main(String[] args) throws Exception {
        System.out.println("=== SkillImportServiceTest 开始 ===");

        Path appData = Files.createTempDirectory("skill-import-test");
        String original = System.getProperty("app.userdata");
        System.setProperty("app.userdata", appData.toString());
        try {
            testNormalImportWithAssets();
            testRejectWithoutFrontmatter();
            testBomAndCrlf();
            testOriginalNamePriority();
            testTriggersFromMetadata();
            testTriggersFromDescription();
            testNestedMetadata();
            testDuplicateNameSuffix();
            testSkipHiddenFiles();
            testAllowedToolsToJson();
            testRejectBadYaml();
            testRejectWhenNoSkillFile();
            testIgnoreNonStandardDirs();
            testTruncateLongOptionalFields();
            testSuffixKeepsNameWithinColumn();
            testRejectOversizedSkillFile();
            testConfidenceFromMetadata();
            testDescriptionKeepsStandardLimit();
        } finally {
            if (original == null) {
                System.clearProperty("app.userdata");
            } else {
                System.setProperty("app.userdata", original);
            }
            deleteDir(appData);
        }

        System.out.println("=== 结束：passed=" + passed + ", failed=" + failed + " ===");
        if (failed > 0) {
            System.exit(1);
        }
    }

    // ==================== A 组：正常导入 ====================

    /** A1：标准目录 → 字段全部映射 + 三类附件都复制过去 + SKILL.md 本身不复制 */
    private static void testNormalImportWithAssets() throws IOException {
        Path src = newDir();
        write(src.resolve("SKILL.md"), String.join("\n",
                "---",
                "name: code-review",
                "description: 审查代码质量，找出潜在缺陷。",
                "allowed-tools: file_explorer file_writer",
                "---",
                "",
                "# 步骤",
                "1. 读文件",
                "2. 找问题"));
        write(src.resolve("scripts/rotate.py"), "print(1)");
        write(src.resolve("references/api.md"), "# API");
        write(src.resolve("assets/tpl.json"), "{}");

        FakeSkillService fake = new FakeSkillService();
        SkillImportService service = new SkillImportServiceImpl(fake, new SkillAssetServiceImpl());
        SkillImportService.ImportResult result = service.importFromDir(src.toString(), 1L);

        Skill saved = fake.saved.isEmpty() ? null : fake.saved.get(0);
        check("A1 落库了一条技能", saved != null, "没有落库");
        if (saved == null) {
            return;
        }
        check("A1 name 映射正确", "code-review".equals(saved.getName()), saved.getName());
        check("A1 description 映射正确", "审查代码质量，找出潜在缺陷。".equals(saved.getDescription()),
                saved.getDescription());
        check("A1 instructions 映射正确",
                saved.getInstructions() != null && saved.getInstructions().contains("# 步骤"),
                String.valueOf(saved.getInstructions()));
        check("A1 allowed-tools 转成 JSON 数组",
                "[\"file_explorer\",\"file_writer\"]".equals(saved.getToolNames()),
                String.valueOf(saved.getToolNames()));
        check("A1 置信度默认 0.5", Double.valueOf(0.5).equals(saved.getConfidence()),
                String.valueOf(saved.getConfidence()));
        // 与「技能管理页手动创建」一致；写成 "custom" 会让技能在按 agentType 过滤的查询里消失
        check("A1 agent_type 与手动创建一致", "code_assistant".equals(saved.getAgentType()),
                String.valueOf(saved.getAgentType()));
        check("A1 附件计数 3", result.assetCount() == 3, "实际=" + result.assetCount());
        check("A1 result 带 skillId", result.skillId() == saved.getId(), result.skillId() + " vs " + saved.getId());

        // 附件真的落盘了
        Path skillDir = new SkillAssetServiceImpl().skillDir(saved.getId());
        check("A1 脚本落盘", Files.isRegularFile(skillDir.resolve("scripts/rotate.py")), "缺失");
        check("A1 参考文档落盘", Files.isRegularFile(skillDir.resolve("references/api.md")), "缺失");
        check("A1 素材落盘", Files.isRegularFile(skillDir.resolve("assets/tpl.json")), "缺失");
    }

    /** A2：没有 frontmatter → 明确报错，不做猜测性兜底 */
    private static void testRejectWithoutFrontmatter() throws IOException {
        Path src = newDir();
        write(src.resolve("SKILL.md"), "# 只有正文，没有元信息\n");

        String message = expectFailure(src);
        check("A2 无 frontmatter 被拒", message != null, "竟然导入成功了");
        check("A2 错误说明是 frontmatter 问题",
                message != null && message.contains("frontmatter"), String.valueOf(message));
    }

    /** A3：Windows 记事本的 BOM + CRLF 必须能正常解析 */
    private static void testBomAndCrlf() throws IOException {
        Path src = newDir();
        // 刻意用 \r\n + BOM：这是 Windows 记事本存盘的默认产物
        write(src.resolve("SKILL.md"),
                "\uFEFF---\r\nname: bom-test\r\ndescription: 带 BOM 的文件\r\n---\r\n\r\n正文内容\r\n");

        FakeSkillService fake = new FakeSkillService();
        SkillImportService.ImportResult result =
                new SkillImportServiceImpl(fake, new SkillAssetServiceImpl()).importFromDir(src.toString(), 1L);

        check("A3 BOM/CRLF 能解析", "bom-test".equals(result.name()), result.name());
        check("A3 正文正确", fake.saved.get(0).getInstructions().contains("正文内容"),
                String.valueOf(fake.saved.get(0).getInstructions()));
        // description 里不该残留 \r
        check("A3 字段无残留回车", !result.description().contains("\r"), result.description());
    }

    // ==================== B 组：四个决策 ====================

    /** B1（决策 1）：original_name 优先，中文技能名能还原 */
    private static void testOriginalNamePriority() throws IOException {
        String md = String.join("\n",
                "---",
                "name: code-review",
                "description: 审查代码",
                "metadata:",
                "  codecraft.original_name: 代码审查",
                "---",
                "正文");
        Path src = newDir();
        write(src.resolve("SKILL.md"), md);

        FakeSkillService fake = new FakeSkillService();
        SkillImportService.ImportResult result =
                new SkillImportServiceImpl(fake, new SkillAssetServiceImpl()).importFromDir(src.toString(), 1L);
        check("B1 还原中文原名", "代码审查".equals(result.name()), result.name());

        // 没有 original_name 时回落到标准 name
        Path src2 = newDir();
        write(src2.resolve("SKILL.md"), String.join("\n",
                "---", "name: plain-skill", "description: 普通技能", "---", "正文"));
        FakeSkillService fake2 = new FakeSkillService();
        SkillImportService.ImportResult r2 =
                new SkillImportServiceImpl(fake2, new SkillAssetServiceImpl()).importFromDir(src2.toString(), 1L);
        check("B1 无原名时用标准 name", "plain-skill".equals(r2.name()), r2.name());
    }

    /** B2（决策 3 前半）：metadata 里的触发词优先 */
    private static void testTriggersFromMetadata() throws IOException {
        Path src = newDir();
        write(src.resolve("SKILL.md"), String.join("\n",
                "---",
                "name: trig-meta",
                "description: 描述里没有触发词段",
                "metadata:",
                "  codecraft.trigger_words: 审查代码、CR",
                "---",
                "正文"));

        FakeSkillService fake = new FakeSkillService();
        new SkillImportServiceImpl(fake, new SkillAssetServiceImpl()).importFromDir(src.toString(), 1L);
        check("B2 metadata 触发词被还原",
                "[\"审查代码\",\"CR\"]".equals(fake.saved.get(0).getTriggerWords()),
                String.valueOf(fake.saved.get(0).getTriggerWords()));
    }

    /** B3（决策 3 后半）：没有 metadata 时，从 description 的 Use when 段反向解析 */
    private static void testTriggersFromDescription() throws IOException {
        Path src = newDir();
        write(src.resolve("SKILL.md"), String.join("\n",
                "---",
                "name: trig-desc",
                "description: 审查代码质量。Use when 用户提到：审查、CR、代码检查",
                "---",
                "正文"));

        FakeSkillService fake = new FakeSkillService();
        SkillImportService.ImportResult result =
                new SkillImportServiceImpl(fake, new SkillAssetServiceImpl()).importFromDir(src.toString(), 1L);

        check("B3 description 触发词被解析",
                "[\"审查\",\"CR\",\"代码检查\"]".equals(fake.saved.get(0).getTriggerWords()),
                String.valueOf(fake.saved.get(0).getTriggerWords()));
        check("B3 description 已剥离触发词段", !result.description().contains("Use when"),
                result.description());
        check("B3 description 保留纯描述", result.description().contains("审查代码质量"),
                result.description());
        // 关键：不能把用户原文的句号当「导出时补的」剥掉，否则往返一次标点就没了
        check("B3 句末标点未丢失", result.description().endsWith("。"), result.description());
    }

    /** B4（决策 2）：重名自动加 (2)，不中断导入 */
    private static void testDuplicateNameSuffix() throws IOException {
        FakeSkillService fake = new FakeSkillService();
        Skill existing = new Skill();
        existing.setId(1L);
        existing.setName("代码审查");
        fake.existing.add(existing);

        SkillImportService service = new SkillImportServiceImpl(fake, new SkillAssetServiceImpl());

        Path src1 = newDir();
        write(src1.resolve("SKILL.md"), String.join("\n",
                "---", "name: a", "description: d",
                "metadata:", "  codecraft.original_name: 代码审查", "---", "正文"));
        SkillImportService.ImportResult r1 = service.importFromDir(src1.toString(), 1L);
        check("B4 首次重名加 (2)", "代码审查 (2)".equals(r1.name()), r1.name());

        Path src2 = newDir();
        write(src2.resolve("SKILL.md"), String.join("\n",
                "---", "name: b", "description: d",
                "metadata:", "  codecraft.original_name: 代码审查", "---", "正文"));
        SkillImportService.ImportResult r2 = service.importFromDir(src2.toString(), 1L);
        check("B4 再次重名加 (3)", "代码审查 (3)".equals(r2.name()), r2.name());
    }

    /**
     * B5：嵌套的 metadata 要序列化成 JSON 文本。
     *
     * <p>直接 `String.valueOf(map)` 会得到 Java 的 `{retries=3}` —— 既不是合法 JSON
     * 也不可读，写回数据库就是脏数据。</p>
     */
    private static void testNestedMetadata() throws IOException {
        Path src = newDir();
        write(src.resolve("SKILL.md"), String.join("\n",
                "---",
                "name: nested-meta",
                "description: d",
                "metadata:",
                "  author: me",
                "  config:",
                "    retries: 3",
                "---",
                "正文"));

        FakeSkillService fake = new FakeSkillService();
        new SkillImportServiceImpl(fake, new SkillAssetServiceImpl()).importFromDir(src.toString(), 1L);
        String meta = String.valueOf(fake.saved.get(0).getMetadata());

        check("B5 平铺键保留", meta.contains("me"), meta);
        // 嵌套对象会被序列化成「转义后的 JSON 字符串」写在 config 的值里：
        //   {"author":"me","config":"{\"retries\":3}"}
        // 关键是别出现 Java 的 {retries=3}（那才是序列化失败的痕迹）
        check("B5 嵌套值转成 JSON 文本",
                meta.contains("retries") && !meta.contains("retries="), meta);
    }

    // ==================== C 组：安全边界与容错 ====================

    /** C1：隐藏文件不跟着技能走（.env / .npmrc / 私钥不该被导入） */
    private static void testSkipHiddenFiles() throws IOException {
        Path src = newDir();
        write(src.resolve("SKILL.md"), String.join("\n",
                "---", "name: hidden-test", "description: d", "---", "正文"));
        write(src.resolve(".env"), "SECRET=xxx");
        write(src.resolve("scripts/.hidden"), "x");
        write(src.resolve("scripts/ok.py"), "print(1)");

        FakeSkillService fake = new FakeSkillService();
        SkillImportService.ImportResult result =
                new SkillImportServiceImpl(fake, new SkillAssetServiceImpl()).importFromDir(src.toString(), 1L);

        Path skillDir = new SkillAssetServiceImpl().skillDir(result.skillId());
        check("C1 .env 未导入", !Files.exists(skillDir.resolve(".env")), "竟然导入了");
        check("C1 隐藏脚本未导入", !Files.exists(skillDir.resolve("scripts/.hidden")), "竟然导入了");
        check("C1 正常脚本已导入", Files.isRegularFile(skillDir.resolve("scripts/ok.py")), "缺失");
        check("C1 被跳过的数量有统计", result.skippedAssets() >= 2, "实际=" + result.skippedAssets());
    }

    /** C2：allowed-tools 空格分隔 → JSON 数组（与项目存储格式对齐） */
    private static void testAllowedToolsToJson() throws IOException {
        Path src = newDir();
        write(src.resolve("SKILL.md"), String.join("\n",
                "---",
                "name: tools-test",
                "description: d",
                "allowed-tools: file_explorer  file_writer   command",
                "---",
                "正文"));

        FakeSkillService fake = new FakeSkillService();
        new SkillImportServiceImpl(fake, new SkillAssetServiceImpl()).importFromDir(src.toString(), 1L);
        // 多个空格也要正确切分，不能产出空串
        check("C2 多空格也能正确切分",
                "[\"file_explorer\",\"file_writer\",\"command\"]".equals(fake.saved.get(0).getToolNames()),
                String.valueOf(fake.saved.get(0).getToolNames()));

        // 没有 allowed-tools 时存 "[]"（列是 NOT NULL，不能给 null）
        Path src2 = newDir();
        write(src2.resolve("SKILL.md"), String.join("\n",
                "---", "name: no-tools", "description: d", "---", "正文"));
        FakeSkillService fake2 = new FakeSkillService();
        new SkillImportServiceImpl(fake2, new SkillAssetServiceImpl()).importFromDir(src2.toString(), 1L);
        check("C2 无工具时存 []", "[]".equals(fake2.saved.get(0).getToolNames()),
                String.valueOf(fake2.saved.get(0).getToolNames()));
    }

    /** C3：坏 YAML 要给出可读原因（最常见的是值里含冒号却没加引号） */
    private static void testRejectBadYaml() throws IOException {
        Path src = newDir();
        write(src.resolve("SKILL.md"), String.join("\n",
                "---",
                "name: bad-yaml",
                "description: 这是一个: 带冒号但没加引号的描述",
                "---",
                "正文"));

        String message = expectFailure(src);
        check("C3 坏 YAML 被拒", message != null, "竟然导入成功了");
        check("C3 错误提示指向 YAML",
                message != null && message.contains("YAML"), String.valueOf(message));
    }

    /** C4：目录里没有 SKILL.md → 报错说清该选哪一层 */
    private static void testRejectWhenNoSkillFile() throws IOException {
        Path src = newDir();
        write(src.resolve("README.md"), "not a skill");

        String message = expectFailure(src);
        check("C4 无 SKILL.md 被拒", message != null, "竟然导入成功了");
        check("C4 提示指向 SKILL.md",
                message != null && message.contains("SKILL.md"), String.valueOf(message));
    }

    /**
     * C5：根目录下的非标准子目录不复制，但必须告知用户。
     *
     * <p>这是安全边界（避免误选项目目录时抄 node_modules）与用户知情权之间的平衡：
     * 复制可以不做，但不能「静默不做」——用户看到「跳过 0 个」会以为整个目录都导进来了。</p>
     */
    private static void testIgnoreNonStandardDirs() throws IOException {
        Path src = newDir();
        write(src.resolve("SKILL.md"), String.join("\n",
                "---", "name: dirs-test", "description: d", "---", "正文"));
        write(src.resolve("docs/guide.md"), "# guide");
        write(src.resolve("examples/demo.py"), "print(1)");
        write(src.resolve("scripts/ok.py"), "print(1)");

        FakeSkillService fake = new FakeSkillService();
        SkillImportService.ImportResult result =
                new SkillImportServiceImpl(fake, new SkillAssetServiceImpl()).importFromDir(src.toString(), 1L);

        Path skillDir = new SkillAssetServiceImpl().skillDir(result.skillId());
        check("C5 docs 目录未复制", !Files.exists(skillDir.resolve("docs")), "竟然复制了");
        check("C5 examples 目录未复制", !Files.exists(skillDir.resolve("examples")), "竟然复制了");
        check("C5 标准子目录正常复制",
                Files.isRegularFile(skillDir.resolve("scripts/ok.py")), "缺失");
        check("C5 提示里点名了被忽略的子目录",
                result.warnings().stream().anyMatch(w -> w.contains("docs") && w.contains("examples")),
                result.warnings().toString());
    }

    /**
     * C6：外部技能的超长 license / compatibility 必须按列宽截断。
     *
     * <p>数据库列是 VARCHAR(100) / VARCHAR(500)，别人写的 SKILL.md 不受这个约束。
     * 不截断的话，一个 200 字符的 license 就足以让整次导入以「Value too long」失败——
     * 用户看到的是一条 SQL 报错，而不是「这个字段太长了」。</p>
     */
    private static void testTruncateLongOptionalFields() throws IOException {
        Path src = newDir();
        write(src.resolve("SKILL.md"), String.join("\n",
                "---",
                "name: long-fields",
                "description: d",
                "license: " + "L".repeat(200),
                "compatibility: " + "C".repeat(700),
                "---",
                "正文"));

        FakeSkillService fake = new FakeSkillService();
        SkillImportService.ImportResult result =
                new SkillImportServiceImpl(fake, new SkillAssetServiceImpl()).importFromDir(src.toString(), 1L);
        Skill saved = fake.saved.get(0);

        check("C6 license 截断到 100",
                saved.getLicense() != null && saved.getLicense().length() == 100,
                "长度=" + (saved.getLicense() == null ? "null" : saved.getLicense().length()));
        check("C6 compatibility 截断到 500",
                saved.getCompatibility() != null && saved.getCompatibility().length() == 500,
                "长度=" + (saved.getCompatibility() == null ? "null" : saved.getCompatibility().length()));
        check("C6 有截断提示",
                result.warnings().stream().anyMatch(w -> w.contains("已截断")),
                result.warnings().toString());
    }

    /**
     * C7：名字顶到列宽上限时，重名后缀不能再把总长撑破。
     *
     * <p>流程是先按 100 截断、再查重加 {@code " (2)"}——正好 100 字符且重名时会变成
     * 104 字符，插入直接失败。这种边界平时测不出来，真遇到时用户只看到一串 SQL 报错。</p>
     */
    private static void testSuffixKeepsNameWithinColumn() throws IOException {
        String longName = "技".repeat(100);
        FakeSkillService fake = new FakeSkillService();
        Skill existing = new Skill();
        existing.setId(1L);
        existing.setName(longName);
        fake.existing.add(existing);

        Path src = newDir();
        write(src.resolve("SKILL.md"), String.join("\n",
                "---", "name: long-name", "description: d",
                "metadata:", "  codecraft.original_name: " + longName, "---", "正文"));

        SkillImportService.ImportResult result =
                new SkillImportServiceImpl(fake, new SkillAssetServiceImpl()).importFromDir(src.toString(), 1L);

        check("C7 重名后缀后不超 100 字符", result.name().length() <= 100,
                "长度=" + result.name().length());
        check("C7 仍然加了重名后缀", result.name().endsWith("(2)"), result.name());
    }

    /** C8：超大 SKILL.md 必须在读进内存之前拦住（否则是后端 OOM，不是一次导入失败） */
    private static void testRejectOversizedSkillFile() throws IOException {
        Path src = newDir();
        StringBuilder sb = new StringBuilder("---\nname: big\ndescription: d\n---\n");
        while (sb.length() < 6 * 1024 * 1024) {
            sb.append("x".repeat(4096));
        }
        write(src.resolve("SKILL.md"), sb.toString());

        String message = expectFailure(src);
        check("C8 超大文件被拒", message != null, "竟然导入成功了");
        check("C8 提示指向文件过大", message != null && message.contains("过大"), String.valueOf(message));
    }

    /**
     * C9：metadata 里的置信度必须还原（导出时写入的 codecraft.confidence）。
     *
     * <p>置信度是技能在本机长期积累的训练结果：没有这个键才用 0.5 起步；
     * 有键就必须原样带回来，否则「导出 → 导入」一次，用了几十次练出来的 0.96 直接归零。
     * 非法值不能卡住导入，回落 0.5 并提示即可。</p>
     */
    private static void testConfidenceFromMetadata() throws IOException {
        // ① 有值 → 原样还原
        Path src = newDir();
        write(src.resolve("SKILL.md"), String.join("\n",
                "---",
                "name: conf-meta",
                "description: d",
                "metadata:",
                "  codecraft.confidence: 0.87",
                "---",
                "正文"));
        FakeSkillService fake = new FakeSkillService();
        new SkillImportServiceImpl(fake, new SkillAssetServiceImpl()).importFromDir(src.toString(), 1L);
        check("C9 置信度被还原", Double.valueOf(0.87).equals(fake.saved.get(0).getConfidence()),
                String.valueOf(fake.saved.get(0).getConfidence()));

        // ② 没有键 → 0.5 起步
        Path src2 = newDir();
        write(src2.resolve("SKILL.md"), String.join("\n",
                "---", "name: conf-none", "description: d", "---", "正文"));
        FakeSkillService fake2 = new FakeSkillService();
        new SkillImportServiceImpl(fake2, new SkillAssetServiceImpl()).importFromDir(src2.toString(), 1L);
        check("C9 无置信度时用 0.5", Double.valueOf(0.5).equals(fake2.saved.get(0).getConfidence()),
                String.valueOf(fake2.saved.get(0).getConfidence()));

        // ③ 非法值 → 回落 0.5 + 提示，不能抛异常
        Path src3 = newDir();
        write(src3.resolve("SKILL.md"), String.join("\n",
                "---", "name: conf-bad", "description: d",
                "metadata:", "  codecraft.confidence: abc", "---", "正文"));
        FakeSkillService fake3 = new FakeSkillService();
        SkillImportService.ImportResult r3 =
                new SkillImportServiceImpl(fake3, new SkillAssetServiceImpl()).importFromDir(src3.toString(), 1L);
        check("C9 非法置信度回落 0.5", Double.valueOf(0.5).equals(fake3.saved.get(0).getConfidence()),
                String.valueOf(fake3.saved.get(0).getConfidence()));
        check("C9 非法置信度有提示",
                r3.warnings().stream().anyMatch(w -> w.contains("confidence")),
                r3.warnings().toString());
    }

    /**
     * C10：description 上限必须与导出/标准一致（1024），不能再用 500 砍一半。
     *
     * <p>导出按标准写满 1024，导入若只收 500，往返一次描述就少一半内容——
     * 而且用户看不出是「导入砍的」，只会觉得技能描述莫名其妙丢了。</p>
     */
    private static void testDescriptionKeepsStandardLimit() throws IOException {
        // ① 900 字（旧 500 限制会砍掉近一半）→ 必须完整保留
        String longDesc = "描".repeat(900);
        Path src = newDir();
        write(src.resolve("SKILL.md"), String.join("\n",
                "---",
                "name: long-desc",
                "description: " + longDesc,
                "---",
                "正文"));

        FakeSkillService fake = new FakeSkillService();
        SkillImportService.ImportResult result =
                new SkillImportServiceImpl(fake, new SkillAssetServiceImpl()).importFromDir(src.toString(), 1L);
        check("C10 900 字描述完整保留", longDesc.equals(result.description()),
                "长度=" + result.description().length());
        check("C10 未触发截断提示",
                result.warnings().stream().noneMatch(w -> w.contains("已截断")),
                result.warnings().toString());

        // ② 超过标准上限 1024 → 才截断
        Path src2 = newDir();
        write(src2.resolve("SKILL.md"), String.join("\n",
                "---", "name: too-long-desc", "description: " + "描".repeat(1200), "---", "正文"));
        FakeSkillService fake2 = new FakeSkillService();
        SkillImportService.ImportResult r2 =
                new SkillImportServiceImpl(fake2, new SkillAssetServiceImpl()).importFromDir(src2.toString(), 1L);
        check("C10 超过 1024 才截断", r2.description().length() == 1024,
                "长度=" + r2.description().length());
    }

    // ==================== 辅助 ====================

    /** 期望导入失败，返回异常消息；成功返回 null */
    private static String expectFailure(Path src) {
        try {
            new SkillImportServiceImpl(new FakeSkillService(), new SkillAssetServiceImpl())
                    .importFromDir(src.toString(), 1L);
            return null;
        } catch (IllegalArgumentException e) {
            return e.getMessage();
        } catch (Exception e) {
            return e.getMessage();
        }
    }

    /**
     * 只实现导入用到的两个方法，其余抛异常。
     *
     * <p>不引 Mockito 是项目惯例（现有测试都是纯 Java），也正因为只用到这两个，
     * 手写实现的成本比重构整个测试链路低得多。</p>
     */
    private static final class FakeSkillService implements SkillService {

        final List<Skill> saved = new ArrayList<>();
        final List<Skill> existing = new ArrayList<>();

        @Override
        public Skill createSkill(Skill skill) {
            skill.setId(ID_SEQ.incrementAndGet());
            saved.add(skill);
            return skill;
        }

        @Override
        public List<Skill> listSkills(Long userId) {
            List<Skill> all = new ArrayList<>(existing);
            all.addAll(saved);
            return all;
        }

        @Override
        public Skill createSkill(String name, String description, String toolNames, String instructions,
                                 String triggerWords, Long userId, String agentType) {
            throw new UnsupportedOperationException();
        }

        @Override
        public Skill updateSkill(Long skillId, String name, String description, String toolNames,
                                 String instructions, String triggerWords, Long userId) {
            throw new UnsupportedOperationException();
        }

        @Override
        public Skill updateSkill(Long skillId, Skill patch, Long userId) {
            throw new UnsupportedOperationException();
        }

        @Override
        public void deleteSkill(Long skillId, Long userId) {
            throw new UnsupportedOperationException();
        }

        @Override
        public List<Skill> listActiveSkills(Long userId, String agentType) {
            throw new UnsupportedOperationException();
        }

        @Override
        public List<Skill> listActiveByAgentConfigId(Long agentConfigId) {
            throw new UnsupportedOperationException();
        }

        @Override
        public Skill getSkillById(Long skillId) {
            throw new UnsupportedOperationException();
        }

        @Override
        public Skill reportResult(Long skillId, boolean success) {
            throw new UnsupportedOperationException();
        }

        @Override
        public double calculateSimilarity(Skill a, Skill b) {
            throw new UnsupportedOperationException();
        }
    }

    private static void write(Path path, String content) throws IOException {
        Path parent = path.getParent();
        if (parent != null) {
            Files.createDirectories(parent);
        }
        Files.write(path, content.getBytes(StandardCharsets.UTF_8));
    }

    private static Path newDir() throws IOException {
        return Files.createTempDirectory("skill-import-case");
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
