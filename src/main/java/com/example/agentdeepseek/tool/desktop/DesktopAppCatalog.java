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
 * 已安装应用目录（开始菜单 AppsFolder）+ 启动。
 *
 * <p><b>为什么需要它</b>：此前模型只能操作「已经开着的窗口」，没法说「先把记事本打开」。
 * 这里枚举 {@code shell:AppsFolder}（开始菜单里能看到的条目：打包应用 + 桌面快捷方式），
 * 并支持按名称或 target 启动一个。</p>
 *
 * <p><b>target 的两种形态</b>：打包应用是 AUMID（如 {@code Microsoft.WindowsCalculator_8wekyb3d8bbwe!App}），
 * 经典应用是可执行文件路径。{@link #launch} 两种都收（脚本侧按「是不是盘符路径」区分）。</p>
 *
 * <p>脚本跑在常驻 worker 里（{@code win-apps.ps1}）；失败不抛异常，返回带原因的失败结果。</p>
 */
@Slf4j
@Component
public class DesktopAppCatalog {

    /** 内嵌脚本资源路径 */
    private static final String SCRIPT_RESOURCE = "/tool/desktop/win-apps.ps1";

    /** 枚举超时（毫秒；AppsFolder 枚举可能要 1 秒多一点） */
    private static final long TIMEOUT_LIST_MS = 15000L;

    /** 启动超时（毫秒） */
    private static final long TIMEOUT_LAUNCH_MS = 8000L;

    private final ObjectMapper objectMapper;

    private final UiaScriptRunner scriptRunner;

    public DesktopAppCatalog(ObjectMapper objectMapper, UiaScriptRunner scriptRunner) {
        this.objectMapper = objectMapper;
        this.scriptRunner = scriptRunner;
    }

    /** 一个已安装应用 */
    public record AppEntry(String name, String target) {

        public AppEntry {
            name = name == null ? "" : name;
            target = target == null ? "" : target;
        }
    }

    /** 枚举结果 */
    public record ListResult(boolean ok, List<AppEntry> apps, int total, boolean capped, String detail) {

        public ListResult {
            apps = apps == null ? List.of() : List.copyOf(apps);
            detail = detail == null ? "" : detail;
        }
    }

    /** 启动结果 */
    public record LaunchResult(boolean ok, String detail) {

        public LaunchResult {
            detail = detail == null ? "" : detail;
        }
    }

    /**
     * 枚举已安装应用（可带关键字过滤：名称或 target 包含即命中，忽略大小写）。
     *
     * @param query 关键字（空/null = 不过滤）
     */
    public ListResult list(String query) {
        if (!DesktopPlatforms.isWindows()) {
            return new ListResult(false, List.of(), 0, false, "当前系统不是 Windows（应用目录仅在 Windows 生效）");
        }
        Path outFile = null;
        try {
            outFile = Files.createTempFile("codecraft-win-apps-", ".json");
            Map<String, String> params = new LinkedHashMap<>();
            params.put("Action", "list");
            params.put("Query", query == null ? "" : query);
            params.put("OutFile", outFile.toString());
            UiaScriptRunner.Result run = scriptRunner.execute(
                    "winapps", SCRIPT_RESOURCE, "codecraft-win-apps-l", params, TIMEOUT_LIST_MS);
            if (!run.ok()) {
                return new ListResult(false, List.of(), 0, false, run.error());
            }
            if (!Files.isRegularFile(outFile) || Files.size(outFile) == 0) {
                return new ListResult(false, List.of(), 0, false, "应用目录脚本没有产出结果文件");
            }
            JsonNode root = objectMapper.readTree(Files.readAllBytes(outFile));
            List<AppEntry> apps = new ArrayList<>();
            for (JsonNode node : root.path("apps")) {
                String name = node.path("name").asText("").trim();
                if (name.isEmpty()) {
                    continue;
                }
                apps.add(new AppEntry(name, node.path("target").asText("")));
            }
            return new ListResult(true, apps, root.path("total").asInt(apps.size()),
                    root.path("capped").asBoolean(false), "");
        } catch (Exception e) {
            log.debug("应用目录枚举异常: {}", e.getMessage());
            return new ListResult(false, List.of(), 0, false,
                    e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage());
        } finally {
            deleteQuietly(outFile);
        }
    }

    /**
     * 启动一个应用。
     *
     * @param target AUMID 或可执行文件路径（从 {@link #list} 的 target 原样传入）
     */
    public LaunchResult launch(String target) {
        if (!DesktopPlatforms.isWindows()) {
            return new LaunchResult(false, "当前系统不是 Windows（应用启动仅在 Windows 生效）");
        }
        if (target == null || target.isBlank()) {
            return new LaunchResult(false, "缺少要启动的应用目标（AUMID 或 exe 路径）");
        }
        Path outFile = null;
        try {
            outFile = Files.createTempFile("codecraft-win-launch-", ".json");
            Map<String, String> params = new LinkedHashMap<>();
            params.put("Action", "launch");
            params.put("Target", target.trim());
            params.put("OutFile", outFile.toString());
            UiaScriptRunner.Result run = scriptRunner.execute(
                    "winlaunch", SCRIPT_RESOURCE, "codecraft-win-launch-", params, TIMEOUT_LAUNCH_MS);
            if (!run.ok()) {
                return new LaunchResult(false, run.error());
            }
            if (!Files.isRegularFile(outFile) || Files.size(outFile) == 0) {
                return new LaunchResult(false, "启动脚本没有产出结果文件");
            }
            JsonNode root = objectMapper.readTree(Files.readAllBytes(outFile));
            boolean ok = root.path("ok").asBoolean(false);
            return new LaunchResult(ok, root.path("reason").asText(""));
        } catch (Exception e) {
            log.debug("应用启动异常: {}", e.getMessage());
            return new LaunchResult(false,
                    e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage());
        } finally {
            deleteQuietly(outFile);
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
