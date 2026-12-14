package com.example.agentdeepseek.knowledge.service.skill;

import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.stream.Stream;

/**
 * 技能附件仓库：管理每个技能自己的资源目录（Agent Skills 规范的第三层）。
 *
 * <h3>为什么需要它</h3>
 * <p>技能本身只存数据库（名称 / 描述 / 执行步骤），这是「渐进式披露」的前两层：
 * L1 技能目录常驻上下文、L2 执行步骤在 {@code skill action=load} 时加载。
 * 但真正的技能往往还带资源：一段反复重写的脚本、一份长 API 文档、一个输出模板。
 * 这些塞进「执行步骤」会白白吃 token —— 脚本写进正文，模型每轮都要读一遍；
 * 放到磁盘上则可以直接<b>执行</b>而不<b>阅读</b>。</p>
 *
 * <p>这就是 {@code scripts/} / {@code references/} / {@code assets/} 三个目录的意义：</p>
 * <ul>
 *   <li>{@code scripts/} —— 可执行代码（Python / Bash / JS）。模型用 {@code command} 跑它，
 *       只拿输出，代码本身不进上下文；</li>
 *   <li>{@code references/} —— 需要查阅的长文档。模型用 {@code file_explorer} 按需读某一段；</li>
 *   <li>{@code assets/} —— 输出用的素材（模板、图片、样板代码），只被引用，不被读取。</li>
 * </ul>
 *
 * <h3>三个关键取舍</h3>
 * <ol>
 *   <li><b>放用户数据目录，不放项目里。</b>技能是「用户资产」而不是「项目资产」
 *       （{@code Skill.userId} 就是用户级），同一套技能应该在任何项目里都能用。
 *       放进项目根就成了「换项目就丢」。</li>
 *   <li><b>目录名用技能 ID，不用技能名。</b>技能名可改、可重名、可含中文和空格，
 *       拿它当目录名会带来改名迁移、重名冲突、跨平台编码三类问题。ID 天然唯一且稳定。</li>
 *   <li><b>不把附件清单存数据库，每次实时扫磁盘。</b>用户完全可能用文件管理器直接往目录里拖文件，
 *       我们不该要求「必须先上传」才能生效。实时扫描的代价只是一次目录遍历，
 *       换来的是「放进去就能用」。</li>
 * </ol>
 *
 * <p>目录根解析与 {@code DetourHintCacheStore} 保持一致：优先 {@code -Dapp.userdata}
 * （Electron 启动时传入），缺失时退到 {@code user.dir/runtime}（IDE 直接运行时的开发场景，
 * 该目录已在 .gitignore 中）。</p>
 */
@Slf4j
@Service
public class SkillAssetService {

    /** 用户数据区下的技能目录名 */
    private static final String SKILLS_DIR = "skills";

    /** 三类附件子目录（与 Agent Skills 规范一致） */
    public static final List<String> CATEGORIES = List.of("scripts", "references", "assets");

    /** 每类最多列出多少个文件：超过就截断，避免一个几百文件的目录把上下文刷满 */
    public static final int MAX_FILES_PER_CATEGORY = 20;

    /**
     * 导入时单个附件的大小上限。
     *
     * <p>放在这里而不是导入器里，是因为<b>导出也需要引用它</b>：导出本身是全量的
     * （不丢用户的东西），但要提前告诉用户「对方导入时会跳过哪些」。
     * 两边共用一个常量，限制调整时不会漏改一处。</p>
     */
    public static final long IMPORT_MAX_FILE_BYTES = 10L * 1024 * 1024;

    /** 导入时的附件总数上限，同理导出侧会引用它做提示 */
    public static final int IMPORT_MAX_FILE_COUNT = 50;

    /** 单个文件列出上限（字节）：超过的不逐个列举，只给一条汇总提示 */
    private static final long MAX_LISTED_FILE_BYTES = 2L * 1024 * 1024;

    // ==================== 对外接口 ====================

    /**
     * 技能目录根（所有技能的父目录）。
     * <p>只做路径拼接，不保证存在——调用方需要时自己判断。</p>
     */
    public Path skillsRoot() {
        String appUserData = System.getProperty("app.userdata");
        if (appUserData != null && !appUserData.isBlank()) {
            return Paths.get(appUserData, SKILLS_DIR).toAbsolutePath().normalize();
        }
        String userDir = System.getProperty("user.dir");
        if (userDir != null && !userDir.isBlank()) {
            return Paths.get(userDir, "runtime", SKILLS_DIR).toAbsolutePath().normalize();
        }
        // 极端兜底：JVM 一定会有 user.dir，走到这里说明环境异常，用相对路径也比抛异常好
        return Paths.get(SKILLS_DIR).toAbsolutePath().normalize();
    }

    /** 某个技能的目录（不保证存在） */
    public Path skillDir(long skillId) {
        return skillsRoot().resolve(String.valueOf(skillId)).normalize();
    }

