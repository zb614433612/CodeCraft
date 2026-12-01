package com.example.agentdeepseek.tool.desktop;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.awt.Rectangle;
import java.awt.image.BufferedImage;
import java.util.List;

/**
 * 桌面自动化 batch4 纯函数单元测试（main 方法式，无需 JUnit 容器）。
 *
 * <p>覆盖点（都是"改错了不会报错、只会悄悄降级"的地方）：</p>
 * <ol>
 *   <li><b>元素 JSON 解析</b>：脚本输出从"裸数组"改成"total/matched/capped 包一层对象"，
 *       解析必须同时兼容新旧格式，且尺寸非正的脏数据要跳过（否则会画出 0×0 徽标）。</li>
 *   <li><b>OCR 坐标换算</b>：OCR 返回的是<b>图片像素</b>坐标，必须叠加截图区域原点、
 *       并按 region/图片 的比例缩放，才能变成与 {@link DetectedElement} 契约一致的物理屏幕坐标。
 *       换算错了一律"能测出来但不准"，属于最难发现的一类缺陷。</li>
 *   <li><b>能力判定</b>：{@link DetectedElement#supports} 按逗号分隔精确匹配，
 *       不能把 "value" 误判成 "invoke"（否则模型会对着输入框调 invoke）。</li>
 *   <li><b>元素清单登记表</b>：1-based 编号、名称匹配优先级、越界/过期返回 null。</li>
 * </ol>
 *
 * <p>运行方式：</p>
 * <pre>
 * mvn test-compile -DskipTests
 * mvn exec:java "-Dexec.mainClass=com.example.agentdeepseek.tool.desktop.DesktopAutomationTest" "-Dexec.classpathScope=test"
 * </pre>
 */
public class DesktopAutomationTest {

    private static int passed = 0;
    private static int failed = 0;

    private static final ObjectMapper MAPPER = new ObjectMapper();

    public static void main(String[] args) throws Exception {
        System.out.println("=== DesktopAutomationTest 开始 ===");

        // A 组：元素 JSON 解析（新/旧格式 + 脏数据）
        testParseBatch4Format();
        testParseLegacyArrayFormat();
        testParseEmptyAndInvalid();
        testParseSkipsInvalidSize();
        testParseCapsFromScript();

        // B 组：OCR 坐标换算
        testOcrConvertOneToOne();
        testOcrConvertScaledRegion();
        testOcrConvertFiltersNoise();
        testOcrConvertTruncatesLongText();

        // C 组：元素能力判定
        testCapabilityMatching();
        testSupportsClickSemantics();

        // D 组：元素清单登记表
        testRegistryByNumber();
        testRegistryByNamePriority();
        testRegistryOutOfRange();

        System.out.println("=== 结果：通过 " + passed + " 项，失败 " + failed + " 项 ===");
        if (failed > 0) {
            throw new AssertionError("DesktopAutomationTest 存在 " + failed + " 项失败");
        }
    }

    // ==================== A 组：元素 JSON 解析 ====================

    private static void testParseBatch4Format() throws Exception {
        String json = "{\"total\":469,\"matched\":139,\"capped\":true,\"elements\":["
                + "{\"name\":\"保存\",\"type\":\"Button\",\"x\":10,\"y\":20,\"w\":80,\"h\":30,"
                + "\"enabled\":true,\"aid\":\"btnSave\",\"caps\":\"invoke\"},"
                + "{\"name\":\"搜索框\",\"type\":\"Edit\",\"x\":100,\"y\":20,\"w\":200,\"h\":30,"
                + "\"enabled\":false,\"aid\":\"\",\"caps\":\"value\"}]}";
        List<DetectedElement> list = UiaElementDetector.parseElements(MAPPER.readTree(json));
        assertEquals("新格式：元素数量", 2, list.size());
        assertEquals("新格式：名称含中文", "保存", list.get(0).name());
        assertEquals("新格式：类型", "Button", list.get(0).type());
        assertEquals("新格式：AutomationId", "btnSave", list.get(0).automationId());
        assertEquals("新格式：能力", "invoke", list.get(0).capabilities());
        assertTrue("新格式：support invoke", list.get(0).supports(DetectedElement.CAP_INVOKE));
        assertEquals("新格式：中心点 X", 50, list.get(0).centerX());
        assertEquals("新格式：中心点 Y", 35, list.get(0).centerY());
        assertTrue("新格式：禁用标记透传", !list.get(1).enabled());
    }

