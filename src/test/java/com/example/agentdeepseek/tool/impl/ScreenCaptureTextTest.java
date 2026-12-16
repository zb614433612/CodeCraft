package com.example.agentdeepseek.tool.impl;

import com.example.agentdeepseek.tool.desktop.DetectedElement;
import com.example.agentdeepseek.tool.desktop.ElementDetectionResult;

import java.awt.Rectangle;
import java.util.List;

/**
 * 截图返回文本渲染单元测试（main 方法式，无需 JUnit 容器）。
 *
 * <p>这两个方法是"模型读到的说明书"，写错了不会报错、只会让模型用错工具，所以逐条钉死：</p>
 * <ol>
 *   <li><b>{@link ScreenCaptureTool#buildElementListText}</b>：编号从 1 开始、坐标按截图区域
 *       归一化（0~1000）、能力标注（可免坐标触发 / 可免坐标写入 / 已禁用）必须与实际能力一致——
 *       标注错了模型就会对着不支持的控件调 click_element，拿到一堆失败。</li>
 *   <li><b>{@link ScreenCaptureTool#buildDetectionStatusText}</b>：四种检测状态必须给人话解释，
 *       尤其是 EMPTY 要说明"为什么认不出 + 该怎么办"（自绘界面 / 提权程序 / region 放大），
 *       而不是留白让模型继续瞎猜坐标。</li>
 * </ol>
 *
 * <p>运行方式：</p>
 * <pre>
 * mvn test-compile -DskipTests
 * mvn exec:java "-Dexec.mainClass=com.example.agentdeepseek.tool.impl.ScreenCaptureTextTest" "-Dexec.classpathScope=test"
 * </pre>
 */
public class ScreenCaptureTextTest {

    private static int passed = 0;
    private static int failed = 0;

    public static void main(String[] args) {
        System.out.println("=== ScreenCaptureTextTest 开始 ===");

        // A 组：元素清单渲染
        testEmptyElements();
        testElementListBasics();
        testCapabilitySuffix();
        testClampNormalization();

        // B 组：识别状态文案
        testStatusOk();
        testStatusOkCapped();
        testStatusEmpty();
        testStatusFailed();
        testStatusUnsupported();
        testStatusNull();

        // C 组：状态 + 清单组合段（★ 回归：OCR 兜底时清单不能丢、文案不能自相矛盾）
        testDetectionSectionOcrFallback();
        testDetectionSectionUiaNormal();
        testDetectionSectionEmptyNoOcr();
        testDetectionSectionNull();

        System.out.println("=== 结果：通过 " + passed + " 项，失败 " + failed + " 项 ===");
        if (failed > 0) {
            throw new AssertionError("ScreenCaptureTextTest 存在 " + failed + " 项失败");
        }
    }

    // ==================== A 组：元素清单渲染 ====================

    private static void testEmptyElements() {
        assertEquals("空清单 → 空字符串", "",
                ScreenCaptureTool.buildElementListText(List.of(), new Rectangle(0, 0, 100, 100)));
        assertEquals("null 清单 → 空字符串", "",
                ScreenCaptureTool.buildElementListText(null, new Rectangle(0, 0, 100, 100)));
        assertEquals("null 区域 → 空字符串", "",
                ScreenCaptureTool.buildElementListText(
                        List.of(new DetectedElement("A", "Button", 0, 0, 10, 10)), null));
    }

    private static void testElementListBasics() {
        Rectangle target = new Rectangle(100, 200, 1000, 500);
        List<DetectedElement> elements = List.of(
                new DetectedElement("保存", "Button", 100, 200, 100, 50, true, "btnSave", "invoke"),
                new DetectedElement("搜索", "Edit", 600, 450, 200, 50, true, "search", "value"));
        String text = ScreenCaptureTool.buildElementListText(elements, target);

        assertContains("清单：含标题", text, "【元素清单】");
        assertContains("清单：含数量", text, "2 个可交互元素");
        assertContains("清单：编号从 1 开始", text, "#1「保存」");
        assertContains("清单：第二个编号", text, "#2「搜索」");
        assertContains("清单：含类型", text, "(Button)");
        // 元素 (100,200,100,50) 的中心在区域原点 → 归一化 (50, 50)
        assertContains("清单：中心点归一化正确", text, "→ (50, 50)");
        assertContains("清单：含用法提示", text, "click_element");
        assertContains("清单：提示可写入", text, "set_value");
    }

