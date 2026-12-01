package com.example.agentdeepseek.tool.desktop;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.awt.Rectangle;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.TimeUnit;

/**
 * Windows UIAutomation 元素检测器（SoM 截图编号 + 语义能力的数据源）。
 *
 * <p>实现方式（零新依赖）：内嵌 PowerShell 脚本 {@value #SCRIPT_RESOURCE}（首次调用时释放到临时文件并缓存）
 * → {@link ProcessBuilder} 执行（不经 shell）：
 * {@code powershell -NoProfile -ExecutionPolicy Bypass -File <script> -Region "x,y,w,h" -OutFile <temp.json>}
 * → waitFor 超时 {@value #TIMEOUT_MS} 毫秒（超时强杀降级）→ Jackson 解析 JSON 文件（stdout 编码不可靠，POC 结论）。</p>
 *
 * <p>脚本输出格式（batch4）：</p>
 * <pre>
 * {"total":469,"matched":139,"capped":true,
 *  "elements":[{"name","type","x","y","w","h","enabled","aid","caps"}, ...]}
 * </pre>
 * <p>兼容旧格式（纯数组）：解析时自动识别，避免历史脚本/单测样例失效。</p>
 *
 * <p><b>失败不再静默</b>（batch4 改造）：降级时返回带 {@link ElementDetectionResult.Status} 的结果，
 * 让 screen_capture 能明确告知模型"当前界面认不出来，坐标只能估读"，而不是悄悄退回瞎猜坐标。</p>
 *
 * <p>性能：脚本侧改用 UIA CacheRequest 批量取属性（一次跨进程往返），元素上限由 40 提到 80；
 * 实测 469 个元素的桌面枚举+过滤+能力探测总耗时从 ≈2s 降到 ≈1.1s（脚本内耗）。</p>
 */
@Slf4j
@Component
public class UiaElementDetector implements DesktopElementDetector {

    /** 内嵌脚本资源路径 */
    private static final String SCRIPT_RESOURCE = "/scripts/uia-dump.ps1";

    /** 脚本执行超时（毫秒；实测 ≈1.1s，5s 为余量上限） */
    private static final long TIMEOUT_MS = 5000;

    /** 单次检测元素上限（与脚本侧一致；超出截断） */
    static final int MAX_ELEMENTS = 80;

    private final ObjectMapper objectMapper;

    /** 已释放脚本的缓存路径（首次调用释放；JVM 生命周期内复用） */
    private volatile Path cachedScriptPath;

    public UiaElementDetector(ObjectMapper objectMapper) {
        this.objectMapper = objectMapper;
    }