    /**
     * 扫描某个技能的附件。
     *
     * <p>目录不存在 = 没有附件（正常状态，不是错误）。扫描失败也只记日志返回空清单——
     * 附件是锦上添花，绝不能让「技能加载」因为一个坏文件而失败。</p>
     *
     * @param skillId 技能 ID
     */
    public AssetListing list(long skillId) {
        Path dir = skillDir(skillId);
        List<Asset> assets = new ArrayList<>();
        boolean truncated = false;

        for (String category : CATEGORIES) {
            Path categoryDir = dir.resolve(category);
            if (!Files.isDirectory(categoryDir)) {
                continue;
            }
            List<Path> files;
            try (Stream<Path> walk = Files.walk(categoryDir, 3)) {
                files = walk.filter(Files::isRegularFile)
                        .filter(p -> !isHidden(p))
                        .sorted(Comparator.comparing(Path::toString))
                        .toList();
            } catch (IOException e) {
                log.debug("扫描技能附件目录失败: {} - {}", categoryDir, e.getMessage());
                continue;
            }
            int listed = 0;
            for (Path file : files) {
                if (listed >= MAX_FILES_PER_CATEGORY) {
                    truncated = true;
                    break;
                }
                long size;
                try {
                    size = Files.size(file);
                } catch (IOException e) {
                    continue;
                }
                if (size > MAX_LISTED_FILE_BYTES) {
                    assets.add(new Asset(category, toRelative(dir, file), size, true));
                    listed++;
                    continue;
                }
                assets.add(new Asset(category, toRelative(dir, file), size, false));
                listed++;
            }
        }
        return new AssetListing(dir, assets, truncated);
    }

    /**
     * 确保技能目录存在（导入附件、或首次写入时用）。
     *
     * <p>同时把三个子目录建出来——空目录本身就是一种「说明书」，
     * 用户打开目录一眼就知道脚本该放哪儿。</p>
     */
    public boolean ensureDir(long skillId) {
        try {
            Path dir = skillDir(skillId);
            Files.createDirectories(dir);
            for (String category : CATEGORIES) {
                Files.createDirectories(dir.resolve(category));
            }
            return true;
        } catch (IOException e) {
            log.warn("创建技能附件目录失败: skillId={} - {}", skillId, e.getMessage());
            return false;
        }
    }

    /**
     * 把一段内容写入技能目录下的指定相对路径（导入附件用）。
     *
     * <p><b>必须做越界校验</b>：{@code relativePath} 来自外部文件结构，
     * 一个 {@code "../../evil"} 就能写到用户数据区之外。这里解析后强制检查
     * 目标仍在技能目录内，不通过直接拒绝。</p>
     *
     * @param skillId      技能 ID
     * @param relativePath 相对技能目录的路径（如 {@code scripts/rotate.py}）
     * @param content      文件内容
     * @return 是否写入成功
     */
    public boolean writeAsset(long skillId, String relativePath, byte[] content) {
        if (relativePath == null || relativePath.isBlank() || content == null) {
            return false;
        }
        Path dir = skillDir(skillId);
        Path target = dir.resolve(relativePath).normalize();
        if (!target.startsWith(dir)) {
            log.warn("拒绝越界的附件路径: skillId={}, path={}", skillId, relativePath);
            return false;
        }
        try {
            Files.createDirectories(target.getParent());
            Files.write(target, content);
            return true;
        } catch (IOException e) {
            log.warn("写入附件失败: skillId={}, path={} - {}", skillId, relativePath, e.getMessage());
            return false;
        }
    }

    /**
     * 删除某个技能的整个附件目录（删除技能时调用）。
     *
     * <p><b>失败只记日志，不抛异常</b>：技能已经从数据库删掉了，如果因为某个附件文件被占用
     * 就让整个删除操作失败，用户会看到「技能删不掉」这种更糟糕的结果。
     * 残留目录下次 {@link #ensureDir} 时会被复用，不会造成故障。</p>
     *
     * @return 是否清理成功（供调用方决定要不要在结果里提一句）
     */
    public boolean deleteSkillDir(long skillId) {
        Path dir = skillDir(skillId);
        if (!Files.exists(dir)) {
            return true;
        }
        try (Stream<Path> walk = Files.walk(dir)) {
            walk.sorted(Comparator.reverseOrder()).forEach(p -> {
                try {
                    Files.deleteIfExists(p);
                } catch (IOException e) {
                    log.debug("删除技能附件失败（跳过）: {} - {}", p, e.getMessage());
                }
            });
            log.info("已清理技能附件目录: skillId={}, dir={}", skillId, dir);
            return !Files.exists(dir);
        } catch (IOException e) {
            log.warn("清理技能附件目录失败: skillId={} - {}", skillId, e.getMessage());
            return false;
        }
    }

    /** 人类可读的文件大小（写进提示词给模型看，不需要精确到字节） */
    public static String humanSize(long bytes) {
        if (bytes < 1024) {
            return bytes + " B";
        }
        if (bytes < 1024 * 1024) {
            return String.format("%.1f KB", bytes / 1024.0);
        }
        return String.format("%.1f MB", bytes / (1024.0 * 1024.0));
    }

    // ==================== 数据载体 ====================

    /**
     * 单个附件。
     *
     * @param category   类别目录名（scripts / references / assets）
     * @param relativePath 相对技能目录的路径（含类别前缀，如 {@code scripts/rotate.py}）
     * @param sizeBytes  文件大小
     * @param oversized  是否超过逐个列举的大小上限（此时不保证能用工具直接读）
     */
    public record Asset(String category, String relativePath, long sizeBytes, boolean oversized) {
    }

    /**
     * 扫描结果。
     *
     * @param dir       技能目录绝对路径（要写进提示词，让模型知道该往哪儿找）
     * @param assets    附件清单（按类别 + 路径排序）
     * @param truncated 是否因为文件过多被截断
     */
    public record AssetListing(Path dir, List<Asset> assets, boolean truncated) {

        /** 是否有任何附件 */
        public boolean isEmpty() {
            return assets.isEmpty();
        }
    }

    // ==================== 内部实现 ====================

    private boolean isHidden(Path path) {
        Path name = path.getFileName();
        return name != null && name.toString().startsWith(".");
    }

    private String toRelative(Path root, Path file) {
        try {
            return root.relativize(file).toString().replace('\\', '/');
        } catch (RuntimeException e) {
            return file.getFileName() == null ? "?" : file.getFileName().toString();
        }
    }
}