    private static void testCapabilitySuffix() {
        Rectangle target = new Rectangle(0, 0, 1000, 1000);
        // invoke → 可免坐标触发
        String invokeText = ScreenCaptureTool.buildElementListText(
                List.of(new DetectedElement("A", "Button", 0, 0, 10, 10, true, "", "invoke")), target);
        assertContains("能力标注：invoke → 可免坐标触发", invokeText, "[可免坐标触发]");

        // value → 可免坐标写入
        String valueText = ScreenCaptureTool.buildElementListText(
                List.of(new DetectedElement("B", "Edit", 0, 0, 10, 10, true, "", "value")), target);
        assertContains("能力标注：value → 可免坐标写入", valueText, "[可免坐标写入]");

        // 两者都有 → 叠加
        String bothText = ScreenCaptureTool.buildElementListText(
                List.of(new DetectedElement("C", "Button", 0, 0, 10, 10, true, "", "invoke,value")), target);
        assertContains("能力标注：两者叠加", bothText, "可免坐标触发/可免坐标写入");

        // 禁用 → 标注
        String disabledText = ScreenCaptureTool.buildElementListText(
                List.of(new DetectedElement("D", "Button", 0, 0, 10, 10, false, "", "invoke")), target);
        assertContains("能力标注：禁用", disabledText, "当前已禁用");

        // 无能力 → 元素行上不加标注（保持清单干净）
        // 注意：只能看元素行本身——清单尾部的「标注说明」段固定含 [当前焦点] 等字样，
        // 拿整段文本判 contains("[") 会把说明当成元素标注（batch5 修）。
        String plainText = ScreenCaptureTool.buildElementListText(
                List.of(new DetectedElement("E", "Pane", 0, 0, 10, 10)), target);
        String plainLine = elementLine(plainText, "E");
        assertTrue("能力标注：无能力时元素行不加后缀", plainLine != null && !plainLine.contains("["));
    }

    /** 从元素清单整段文本里取出某个元素所在的那一行（按「名称」匹配；找不到返回 null） */
    private static String elementLine(String text, String name) {
        if (text == null) {
            return null;
        }
        for (String line : text.split("\n")) {
            if (line.contains("「" + name + "」")) {
                return line;
            }
        }
        return null;
    }

    private static void testClampNormalization() {
        // 元素超出截图区域（多显示器/托盘窗口残留）时，归一化坐标必须 clamp 在 0~1000
        Rectangle target = new Rectangle(0, 0, 100, 100);
        String text = ScreenCaptureTool.buildElementListText(
                List.of(new DetectedElement("越界", "Pane", -500, -500, 10, 10)), target);
        assertContains("坐标 clamp：不出现负数", text, "→ (0, 0)");

        String rightText = ScreenCaptureTool.buildElementListText(
                List.of(new DetectedElement("右下", "Pane", 500, 500, 10, 10)), target);
        assertContains("坐标 clamp：不超过 1000", rightText, "→ (1000, 1000)");
    }

    // ==================== B 组：识别状态文案 ====================

    private static void testStatusOk() {
        ElementDetectionResult result = ElementDetectionResult.of(
                List.of(new DetectedElement("A", "Button", 0, 0, 10, 10)), 469, 80, false, "");
        String text = ScreenCaptureTool.buildDetectionStatusText(result);
        assertContains("状态 OK：含正常标识", text, "【元素识别】正常");
        assertContains("状态 OK：含元素数", text, "1 个可交互元素");
        assertTrue("状态 OK：不提示截断", !text.contains("只列出"));
    }

    private static void testStatusOkCapped() {
        ElementDetectionResult result = ElementDetectionResult.of(
                List.of(new DetectedElement("A", "Button", 0, 0, 10, 10)), 469, 139, true, "");
        String text = ScreenCaptureTool.buildDetectionStatusText(result);
        assertContains("状态 OK 截断：说明只列出前 N 个", text, "只列出最靠前的");
        assertContains("状态 OK 截断：给出总数", text, "139");
    }

    private static void testStatusEmpty() {
        ElementDetectionResult result = ElementDetectionResult.of(List.of(), 0, 0, false, "");
        String text = ScreenCaptureTool.buildDetectionStatusText(result);
        assertContains("状态 EMPTY：明说未识别到", text, "未识别到任何可交互元素");
        assertContains("状态 EMPTY：给出自绘界面原因", text, "自绘界面");
        assertContains("状态 EMPTY：给出提权原因", text, "管理员权限");
        assertContains("状态 EMPTY：给出 region 放大建议", text, "region 放大");
    }