    @Override
    public ElementDetectionResult detect(Rectangle physicalRegion) {
        if (!isWindows()) {
            return ElementDetectionResult.unsupported("当前系统不是 Windows（UIA 元素检测仅在 Windows 生效）");
        }
        if (physicalRegion == null || physicalRegion.width <= 0 || physicalRegion.height <= 0) {
            return ElementDetectionResult.failed("检测区域非法（宽高必须为正）");
        }
        Path outFile = null;
        try {
            Path script = ensureScriptFile();
            outFile = Files.createTempFile("codecraft-uia-out-", ".json");
            List<String> command = List.of(
                    "powershell", "-NoProfile", "-ExecutionPolicy", "Bypass",
                    "-File", script.toString(),
                    "-Region", physicalRegion.x + "," + physicalRegion.y
                            + "," + physicalRegion.width + "," + physicalRegion.height,
                    "-OutFile", outFile.toString());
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
                log.debug("UIA 元素检测被中断");
                return ElementDetectionResult.failed("检测被中断");
            }
            if (!finished) {
                process.destroyForcibly();
                log.debug("UIA 元素检测超时（{}ms；已终止）", TIMEOUT_MS);
                return ElementDetectionResult.failed("检测脚本超时（" + TIMEOUT_MS + "ms）");
            }
            if (process.exitValue() != 0) {
                log.debug("UIA 元素检测脚本退出码={}", process.exitValue());
                return ElementDetectionResult.failed("检测脚本退出码=" + process.exitValue());
            }
            if (!Files.isRegularFile(outFile) || Files.size(outFile) == 0) {
                return ElementDetectionResult.failed("检测脚本未产出结果文件");
            }
            JsonNode root = objectMapper.readTree(Files.readAllBytes(outFile));
            List<DetectedElement> elements = parseElements(root);
            int total = root != null && root.isObject() ? root.path("total").asInt(elements.size()) : elements.size();
            int matched = root != null && root.isObject() ? root.path("matched").asInt(elements.size()) : elements.size();
            boolean capped = root != null && root.isObject() && root.path("capped").asBoolean(false);
            log.debug("UIA 元素检测完成: region={},{},{},{} physical, total={}, matched={}, out={}, capped={}",
                    physicalRegion.x, physicalRegion.y, physicalRegion.width, physicalRegion.height,
                    total, matched, elements.size(), capped);
            return ElementDetectionResult.of(elements, total, matched, capped, "");
        } catch (Exception e) {
            log.debug("UIA 元素检测失败: {}", e.getMessage());
            return ElementDetectionResult.failed(e.getMessage());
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
     * 解析脚本输出的 JSON（★ 纯函数，供验证/单测）：
     * 兼容 batch4 对象形态（{@code {"elements":[...]}}）与历史纯数组形态；
     * 空/null/非法结构 → 空列表。
     *
     * @param root Jackson 解析出的根节点（可为 null）
     * @return 元素列表（缺失关键字段或尺寸非正的条目跳过；上限 {@link #MAX_ELEMENTS} 防御截断）
     */
    static List<DetectedElement> parseElements(JsonNode root) {
        if (root == null || root.isNull() || root.isMissingNode()) {
            return List.of();
        }
        JsonNode arrayNode;
        if (root.isArray()) {
            arrayNode = root;
        } else if (root.isObject()) {
            arrayNode = root.path("elements");
            if (!arrayNode.isArray()) {
                return List.of();
            }
        } else {
            return List.of();
        }
        List<DetectedElement> result = new ArrayList<>();
        for (JsonNode node : arrayNode) {
            DetectedElement element = parseOne(node);
            if (element != null) {
                result.add(element);
            }
            if (result.size() >= MAX_ELEMENTS) {
                break;
            }
        }
        return result;
    }

    /** 解析单个元素节点（缺失/非法跳过；尺寸非正视为无效——脚本侧已过滤，此处为防御） */
    private static DetectedElement parseOne(JsonNode node) {
        if (node == null || !node.isObject()) {
            return null;
        }
        int width = node.path("w").asInt(0);
        int height = node.path("h").asInt(0);
        if (width <= 0 || height <= 0) {
            return null;
        }
        return new DetectedElement(
                node.path("name").asText(""),
                node.path("type").asText(""),
                node.path("x").asInt(0),
                node.path("y").asInt(0),
                width,
                height,
                node.path("enabled").asBoolean(true),
                node.path("aid").asText(""),
                node.path("caps").asText(""));
    }

    /**
     * 确保脚本已释放到临时文件（首次调用释放；缓存路径，后续复用）。
     * 释放失败（资源缺失/临时目录不可写）抛异常，由 {@link #detect} 统一降级。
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
            try (InputStream in = UiaElementDetector.class.getResourceAsStream(SCRIPT_RESOURCE)) {
                if (in == null) {
                    throw new IllegalStateException("内嵌脚本资源缺失: " + SCRIPT_RESOURCE);
                }
                Path script = Files.createTempFile("codecraft-uia-", ".ps1");
                Files.write(script, in.readAllBytes());
                script.toFile().deleteOnExit();
                cachedScriptPath = script;
                log.debug("UIA 检测脚本已释放: {}", script);
                return script;
            }
        }
    }

    /** 当前系统是否为 Windows（非 Windows 直接空结果——检测仅在 Windows 生效） */
    private static boolean isWindows() {
        return System.getProperty("os.name", "").toLowerCase(Locale.ROOT).contains("win");
    }
}
