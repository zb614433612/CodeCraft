package com.example.agentdeepseek.tool.desktop;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 元素清单坐标「已被覆盖」判定（{@link DesktopElementCoverage}）的单元测试。
 *
 * <p>统一夹具：{@code physicalWidth=1000, physicalHeight=1000} → 1 归一化单位 = 1px，
 * 中心容差 {@code tol = max(1, ceil(2 * 1000 / 1000)) = 2px}，断言可写死。</p>
 *
 * <p>这是预检闸门上的<b>放行判据</b>：判宽了等于给目测坐标开后门（精度回退），
 * 所以正例之外必须把「巨型容器 / 相邻元素 / 大元素 / 旧快照 / 越界坐标」五类反例都钉死。</p>
 */
class DesktopElementCoverageTest {

    /** 默认基准时间戳：快照取 10_005（同一次 capture 的真实形态：快照写入略晚于 ctx） */
    private static final long CTX_AT = 10_000L;

    private static CaptureContext ctx() {
        return ctxAt(CTX_AT);
    }

    private static CaptureContext ctxAt(long capturedAtEpochMs) {
        return new CaptureContext(0, 0, 1000, 1000, 1000, 1000, "f", capturedAtEpochMs);
    }

    private static DesktopElementRegistry.ElementSnapshot snap(long capturedAtEpochMs, DetectedElement... elements) {
        return new DesktopElementRegistry.ElementSnapshot("snap", List.of(elements), capturedAtEpochMs);
    }

    private static DetectedElement el(String type, int x, int y, int w, int h) {
        return new DetectedElement("e", type, x, y, w, h);
    }

    @Test
    @DisplayName("TC-09 清单内元素中心 → 放行")
    void elementCenterIsCovered() {
        DetectedElement e = el("Button", 100, 200, 60, 40);   // 中心 (130, 220)
        assertTrue(DesktopElementCoverage.isCovered(ctx(), snap(10_005L, e), 130, 220));
    }

    @Test
    @DisplayName("TC-10 中心 ±2 归一化单位内命中，±3 不命中（X/Y 各用本维容差）")
    void centerToleranceIsTwoUnitsPerAxis() {
        DetectedElement e = el("Button", 100, 200, 60, 40);
        DesktopElementRegistry.ElementSnapshot s = snap(10_005L, e);
        assertTrue(DesktopElementCoverage.isCovered(ctx(), s, 132, 220), "X +2 应命中");
        assertTrue(DesktopElementCoverage.isCovered(ctx(), s, 128, 220), "X -2 应命中");
        assertTrue(DesktopElementCoverage.isCovered(ctx(), s, 130, 222), "Y +2 应命中");
        assertTrue(DesktopElementCoverage.isCovered(ctx(), s, 130, 218), "Y -2 应命中");
        assertFalse(DesktopElementCoverage.isCovered(ctx(), s, 133, 220), "X +3 超出容差");
        assertFalse(DesktopElementCoverage.isCovered(ctx(), s, 130, 223), "Y +3 超出容差");
    }

    @Test
    @DisplayName("TC-11 越界归一化坐标一律不放行（即使 clamp 后会落在边缘元素上）")
    void outOfRangeCoordinatesNeverPass() {
        // 元素贴右下边界：中心 (980, 980)，矩形 [960,1000]×[960,1000]
        DetectedElement edge = el("Pane", 960, 960, 40, 40);
        DesktopElementRegistry.ElementSnapshot s = snap(10_005L, edge);
        assertFalse(DesktopElementCoverage.isCovered(ctx(), s, -1, 500));
        assertFalse(DesktopElementCoverage.isCovered(ctx(), s, 2000, 500));
        assertFalse(DesktopElementCoverage.isCovered(ctx(), s, 500, 2001));
        // 关键：normX=2000 会被 normToScreenX 夹到 999（落在该元素矩形内）——
        // 越界必须在步 0 就被拒，不能靠 clamp 之后的结果碰运气
        assertFalse(DesktopElementCoverage.isCovered(ctx(), s, 2000, 2000),
                "越界坐标不得因 clamp 到边缘元素而误判为已覆盖");
        // 对照：该元素的合法坐标（中心）仍命中
        assertTrue(DesktopElementCoverage.isCovered(ctx(), s, 980, 980));
    }

    @Test
    @DisplayName("TC-12 空清单 / snapshot 为 null / ctx 为 null → 一律不放行且不抛异常")
    void nullAndEmptyInputsAreNeverCovered() {
        DetectedElement e = el("Button", 100, 200, 60, 40);
        assertFalse(assertDoesNotThrow(
                () -> DesktopElementCoverage.isCovered(ctx(), snap(10_005L), 130, 220)), "空清单 → 不放行");
        assertFalse(assertDoesNotThrow(
                () -> DesktopElementCoverage.isCovered(ctx(), null, 130, 220)), "snapshot=null → 不放行");
        assertFalse(assertDoesNotThrow(
                () -> DesktopElementCoverage.isCovered(null, snap(10_005L, e), 130, 220)), "ctx=null → 不放行");
        assertFalse(assertDoesNotThrow(
                () -> DesktopElementCoverage.isCovered(null, null, 130, 220)), "两者都为 null → 不放行");
    }

