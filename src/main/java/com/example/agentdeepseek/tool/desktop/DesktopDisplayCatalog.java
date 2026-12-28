package com.example.agentdeepseek.tool.desktop;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.awt.AWTError;
import java.awt.HeadlessException;
import java.awt.Rectangle;
import java.awt.Toolkit;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 显示器几何数据源（物理像素）：显示器矩形列表 + 全虚拟屏并集。
 *
 * <p><b>为什么需要它</b>：坐标协议是物理像素，窗口清单 / 截图 / UIA 三个脚本都自己调
 * {@code SetProcessDpiAwareness(2)}，而 Java 侧此前用 AWT（{@code GraphicsEnvironment} /
 * {@code GraphicsDevice}）取屏幕矩形——那套 API 与脚本侧不一定同口径（高 DPI 下更明显），
 * 且是几何数据对 Java 桌面会话的最后一道硬依赖。本类把几何改由 {@code win-display.ps1} 提供，
 * 与窗口矩形、UIA 元素矩形落在同一个坐标空间。</p>
 *
 * <p><b>执行入口</b>：复用现有 {@link UiaScriptRunner}（本包内的包私有类）的
 * {@code execute(op, resourcePath, tempPrefix, params, timeoutMs)}——{@code resourcePath} 本就是通用入参
 * （{@code DesktopWindowEnumerator} 已用同一入口跑 {@code win-list.ps1}）。
 * 因此本类<b>必须留在 {@code com.example.agentdeepseek.tool.desktop} 包内</b>（不得挪包、不得新建第二套脚本执行器）。</p>
 *
 * <p><b>降级链（三级，{@link #virtualScreen()} 永不为 null）</b>：</p>
 * <ol>
 *   <li>非 Windows / 脚本失败 / JSON 解析不出显示器 → 跳过脚本；</li>
 *   <li>{@code Toolkit.getToolkit().getScreenSize()}（<b>只覆盖主屏</b>：非 Windows 多屏是能力降级，
 *       本次不展开）；<b>整段 try/catch（HeadlessException / AWTError）</b>——无头 CI / 容器里
 *       {@code Toolkit} 取屏幕尺寸会抛错，不包会把一次截图直接打挂；</li>
 *   <li>上一步也失败 → {@code 1920×1080}（与既有兜底一致）。</li>
 * </ol>
 *
 * <p><b>缓存 60s</b>：PowerShell 起进程 + {@code Add-Type} 编译 C# 约 300~500ms，而 capture 是高频路径；
 * 显示器布局变化是极低频事件（改分辨率 / 插拔屏），60s 内的过期数据不会造成错误点击——
 * 窗口级动作另有窗口基准校验（{@link DesktopWindowBaseline}）兜底。
 * 另：{@code UiaScriptRunner.execute} 内部有 {@code ReentrantLock} 串行化，缓存也让一次 capture 里
 * 多个调用点只跑一次脚本。</p>
 */
@Slf4j
@Component
public class DesktopDisplayCatalog {

    /** 显示器几何脚本资源路径 */
    private static final String SCRIPT_RESOURCE = "/tool/desktop/win-display.ps1";

    /** 脚本执行超时（毫秒；与 win-list / win-capture 同量级） */
    private static final long TIMEOUT_MS = 6000L;

    /** 进程内缓存时长（毫秒）：一次 capture 内多处取用只跑一次脚本 */
    private static final long CACHE_TTL_MS = 60_000L;

    /** 最后兜底（与既有的 1920×1080 兜底一致） */
    private static final Rectangle FALLBACK = new Rectangle(0, 0, 1920, 1080);

    private final ObjectMapper objectMapper;

    private final UiaScriptRunner scriptRunner;

    private volatile long cachedAt = 0L;
    private volatile List<Rectangle> cachedMonitors = List.of();
    private volatile Rectangle cachedVirtual = FALLBACK;

    public DesktopDisplayCatalog(ObjectMapper objectMapper, UiaScriptRunner scriptRunner) {
        this.objectMapper = objectMapper;
        this.scriptRunner = scriptRunner;
    }

    /**
     * 全虚拟屏并集矩形（所有显示器并集）。
     *
     * @return 永不为 null，宽高恒 &gt; 0（三级降级兜底）
     */
    public Rectangle virtualScreen() {
        ensureFresh();
        return cachedVirtual;
    }

    /**
     * 各显示器矩形列表（物理像素，顺序 = 系统枚举顺序）。
     *
     * @return 可能为空列表（只有脚本与 AWT 都失败且无虚拟屏信息时）；调用方据此报「未检测到显示器」
     */
    public List<Rectangle> monitors() {
        ensureFresh();
        return cachedMonitors;
    }

    /** 清空缓存（诊断 / 单测用） */
    public void invalidate() {
        cachedAt = 0L;
    }

    // ==================== 取数 ====================

    private void ensureFresh() {
        long now = System.currentTimeMillis();
        if (cachedAt > 0L && now - cachedAt <= CACHE_TTL_MS) {
            return;
        }
        synchronized (this) {
            now = System.currentTimeMillis();
            if (cachedAt > 0L && now - cachedAt <= CACHE_TTL_MS) {
                return;
            }
            List<Rectangle> monitors = parseMonitors(runDisplayScript());
            if (monitors.isEmpty()) {
                Rectangle primary = awtPrimaryScreen();
                monitors = List.of(primary);
                log.warn("显示器几何不可用（脚本失败 / 非 Windows / AWT 不可用），退到主屏兜底: {}", primary);
            }
            cachedMonitors = List.copyOf(monitors);
            cachedVirtual = unionOf(monitors);
            cachedAt = System.currentTimeMillis();
        }
    }

    /**
     * 跑一次显示器几何脚本，返回输出 JSON 文本。
     *
     * <p>非 Windows / 脚本失败 / 结果文件缺失一律返回空串（调用方走 AWT → 1920×1080 兜底），
     * 不抛异常。包可见：单测直接覆盖本方法喂假 JSON，避免为了测试引入第二套脚本执行器。</p>
     */
    String runDisplayScript() {
        if (scriptRunner == null || objectMapper == null) {
            return "";
        }
        if (!DesktopPlatforms.isWindows()) {
            return "";   // 非 Windows：没有 PowerShell，直接走 AWT 兜底
        }
        Path outFile = null;
        try {
            outFile = Files.createTempFile("codecraft-win-display-", ".json");
            Map<String, String> params = new LinkedHashMap<>();
            params.put("OutFile", outFile.toString());
            UiaScriptRunner.Result result = scriptRunner.execute(
                    "windisplay", SCRIPT_RESOURCE, "codecraft-win-display-", params, TIMEOUT_MS);
            if (!result.ok()) {
                log.warn("显示器几何脚本执行失败（退 AWT 主屏兜底）: {}", result.error());
                return "";
            }
            if (!Files.isRegularFile(outFile) || Files.size(outFile) == 0) {
                log.warn("显示器几何脚本未产出结果文件（退 AWT 主屏兜底）");
                return "";
            }
            return Files.readString(outFile, StandardCharsets.UTF_8);
        } catch (Exception e) {
            log.warn("显示器几何脚本异常（退 AWT 主屏兜底）: {}", e.getMessage());
            return "";
        } finally {
            if (outFile != null) {
                try {
                    Files.deleteIfExists(outFile);
                } catch (IOException ignored) {
                    // 临时文件清理失败不影响主链
                }
            }
        }
    }

    /** 解析脚本 JSON；`monitors` 为空时退用 `virtual`（有些环境只报虚拟屏），再不行返回空列表 */
    private List<Rectangle> parseMonitors(String json) {
        if (json == null || json.isBlank()) {
            return List.of();
        }
        try {
            JsonNode root = objectMapper.readTree(json);
            List<Rectangle> monitors = new ArrayList<>();
            JsonNode monitorsNode = root.path("monitors");
            if (monitorsNode.isArray()) {
                for (JsonNode node : monitorsNode) {
                    int w = node.path("w").asInt(0);
                    int h = node.path("h").asInt(0);
                    if (w <= 0 || h <= 0) {
                        continue;
                    }
                    monitors.add(new Rectangle(node.path("x").asInt(0), node.path("y").asInt(0), w, h));
                }
            }
            if (!monitors.isEmpty()) {
                return monitors;
            }
            JsonNode virtualNode = root.path("virtual");
            int vw = virtualNode.path("w").asInt(0);
            int vh = virtualNode.path("h").asInt(0);
            if (vw > 0 && vh > 0) {
                return List.of(new Rectangle(virtualNode.path("x").asInt(0), virtualNode.path("y").asInt(0),
                        vw, vh));
            }
            return List.of();
        } catch (Exception e) {
            log.warn("显示器几何 JSON 解析失败（退 AWT 主屏兜底）: {}", e.getMessage());
            return List.of();
        }
    }

    /**
     * AWT 主屏兜底（<b>只覆盖主屏</b>；多屏非 Windows 平台是能力降级）。
     *
     * <p>注意：这里用的是 {@code java.awt.Toolkit}，<b>不是</b> {@code GraphicsEnvironment} /
     * {@code GraphicsDevice}——不违反「desktop 相关代码不再用 GraphicsEnvironment 取屏幕矩形」这条验收。包可见：单测可覆盖。</p>
     */
    Rectangle awtPrimaryScreen() {
        try {
            java.awt.Dimension size = Toolkit.getDefaultToolkit().getScreenSize();
            if (size != null && size.width > 0 && size.height > 0) {
                return new Rectangle(0, 0, size.width, size.height);
            }
        } catch (HeadlessException | AWTError e) {
            log.debug("AWT 主屏尺寸不可用（无头环境？）: {}", e.getMessage());
        } catch (Exception e) {
            log.debug("AWT 主屏尺寸异常: {}", e.getMessage());
        }
        return FALLBACK;
    }

    private static Rectangle unionOf(List<Rectangle> monitors) {
        Rectangle union = null;
        for (Rectangle monitor : monitors) {
            if (monitor == null || monitor.width <= 0 || monitor.height <= 0) {
                continue;
            }
            union = (union == null) ? monitor : union.union(monitor);
        }
        if (union == null || union.width <= 0 || union.height <= 0) {
            return FALLBACK;
        }
        return union;
    }
}
