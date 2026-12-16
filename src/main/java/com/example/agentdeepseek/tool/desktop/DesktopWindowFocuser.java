package com.example.agentdeepseek.tool.desktop;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 把指定窗口还原并切到前台（Win32：ShowWindow + SetForegroundWindow + AttachThreadInput）。
 *
 * <p><b>为什么需要它</b>：后台消息投递能不依赖前台窗口，但有两件事绕不过去——
 * 最小化窗口没有可见矩形（截不到图），而且大多数程序在最小化状态下会忽略投递的输入。
 * 所以模型需要一句「把这个窗口拿到前台」。</p>
 *
 * <p><b>为什么走 PowerShell 而不是 Java</b>：前台窗口是 OS 级概念，{@code java.awt.Robot}
 * 只能发送输入事件，改不了窗口状态；这里用 Win32 API（经常驻 PowerShell 执行器调用，
 * 不额外起进程）。{@link #focus} 返回的是<b>实测结果</b>（是否真的成了前台），
 * 不是「我调了 API 就当成功」。</p>
 */
@Slf4j
@Component
public class DesktopWindowFocuser {

    /** focus 脚本资源路径 */
    private static final String SCRIPT_RESOURCE = "/tool/desktop/win-focus.ps1";

    /** 脚本超时（毫秒；含窗口还原等待，给足余量） */
    private static final long TIMEOUT_MS = 8000L;

    private final ObjectMapper objectMapper;
    private final UiaScriptRunner scriptRunner;

    public DesktopWindowFocuser(ObjectMapper objectMapper, UiaScriptRunner scriptRunner) {
        this.objectMapper = objectMapper;
        this.scriptRunner = scriptRunner;
    }

    /**
     * 聚焦结果。
     *
     * @param ok        是否真的成了前台（false 时 {@code reason} 给出原因）
     * @param reason    结果短码：ok / not_found / focus_refused / bad_hwnd / 脚本错误文本
     * @param window    聚焦后重新读到的窗口矩形（可空）
     */
    public record FocusResult(boolean ok, String reason, DesktopWindow window) {

        public FocusResult {
            reason = reason == null ? "" : reason;
        }
    }

    /**
     * 还原并聚焦目标窗口（按 hwnd）。
     */
    public FocusResult focus(DesktopWindow window) {
        if (window == null || window.hwnd() <= 0) {
            return new FocusResult(false, "bad_hwnd", null);
        }
        if (!DesktopPlatforms.isWindows()) {
            return new FocusResult(false, "当前系统不是 Windows", null);
        }
        Path outFile = null;
        try {
            outFile = Files.createTempFile("codecraft-win-focus-", ".json");
            Map<String, String> params = new LinkedHashMap<>();
            params.put("Hwnd", String.valueOf(window.hwnd()));
            params.put("OutFile", outFile.toString());
            UiaScriptRunner.Result run = scriptRunner.execute(
                    "winfocus", SCRIPT_RESOURCE, "codecraft-win-focus-", params, TIMEOUT_MS);
            if (!run.ok()) {
                return new FocusResult(false, run.error(), null);
            }
            if (!Files.isRegularFile(outFile) || Files.size(outFile) == 0) {
                return new FocusResult(false, "聚焦脚本未产出结果文件", null);
            }
            JsonNode root = objectMapper.readTree(Files.readAllBytes(outFile));
            boolean ok = root.path("ok").asBoolean(false);
            String reason = root.path("reason").asText("");
            DesktopWindow after = new DesktopWindow(
                    root.path("hwnd").asLong(window.hwnd()),
                    root.path("title").asText(window.title()),
                    window.className(),
                    window.processId(),
                    window.processName(),
                    root.path("x").asInt(window.x()),
                    root.path("y").asInt(window.y()),
                    root.path("w").asInt(window.width()),
                    root.path("h").asInt(window.height()),
                    root.path("minimized").asBoolean(false),
                    root.path("foreground").asBoolean(ok));
            return new FocusResult(ok, reason, after);
        } catch (Exception e) {
            log.debug("窗口聚焦异常: {}", e.getMessage());
            return new FocusResult(false, e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage(), null);
        } finally {
            if (outFile != null) {
                try {
                    Files.deleteIfExists(outFile);
                } catch (Exception ignored) {
                    // 清理失败不影响主链
                }
            }
        }
    }
}