    private static void testStatusFailed() {
        String text = ScreenCaptureTool.buildDetectionStatusText(
                ElementDetectionResult.failed("脚本超时（5000ms）"));
        assertContains("状态 FAILED：明说检测失败", text, "检测失败");
        assertContains("状态 FAILED：带原因", text, "脚本超时");
        assertContains("状态 FAILED：说明不代表界面没控件", text, "不代表界面没有控件");
    }

    private static void testStatusUnsupported() {
        String text = ScreenCaptureTool.buildDetectionStatusText(
                ElementDetectionResult.unsupported("当前系统不是 Windows"));
        assertContains("状态 UNSUPPORTED：明说环境不可用", text, "当前环境不可用");
        assertContains("状态 UNSUPPORTED：带原因", text, "不是 Windows");
    }

    private static void testStatusNull() {
        assertEquals("状态 null → 空字符串", "", ScreenCaptureTool.buildDetectionStatusText(null));
    }

    // ==================== C 组：状态 + 清单组合段 ====================

    /**
     * 回归用例：OCR 兜底时必须用「实际展示的清单」（OCR 结果），
     * 而不是 detection 里的空列表 —— 否则图上画了徽标、文本里却没清单，
     * 且"未识别到任何元素"会与"已识别出 N 行文字"自相矛盾。
     */
    private static void testDetectionSectionOcrFallback() {
        Rectangle target = new Rectangle(0, 0, 1000, 1000);
        ElementDetectionResult empty = ElementDetectionResult.of(List.of(), 0, 0, false, "");
        List<DetectedElement> ocrElements = List.of(
                new DetectedElement("Docker", "OcrText", 100, 200, 60, 14));
        String ocrNote = "\n· 【看图识字兜底】UIA 未识别到控件，已用系统 OCR（zh-Hans-CN）识别出 1 行文字";

        String text = ScreenCaptureTool.buildDetectionSection(empty, ocrElements, target, ocrNote);
        assertContains("OCR 兜底：保留兜底说明", text, "【看图识字兜底】");
        assertContains("OCR 兜底：清单仍然输出", text, "#1「Docker」(OcrText)");
        assertTrue("OCR 兜底：不出现「未识别到任何元素」的自相矛盾文案",
                !text.contains("未识别到任何可交互元素"));
        assertTrue("OCR 兜底：不出现 EMPTY 的建议段", !text.contains("region 放大目标区域"));
    }

    private static void testDetectionSectionUiaNormal() {
        Rectangle target = new Rectangle(0, 0, 1000, 1000);
        List<DetectedElement> elements = List.of(
                new DetectedElement("保存", "Button", 100, 200, 100, 50, true, "btnSave", "invoke"));
        ElementDetectionResult ok = ElementDetectionResult.of(elements, 469, 80, false, "");

        String text = ScreenCaptureTool.buildDetectionSection(ok, elements, target, "");
        assertContains("正常流程：状态段在", text, "【元素识别】正常");
        assertContains("正常流程：清单在", text, "#1「保存」");
        assertTrue("正常流程：不出现兜底文案", !text.contains("看图识字兜底"));
    }

    private static void testDetectionSectionEmptyNoOcr() {
        Rectangle target = new Rectangle(0, 0, 1000, 1000);
        ElementDetectionResult empty = ElementDetectionResult.of(List.of(), 0, 0, false, "");

        String text = ScreenCaptureTool.buildDetectionSection(empty, List.of(), target, "");
        assertContains("空且未走 OCR：明说未识别到", text, "未识别到任何可交互元素");
        assertTrue("空且未走 OCR：不输出清单段", !text.contains("【元素清单】"));
    }

    private static void testDetectionSectionNull() {
        assertEquals("未开启检测（detection=null）→ 空字符串", "",
                ScreenCaptureTool.buildDetectionSection(null, List.of(), new Rectangle(0, 0, 10, 10), ""));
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

    private static void assertContains(String name, String text, String expectedPart) {
        boolean ok = text != null && text.contains(expectedPart);
        if (ok) {
            passed++;
            System.out.println("  [PASS] " + name);
        } else {
            failed++;
            System.out.println("  [FAIL] " + name + "  期望包含=" + expectedPart + " 实际=" + text);
        }
    }
}
