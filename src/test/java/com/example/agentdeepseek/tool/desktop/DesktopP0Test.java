package com.example.agentdeepseek.tool.desktop;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 桌面自动化 P0 批次的纯逻辑单元测试。
 *
 * <p>覆盖点（都是「改错了不会报错、只会悄悄退化」的地方）：</p>
 * <ol>
 *   <li>元素快照标识：写进快照、被新快照覆盖、无快照返回空串。</li>
 *   <li>UIA 输出解析：snapshotId 字段容错（缺失 / 非对象 / null）。</li>
 *   <li>坐标 clamp：1000 必须落在区域内（不能到右/下边界外一个像素）。</li>
 *   <li>窗口基准：DPI 变了要判失效；DPI 未知时不做 DPI 校验。</li>
 *   <li>用户空闲门禁：够空闲直接放行、不够就等、等超时放弃、读数不可用时放行。</li>
 *   <li>落点遮挡短码识别。</li>
 *   <li>窗口枚举 JSON 的 dpi 字段透传（缺失默认 0）。</li>
 * </ol>
 */
class DesktopP0Test {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    // ==================== 元素快照标识 ====================

    @Test
    @DisplayName("元素登记表：快照标识随 put 写入，新 put 覆盖旧标识")
    void registryCarriesSnapshotIdAndOverwritesOnNewPut() {
        DesktopElementRegistry registry = new DesktopElementRegistry();
        registry.put(1L, "snap-a",
                List.of(new DetectedElement("确定", "Button", 10, 20, 80, 30, true, "ok", "invoke")));
        assertEquals("snap-a", registry.snapshotIdOf(1L));
        assertEquals("确定", registry.byNumber(1L, 1).name());

        registry.put(1L, "snap-b",
                List.of(new DetectedElement("取消", "Button", 100, 20, 80, 30, true, "cancel", "invoke")));
        assertEquals("snap-b", registry.snapshotIdOf(1L), "新快照覆盖旧快照标识");
        assertEquals("取消", registry.byNumber(1L, 1).name());

        // 旧签名不带快照标识 → 空串（语义动作退回归按线索匹配）
        registry.put(1L, List.of(new DetectedElement("保存", "Button", 0, 0, 10, 10)));
        assertEquals("", registry.snapshotIdOf(1L));

        assertEquals("", registry.snapshotIdOf(999L), "无快照 → 空串");
        assertEquals("", registry.snapshotIdOf(null), "null 会话 → 空串");
    }

    @Test
    @DisplayName("UIA 输出解析：snapshotId 缺失 / 非对象 / null 一律空串")
    void parsesSnapshotIdFromDetectorJson() throws Exception {
        JsonNode withId = MAPPER.readTree("{\"snapshotId\":\"abc123\",\"elements\":[]}");
        assertEquals("abc123", UiaElementDetector.parseSnapshotId(withId));
        assertEquals("", UiaElementDetector.parseSnapshotId(MAPPER.readTree("{\"elements\":[]}")));
        assertEquals("", UiaElementDetector.parseSnapshotId(MAPPER.readTree("[]")));
        assertEquals("", UiaElementDetector.parseSnapshotId(null));
    }

    @Test
    @DisplayName("检测结果：新工厂方法带 snapshotId，旧工厂方法为空串")
    void detectionResultCarriesSnapshotId() {
        ElementDetectionResult ok = ElementDetectionResult.of(
                List.of(new DetectedElement("A", "Button", 0, 0, 10, 10)), 10, 10, false, "", "snap-1");
        assertEquals("snap-1", ok.snapshotId());
        assertEquals("", ElementDetectionResult.of(List.of(), 0, 0, false, "").snapshotId());
        assertEquals("", ElementDetectionResult.failed("x").snapshotId());
        assertEquals("", ElementDetectionResult.unsupported("x").snapshotId());
    }

    // ==================== 坐标 clamp ====================

    @Test
    @DisplayName("归一化坐标：1000 必须落在区域右侧/下侧内（不能到边界外一像素）")
    void normToScreenClampsToAreaInside() {
        CaptureContext ctx = new CaptureContext(0, 0, 1920, 1080, 1920, 1080, "f", 1L);
        assertEquals(0, ctx.normToScreenX(0));
        assertEquals(0, ctx.normToScreenY(0));
        assertEquals(1919, ctx.normToScreenX(1000));
        assertEquals(1079, ctx.normToScreenY(1000));
        assertEquals(960, ctx.normToScreenX(500));
        assertEquals(540, ctx.normToScreenY(500));
    }

    // ==================== 窗口基准：DPI ====================

    private static CaptureContext windowCtx(int dpi) {
        return new CaptureContext(0, 0, 800, 600, 800, 600, "f", 1L,
                100L, "记事本", 0, 0, 800, 600, dpi);
    }

