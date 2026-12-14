package com.example.agentdeepseek.knowledge.service.skill;

import com.example.agentdeepseek.knowledge.service.skill.impl.SkillAssetServiceImpl;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.List;
import java.util.stream.Stream;

/**
 * 技能附件仓库（{@link SkillAssetService}）单元测试。
 *
 * <p>风格与项目既有测试一致：main 方法式，无需 JUnit 容器。</p>
 *
 * <h3>这组测试在守什么</h3>
 * <p>附件功能的价值在于「放进去就能用」——用户把脚本拖进目录、下一轮技能加载就能看到。
 * 所以测试重点不是 CRUD，而是三条容易被忽略的边界：</p>
 * <ol>
 *   <li><b>目录必须落在用户数据区</b>，不能落进项目根：技能是用户级资产，
 *       换项目就该还能用；落进项目就成了「换项目就丢」；</li>
 *   <li><b>目录不存在 / 空目录 / 隐藏文件都不能报错</b>：这是绝大多数技能的常态，
 *       把常态当异常处理会让技能加载整体失败；</li>
 *   <li><b>文件多了必须截断</b>：一个放了 200 个脚本的目录如果全列进提示词，
 *       比不带附件还糟（直接把上下文刷满）。</li>
 * </ol>
 *
 * <p>运行方式：</p>
 * <pre>
 * mvn test-compile -DskipTests
 * mvn exec:java "-Dexec.mainClass=com.example.agentdeepseek.service.SkillAssetServiceTest" "-Dexec.classpathScope=test"
 * </pre>
 */
public class SkillAssetServiceTest {

    private static int passed = 0;
    private static int failed = 0;

    public static void main(String[] args) throws Exception {
        System.out.println("=== SkillAssetServiceTest 开始 ===");

        testRootUsesAppUserData();
        testRootFallsBackToRuntime();
        testScanThreeCategories();
        testEmptyDirIsEmpty();
        testHiddenFilesSkipped();
        testNestedSubDirFound();
        testTruncateWhenTooManyFiles();
        testHumanSize();
        testDeleteSkillDir();

        System.out.println("=== 结束：passed=" + passed + ", failed=" + failed + " ===");
        if (failed > 0) {
            System.exit(1);
        }
    }

    /** A1：配了 app.userdata 就用它（Electron 启动时的生产形态） */
    private static void testRootUsesAppUserData() throws IOException {
        Path appData = newDir();
        String original = System.getProperty("app.userdata");
        try {
            System.setProperty("app.userdata", appData.toString());
            SkillAssetService service = new SkillAssetServiceImpl();

            Path root = service.skillsRoot();
            check("A1 根目录取 app.userdata/skills",
                    root.equals(appData.resolve("skills").toAbsolutePath().normalize()),
                    "实际=" + root);

            Path dir = service.skillDir(42L);
            check("A1 技能目录用 ID 命名", dir.getFileName().toString().equals("42"), "实际=" + dir.getFileName());
            check("A1 技能目录位于根目录下", dir.getParent().equals(root), "实际父目录=" + dir.getParent());
        } finally {
            restoreProperty("app.userdata", original);
            deleteDir(appData);
        }
    }

    /** A2：没配 app.userdata 时退化到 user.dir/runtime/skills（IDE 直接运行的开发形态） */
    private static void testRootFallsBackToRuntime() throws IOException {
        String original = System.getProperty("app.userdata");
        try {
            System.clearProperty("app.userdata");
            Path root = new SkillAssetServiceImpl().skillsRoot();
            check("A2 缺省时退化到 runtime/skills",
                    root.endsWith(java.nio.file.Paths.get("runtime", "skills")),
                    "实际=" + root);
        } finally {
            restoreProperty("app.userdata", original);
        }
    }