    @Test
    @DisplayName("TC-13 快照时间戳判据：只拒「更旧」，同一次 capture 的等号/略晚都可放行")
    void snapshotMustNotBeOlderThanBaseline() {
        DetectedElement e = el("Button", 100, 200, 60, 40);
        assertFalse(DesktopElementCoverage.isCovered(ctxAt(10_000L), snap(9_999L, e), 130, 220),
                "跨 capture 的旧快照不得用于放行");
        assertTrue(DesktopElementCoverage.isCovered(ctxAt(10_000L), snap(10_000L, e), 130, 220),
                "等号（同一时刻）放行");
        assertTrue(DesktopElementCoverage.isCovered(ctxAt(10_000L), snap(10_005L, e), 130, 220),
                "同一次 capture：快照写入晚于 ctx 起始时刻，必须放行");
    }

    @Test
    @DisplayName("TC-14 巨型容器：只有中心邻域命中才放行，矩形内任意点不命中")
    void giantContainerOnlyCoversItsCenterNeighborhood() {
        DetectedElement pane = el("Pane", 0, 0, 1000, 1000);   // 中心 (500, 500)
        DesktopElementRegistry.ElementSnapshot s = snap(10_005L, pane);
        assertFalse(DesktopElementCoverage.isCovered(ctx(), s, 100, 100));
        assertFalse(DesktopElementCoverage.isCovered(ctx(), s, 900, 900));
        assertFalse(DesktopElementCoverage.isCovered(ctx(), s, 500, 100), "容器只认中心，不认矩形");
        assertTrue(DesktopElementCoverage.isCovered(ctx(), s, 500, 500));
    }

    @Test
    @DisplayName("TC-15 小元素整块命中（闭区间）；相邻元素之间的缝隙不被吞并")
    void smallTargetWholeRectAndNoEdgeBleed() {
        DetectedElement small = el("Button", 100, 100, 40, 20);   // 中心 (120, 110)
        DesktopElementRegistry.ElementSnapshot s = snap(10_005L, small);
        assertTrue(DesktopElementCoverage.isCovered(ctx(), s, 100, 100), "左上角（含边界）");
        assertTrue(DesktopElementCoverage.isCovered(ctx(), s, 139, 100), "右侧边界内");
        assertTrue(DesktopElementCoverage.isCovered(ctx(), s, 100, 119), "下侧边界内");
        assertTrue(DesktopElementCoverage.isCovered(ctx(), s, 139, 119));
        assertTrue(DesktopElementCoverage.isCovered(ctx(), s, 120, 110), "中心");

        // 相邻两元素 A[0,40] 与 B[60,100]，缝隙 50 处的点不得被任何一方吞并（容差不外扩）
        DetectedElement a = el("Button", 0, 0, 40, 40);    // 中心 (20, 20)
        DetectedElement b = el("Button", 60, 0, 40, 40);   // 中心 (80, 20)
        assertFalse(DesktopElementCoverage.isCovered(ctx(), snap(10_005L, a, b), 50, 20),
                "缝隙里的点不得被判为已覆盖");
    }

    @Test
    @DisplayName("TC-16 大元素只走中心判据（矩形内的非中心点不放行）")
    void largeTargetOnlyMatchesCenterTolerance() {
        DetectedElement big = el("Pane", 100, 100, 200, 100);   // 中心 (200, 150)
        assertFalse(DesktopElementCoverage.isCovered(ctx(), snap(10_005L, big), 250, 150),
                "最长边 200 > 50 → 不走「小目标整块」判据");
        assertTrue(DesktopElementCoverage.isCovered(ctx(), snap(10_005L, big), 200, 150));
    }

    @Test
    @DisplayName("BUG-01 预检刷新后：同一次 capture 的其它清单坐标仍应被放行")
    void previewRefreshKeepsOtherListCoordinatesCovered() {
        long baselineAt = 20_000L;
        DetectedElement a = el("Button", 100, 200, 60, 40);    // 中心 (130, 220)
        DetectedElement b = el("Button", 400, 600, 60, 40);    // 中心 (430, 620)
        DesktopElementRegistry.ElementSnapshot snapshot = snap(baselineAt + 5, a, b);

        // 预检前的基准：两个点都被覆盖
        assertTrue(DesktopElementCoverage.isCovered(ctxAt(baselineAt), snapshot, 130, 220));
        assertTrue(DesktopElementCoverage.isCovered(ctxAt(baselineAt), snapshot, 430, 620));

        // 预检图刷新后的 ctx：图像/标准尺寸/fileId 都换了，但 capturedAtEpochMs 必须仍是原基准时刻
        CaptureContext afterPreview = new CaptureContext(0, 0, 1000, 1000, 1280, 1280, "verify-img", baselineAt);
        assertTrue(DesktopElementCoverage.isCovered(afterPreview, snapshot, 430, 620),
                "预检刷新不得让同一快照的其它清单坐标失去放行资格（BUG-01 / RT-04）");

        // 对照：若把 capturedAtEpochMs 刷成 now，则「快照比基准旧」成立 → 整份清单都不再覆盖（BUG-01 的成因）
        CaptureContext refreshedTooNew = new CaptureContext(0, 0, 1000, 1000, 1280, 1280, "verify-img",
                baselineAt + 50);
        assertFalse(DesktopElementCoverage.isCovered(refreshedTooNew, snapshot, 430, 620),
                "把 capturedAt 刷成 now 就会让 snapshot < ctx → 放行失效（这就是 BUG-01）");
    }
}
