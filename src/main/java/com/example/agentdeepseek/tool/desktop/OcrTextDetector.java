package com.example.agentdeepseek.tool.desktop;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import javax.imageio.ImageIO;
import java.awt.Rectangle;
import java.awt.image.BufferedImage;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.TimeUnit;

/**
 * 看图识字兜底检测器（Windows 自带 OCR：Windows.Media.Ocr，零第三方依赖）。
 *
 * <p>何时使用：当 UIAutomation 认不出任何控件时（自绘界面 / 游戏 / 以管理员权限运行的程序），
 * 控件树是空的，但界面上的<b>文字</b>还在。此时用系统 OCR 把像素变成"文字 + 包围盒"，
 * 给模型一批可点的文字锚点，比纯目测网格刻度准得多。</p>
 *
 * <p>实现：{@link BufferedImage} 存临时 PNG → 内嵌脚本 {@value #SCRIPT_RESOURCE} 经
 * {@link ProcessBuilder} 调用（不经 shell）→ 解析 JSON → 图片像素坐标换算成<b>物理屏幕坐标</b>
 * （与 {@link DetectedElement} 坐标契约一致）。</p>
 *
 * <p>降级铁律：非 Windows / 无 OCR 语言包 / 脚本超时 / 解析失败 → 空结果 + 原因，
 * 绝不抛异常、绝不阻断截图主链。</p>
 */
@Slf4j
@Component
public class OcrTextDetector {

    /** 内嵌 OCR 脚本资源路径 */
    private static final String SCRIPT_RESOURCE = "/scripts/ocr-screen.ps1";

    /** 脚本执行超时（毫秒；实测 1920x1080 约 1s，8s 余量上限） */
    private static final long TIMEOUT_MS = 8000;

    /** 单次最多返回的文字行数（防清单被文字淹没） */
    private static final int MAX_LINES = 60;

    /** 文字行最小尺寸（物理像素；太小的是噪点/标点残片） */
    private static final int MIN_TEXT_HEIGHT = 8;

    private final ObjectMapper objectMapper;

    /** 已释放脚本的缓存路径（首次调用释放；JVM 生命周期内复用） */
    private volatile Path cachedScriptPath;

    public OcrTextDetector(ObjectMapper objectMapper) {
        this.objectMapper = objectMapper;
    }

    /**
     * OCR 检测结果。
     *
     * @param elements 识别出的文字行（{@code type="OcrText"}，坐标为物理屏幕像素；可能为空）
     * @param language 识别语言标签（如 zh-Hans-CN；失败时为空）
     * @param detail   失败原因（成功时为空字符串）
     */
    public record OcrDetection(List<DetectedElement> elements, String language, String detail) {

        public OcrDetection {
            elements = elements == null ? List.of() : List.copyOf(elements);
            language = language == null ? "" : language;
            detail = detail == null ? "" : detail;
        }

        public boolean hasElements() {
            return !elements.isEmpty();
        }

        public static OcrDetection empty(String detail) {
            return new OcrDetection(List.of(), "", detail);
        }
    }