    private static DesktopWindow sameWindow(int dpi) {
        return new DesktopWindow(100L, "记事本", "Notepad", 1, "notepad",
                0, 0, 800, 600, false, true, dpi);
    }

    @Test
    @DisplayName("窗口基准：DPI 变了（矩形没变）也判失效")
    void baselineTreatsDpiChangeAsMoved() {
        assertEquals(DesktopWindowBaseline.Status.VALID,
                DesktopWindowBaseline.check(windowCtx(96), List.of(sameWindow(96))).status());
        assertEquals(DesktopWindowBaseline.Status.MOVED,
                DesktopWindowBaseline.check(windowCtx(96), List.of(sameWindow(144))).status());
    }

    @Test
    @DisplayName("窗口基准：DPI 未知（0）时不做 DPI 校验，不误报")
    void baselineIgnoresDpiWhenUnknown() {
        assertEquals(DesktopWindowBaseline.Status.VALID,
                DesktopWindowBaseline.check(windowCtx(0), List.of(sameWindow(144))).status());
        assertEquals(DesktopWindowBaseline.Status.VALID,
                DesktopWindowBaseline.check(windowCtx(96), List.of(sameWindow(0))).status());
    }

    @Test
    @DisplayName("DesktopWindow 兼容构造：DPI 默认 0")
    void windowCompatConstructorDefaultsDpiToZero() {
        DesktopWindow w = new DesktopWindow(7L, "t", "", 0, "", 0, 0, 10, 10, false, false);
        assertEquals(0, w.dpi());
    }

    // ==================== 用户空闲门禁 ====================

    @Test
    @DisplayName("空闲门禁：已足够空闲直接放行")
    void awaitQuietReturnsImmediatelyWhenAlreadyIdle() {
        DesktopUserActivity.WaitResult r = DesktopUserActivity.awaitQuiet(() -> 800L, 500, 1000);
        assertTrue(r.ok());
        assertEquals(800L, r.idleMs());
    }

    @Test
    @DisplayName("空闲门禁：用户刚停手 → 等到够安静再放行")
    void awaitQuietWaitsUntilUserStops() {
        long[] sequence = {100L, 200L, 400L, 700L};
        AtomicInteger index = new AtomicInteger();
        DesktopUserActivity.WaitResult r = DesktopUserActivity.awaitQuiet(
                () -> sequence[Math.min(index.getAndIncrement(), sequence.length - 1)], 500, 2000);
        assertTrue(r.ok());
        assertTrue(r.idleMs() >= 500, "放行时的读数应已达到 quietMs");
    }

    @Test
    @DisplayName("空闲门禁：用户一直在动 → 等超时后拒绝派发")
    void awaitQuietGivesUpWhenUserKeepsTyping() {
        DesktopUserActivity.WaitResult r = DesktopUserActivity.awaitQuiet(() -> 0L, 500, 60);
        assertFalse(r.ok());
        assertEquals("still-active", r.detail());
    }

    @Test
    @DisplayName("空闲门禁：读不到读数（-1）→ 放行，不因探测失败卡死主链")
    void awaitQuietPassesWhenIdleUnavailable() {
        DesktopUserActivity.WaitResult r = DesktopUserActivity.awaitQuiet(() -> -1L, 500, 100);
        assertTrue(r.ok());
        assertEquals(-1L, r.idleMs());
        assertEquals("idle-unavailable", r.detail());
    }

    // ==================== 落点遮挡短码 ====================

    @Test
    @DisplayName("遮挡判定：point_not_in_window / no_target_control 才算遮挡")
    void occlusionReasonsAreRecognised() {
        assertTrue(DesktopBackgroundInput.isOccluded("point_not_in_window"));
        assertTrue(DesktopBackgroundInput.isOccluded("no_target_control"));
        assertFalse(DesktopBackgroundInput.isOccluded("ok"));
        assertFalse(DesktopBackgroundInput.isOccluded("bad_hwnd"));
        assertFalse(DesktopBackgroundInput.isOccluded(""));
        assertFalse(DesktopBackgroundInput.isOccluded(null));
    }

    // ==================== 窗口枚举 dpi ====================

    @Test
    @DisplayName("窗口枚举解析：dpi 字段透传，缺失默认 0")
    void windowListJsonCarriesDpi() throws Exception {
        String json = "{\"windows\":[{\"hwnd\":7,\"title\":\"A\",\"x\":0,\"y\":0,\"w\":100,\"h\":50,\"dpi\":144},"
                + "{\"hwnd\":8,\"title\":\"B\",\"x\":0,\"y\":0,\"w\":100,\"h\":50}]}";
        DesktopWindowEnumerator.WindowList list = DesktopWindowEnumerator.parse(MAPPER.readTree(json));
        assertEquals(144, list.byNumber(1).dpi());
        assertEquals(0, list.byNumber(2).dpi(), "缺 dpi 字段 → 0（未知）");
    }
}
