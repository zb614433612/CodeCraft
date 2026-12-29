package com.example.agentdeepseek.tool.impl;

import com.example.agentdeepseek.asset.service.FileAssetService;
import com.example.agentdeepseek.util.ProjectRootContext;
import lombok.extern.slf4j.Slf4j;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Base64;
import java.util.Locale;

/**
 * 媒体生成工具的公共输入/落盘辅助（图片、视频工具共用）。
 *
 * <p>统一处理「聊天里上传的图片怎么传给生成模型」：</p>
 * <ul>
 *   <li>用户上传图片 → 文件资产（fileAssetId）→ {@link FileAssetService#resolveLocalFileForTool}
 *       读本地副本 → Base64 data URI（实测两个生成接口都接受 data URI，无需公网 URL / OSS）；</li>
 *   <li>也兼容直接传图片 URL、data URI、本地文件路径；</li>
 *   <li>生成结果统一落盘到 {@code <项目根>/.codecraft/generated-media/}，
 *       方便前端经 {@code /api/project/raw} 预览与用户在工作区找到文件。</li>
 * </ul>
 */
@Slf4j
public final class MediaInputSupport {

    /** 参考图大小上限（base64 后约 1.33 倍；过大容易触发上游 400） */
    private static final long MAX_INPUT_IMAGE_BYTES = 10L * 1024 * 1024;

    private static final String GENERATED_SUBDIR = ".codecraft/generated-media";

    private MediaInputSupport() {
    }

    /** 由文件资产 ID 读出本地副本并转 Base64 data URI（校验归属与大小） */
    public static String assetToDataUri(FileAssetService fileAssetService, Long assetId, Long userId) {
        if (assetId == null) {
            throw new IllegalArgumentException("file_asset_id 不能为空");
        }
        if (userId == null) {
            throw new IllegalArgumentException("当前缺少用户身份，无法读取文件资产");
        }
        Path path = fileAssetService.resolveLocalFileForTool(assetId, userId);
        if (path == null || !Files.exists(path)) {
            throw new IllegalArgumentException("文件资产本地副本不存在（file_asset_id=" + assetId + "）");
        }
        return pathToDataUri(path);
    }

    /**
     * 解析图片来源：支持 data URI、http(s) URL、本地文件路径（相对路径按项目根解析）。
     * 本地文件统一转 Base64 data URI。
     */
    public static String resolveImageInput(String raw) {
        String value = raw == null ? "" : raw.trim();
        if (value.isEmpty()) {
            throw new IllegalArgumentException("图片输入为空");
        }
        String lower = value.toLowerCase(Locale.ROOT);
        if (lower.startsWith("data:image/")) {
            return value;
        }
        if (lower.startsWith("http://") || lower.startsWith("https://")) {
            return value;
        }
        Path path = Path.of(value);
        if (!path.isAbsolute()) {
            path = Path.of(ProjectRootContext.get()).resolve(value).normalize();
        }
        if (!Files.exists(path)) {
            throw new IllegalArgumentException("图片文件不存在: " + value);
        }
        return pathToDataUri(path);
    }

    /** 本地图片文件 → Base64 data URI（含大小与格式校验） */
    public static String pathToDataUri(Path path) {
        try {
            long size = Files.size(path);
            if (size > MAX_INPUT_IMAGE_BYTES) {
                throw new IllegalArgumentException("参考图过大（" + (size / 1024 / 1024) + "MB，上限 10MB）");
            }
            byte[] bytes = Files.readAllBytes(path);
            return toDataUri(bytes);
        } catch (IllegalArgumentException e) {
            throw e;
        } catch (Exception e) {
            throw new IllegalArgumentException("读取图片失败: " + e.getMessage(), e);
        }
    }

    /** 生成结果目录：<项目根>/.codecraft/generated-media（自动创建） */
    public static Path generatedDir() {
        Path root = Path.of(ProjectRootContext.get()).toAbsolutePath().normalize();
        Path dir = root.resolve(".codecraft").resolve("generated-media");
        try {
            Files.createDirectories(dir);
        } catch (Exception e) {
            throw new IllegalStateException("创建生成结果目录失败: " + e.getMessage(), e);
        }
        return dir;
    }

    /** 展示用相对路径（相对项目根，统一用 /）；不在根内时退回绝对路径 */
    public static String displayPath(Path file) {
        try {
            Path root = Path.of(ProjectRootContext.get()).toAbsolutePath().normalize();
            Path abs = file.toAbsolutePath().normalize();
            if (abs.startsWith(root)) {
                return root.relativize(abs).toString().replace('\\', '/');
            }
            return abs.toString().replace('\\', '/');
        } catch (Exception e) {
            return file.toString().replace('\\', '/');
        }
    }

    /** 图片字节 → Base64 data URI（魔数识别 JPEG/PNG/GIF/WebP） */
    public static String toDataUri(byte[] bytes) {
        String mime = detectImageMime(bytes);
        if (mime == null) {
            throw new IllegalArgumentException("不支持的图片格式（仅支持 JPEG/PNG/GIF/WebP）");
        }
        return "data:" + mime + ";base64," + Base64.getEncoder().encodeToString(bytes);
    }

    /** 魔数识别图片 MIME；识别不了返回 null */
    public static String detectImageMime(byte[] b) {
        if (b == null || b.length < 12) {
            return null;
        }
        if ((b[0] & 0xFF) == 0x89 && b[1] == 0x50 && b[2] == 0x4E && b[3] == 0x47) return "image/png";
        if ((b[0] & 0xFF) == 0xFF && (b[1] & 0xFF) == 0xD8) return "image/jpeg";
        if (b[0] == 'G' && b[1] == 'I' && b[2] == 'F') return "image/gif";
        if (b[0] == 'R' && b[1] == 'I' && b[2] == 'F' && b[3] == 'F'
                && b[8] == 'W' && b[9] == 'E' && b[10] == 'B' && b[11] == 'P') return "image/webp";
        return null;
    }

    /** 按 MIME 推断图片文件扩展名 */
    public static String imageExtension(String mime) {
        if ("image/jpeg".equals(mime)) return ".jpg";
        if ("image/gif".equals(mime)) return ".gif";
        if ("image/webp".equals(mime)) return ".webp";
        return ".png";
    }

    /** 新增/覆盖写入参数用：生成一个短随机后缀 */
    public static String shortId() {
        return Long.toHexString(System.nanoTime() & 0xFFFFFFL);
    }

    /** 时间戳（yyyyMMdd-HHmmss） */
    public static String timestamp() {
        return java.time.LocalDateTime.now()
                .format(java.time.format.DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss"));
    }
}
