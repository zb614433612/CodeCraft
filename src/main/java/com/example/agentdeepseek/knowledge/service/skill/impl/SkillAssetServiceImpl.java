package com.example.agentdeepseek.knowledge.service.skill.impl;

import com.example.agentdeepseek.knowledge.service.skill.SkillAssetService;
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
 * 技能附件仓库实现。
 *
 * <p>背景：技能本身只存数据库（名称 / 描述 / 执行步骤），这是 Agent Skills 渐进式披露的前两层：
 * L1 技能目录常驻上下文、L2 执行步骤在加载时读入。真正的技能往往还带资源
 * （一段反复重写的脚本、一份长 API 文档、一个输出模板）——这些塞进正文会白白吃 token，
 * 放到磁盘上则可以直接<b>执行</b>而不<b>阅读</b>。这就是 scripts / references / assets 三层的意义。</p>
 *
 * <p>约束与安全边界见 {@link SkillAssetService} 接口注释；本类只实现文件系统操作。</p>
 */
@Slf4j
@Service
public class SkillAssetServiceImpl implements SkillAssetService {

    /** 用户数据区下的技能目录名 */
    private static final String SKILLS_DIR = "skills";

    /** 单个文件列出上限（字节）：超过的不逐个列举，只给一条汇总提示 */
    private static final long MAX_LISTED_FILE_BYTES = 2L * 1024 * 1024;

    @Override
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

    @Override
    public Path skillDir(long skillId) {
        return skillsRoot().resolve(String.valueOf(skillId)).normalize();
    }

    @Override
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

    @Override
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

    @Override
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

    @Override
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

    /** 隐藏文件（以 . 开头）不列出，避免 .DS_Store 之类噪声 */
    private boolean isHidden(Path path) {
        Path name = path.getFileName();
        return name != null && name.toString().startsWith(".");
    }

    /** 统一成 '/' 分隔的相对路径（写进提示词，跨平台一致） */
    private String toRelative(Path root, Path file) {
        try {
            return root.relativize(file).toString().replace('\\', '/');
        } catch (RuntimeException e) {
            return file.getFileName() == null ? "?" : file.getFileName().toString();
        }
    }
}