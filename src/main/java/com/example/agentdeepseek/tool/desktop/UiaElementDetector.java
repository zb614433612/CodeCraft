package com.example.agentdeepseek.tool.desktop;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.awt.Rectangle;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Windows UIAutomation 元素检测器（SoM 截图编号 + 语义能力的数据源）。
 *
 * <p>实现方式（零新依赖）：内嵌 PowerShell 脚本 {@value #SCRIPT_RESOURCE}（首次调用时释放到临时文件并缓存）
 * → 交给 {@link UiaScriptRunner} 的<b>常驻 PowerShell 进程</b>执行（不再每次现起进程）：
 * {@code powershell -NoProfile -ExecutionPolicy Bypass -File <script> -Region "x,y,w,h" -OutFile <temp.json>}
 * → 超时 {@value #TIMEOUT_MS} 毫秒（超时会杀掉 worker，下次重建）→ Jackson 解析 JSON 文件（stdout 编码不可靠，POC 结论）。</p>
 *
 * <p>脚本输出格式（batch5）：</p>
 * <pre>
 * {"total":469,"matched":139,"capped":true,
 *  "elements":[{"name","type","x","y","w","h","enabled","aid","caps",
 *               "val","focused","sel","exp","depth"}, ...]}
 * </pre>
 * <p>兼容旧格式（纯数组）：解析时自动识别，避免历史脚本/单测样例失效。batch5 新增的
 * val/focused/sel/exp/depth 缺失时取默认值（空串/false/null/0），旧脚本输出照样能解析。</p>
 *
 * <p><b>batch5.1：快照直引（snapshotId）</b>：脚本把本次披露的元素对象留在常驻 worker
 * 内存里，并在输出里带一个 {@code snapshotId}。语义动作带着（snapshotId + 编号）回传，
 * worker 直接用保留的原生引用触发，不再全量扫描打分（同名控件不会撞车，也省一次扫描）。</p>
 *
 * <p><b>失败不再静默</b>（batch4 改造）：降级时返回带 {@link ElementDetectionResult.Status} 的结果，
 * 让 screen_capture 能明确告知模型"当前界面认不出来，坐标只能估读"，而不是悄悄退回瞎猜坐标。</p>
 *
 * <p>性能：脚本侧用 UIA CacheRequest 批量取属性（一次跨进程往返），元素上限 80；
 * 常驻进程后实测从「每次 ≈2.1s（含 1.3s 进程启动+程序集加载）」降到「首次 1.7s、之后 ≈0.85s」。</p>
 */
@Slf4j
@Component
public class UiaElementDetector implements DesktopElementDetector {

    /** 内嵌脚本资源路径 */
    private static final String SCRIPT_RESOURCE = "/tool/desktop/uia-dump.ps1";

    /** 脚本执行超时（毫秒；实测 ≈0.8s（常驻进程）/≈2.1s（冷启动），5s 为余量上限） */
    private static final long TIMEOUT_MS = 5000;

    /** 单次检测元素上限（与脚本侧一致；超出截断） */
    static final int MAX_ELEMENTS = 80;

    private final ObjectMapper objectMapper;

    /** 常驻 PowerShell 执行器（UIA 脚本不再每次现起进程；与语义操作器共用同一实例） */
    private final UiaScriptRunner scriptRunner;

    public UiaElementDetector(ObjectMapper objectMapper, UiaScriptRunner scriptRunner) {
        this.objectMapper = objectMapper;
        this.scriptRunner = scriptRunner;
    }

    @Override
    public ElementDetectionResult detect(Rectangle physicalRegion) {
        if (!DesktopPlatforms.isWindows()) {
            return ElementDetectionResult.unsupported("当前系统不是 Windows（UIA 元素检测仅在 Windows 生效）");
        }
        if (physicalRegion == null || physicalRegion.width <= 0 || physicalRegion.height <= 0) {
            return ElementDetectionResult.failed("检测区域非法（宽高必须为正）");
        }
        Path outFile = null;
        try {
            outFile = Files.createTempFile("codecraft-uia-out-", ".json");
            Map<String, String> params = new LinkedHashMap<>();
            params.put("Region", physicalRegion.x + "," + physicalRegion.y
                    + "," + physicalRegion.width + "," + physicalRegion.height);
            params.put("OutFile", outFile.toString());
            UiaScriptRunner.Result result = scriptRunner.execute(
                    "dump", SCRIPT_RESOURCE, "codecraft-uia-", params, TIMEOUT_MS);
            if (!result.ok()) {
                log.debug("UIA 元素检测脚本执行失败: {}", result.error());
                return ElementDetectionResult.failed(result.error());
            }
            if (!Files.isRegularFile(outFile) || Files.size(outFile) == 0) {
                return ElementDetectionResult.failed("检测脚本未产出结果文件");
            }
            JsonNode root = objectMapper.readTree(Files.readAllBytes(outFile));
            List<DetectedElement> elements = parseElements(root);
            int total = root != null && root.isObject() ? root.path("total").asInt(elements.size()) : elements.size();
            int matched = root != null && root.isObject() ? root.path("matched").asInt(elements.size()) : elements.size();
            boolean capped = root != null && root.isObject() && root.path("capped").asBoolean(false);
            String snapshotId = parseSnapshotId(root);
            int unreadable = root != null && root.isObject() ? root.path("unreadable").asInt(0) : 0;
            log.debug("UIA 元素检测完成: region={},{},{},{} physical, total={}, matched={}, out={}, capped={}, snapshot={}, unreadable={}",
                    physicalRegion.x, physicalRegion.y, physicalRegion.width, physicalRegion.height,
                    total, matched, elements.size(), capped, snapshotId, unreadable);
            return ElementDetectionResult.of(elements, total, matched, capped, "", snapshotId, unreadable);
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
     * 解析脚本输出里的 UIA 快照标识（★ 纯函数，供验证）：缺失 / 非对象 / 非字符串 → 空字符串。
     *
     * <p>旧脚本不输出这个字段，此时返回空字符串：语义动作会自动退回按名称打分匹配，
     * 不会把旧格式当成「快照存在但编号对不上」而报错。</p>
     */
    static String parseSnapshotId(JsonNode root) {
        if (root == null || !root.isObject()) {
            return "";
        }
        JsonNode node = root.path("snapshotId");
        if (node.isMissingNode() || node.isNull()) {
            return "";
        }
        return node.asText("").trim();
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
                node.path("caps").asText(""),
                node.path("val").asText(""),
                node.path("focused").asBoolean(false),
                optionalBoolean(node, "sel"),
                textOrNull(node, "exp"),
                node.path("depth").asInt(0));
    }

    /**
     * 可选布尔字段：缺失 / null 返回 null（表示“控件无此状态”），否则取布尔值。
     *
     * <p>不能直接 asBoolean(false)：那会把“无选中能力”和“未选中”混为一谈。</p>
     */
    private static Boolean optionalBoolean(JsonNode node, String field) {
        JsonNode value = node.path(field);
        if (value.isMissingNode() || value.isNull()) {
            return null;
        }
        return value.asBoolean(false);
    }

    /** 可选文本字段：缺失 / null / 空白返回 null，否则返回文本 */
    private static String textOrNull(JsonNode node, String field) {
        JsonNode value = node.path(field);
        if (value.isMissingNode() || value.isNull()) {
            return null;
        }
        String text = value.asText("").trim();
        return text.isEmpty() ? null : text;
    }
}