    /** B1：三类附件都要能扫到，且 relativePath 带类别前缀 */
    private static void testScanThreeCategories() throws IOException {
        Path appData = newDir();
        String original = System.getProperty("app.userdata");
        try {
            System.setProperty("app.userdata", appData.toString());
            SkillAssetService service = new SkillAssetServiceImpl();
            long skillId = 7L;

            writeAsset(service, skillId, "scripts/rotate.py", "print('hi')");
            writeAsset(service, skillId, "references/api.md", "# API\n");
            writeAsset(service, skillId, "assets/template.json", "{}");

            SkillAssetService.AssetListing listing = service.list(skillId);

            check("B1 扫到 3 个附件", listing.assets().size() == 3, "实际=" + listing.assets().size());
            check("B1 没有截断", !listing.truncated(), "truncated=true");
            check("B1 空判断为 false", !listing.isEmpty(), "isEmpty=true");

            boolean hasScripts = listing.assets().stream()
                    .anyMatch(a -> a.relativePath().equals("scripts/rotate.py") && "scripts".equals(a.category()));
            boolean hasRefs = listing.assets().stream()
                    .anyMatch(a -> a.relativePath().equals("references/api.md") && "references".equals(a.category()));
            boolean hasAssets = listing.assets().stream()
                    .anyMatch(a -> a.relativePath().equals("assets/template.json") && "assets".equals(a.category()));

            check("B1 scripts 条目正确", hasScripts, "缺少 scripts/rotate.py");
            check("B1 references 条目正确", hasRefs, "缺少 references/api.md");
            check("B1 assets 条目正确", hasAssets, "缺少 assets/template.json");
            check("B1 大小非负", listing.assets().stream().allMatch(a -> a.sizeBytes() >= 0), "出现负值");
        } finally {
            restoreProperty("app.userdata", original);
            deleteDir(appData);
        }
    }

    /** B2：目录根本不存在 → 空清单而不是异常（绝大多数技能的常态） */
    private static void testEmptyDirIsEmpty() throws IOException {
        Path appData = newDir();
        String original = System.getProperty("app.userdata");
        try {
            System.setProperty("app.userdata", appData.toString());
            SkillAssetService service = new SkillAssetServiceImpl();

            SkillAssetService.AssetListing listing = service.list(999L);

            check("B2 目录不存在时返回空清单", listing.isEmpty(), "竟然有 " + listing.assets().size() + " 个");
            check("B2 目录不存在时不报错", !listing.truncated(), "truncated=true");
        } finally {
            restoreProperty("app.userdata", original);
            deleteDir(appData);
        }
    }

    /** B3：点开头的文件（.gitkeep / .DS_Store）不该出现在清单里 */
    private static void testHiddenFilesSkipped() throws IOException {
        Path appData = newDir();
        String original = System.getProperty("app.userdata");
        try {
            System.setProperty("app.userdata", appData.toString());
            SkillAssetService service = new SkillAssetServiceImpl();
            long skillId = 3L;

            writeAsset(service, skillId, "scripts/.gitkeep", "");
            writeAsset(service, skillId, "scripts/real.sh", "echo hi");

            SkillAssetService.AssetListing listing = service.list(skillId);

            check("B3 跳过隐藏文件", listing.assets().size() == 1, "实际=" + listing.assets().size());
            check("B3 保留正常文件",
                    listing.assets().get(0).relativePath().equals("scripts/real.sh"),
                    "实际=" + listing.assets().get(0).relativePath());
        } finally {
            restoreProperty("app.userdata", original);
            deleteDir(appData);
        }
    }

    /** B4：类别目录下再套一层子目录也要能扫到（scripts/lib/util.py 这种写法很常见） */
    private static void testNestedSubDirFound() throws IOException {
        Path appData = newDir();
        String original = System.getProperty("app.userdata");
        try {
            System.setProperty("app.userdata", appData.toString());
            SkillAssetService service = new SkillAssetServiceImpl();
            long skillId = 4L;

            writeAsset(service, skillId, "scripts/lib/util.py", "def f(): pass");

            SkillAssetService.AssetListing listing = service.list(skillId);

            check("B4 子目录里的文件能扫到", listing.assets().size() == 1, "实际=" + listing.assets().size());
            check("B4 相对路径含子目录",
                    listing.assets().get(0).relativePath().equals("scripts/lib/util.py"),
                    "实际=" + listing.assets().get(0).relativePath());
        } finally {
            restoreProperty("app.userdata", original);
            deleteDir(appData);
        }
    }