    private static void testParseLegacyArrayFormat() throws Exception {
        String json = "[{\"name\":\"A\",\"type\":\"Button\",\"x\":0,\"y\":0,\"w\":10,\"h\":10},"
                + "{\"name\":\"B\",\"type\":\"Text\",\"x\":20,\"y\":20,\"w\":10,\"h\":10}]";
        List<DetectedElement> list = UiaElementDetector.parseElements(MAPPER.readTree(json));
        assertEquals("旧格式：元素数量", 2, list.size());
        assertEquals("旧格式：默认可用", true, list.get(0).enabled());
        assertEquals("旧格式：能力为空", "", list.get(0).capabilities());
        assertTrue("旧格式：不支持语义操作", !list.get(0).supportsClickSemantics());
    }

    private static void testParseEmptyAndInvalid() throws Exception {
        assertEquals("null 根节点 → 空", 0, UiaElementDetector.parseElements(null).size());
        assertEquals("空对象 → 空", 0, UiaElementDetector.parseElements(MAPPER.readTree("{}")).size());
        assertEquals("空数组 → 空", 0, UiaElementDetector.parseElements(MAPPER.readTree("[]")).size());
        assertEquals("elements 非数组 → 空", 0,
                UiaElementDetector.parseElements(MAPPER.readTree("{\"elements\":\"oops\"}")).size());
        assertEquals("字符串根 → 空", 0,
                UiaElementDetector.parseElements(MAPPER.readTree("\"oops\"")).size());
    }

    private static void testParseSkipsInvalidSize() throws Exception {
        String json = "{\"elements\":["
                + "{\"name\":\"零宽\",\"type\":\"Button\",\"x\":0,\"y\":0,\"w\":0,\"h\":10},"
                + "{\"name\":\"负高\",\"type\":\"Button\",\"x\":0,\"y\":0,\"w\":10,\"h\":-5},"
                + "{\"name\":\"正常\",\"type\":\"Button\",\"x\":0,\"y\":0,\"w\":10,\"h\":10}]}";
        List<DetectedElement> list = UiaElementDetector.parseElements(MAPPER.readTree(json));
        assertEquals("尺寸非正：只保留合法项", 1, list.size());
        assertEquals("尺寸非正：保留的是正常项", "正常", list.get(0).name());
    }

    private static void testParseCapsFromScript() throws Exception {
        JsonNode root = MAPPER.readTree("{\"elements\":[{\"name\":\"X\",\"type\":\"Button\","
                + "\"x\":0,\"y\":0,\"w\":10,\"h\":10,\"caps\":\"invoke,value,select\"}]}");
        DetectedElement element = UiaElementDetector.parseElements(root).get(0);
        assertTrue("多能力：invoke", element.supports("invoke"));
        assertTrue("多能力：value", element.supports("value"));
        assertTrue("多能力：select", element.supports("select"));
        assertTrue("多能力：不支持 expand", !element.supports("expand"));
    }

    // ==================== B 组：OCR 坐标换算 ====================

    private static void testOcrConvertOneToOne() throws Exception {
        BufferedImage image = new BufferedImage(1000, 500, BufferedImage.TYPE_INT_RGB);
        Rectangle region = new Rectangle(100, 200, 1000, 500);
        JsonNode lines = MAPPER.readTree("[{\"text\":\"Docker\",\"x\":10,\"y\":20,\"w\":60,\"h\":14}]")
                .deepCopy();
        List<DetectedElement> list = OcrTextDetector.convert(lines, image, region);
        assertEquals("OCR 1:1：数量", 1, list.size());
        assertEquals("OCR 1:1：物理 X", 110, list.get(0).x());
        assertEquals("OCR 1:1：物理 Y", 220, list.get(0).y());
        assertEquals("OCR 1:1：宽度", 60, list.get(0).width());
        assertEquals("OCR 1:1：类型", "OcrText", list.get(0).type());
        assertTrue("OCR 1:1：无语义能力", !list.get(0).supportsClickSemantics());
    }

