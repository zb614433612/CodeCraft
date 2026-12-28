package com.example.agentdeepseek.tool.desktop;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.awt.Rectangle;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 窗口级抽象（枚举解析 / 窗口基准校验 / 清单渲染）的单元测试。
 *
 * <p>这些逻辑全是「改错了不会报错、只会让模型点错地方」的那类：窗口编号错位、
 * 窗口挪了却判成有效、清单把最小化窗口标成可截图——所以逐条钉死。</p>
 */
class DesktopWindowBaselineTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private static DesktopWindow win(long hwnd, int x, int y, int w, int h,
                                     boolean minimized, boolean foreground) {
        return new DesktopWindow(hwnd, "记事本", "Notepad", 100, "notepad",
                x, y, w, h, minimized, foreground);
    }

    private static CaptureContext windowCtx(long hwnd, int x, int y, int w, int h) {
        return new CaptureContext(x, y, w, h, w, h, "file-1", System.currentTimeMillis(),
                hwnd, "记事本", x, y, w, h);
    }

    // ==================== 窗口枚举 JSON 解析 ====================

    @Test
    @DisplayName("枚举解析：hwnd/标题/进程/矩形/最小化/前台全部透传")
    void parsesWindowListJson() throws Exception {
        String json = "{\"total\":315,\"capped\":false,\"windows\":[{"
                + "\"hwnd\":264294,\"title\":\"key - 记事本\",\"cls\":\"Notepad\",\"pid\":17148,\"proc\":\"notepad\","
                + "\"x\":595,\"y\":98,\"w\":873,\"h\":751,\"minimized\":false,\"foreground\":true}]}";
        DesktopWindowEnumerator.WindowList list =
                DesktopWindowEnumerator.parse(MAPPER.readTree(json));
        assertEquals(1, list.windows().size());
        assertTrue(list.ok());
        assertEquals(315, list.total());
        DesktopWindow w = list.byNumber(1);
        assertNotNull(w);
        assertEquals(264294L, w.hwnd());
        assertEquals("key - 记事本", w.title());
        assertEquals("notepad", w.processName());
        assertEquals(873, w.width());
        assertTrue(w.foreground());
        assertFalse(w.minimized());
        assertTrue(w.usable());
        assertEquals(1031, w.centerX(), "中心点 = x + 宽/2 = 595 + 436");
        assertEquals(473, w.centerY(), "中心点 = y + 高/2 = 98 + 375");
    }

    @Test
    @DisplayName("枚举解析：编号越界 / 空清单返回 null；脏节点被跳过")
    void windowListLookupAndDirtyData() throws Exception {
        String json = "{\"windows\":[{\"hwnd\":0,\"title\":\"\"},{\"hwnd\":7,\"title\":\"A\",\"w\":10,\"h\":10}]}";
        DesktopWindowEnumerator.WindowList list =
                DesktopWindowEnumerator.parse(MAPPER.readTree(json));
        assertEquals(1, list.windows().size(), "hwnd=0 且无标题的脏节点应被跳过");
        assertEquals("A", list.byNumber(1).title());
        assertNull(list.byNumber(0), "编号 0 越界");
        assertNull(list.byNumber(2), "编号越界");
        assertEquals(7L, list.byHwnd(7).hwnd());
        assertNull(list.byHwnd(9999));

        DesktopWindowEnumerator.WindowList empty = DesktopWindowEnumerator.parse(MAPPER.readTree("{}"));
        assertTrue(empty.windows().isEmpty());
    }

    // ==================== 窗口基准校验 ====================

    @Test
    @DisplayName("基准校验：非窗口级截图 → NOT_WINDOW_SCOPED（不校验）")
    void plainCaptureIsNotWindowScoped() {
        CaptureContext plain = new CaptureContext(0, 0, 1920, 1080, 1920, 1080, "f", System.currentTimeMillis());
        DesktopWindowBaseline.CheckResult result = DesktopWindowBaseline.check(plain, List.of(win(1, 0, 0, 100, 100, false, true)));
        assertEquals(DesktopWindowBaseline.Status.NOT_WINDOW_SCOPED, result.status());
        assertTrue(result.valid());
        assertFalse(plain.isWindowScoped());
    }

    @Test
    @DisplayName("基准校验：窗口没动 → VALID")
    void windowUnchangedIsValid() {
        CaptureContext ctx = windowCtx(1001, 595, 98, 873, 751);
        DesktopWindowBaseline.CheckResult result =
                DesktopWindowBaseline.check(ctx, List.of(win(1001, 595, 98, 873, 751, false, false)));
        assertEquals(DesktopWindowBaseline.Status.VALID, result.status());
        assertTrue(result.valid());
        assertNull(DesktopWindowBaseline.buildInvalidText(ctx, result));
    }

    @Test
    @DisplayName("基准校验：窗口被移动/改尺寸 → MOVED（旧坐标已指向别处）")
    void windowMovedIsInvalid() {
        CaptureContext ctx = windowCtx(1001, 595, 98, 873, 751);
        // 移动 200 像素
        DesktopWindowBaseline.CheckResult moved = DesktopWindowBaseline.check(
                ctx, List.of(win(1001, 795, 98, 873, 751, false, false)));
        assertEquals(DesktopWindowBaseline.Status.MOVED, moved.status());
        assertFalse(moved.valid());
        String text = DesktopWindowBaseline.buildInvalidText(ctx, moved);
        assertNotNull(text);
        assertTrue(text.contains("窗口已变化"));
        assertTrue(text.contains("重新调用 desktop(action=capture, window=N)"), "必须给出重截图的明确指引");

        // 改尺寸也应判失效
        DesktopWindowBaseline.CheckResult resized = DesktopWindowBaseline.check(
                ctx, List.of(win(1001, 595, 98, 1200, 751, false, false)));
        assertEquals(DesktopWindowBaseline.Status.MOVED, resized.status());
    }

    @Test
    @DisplayName("基准校验：窗口已关闭 / 已最小化 → GONE")
    void windowGoneOrMinimizedIsInvalid() {
        CaptureContext ctx = windowCtx(1001, 595, 98, 873, 751);

        DesktopWindowBaseline.CheckResult closed = DesktopWindowBaseline.check(ctx, List.of());
        assertEquals(DesktopWindowBaseline.Status.GONE, closed.status());
        assertTrue(DesktopWindowBaseline.buildInvalidText(ctx, closed).contains("已关闭或已最小化"));

        DesktopWindowBaseline.CheckResult min = DesktopWindowBaseline.check(
                ctx, List.of(win(1001, -32000, -32000, 160, 28, true, false)));
        assertEquals(DesktopWindowBaseline.Status.GONE, min.status());
    }

    @Test
    @DisplayName("TC-20 容差 1px：偏移 1px 通过、2px 判已移动")
    void geometryToleranceIsOnePixel() {
        assertEquals(1, DesktopWindowBaseline.GEOMETRY_TOLERANCE,
                "容差必须是 1：写 0 会把静止窗口误拒，写 ≥2 则 2px 用例不过");
        CaptureContext ctx = windowCtx(1001, 595, 98, 873, 751);
        assertEquals(DesktopWindowBaseline.Status.VALID, DesktopWindowBaseline.check(
                ctx, List.of(win(1001, 596, 98, 873, 751, false, false))).status(), "X +1px 在容差内");
        assertEquals(DesktopWindowBaseline.Status.VALID, DesktopWindowBaseline.check(
                ctx, List.of(win(1001, 595, 99, 873, 751, false, false))).status(), "Y +1px 在容差内");
        assertEquals(DesktopWindowBaseline.Status.VALID, DesktopWindowBaseline.check(
                ctx, List.of(win(1001, 595, 98, 874, 751, false, false))).status(), "宽 +1px 在容差内");
        assertEquals(DesktopWindowBaseline.Status.VALID, DesktopWindowBaseline.check(
                ctx, List.of(win(1001, 595, 98, 873, 752, false, false))).status(), "高 +1px 在容差内");
        assertEquals(DesktopWindowBaseline.Status.MOVED, DesktopWindowBaseline.check(
                ctx, List.of(win(1001, 597, 98, 873, 751, false, false))).status(), "X +2px 超出容差");
        assertEquals(DesktopWindowBaseline.Status.MOVED, DesktopWindowBaseline.check(
                ctx, List.of(win(1001, 595, 98, 875, 751, false, false))).status(), "宽 +2px 超出容差");

        assertTrue(DesktopWindowBaseline.sameBounds(new Rectangle(0, 0, 10, 10), new Rectangle(1, 0, 10, 10)));
        assertFalse(DesktopWindowBaseline.sameBounds(new Rectangle(0, 0, 10, 10), new Rectangle(2, 0, 10, 10)));
    }

    @Test
    @DisplayName("窗口矩形：可截图判定（最小化 / 零尺寸不可用）")
    void usableFlag() {
        assertTrue(win(1, 0, 0, 100, 100, false, false).usable());
        assertFalse(win(1, 0, 0, 100, 100, true, false).usable(), "最小化窗口不可截图");
        assertFalse(win(1, 0, 0, 0, 100, false, false).usable(), "零宽不可用");
    }

    @Test
    @DisplayName("CaptureContext 窗口字段：窗口级上下文带出窗口矩形，兼容旧 8 参构造")
    void captureContextWindowFields() {
        CaptureContext ctx = windowCtx(1001, 595, 98, 873, 751);
        assertTrue(ctx.isWindowScoped());
        assertEquals(1001L, ctx.windowHwnd());
        assertEquals(new Rectangle(595, 98, 873, 751), ctx.windowBounds());

        CaptureContext plain = new CaptureContext(0, 0, 1920, 1080, 1920, 1080, "f", 1L);
        assertFalse(plain.isWindowScoped());
        assertEquals("", plain.windowTitle());
        assertEquals(new Rectangle(0, 0, 1920, 1080), plain.windowBounds());
    }

    @Test
    @DisplayName("窗口基准上下文构造：窗口截图带窗口信息，普通截图不带")
    void buildCaptureContextFromWindow() {
        DesktopWindow w = win(1001, 595, 98, 873, 751, false, false);
        CaptureContext ctx = new CaptureContext(595, 98, 873, 751, 873, 751, "file-1",
                System.currentTimeMillis(), w.hwnd(), w.title(),
                w.x(), w.y(), w.width(), w.height());
        assertEquals(1001L, ctx.windowHwnd());
        assertEquals("记事本", ctx.windowTitle());
        assertEquals(595, ctx.windowX());
    }

    // ==================== 校验不可用（UNAVAILABLE，B2） ====================

    @Test
    @DisplayName("TC-23 校验不可用：走显式分支，前缀正确且不误报「已关闭或已最小化」")
    void unavailableStatusHasItsOwnWording() {
        CaptureContext ctx = windowCtx(1001, 595, 98, 873, 751);

        String direct = DesktopWindowBaseline.buildUnavailableText(ctx, "enum failed");
        assertTrue(direct.startsWith("【窗口基准校验失败】"), "前缀必须是【窗口基准校验失败】：" + direct);
        assertFalse(direct.contains("已关闭或已最小化"), "枚举失败不得报成窗口被关掉");
        assertTrue(direct.contains("action=windows"), "必须给重新枚举的出口");
        assertTrue(direct.contains("action=capture, window=N"), "必须给重新截图的出口");
        assertTrue(direct.contains("全屏"), "必须有「改用全屏」第三条出口（否则枚举长期失效即死路）");

        String viaInvalid = DesktopWindowBaseline.buildInvalidText(ctx,
                new DesktopWindowBaseline.CheckResult(DesktopWindowBaseline.Status.UNAVAILABLE, null));
        assertNotNull(viaInvalid, "UNAVAILABLE 不得被当成 valid 而返回 null");
        assertTrue(viaInvalid.startsWith("【窗口基准校验失败】"), "UNAVAILABLE 不得落进 GONE 兜底支");
        assertFalse(viaInvalid.contains("已关闭或已最小化"));
        assertTrue(viaInvalid.contains("全屏"));
    }

    @Test
    @DisplayName("TC-24 校验不可用文案：error 摘要单行且截断，三个出口不被挤掉")
    void unavailableTextSanitisesLongError() {
        StringBuilder longError = new StringBuilder();
        for (int i = 0; i < 8; i++) {
            longError.append("line").append(i).append(": a very long script failure message\r\n");
        }
        String text = DesktopWindowBaseline.buildUnavailableText(windowCtx(1001, 595, 98, 873, 751),
                longError.toString());
        assertEquals(2, text.split("\n").length, "文案应只有两行（原因段 + 下一步段），error 不得带换行");
        int start = text.indexOf("窗口枚举失败：");
        assertTrue(start > 0, "缺少枚举失败原因段");
        start += "窗口枚举失败：".length();
        int end = text.indexOf("）", start);
        assertTrue(end > start, "原因段未闭合");
        assertTrue(end - start <= 120, "error 摘要应 ≤120 字符，实际=" + (end - start));
        assertTrue(text.contains("action=windows"));
        assertTrue(text.contains("action=capture, window=N"));
        assertTrue(text.contains("全屏"));
    }

    // ==================== 矩形口径（frame，B3） ====================

    private static DesktopWindow winFrame(long hwnd, int x, int y, int w, int h, String frame) {
        return new DesktopWindow(hwnd, "记事本", "Notepad", 100, "notepad",
                x, y, w, h, false, false, 96, frame);
    }

    private static CaptureContext windowCtxFrame(long hwnd, int x, int y, int w, int h, String frame) {
        return new CaptureContext(x, y, w, h, w, h, "file-1", System.currentTimeMillis(),
                hwnd, "记事本", x, y, w, h, 96, frame);
    }

    @Test
    @DisplayName("TC-21 矩形口径不一致即判已移动（数值碰巧相等也要拒）；空串视作 rect")
    void frameMismatchIsMoved() {
        CaptureContext dwmCtx = windowCtxFrame(1001, 595, 98, 873, 751, "dwm");
        // 数值完全相同，但一侧 dwm 一侧 rect（或空串）→ 必须拒：口径变了基准就变了
        assertEquals(DesktopWindowBaseline.Status.MOVED, DesktopWindowBaseline.check(
                dwmCtx, List.of(win(1001, 595, 98, 873, 751, false, false))).status(),
                "dwm 基准 vs 空串(rect) 窗口：数值相同也要判 MOVED");
        assertEquals(DesktopWindowBaseline.Status.MOVED, DesktopWindowBaseline.check(
                dwmCtx, List.of(winFrame(1001, 595, 98, 873, 751, "rect"))).status());
        assertEquals(DesktopWindowBaseline.Status.VALID, DesktopWindowBaseline.check(
                dwmCtx, List.of(winFrame(1001, 595, 98, 873, 751, "dwm"))).status(), "口径一致才有效");
        assertEquals(DesktopWindowBaseline.Status.VALID, DesktopWindowBaseline.check(
                windowCtxFrame(1001, 595, 98, 873, 751, ""),
                List.of(winFrame(1001, 595, 98, 873, 751, "rect"))).status(), "空串与 rect 同口径");
    }

    @Test
    @DisplayName("TC-22 口径变化文案：不打印数值对比行，但有重截出口")
    void frameChangeWordingHasNoNumericComparison() {
        CaptureContext dwmCtx = windowCtxFrame(1001, 595, 98, 873, 751, "dwm");
        DesktopWindow now = winFrame(1001, 595, 98, 873, 751, "rect");
        DesktopWindowBaseline.CheckResult result = DesktopWindowBaseline.check(dwmCtx, List.of(now));
        assertEquals(DesktopWindowBaseline.Status.MOVED, result.status());
        String text = DesktopWindowBaseline.buildInvalidText(dwmCtx, result);
        assertNotNull(text);
        assertTrue(text.contains("口径"), "要说清是矩形取值口径变了：" + text);
        assertFalse(text.contains("位置或尺寸"), "不得说成位置/尺寸变了（数值其实一样）");
        assertFalse(text.contains("→ 现在"), "口径变化时不打印数值对比行");
        assertTrue(text.contains("desktop(action=capture, window=N)"), "必须给重截出口");
    }

    @Test
    @DisplayName("TC-30 未回归：DPI 变化仍只讲 DPI，不被口径分支吃掉")
    void dpiChangeWordingStaysIntact() {
        CaptureContext ctx = windowCtxFrame(1001, 595, 98, 873, 751, "dwm");
        DesktopWindow now = new DesktopWindow(1001, "记事本", "Notepad", 100, "notepad",
                595, 98, 873, 751, false, false, 144, "dwm");
        DesktopWindowBaseline.CheckResult result = DesktopWindowBaseline.check(ctx, List.of(now));
        assertEquals(DesktopWindowBaseline.Status.MOVED, result.status(), "DPI 变了也判失效");
        String text = DesktopWindowBaseline.buildInvalidText(ctx, result);
        assertTrue(text.contains("显示缩放（DPI）"), "DPI 分支话术应保留：" + text);
        assertFalse(text.contains("口径"), "口径分支不得吃掉 DPI 分支");
    }

    @Test
    @DisplayName("TC-26 兼容构造与口径存取：11/12/13 参窗口、15/16 参上下文，null 规范化为空串")
    void compatConstructorsAndFrameKind() {
        DesktopWindow w11 = new DesktopWindow(7L, "t", "", 0, "", 0, 0, 10, 10, false, false);
        DesktopWindow w12 = new DesktopWindow(7L, "t", "", 0, "", 0, 0, 10, 10, false, false, 144);
        DesktopWindow w13 = new DesktopWindow(7L, "t", "", 0, "", 0, 0, 10, 10, false, false, 144, "dwm");
        assertEquals("rect", w11.frameKind(), "11 参（无 frame）→ rect");
        assertEquals("rect", w12.frameKind(), "12 参（无 frame）→ rect");
        assertEquals("dwm", w13.frameKind());
        assertEquals("", w11.frame(), "无 frame 时记空串");

        DesktopWindow wNull = new DesktopWindow(7L, "t", "", 0, "", 0, 0, 10, 10, false, false, 144, null);
        assertEquals("", wNull.frame(), "null 规范化为空串（不 NPE）");
        assertEquals("rect", wNull.frameKind());

        CaptureContext c15 = new CaptureContext(0, 0, 100, 100, 100, 100, "f", 1L, 9L, "t", 0, 0, 100, 100, 96);
        assertEquals("rect", c15.windowFrameKind());
        assertEquals("", c15.windowFrame());
        CaptureContext c16 = new CaptureContext(0, 0, 100, 100, 100, 100, "f", 1L, 9L, "t", 0, 0, 100, 100, 96, "dwm");
        assertEquals("dwm", c16.windowFrameKind());
        CaptureContext cNull = new CaptureContext(0, 0, 100, 100, 100, 100, "f", 1L, 9L, "t", 0, 0, 100, 100, 96, null);
        assertEquals("", cNull.windowFrame());
        assertEquals("rect", cNull.windowFrameKind());
    }

    @Test
    @DisplayName("TC-27 枚举解析 frame：缺字段默认空串（→rect），有字段原值透传")
    void windowListParsesFrame() throws Exception {
        String json = "{\"windows\":[{\"hwnd\":7,\"title\":\"A\",\"x\":0,\"y\":0,\"w\":100,\"h\":50,\"frame\":\"dwm\"},"
                + "{\"hwnd\":8,\"title\":\"B\",\"x\":0,\"y\":0,\"w\":100,\"h\":50}]}";
        DesktopWindowEnumerator.WindowList list = DesktopWindowEnumerator.parse(MAPPER.readTree(json));
        assertEquals("dwm", list.byNumber(1).frame(), "frame 字段必须真的落到 DesktopWindow 上");
        assertEquals("dwm", list.byNumber(1).frameKind());
        assertEquals("", list.byNumber(2).frame(), "缺 frame 字段 → 空串");
        assertEquals("rect", list.byNumber(2).frameKind(), "空串视作 rect");
    }

    @Test
    @DisplayName("TC-27 逐窗图结果：旧 3 参构造默认 rect，显式 dwm 透传，空白归 rect")
    void windowCaptureResultFrameDefaultsToRect() {
        assertEquals("rect", new DesktopWindowCapture.Result(false, null, "printwindow_failed").frame());
        assertEquals("dwm", new DesktopWindowCapture.Result(true, null, "", "dwm").frame());
        assertEquals("rect", new DesktopWindowCapture.Result(true, null, "", "  ").frame(), "空白 → rect");
        assertEquals("rect", new DesktopWindowCapture.Result(true, null, "", null).frame(), "null → rect");
    }
}
