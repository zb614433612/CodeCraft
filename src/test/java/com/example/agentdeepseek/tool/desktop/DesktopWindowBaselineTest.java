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
    @DisplayName("基准校验：±8px 容差不误判（窗口阴影/抖动不算移动）")
    void geometryTolerance() {
        CaptureContext ctx = windowCtx(1001, 595, 98, 873, 751);
        DesktopWindowBaseline.CheckResult within = DesktopWindowBaseline.check(
                ctx, List.of(win(1001, 599, 98, 873, 751, false, false)));
        assertEquals(DesktopWindowBaseline.Status.VALID, within.status(), "+4px 在容差内应判有效");

        assertTrue(DesktopWindowBaseline.sameBounds(new Rectangle(0, 0, 10, 10), new Rectangle(8, 0, 10, 10)));
        assertFalse(DesktopWindowBaseline.sameBounds(new Rectangle(0, 0, 10, 10), new Rectangle(9, 0, 10, 10)));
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
}