    private static void testOcrConvertScaledRegion() throws Exception {
        // 图片是 region 的一半大（例如截图被缩放后再 OCR）：坐标应放大 2 倍
        BufferedImage image = new BufferedImage(500, 250, BufferedImage.TYPE_INT_RGB);
        Rectangle region = new Rectangle(0, 0, 1000, 500);
        JsonNode lines = MAPPER.readTree("[{\"text\":\"Git\",\"x\":10,\"y\":10,\"w\":50,\"h\":10}]");
        List<DetectedElement> list = OcrTextDetector.convert(lines, image, region);
        assertEquals("OCR 缩放：数量", 1, list.size());
        assertEquals("OCR 缩放：X 放大 2 倍", 20, list.get(0).x());
        assertEquals("OCR 缩放：Y 放大 2 倍", 20, list.get(0).y());
        assertEquals("OCR 缩放：宽度放大 2 倍", 100, list.get(0).width());
    }

    private static void testOcrConvertFiltersNoise() throws Exception {
        BufferedImage image = new BufferedImage(100, 100, BufferedImage.TYPE_INT_RGB);
        JsonNode lines = MAPPER.readTree("["
                + "{\"text\":\"\",\"x\":0,\"y\":0,\"w\":10,\"h\":10},"                       // 空文本
                + "{\"text\":\"噪点\",\"x\":0,\"y\":0,\"w\":0,\"h\":10},"                    // 零宽
                + "{\"text\":\"太小\",\"x\":0,\"y\":0,\"w\":10,\"h\":3},"                    // 高度不足
                + "{\"text\":\"正常\",\"x\":5,\"y\":5,\"w\":10,\"h\":10}]");
        List<DetectedElement> list = OcrTextDetector.convert(lines, image, null);
        assertEquals("OCR 噪声过滤：只保留正常行", 1, list.size());
        assertEquals("OCR 噪声过滤：保留内容", "正常", list.get(0).name());
    }

    private static void testOcrConvertTruncatesLongText() throws Exception {
        BufferedImage image = new BufferedImage(800, 200, BufferedImage.TYPE_INT_RGB);
        StringBuilder longText = new StringBuilder();
        for (int i = 0; i < 60; i++) {
            longText.append('字');
        }
        JsonNode lines = MAPPER.readTree("[{\"text\":\"" + longText + "\",\"x\":0,\"y\":0,\"w\":500,\"h\":14}]");
        List<DetectedElement> list = OcrTextDetector.convert(lines, image, null);
        assertEquals("OCR 长文本：数量", 1, list.size());
        assertTrue("OCR 长文本：已截断到 40 字 + 省略号",
                list.get(0).name().length() == 41 && list.get(0).name().endsWith("…"));
    }

    // ==================== C 组：元素能力判定 ====================

    private static void testCapabilityMatching() {
        DetectedElement valueOnly = new DetectedElement("", "Edit", 0, 0, 10, 10, true, "", "value");
        assertTrue("能力：value 命中", valueOnly.supports("value"));
        assertTrue("能力：invoke 不误命中", !valueOnly.supports("invoke"));
        assertTrue("能力：空能力不支持任何", !new DetectedElement("", "Pane", 0, 0, 1, 1).supports("invoke"));
        assertTrue("能力：null 安全", !valueOnly.supports(null));
        assertTrue("能力：大小写不敏感",
                new DetectedElement("", "Button", 0, 0, 1, 1, true, "", "Invoke").supports("invoke"));
    }

    private static void testSupportsClickSemantics() {
        assertTrue("点击语义：invoke 算",
                new DetectedElement("", "B", 0, 0, 1, 1, true, "", "invoke").supportsClickSemantics());
        assertTrue("点击语义：select 算",
                new DetectedElement("", "B", 0, 0, 1, 1, true, "", "select").supportsClickSemantics());
        assertTrue("点击语义：只有 value 不算",
                !new DetectedElement("", "B", 0, 0, 1, 1, true, "", "value").supportsClickSemantics());
        assertTrue("点击语义：空不算",
                !new DetectedElement("", "B", 0, 0, 1, 1).supportsClickSemantics());
    }

