package com.example.agentdeepseek.tool.impl;

import com.example.agentdeepseek.tool.desktop.CaptureContext;
import com.example.agentdeepseek.tool.desktop.DesktopWindow;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.awt.Rectangle;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 截图上下文时间戳的时序不变量（TC-18）。
 *
 * <p><b>为什么单独一条</b>：预检放行判定（{@code DesktopElementCoverage}）要求「元素快照不得比坐标基准旧」。
 * 同一次 capture 里两者由两次独立写入产生——如果 ctx 的时间戳取自快照写入<b>之后</b>，
 * 判据会恒为「快照更旧」→ 放行永不生效，而单测里用人工构造的相等时间戳仍然全绿。
 * 所以这里直接钉住形参与语句顺序。</p>
 *
 * <p><b>为什么放在这个包</b>：{@code ScreenCaptureTool.buildCaptureContext} 是包可见静态方法，
 * 跨包调不到（被测类在 {@code tool.impl}）。</p>
 */
class ScreenCaptureContextTimingTest {

    private static final String SOURCE =
            "src/main/java/com/example/agentdeepseek/tool/impl/ScreenCaptureTool.java";

    @Test
    @DisplayName("TC-18a 坐标基准使用调用方传入的时间戳（不再自己取一次 now）")
    void buildCaptureContextUsesGivenEpoch() {
        Rectangle target = new Rectangle(0, 0, 800, 600);
        CaptureContext plain = ScreenCaptureTool.buildCaptureContext(target, 800, 600, "file-1", null, 1234L);
        assertEquals(1234L, plain.capturedAtEpochMs(), "无窗口分支必须用传入的时间戳");

        DesktopWindow window = new DesktopWindow(100L, "记事本", "Notepad", 1, "notepad",
                0, 0, 800, 600, false, true, 96);
        CaptureContext windowed = ScreenCaptureTool.buildCaptureContext(target, 800, 600, "file-1", window, 5678L);
        assertEquals(5678L, windowed.capturedAtEpochMs(), "窗口分支必须用传入的时间戳");
        assertEquals(100L, windowed.windowHwnd(), "窗口信息不受时间戳形参影响");
    }

    @Test
    @DisplayName("TC-18b 源码时序：snapshotAt 取自元素快照写入之前，且坐标基准用它")
    void snapshotTimestampIsTakenBeforeElementPut() throws Exception {
        String src = Files.readString(Path.of(SOURCE), StandardCharsets.UTF_8);
        int take = src.indexOf("long snapshotAt = System.currentTimeMillis()");
        int put = src.indexOf("elementRegistry.put(conversationId, elementSnapshotId, elements)");
        int used = src.indexOf("asset.getFileId(), targetWindow, snapshotAt)");
        assertTrue(take > 0, "找不到 snapshotAt 的取值语句");
        assertTrue(put > 0, "找不到 elementRegistry.put(...)");
        assertTrue(used > 0, "坐标基准没有使用 snapshotAt（buildCaptureContext 调用点应传 snapshotAt）");
        assertTrue(take < put,
                "snapshotAt 必须在元素快照写入之前取；否则 ctx 时间戳晚于快照 → 放行判据恒不成立（AC2 静默失效）");
    }

    @Test
    @DisplayName("BUG-01 / RT-04 预检刷新基准：reuse 原 ctx 的 capturedAtEpochMs（不再取 now）")
    void verifyPreviewReusesBaselineTimestamp() throws Exception {
        String src = Files.readString(Path.of(SOURCE), StandardCharsets.UTF_8);
        int preview = src.indexOf("public String renderVerifyPreview(");
        assertTrue(preview > 0, "找不到 renderVerifyPreview");
        int put = src.indexOf("captureContextRegistry.put(conversationId, new CaptureContext(", preview);
        assertTrue(put > preview, "renderVerifyPreview 里找不到刷新 ctx 的 put");
        String block = src.substring(put, Math.min(src.length(), put + 800));
        assertTrue(block.contains("ctx.capturedAtEpochMs()"),
                "刷新基准时必须复用原 ctx 的 capturedAtEpochMs（否则 BUG-01 回归：逐点预检）");
        assertFalse(block.contains("System.currentTimeMillis()"),
                "刷新基准时不得再取 now：快照比基准旧 → 同一清单的其它坐标全被逐点预检");
        assertTrue(block.contains("ctx.windowFrame()"),
                "刷新基准时必须带上原 ctx 的 windowFrame（否则窗口级基准会变成 rect → frame 短路误判「口径变化」）");
    }
}
