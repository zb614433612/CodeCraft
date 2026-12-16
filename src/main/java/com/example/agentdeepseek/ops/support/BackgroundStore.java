package com.example.agentdeepseek.ops.support;

import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Set;
import java.util.UUID;

/**
 * 应用外观媒体本地存储（背景图 / 背景视频）
 * <p>
 * 目录：{@code data/backgrounds/}（可配置 {@code background.store.dir}）；存储文件名 {@code <uuid>.<ext>}；
 * 返回给前端的 URL 形如 {@code /api/appearance/file/<uuid>.<ext>}，由 {@code AppearanceController} 直接流式返回。
 * </p>
 * <p>
 * 设计说明：背景媒体与头像同构，均为本地文件（不上传云端 Files API）；后端只负责媒体文件本身，
 * 不透明度/模糊/开关等设置项由前端 settingsStore 持久化，不入库。
 * 图片（含动图 gif/webp）与视频（mp4/webm）共用同一套存储与读取接口，前端按 URL 后缀分流渲染。
 * </p>
 */
@Slf4j
@Component
public class BackgroundStore {

    /** 背景媒体 URL 前缀（前端据此前缀判定是否为上传媒体，并用于样式铺图 / video src） */
    public static final String URL_PREFIX = "/api/appearance/file/";

    /** 单文件大小上限：图片 10MB */
    private static final long MAX_IMAGE_SIZE = 10 * 1024 * 1024L;

    /**
     * 单文件大小上限：视频 500MB。
     * <p>与 spring.servlet.multipart.max-file-size（全局 500MB）对齐 —— 再大也进不了 Controller，
     * 这里用同额是为了把「太大」的错误在业务层讲清楚，而不是丢一个框架级上传异常。</p>
     */
    private static final long MAX_VIDEO_SIZE = 500 * 1024 * 1024L;

    /** 允许的图片扩展名 */
    private static final Set<String> ALLOWED_IMAGE_EXT = Set.of(".png", ".jpg", ".jpeg", ".gif", ".webp", ".bmp");

    /** 允许的视频扩展名（mp4(H.264) 与 webm(VP9) 在 Chromium/Electron 均原生可播） */
    private static final Set<String> ALLOWED_VIDEO_EXT = Set.of(".mp4", ".webm");

    private final Path storeDir;

    public BackgroundStore(@Value("${background.store.dir:data/backgrounds}") String dirPath) {
        String resolved = (dirPath == null || dirPath.isBlank()) ? "data/backgrounds" : dirPath;
        this.storeDir = Path.of(resolved).toAbsolutePath().normalize();
        try {
            Files.createDirectories(this.storeDir);
            log.info("背景图本地存储目录: {}", this.storeDir);
        } catch (IOException e) {
            throw new RuntimeException("无法创建背景图存储目录: " + resolved, e);
        }
    }

    /**
     * 保存上传的背景媒体文件（图片或视频），返回可访问的相对 URL。
     *
     * @param file 上传文件（multipart）
     * @return URL，形如 {@code /api/appearance/file/<uuid>.<ext>}
     */
    public String save(MultipartFile file) {
        if (file == null || file.isEmpty()) {
            throw new IllegalArgumentException("背景文件为空");
        }

        // 先定扩展名（类型白名单也在这里校验），再按「图片 / 视频」分别比对体积上限
        String ext = resolveExtension(file);
        boolean video = ALLOWED_VIDEO_EXT.contains(ext);
        long maxSize = video ? MAX_VIDEO_SIZE : MAX_IMAGE_SIZE;
        if (file.getSize() > maxSize) {
            throw new IllegalArgumentException(video ? "背景视频不能超过 500MB" : "背景图片不能超过 10MB");
        }

        String storedName = UUID.randomUUID().toString().replace("-", "") + ext;
        Path target = storeDir.resolve(storedName);
        try (InputStream in = file.getInputStream()) {
            Files.copy(in, target, StandardCopyOption.REPLACE_EXISTING);
        } catch (IOException e) {
            throw new IllegalStateException("保存背景文件失败: " + e.getMessage(), e);
        }
        log.info("背景文件已保存: {} ({} bytes, video={})", storedName, file.getSize(), video);
        return URL_PREFIX + storedName;
    }

    /**
     * 按存储文件名（含扩展名）判定是否为视频背景。
     * <p>读取接口据此选择 Content-Type，前端据此选择 video 元素还是样式铺图。</p>
     */
    public static boolean isVideoName(String name) {
        if (name == null) {
            return false;
        }
        String lower = name.toLowerCase();
        return lower.endsWith(".mp4") || lower.endsWith(".webm");
    }

    /**
     * 解析存储文件名的完整路径（含目录逃逸防护）。
     */
    public Path resolve(String storedName) {
        if (storedName == null || storedName.isBlank()) {
            return null;
        }
        Path path = storeDir.resolve(storedName).normalize();
        if (!path.startsWith(storeDir)) {
            log.warn("非法的背景图文件名（目录逃逸）: {}", storedName);
            return null;
        }
        return path;
    }

    /**
     * 按 URL best-effort 删除本地背景媒体文件（非本前缀 URL 静默忽略）。
     */
    public void deleteByUrl(String url) {
        if (url == null || !url.startsWith(URL_PREFIX)) {
            return;
        }
        String name = url.substring(URL_PREFIX.length());
        if (name.isBlank() || name.contains("/") || name.contains("..")) {
            return;
        }
        Path path = resolve(name);
        if (path == null) {
            return;
        }
        try {
            Files.deleteIfExists(path);
            log.info("已删除背景媒体文件: {}", name);
        } catch (IOException e) {
            log.warn("删除旧背景图文件失败: {} - {}", name, e.getMessage());
        }
    }

    /** 存储目录（排查用） */
    public Path getStoreDir() {
        return storeDir;
    }

    private String resolveExtension(MultipartFile file) {
        String original = file.getOriginalFilename();
        String ext = "";
        if (original != null) {
            int dot = original.lastIndexOf('.');
            if (dot >= 0) {
                ext = original.substring(dot).toLowerCase();
            }
        }
        if (ALLOWED_IMAGE_EXT.contains(ext) || ALLOWED_VIDEO_EXT.contains(ext)) {
            return ext;
        }
        String fromType = extFromContentType(file.getContentType());
        if (fromType != null) {
            return fromType;
        }
        throw new IllegalArgumentException("不支持的文件格式，仅支持图片 png/jpg/jpeg/gif/webp/bmp 或视频 mp4/webm");
    }

    private String extFromContentType(String contentType) {
        if (contentType == null) {
            return null;
        }
        String ct = contentType.toLowerCase();
        if (ct.contains("png")) return ".png";
        if (ct.contains("jpeg") || ct.contains("jpg")) return ".jpg";
        if (ct.contains("gif")) return ".gif";
        if (ct.contains("webp")) return ".webp";
        if (ct.contains("bmp")) return ".bmp";
        // 视频：mp4 的 Content-Type 可能是 video/mp4，个别环境为 video/quicktime 或 video/x-m4v
        if (ct.contains("mp4") || ct.contains("m4v")) return ".mp4";
        if (ct.contains("webm")) return ".webm";
        return null;
    }
}