    // ==================== D 组：元素清单登记表 ====================

    private static void testRegistryByNumber() {
        DesktopElementRegistry registry = new DesktopElementRegistry();
        Long conversationId = 1001L;
        DetectedElement first = new DetectedElement("保存", "Button", 0, 0, 80, 30, true, "btnSave", "invoke");
        DetectedElement second = new DetectedElement("取消", "Button", 90, 0, 80, 30, true, "btnCancel", "invoke");
        registry.put(conversationId, List.of(first, second));

        assertEquals("登记表：编号 1 → 第 1 个", "保存", registry.byNumber(conversationId, 1).name());
        assertEquals("登记表：编号 2 → 第 2 个", "取消", registry.byNumber(conversationId, 2).name());
        assertEquals("登记表：编号 0 越界", null, registry.byNumber(conversationId, 0));
        assertEquals("登记表：编号 3 越界", null, registry.byNumber(conversationId, 3));
        assertEquals("登记表：未知会话", null, registry.byNumber(9999L, 1));
    }

    private static void testRegistryByNamePriority() {
        DesktopElementRegistry registry = new DesktopElementRegistry();
        Long conversationId = 1002L;
        registry.put(conversationId, List.of(
                new DetectedElement("保存草稿", "Button", 0, 0, 80, 30),
                new DetectedElement("保存", "MenuItem", 0, 40, 120, 30),
                new DetectedElement("保存", "Button", 200, 0, 80, 30)));

        // 类型过滤生效：只剩 Button；注意 "保存草稿" 也包含 "保存"，作为兜底候选排在精确项之后
        List<DetectedElement> exactButton = registry.byName(conversationId, "保存", "Button");
        assertEquals("按名查找：类型过滤生效（精确 1 + 包含兜底 1）", 2, exactButton.size());
        assertEquals("按名查找：首个是精确匹配", "保存", exactButton.get(0).name());
        assertEquals("按名查找：命中的是按钮", "Button", exactButton.get(0).type());
        assertEquals("按名查找：兜底候选是包含匹配", "保存草稿", exactButton.get(1).name());

        // 不带类型过滤：两个精确匹配在前（保持清单顺序），包含匹配排最后
        List<DetectedElement> exactAny = registry.byName(conversationId, "保存", "");
        assertEquals("按名查找：精确 2 项 + 包含 1 项", 3, exactAny.size());
        assertEquals("按名查找：首个是 MenuItem（清单顺序）", "MenuItem", exactAny.get(0).type());
        assertEquals("按名查找：最后一个才是包含匹配", "保存草稿", exactAny.get(2).name());

        List<DetectedElement> contains = registry.byName(conversationId, "保存", null);
        assertEquals("按名查找：包含匹配也返回", 3, contains.size());

        assertEquals("按名查找：空名 → 空列表", 0, registry.byName(conversationId, "  ", null).size());
        assertEquals("按名查找：无匹配 → 空列表", 0, registry.byName(conversationId, "不存在", null).size());
    }

    private static void testRegistryOutOfRange() {
        DesktopElementRegistry registry = new DesktopElementRegistry();
        Long conversationId = 1003L;
        registry.put(conversationId, List.of());
        assertEquals("空清单：编号 1 → null", null, registry.byNumber(conversationId, 1));
        assertEquals("空清单：按名查找 → 空", 0, registry.byName(conversationId, "任意", null).size());
        assertTrue("空清单：快照仍可读（不返回 null）", registry.get(conversationId) != null);
    }

    // ==================== 断言辅助 ====================

    private static void assertTrue(String name, boolean condition) {
        if (condition) {
            passed++;
            System.out.println("  [PASS] " + name);
        } else {
            failed++;
            System.out.println("  [FAIL] " + name);
        }
    }

    private static void assertEquals(String name, Object expected, Object actual) {
        boolean ok = expected == null ? actual == null : expected.equals(actual);
        if (ok) {
            passed++;
            System.out.println("  [PASS] " + name);
        } else {
            failed++;
            System.out.println("  [FAIL] " + name + "  期望=" + expected + " 实际=" + actual);
        }
    }
}