    /**
     * 对截图做文字识别。
     *
     * @param image  截图（应为<b>原始物理分辨率</b>的图，缩放会降低识别率）
     * @param region 该截图对应的物理屏幕区域（坐标换算基准；可为 null 表示与图 1:1）
     * @return 识别结果（不可为 null）
     */
    public OcrDetection detect(BufferedImage image, Rectangle region) {
        if (!isWindows()) {
            return OcrDetection.empty("当前系统不是 Windows");
        }
        if (image == null || image.getWidth() <= 0 || image.getHeight() <= 0) {
            return OcrDetection.empty("截图为空");
        }
        Path imageFile = null;
        Path outFile = null;
        try {
            Path script = ensureScriptFile();
            imageFile = Files.createTempFile("codecraft-ocr-img-", ".png");
            outFile = Files.createTempFile("codecraft-ocr-out-", ".json");
            ImageIO.write(image, "png", imageFile.toFile());

            List<String> command = List.of(
                    "powershell", "-NoProfile", "-ExecutionPolicy", "Bypass",
                    "-File", script.toString(),
                    "-ImagePath", imageFile.toString(),
                    "-OutFile", outFile.toString(),
                    "-MaxLines", String.valueOf(MAX_LINES));
            ProcessBuilder pb = new ProcessBuilder(command);
            pb.redirectOutput(ProcessBuilder.Redirect.DISCARD);
            pb.redirectError(ProcessBuilder.Redirect.DISCARD);
            Process process = pb.start();
            boolean finished;
            try {
                finished = process.waitFor(TIMEOUT_MS, TimeUnit.MILLISECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                process.destroyForcibly();
                return OcrDetection.empty("OCR 被中断");
            }
            if (!finished) {
                process.destroyForcibly();
                return OcrDetection.empty("OCR 超时（" + TIMEOUT_MS + "ms）");
            }
            if (process.exitValue() != 0) {
                return OcrDetection.empty("OCR 脚本退出码=" + process.exitValue());
            }
            if (!Files.isRegularFile(outFile) || Files.size(outFile) == 0) {
                return OcrDetection.empty("OCR 未产出结果文件");
            }
            JsonNode root = objectMapper.readTree(Files.readAllBytes(outFile));
            if (!root.path("ok").asBoolean(false)) {
                String reason = root.path("reason").asText("");
                String message = root.path("message").asText("");
                log.debug("OCR 识别失败: reason={}, message={}", reason, message);
                return OcrDetection.empty(message.isEmpty() ? reason : message);
            }
            String language = root.path("lang").asText("");
            List<DetectedElement> elements = convert(root.path("lines"), image, region);
            log.debug("OCR 识别完成: lang={}, lines={}, image={}x{}",
                    language, elements.size(), image.getWidth(), image.getHeight());
            return new OcrDetection(elements, language, "");
        } catch (Exception e) {
            log.debug("OCR 检测异常: {}", e.getMessage());
            return OcrDetection.empty(e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage());
        } finally {
            deleteQuietly(imageFile);
            deleteQuietly(outFile);
        }
    }

    /**
     * 把 OCR 的图片像素坐标换算成物理屏幕坐标（纯函数，供单测）。
     *
     * <p>换算：{@code screenX = region.x + imgX × (region.width / imageWidth)}。正常情况下截图就是
     * region 的 1:1 拷贝（缩放比为 1），保留比例换算是为了兼容"图片被二次缩放"的极端场景。</p>
     *
     * @param lines  脚本输出的 {@code lines} 数组
     * @param image  原图（用于取图片尺寸）
     * @param region 截图对应的物理区域（null 时按 1:1 处理，即 region = 图片尺寸、原点 0,0）
     * @return 元素列表（坐标为物理像素；尺寸非正或文字为空的行跳过；上限 {@link #MAX_LINES}）
     */
    static List<DetectedElement> convert(JsonNode lines, BufferedImage image, Rectangle region) {
        if (lines == null || !lines.isArray() || image == null) {
            return List.of();
        }
        int imageWidth = Math.max(1, image.getWidth());
        int imageHeight = Math.max(1, image.getHeight());
        int originX = region == null ? 0 : region.x;
        int originY = region == null ? 0 : region.y;
        int regionWidth = region == null ? imageWidth : Math.max(1, region.width);
        int regionHeight = region == null ? imageHeight : Math.max(1, region.height);
        double scaleX = (double) regionWidth / imageWidth;
        double scaleY = (double) regionHeight / imageHeight;

        List<DetectedElement> result = new ArrayList<>();
        for (JsonNode node : lines) {
            if (result.size() >= MAX_LINES) {
                break;
            }
            String text = node.path("text").asText("").trim();
            int x = node.path("x").asInt(0);
            int y = node.path("y").asInt(0);
            int w = node.path("w").asInt(0);
            int h = node.path("h").asInt(0);
            if (text.isEmpty() || w <= 0 || h <= 0) {
                continue;
            }
            int screenX = originX + (int) Math.round(x * scaleX);
            int screenY = originY + (int) Math.round(y * scaleY);
            int screenW = (int) Math.round(w * scaleX);
            int screenH = (int) Math.round(h * scaleY);
            if (screenH < MIN_TEXT_HEIGHT || screenW <= 0) {
                continue;
            }
            // 名称过长的行截断（防止清单被大段文字撑爆）
            String label = text.length() > 40 ? text.substring(0, 40) + "…" : text;
            result.add(new DetectedElement(label, "OcrText", screenX, screenY, screenW, screenH));
        }
        return result;
    }

    private static void deleteQuietly(Path path) {
        if (path == null) {
            return;
        }
        try {
            Files.deleteIfExists(path);
        } catch (Exception ignored) {
            // 临时文件清理失败不影响主链
        }
    }

    /**
     * 确保脚本已释放到临时文件（首次调用释放；缓存路径，后续复用）。
     */
    private Path ensureScriptFile() throws Exception {
        Path cached = cachedScriptPath;
        if (cached != null && Files.isRegularFile(cached)) {
            return cached;
        }
        synchronized (this) {
            if (cachedScriptPath != null && Files.isRegularFile(cachedScriptPath)) {
                return cachedScriptPath;
            }
            try (InputStream in = OcrTextDetector.class.getResourceAsStream(SCRIPT_RESOURCE)) {
                if (in == null) {
                    throw new IllegalStateException("内嵌脚本资源缺失: " + SCRIPT_RESOURCE);
                }
                Path script = Files.createTempFile("codecraft-ocr-", ".ps1");
                Files.write(script, in.readAllBytes());
                script.toFile().deleteOnExit();
                cachedScriptPath = script;
                log.debug("OCR 脚本已释放: {}", script);
                return script;
            }
        }
    }

    /** 当前系统是否为 Windows */
    private static boolean isWindows() {
        return System.getProperty("os.name", "").toLowerCase(Locale.ROOT).contains("win");
    }
}