    /** B5：文件过多必须截断——全列进提示词会直接刷满上下文 */
    private static void testTruncateWhenTooManyFiles() throws IOException {
        Path appData = newDir();
        String original = System.getProperty("app.userdata");
        try {
            System.setProperty("app.userdata", appData.toString());
            SkillAssetService service = new SkillAssetServiceImpl();
            long skillId = 5L;

            int total = SkillAssetService.MAX_FILES_PER_CATEGORY + 5;
            for (int i = 1; i <= total; i++) {
                writeAsset(service, skillId, String.format("scripts/s%03d.py", i), "# " + i);
            }

            SkillAssetService.AssetListing listing = service.list(skillId);

            check("B5 触发截断标记", listing.truncated(), "truncated=false");
            check("B5 每类不超过上限",
                    listing.assets().size() <= SkillAssetService.MAX_FILES_PER_CATEGORY,
                    "实际=" + listing.assets().size() + "，上限=" + SkillAssetService.MAX_FILES_PER_CATEGORY);
            check("B5 确实扫到了文件", !listing.assets().isEmpty(), "为空");
        } finally {
            restoreProperty("app.userdata", original);
            deleteDir(appData);
        }
    }

    /** C1：大小渲染（写给模型看的，不需要精确到字节） */
    private static void testHumanSize() {
        check("C1 小于 1KB 用 B", "512 B".equals(SkillAssetService.humanSize(512)),
                "实际=" + SkillAssetService.humanSize(512));
        check("C1 KB 保留一位小数", "2.0 KB".equals(SkillAssetService.humanSize(2048)),
                "实际=" + SkillAssetService.humanSize(2048));
        check("C1 MB 保留一位小数", "3.0 MB".equals(SkillAssetService.humanSize(3L * 1024 * 1024)),
                "实际=" + SkillAssetService.humanSize(3L * 1024 * 1024));
    }

    /** D1：删除目录（技能被删时调用） */
    private static void testDeleteSkillDir() throws IOException {
        Path appData = newDir();
        String original = System.getProperty("app.userdata");
        try {
            System.setProperty("app.userdata", appData.toString());
            SkillAssetService service = new SkillAssetServiceImpl();
            long skillId = 8L;

            check("D1 创建目录成功", service.ensureDir(skillId), "ensureDir 返回 false");
            check("D1 三个子目录已建好",
                    Files.isDirectory(service.skillDir(skillId).resolve("scripts"))
                            && Files.isDirectory(service.skillDir(skillId).resolve("references"))
                            && Files.isDirectory(service.skillDir(skillId).resolve("assets")),
                    "子目录缺失");

            writeAsset(service, skillId, "scripts/a.py", "print(1)");
            check("D1 删除前有文件", !service.list(skillId).isEmpty(), "清单为空");

            boolean deleted = service.deleteSkillDir(skillId);
            check("D1 删除成功", deleted, "deleteSkillDir 返回 false");
            check("D1 目录已不存在", !Files.exists(service.skillDir(skillId)), "目录还在");

            check("D1 删除不存在的目录也返回 true", service.deleteSkillDir(skillId), "应视为成功（幂等）");
        } finally {
            restoreProperty("app.userdata", original);
            deleteDir(appData);
        }
    }

    // ==================== 辅助 ====================

    private static void writeAsset(SkillAssetService service, long skillId, String relativePath, String content)
            throws IOException {
        Path target = service.skillDir(skillId).resolve(relativePath);
        Files.createDirectories(target.getParent());
        Files.write(target, content.getBytes(StandardCharsets.UTF_8));
    }

    private static void restoreProperty(String key, String original) {
        if (original == null) {
            System.clearProperty(key);
        } else {
            System.setProperty(key, original);
        }
    }

    private static Path newDir() throws IOException {
        return Files.createTempDirectory("skill-asset-test");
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
