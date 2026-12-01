package com.example.agentdeepseek.tool.desktop;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.TimeUnit;

/**
 * Windows UIAutomation 语义操作执行器（免坐标触发控件）。
 *
 * <p>实现方式（零新依赖）：内嵌脚本 {@value #SCRIPT_RESOURCE}（首次调用释放到临时文件并缓存）→
 * {@link ProcessBuilder} 执行（不经 shell）：</p>
 * <pre>
 * powershell -NoProfile -ExecutionPolicy Bypass -File &lt;script&gt; -ParamFile &lt;params.json&gt;
 * </pre>
 *
 * <p><b>为什么参数走 UTF-8 JSON 文件而不是命令行</b>：中文元素名经 Windows 命令行传递时会被
 * 系统 ANSI 代码页转换弄乱（JVM 拼命令行用系统编码），走文件可完全规避编码问题。</p>
 *
 * <p>脚本侧按 AutomationId → 名称 → 类型 → 矩形中心距 打分定位控件，再通过控件自身的
 * Control Pattern 执行动作——<b>全程不移动鼠标、不产生键鼠事件</b>，因此不受窗口遮挡、
 * 最小化、DPI 缩放影响。</p>
 *
 * <p>降级铁律：任何异常 → {@link ElementOperationResult} 失败结果（附短码 + 原因），
 * 由调用方决定是否退回坐标点击。</p>
 */
@Slf4j
@Component
public class UiaElementOperator implements DesktopElementOperator {

    /** 内嵌脚本资源路径 */
    private static final String SCRIPT_RESOURCE = "/scripts/uia-act.ps1";

    /** 脚本执行超时（毫秒；实测约 1.0~1.3s，8s 为余量上限——操作类调用宁可多等，避免误判失败后重复触发） */
    private static final long TIMEOUT_MS = 8000;

    private final ObjectMapper objectMapper;

    /** 已释放脚本的缓存路径（首次调用释放；JVM 生命周期内复用） */
    private volatile Path cachedScriptPath;

    public UiaElementOperator(ObjectMapper objectMapper) {
        this.objectMapper = objectMapper;
    }

    @Override
    public ElementOperationResult perform(String action, DetectedElement element, String value) {
        if (!isWindows()) {
            return ElementOperationResult.failure(ElementOperationResult.REASON_ERROR,
                    "当前系统不是 Windows（语义操作仅在 Windows 生效）");
        }
        if (action == null || action.isBlank()) {
            return ElementOperationResult.failure(ElementOperationResult.REASON_ERROR, "动作类型为空");
        }
        if (element == null) {
            return ElementOperationResult.failure(ElementOperationResult.REASON_ERROR, "目标元素为空");
        }
        Path paramFile = null;
        Path outFile = null;
        try {
            Path script = ensureScriptFile();
            paramFile = Files.createTempFile("codecraft-uia-act-param-", ".json");
            outFile = Files.createTempFile("codecraft-uia-act-out-", ".json");

            Map<String, Object> params = new LinkedHashMap<>();
            params.put("action", action);
            params.put("name", element.name());
            params.put("type", element.type());
            params.put("aid", element.automationId());
            params.put("rect", element.x() + "," + element.y() + ","
                    + element.width() + "," + element.height());
            params.put("value", value == null ? "" : value);
            params.put("outFile", outFile.toString());
            objectMapper.writeValue(paramFile.toFile(), params);

            List<String> command = List.of(
                    "powershell", "-NoProfile", "-ExecutionPolicy", "Bypass",
                    "-File", script.toString(),
                    "-ParamFile", paramFile.toString());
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
                return ElementOperationResult.failure(ElementOperationResult.REASON_ERROR, "操作被中断");
            }
            if (!finished) {
                process.destroyForcibly();
                log.debug("UIA 语义操作超时（{}ms）", TIMEOUT_MS);
                return ElementOperationResult.failure(ElementOperationResult.REASON_ERROR,
                        "操作脚本超时（" + TIMEOUT_MS + "ms）");
            }
            if (process.exitValue() != 0) {
                log.debug("UIA 语义操作脚本退出码={}", process.exitValue());
                return ElementOperationResult.failure(ElementOperationResult.REASON_ERROR,
                        "操作脚本退出码=" + process.exitValue());
            }
            if (!Files.isRegularFile(outFile) || Files.size(outFile) == 0) {
                return ElementOperationResult.failure(ElementOperationResult.REASON_ERROR,
                        "操作脚本未产出结果文件");
            }

            JsonNode root = objectMapper.readTree(Files.readAllBytes(outFile));
            DetectedElement actual = new DetectedElement(
                    root.path("name").asText(""),
                    root.path("type").asText(""),
                    root.path("x").asInt(0),
                    root.path("y").asInt(0),
                    root.path("w").asInt(0),
                    root.path("h").asInt(0),
                    true,
                    root.path("aid").asText(""),
                    root.path("caps").asText(""));
            boolean ok = root.path("ok").asBoolean(false);
            if (ok) {
                String used = root.path("used").asText("");
                String matchedBy = root.path("matchedBy").asText("");
                log.info("UIA 语义操作成功: action={}, used={}, matchedBy={}, element={}({})",
                        action, used, matchedBy, actual.name(), actual.type());
                return ElementOperationResult.success(used, matchedBy, actual);
            }
            String reason = root.path("reason").asText(ElementOperationResult.REASON_ERROR);
            String message = root.path("message").asText("");
            log.info("UIA 语义操作失败: action={}, reason={}, element={}({})",
                    action, reason, actual.name(), actual.type());
            return new ElementOperationResult(false, reason, "",
                    root.path("matchedBy").asText(""), actual, message);
        } catch (Exception e) {
            log.debug("UIA 语义操作异常: {}", e.getMessage());
            return ElementOperationResult.failure(ElementOperationResult.REASON_ERROR,
                    e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage());
        } finally {
            deleteQuietly(paramFile);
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
            try (InputStream in = UiaElementOperator.class.getResourceAsStream(SCRIPT_RESOURCE)) {
                if (in == null) {
                    throw new IllegalStateException("内嵌脚本资源缺失: " + SCRIPT_RESOURCE);
                }
                Path script = Files.createTempFile("codecraft-uia-act-", ".ps1");
                Files.write(script, in.readAllBytes());
                script.toFile().deleteOnExit();
                cachedScriptPath = script;
                log.debug("UIA 操作脚本已释放: {}", script);
                return script;
            }
        }
    }

    /** 当前系统是否为 Windows */
    private static boolean isWindows() {
        return System.getProperty("os.name", "").toLowerCase(Locale.ROOT).contains("win");
    }
}
