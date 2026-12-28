package com.example.agentdeepseek.tool.desktop;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 桌面顶层窗口枚举（窗口级抽象的数据源）。
 *
 * <p>实现：内嵌脚本 {@value #SCRIPT_RESOURCE} 经 {@link UiaScriptRunner} 的常驻 PowerShell
 * 进程执行，输出 UTF-8 JSON 文件（stdout 编码不可靠），再由 Jackson 解析成
 * {@link DesktopWindow} 列表。非 Windows / 脚本失败时返回空结果（调用方给出人话提示），
 * <b>绝不抛异常打断主链</b>。</p>
 *
 * <p>过滤规则（由脚本侧执行，避免把几百个消息窗口/工具浮窗塞给模型）：可见 + 有标题 +
 * 非 WS_EX_TOOLWINDOW + 非 DWM 隐藏（UWP 保留的隐形窗）；结果按「前台窗口优先，其余保持
 * z-order」排序，上限 {@link #MAX_WINDOWS} 个。</p>
 */
@Slf4j
@Component
public class DesktopWindowEnumerator {

    /** 窗口枚举脚本资源路径 */
    private static final String SCRIPT_RESOURCE = "/tool/desktop/win-list.ps1";

    /** 脚本执行超时（毫秒；实测约 0.3~0.6 秒，含进程预热） */
    private static final long TIMEOUT_MS = 6000;

    /** 单次返回窗口上限（与脚本侧一致；超出截断） */
    public static final int MAX_WINDOWS = 40;

    private final ObjectMapper objectMapper;
    private final UiaScriptRunner scriptRunner;

    public DesktopWindowEnumerator(ObjectMapper objectMapper, UiaScriptRunner scriptRunner) {
        this.objectMapper = objectMapper;
        this.scriptRunner = scriptRunner;
    }

    /**
     * 枚举结果（一次性返回窗口清单与统计，供文案使用）。
     *
     * @param windows 窗口列表（按前台优先 + z-order 排序；可能为空）
     * @param total   枚举到的顶层窗口总数（未过滤前，展示用）
     * @param capped  是否因上限截断
     * @param error   失败原因（成功为空串）
     */
    public record WindowList(List<DesktopWindow> windows, int total, boolean capped, String error) {

        public WindowList {
            windows = windows == null ? List.of() : List.copyOf(windows);
            error = error == null ? "" : error;
        }

        public boolean ok() {
            return error.isEmpty();
        }

        /** 按 1-based 序号取窗口（对外编号用，与文案里的 #N 一致） */
        public DesktopWindow byNumber(int number) {
            if (number < 1 || number > windows.size()) {
                return null;
            }
            return windows.get(number - 1);
        }

        /** 按 hwnd 找（窗口基准失效校验用） */
        public DesktopWindow byHwnd(long hwnd) {
            if (hwnd <= 0) {
                return null;
            }
            for (DesktopWindow window : windows) {
                if (window.hwnd() == hwnd) {
                    return window;
                }
            }
            return null;
        }
    }

    /**
     * 枚举当前所有可操作窗口（非 Windows 返回带原因的失败结果）。
     */
    public WindowList list() {
        if (!DesktopPlatforms.isWindows()) {
            return new WindowList(List.of(), 0, false, "当前系统不是 Windows（窗口枚举仅在 Windows 生效）");
        }
        Path outFile = null;
        try {
            outFile = Files.createTempFile("codecraft-win-list-", ".json");
            Map<String, String> params = new LinkedHashMap<>();
            params.put("OutFile", outFile.toString());
            params.put("MaxWindows", String.valueOf(MAX_WINDOWS));
            UiaScriptRunner.Result result = scriptRunner.execute(
                    "winlist", SCRIPT_RESOURCE, "codecraft-win-list-", params, TIMEOUT_MS);
            if (!result.ok()) {
                log.debug("窗口枚举脚本执行失败: {}", result.error());
                return new WindowList(List.of(), 0, false, result.error());
            }
            if (!Files.isRegularFile(outFile) || Files.size(outFile) == 0) {
                return new WindowList(List.of(), 0, false, "窗口枚举脚本未产出结果文件");
            }
            JsonNode root = objectMapper.readTree(Files.readAllBytes(outFile));
            return parse(root);
        } catch (Exception e) {
            log.debug("窗口枚举异常: {}", e.getMessage());
            return new WindowList(List.of(), 0, false,
                    e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage());
        } finally {
            if (outFile != null) {
                try {
                    Files.deleteIfExists(outFile);
                } catch (Exception ignored) {
                    // 临时文件清理失败不影响主链
                }
            }
        }
    }

    /**
     * 解析脚本输出的 JSON（★ 纯函数，供单测）。
     *
     * <p>容忍脏数据：非对象根节点 → 空结果；单个窗口缺字段取默认值；
     * 尺寸非正（最小化窗口常见）仍保留（模型需要知道它存在，只是不能截图）。</p>
     */
    static WindowList parse(JsonNode root) {
        if (root == null || !root.isObject()) {
            return new WindowList(List.of(), 0, false, "窗口枚举输出格式非法");
        }
        JsonNode windowsNode = root.path("windows");
        if (!windowsNode.isArray()) {
            return new WindowList(List.of(), root.path("total").asInt(0), false, "");
        }
        List<DesktopWindow> windows = new ArrayList<>();
        for (JsonNode node : windowsNode) {
            if (windows.size() >= MAX_WINDOWS) {
                break;
            }
            long hwnd = node.path("hwnd").asLong(0L);
            String title = node.path("title").asText("");
            if (hwnd <= 0 && title.isBlank()) {
                continue;
            }
            windows.add(new DesktopWindow(
                    hwnd,
                    title,
                    node.path("cls").asText(""),
                    node.path("pid").asInt(0),
                    node.path("proc").asText(""),
                    node.path("x").asInt(0),
                    node.path("y").asInt(0),
                    node.path("w").asInt(0),
                    node.path("h").asInt(0),
                    node.path("minimized").asBoolean(false),
                    node.path("foreground").asBoolean(false),
                    node.path("dpi").asInt(0),
                    // 矩形口径（dwm / rect）：缺字段 → 空串 → frameKind() 当 rect。
                    // 不解析它，整套口径统一就白做：ctx 与本清单永远“相同”，frame 短路失效。
                    node.path("frame").asText("")));
        }
        return new WindowList(windows, root.path("total").asInt(windows.size()),
                root.path("capped").asBoolean(false), "");
    }
}
