package com.example.agentdeepseek.tool.desktop;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 逐窗口截图（PrintWindow）——截「窗口自己的画面」，不含遮挡它的窗口与光标。
 *
 * <p><b>为什么需要它</b>：{@code capture(window=N)} 目前是把窗口矩形当屏幕区域去抓屏 ——
 * 只要有别的窗口压在上面，截出来的就是别人的画面，模型会把遮挡物的内容当成目标窗口。
 * PrintWindow 让目标窗口把自己画进一张位图，<b>不受遮挡影响</b>。</p>
 *
 * <p><b>什么时候会失败</b>：硬件覆盖层 / 少数 UWP 表面用 PrintWindow 会返回成功但全黑，
 * 脚本侧做了 16×16 采样黑图检测 → 报 {@code black_frame}；窗口尺寸与结果位图不一致也拒收。
 * 失败时调用方回退到屏幕抓取，并在返回文本里明说「本次可能含遮挡物」。</p>
 *
 * <p>脚本跑在常驻 worker 进程里（{@code win-capture.ps1}），失败绝不抛异常。</p>
 */
@Slf4j
@Component
public class DesktopWindowCapture {

    /** 内嵌脚本资源路径 */
    private static final String SCRIPT_RESOURCE = "/tool/desktop/win-capture.ps1";

    /** 脚本执行超时（毫秒；PrintWindow 很快，给足余量） */
    private static final long TIMEOUT_MS = 6000L;

    private final ObjectMapper objectMapper;

    private final UiaScriptRunner scriptRunner;

    public DesktopWindowCapture(ObjectMapper objectMapper, UiaScriptRunner scriptRunner) {
        this.objectMapper = objectMapper;
        this.scriptRunner = scriptRunner;
    }

    /**
     * 结果。
     *
     * @param ok    是否成功（成功时 image 非空）
     * @param image 窗口自己的画面（物理像素，宽高 = 窗口矩形）
     * @param detail 失败原因短码（ok 为空串）
     * @param frame 本次图像对应的矩形口径：{@code "dwm"}=已裁到可见区；{@code "rect"}=整张
     *              GetWindowRect（未裁剪）。缺省/空一律 {@code "rect"}。
     *              调用方必须拿它与窗口清单的 {@link DesktopWindow#frameKind()} 比：
     *              两个进程可能一次拿到 dwm、一次回退 rect，那时候**即使宽高碰巧相等也不能用**。
     */
    public record Result(boolean ok, BufferedImage image, String detail, String frame) {

        public Result {
            detail = detail == null ? "" : detail;
            frame = (frame == null || frame.isBlank()) ? "rect" : frame;
        }

        /** 兼容构造（无矩形口径信息 → 视作 rect） */
        public Result(boolean ok, BufferedImage image, String detail) {
            this(ok, image, detail, "rect");
        }
    }

    /**
     * 抓取指定窗口的画面。
     *
     * @param window 目标窗口（取 hwnd 与矩形）
     * @return 结果（失败时 {@link Result#ok()} 为 false，绝不抛异常）
     */
    public Result capture(DesktopWindow window) {
        if (!DesktopPlatforms.isWindows()) {
            return new Result(false, null, "unsupported_platform");
        }
        if (window == null || window.hwnd() <= 0) {
            return new Result(false, null, "bad_window");
        }
        Path pngFile = null;
        Path jsonFile = null;
        try {
            pngFile = Files.createTempFile("codecraft-wincap-", ".png");
            jsonFile = Files.createTempFile("codecraft-wincap-", ".json");
            Map<String, String> params = new LinkedHashMap<>();
            params.put("Hwnd", String.valueOf(window.hwnd()));
            params.put("PngFile", pngFile.toString());
            params.put("OutFile", jsonFile.toString());
            UiaScriptRunner.Result run = scriptRunner.execute(
                    "wincap", SCRIPT_RESOURCE, "codecraft-wincap-", params, TIMEOUT_MS);
            if (!run.ok()) {
                return new Result(false, null, run.error());
            }
            if (!Files.isRegularFile(jsonFile) || Files.size(jsonFile) == 0) {
                return new Result(false, null, "no_result_file");
            }
            JsonNode root = objectMapper.readTree(Files.readAllBytes(jsonFile));
            if (!root.path("ok").asBoolean(false)) {
                return new Result(false, null, root.path("reason").asText("unknown"));
            }
            if (!Files.isRegularFile(pngFile) || Files.size(pngFile) == 0) {
                return new Result(false, null, "no_png");
            }
            BufferedImage image = ImageIO.read(pngFile.toFile());
            if (image == null) {
                return new Result(false, null, "png_unreadable");
            }
            if (image.getWidth() != window.width() || image.getHeight() != window.height()) {
                return new Result(false, null, "size_mismatch " + image.getWidth() + "x" + image.getHeight()
                        + " vs window " + window.width() + "x" + window.height());
            }
            String frame = root.path("frame").asText("rect");
            JsonNode diag = root.path("diag");
            if (!diag.isMissingNode() && !diag.isNull()) {
                // 诊断信息不参与任何判定：只为了真机核对时能看到「裁了多少、内容是否贴边」
                log.debug("逐窗口截图诊断: hwnd={}, frame={}, diag={}", window.hwnd(), frame, diag);
            }
            return new Result(true, image, "", frame);
        } catch (Exception e) {
            log.debug("逐窗口截图异常: {}", e.getMessage());
            return new Result(false, null,
                    e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage());
        } finally {
            deleteQuietly(pngFile);
            deleteQuietly(jsonFile);
        }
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
}
