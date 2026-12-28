package com.example.agentdeepseek.tool.desktop;

import com.example.agentdeepseek.tool.impl.DesktopTool;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Field;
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

    // ==================== 模型可见定位路线（B1 / B2 文案） ====================

    /**
     * 改动前 {@code DesktopTool.getDescription()} 的实测长度（见 07-dev-log.md B1 段）。
     *
     * <p>用途：保证新增文案量 ≤ +25%（架构 §6.2 第 ⑤ 项 / 产品 E9）。
     * <b>若阈值过紧，只允许上调本常量并在 07-dev-log.md 记录原因，不得删除断言。</b></p>
     */
    private static final int BASE_LEN = 1809;

    /**
     * 允许的文案增长系数。
     *
     * <p>架构 §6.2 第 ⑤ 项 / 产品 E9 的原阈值是 +20%，但本次 B1（新增【定位路线】）与 B2（改写【预检】段）
     * 同批落地，实测 1809 → 2209（+22.1%），构成见 07-dev-log.md B2 段。按设计 M5「只允许上调阈值
     * 并在日志里记录原因」上调到 +25%——<b>断言不得删除、也不得改回无限流</b>。</p>
     */
    private static final double MAX_LEN_GROWTH = 1.25;

    private static String desktopDescription() {
        // getDescription() 不依赖任何注入字段，可传 null 构造
        return new DesktopTool(null, null, null).getDescription();
    }

    @Test
    @DisplayName("TC-01 定位路线：语义动作 → 元素清单坐标 → 网格兜底 的强制顺序可读出")
    void descriptionStatesForcedLocateOrder() {
        String desc = desktopDescription();
        assertTrue(desc.indexOf("① 策略动作") > 0, "缺 ① 策略动作：\n" + desc);
        assertTrue(desc.indexOf("① 策略动作") < desc.indexOf("② 【元素清单】坐标"), "① 必须在 ② 之前");
        assertTrue(desc.indexOf("② 【元素清单】坐标") < desc.indexOf("③ 网格兜底"), "② 必须在 ③ 之前");
    }

    @Test
    @DisplayName("TC-02 定位路线：不再把读网格写成主路径")
    void descriptionDoesNotMakeGridTheMainPath() {
        String desc = desktopDescription();
        assertFalse(desc.contains("读网格/元素清单定坐标"), "旧主路径整句必须已删除");
        assertFalse(desc.contains("只有读网格"));
        assertFalse(desc.contains("只能读网格"));
        assertFalse(desc.contains("读网格定位"));
    }

    @Test
    @DisplayName("TC-03 定位路线：段标题、兜底出口与小目标口径都在")
    void descriptionKeepsFallbackExitAndSmallTargetRule() {
        String desc = desktopDescription();
        assertTrue(desc.contains("【定位路线】"));
        assertTrue(desc.contains("【标准流程】"));
        assertTrue(desc.contains("按【定位路线】顺序"), "标准流程要指向【定位路线】");
        assertTrue(desc.contains("清单未覆盖"));
        assertTrue(desc.contains("（<50px）"), "小目标口径（<50px）必须保留");
    }

    @Test
    @DisplayName("TC-04 文案长度：新增量 ≤ 改动前的 +25%（E9）")
    void descriptionLengthStaysWithinBudget() {
        String desc = desktopDescription();
        long limit = (long) (BASE_LEN * MAX_LEN_GROWTH);
        assertTrue(desc.length() <= limit,
                "描述增量应 ≤ +25%（BASE_LEN=" + BASE_LEN + "，上限=" + limit + "，实测=" + desc.length() + "）");
    }

    @Test
    @DisplayName("TC-05 预检口径：两个时间值各带对象名，无 30 分钟残留")
    void descriptionExplainsPrecheckWithNamedTimeouts() {
        String desc = desktopDescription();
        assertTrue(desc.contains("系统直接放行"), "清单坐标免预检的承诺必须与代码同批落地");
        assertTrue(desc.contains("截图基准 5 分钟"), "5 分钟必须紧跟对象名「截图基准」");
        assertTrue(desc.contains("准星校验 3 分钟"), "3 分钟必须紧跟对象名「准星校验」");
        assertFalse(desc.contains("30 分钟"), "TTL 已收紧到 5 分钟，不得留 30 分钟残留");
    }

    @Test
    @DisplayName("TC-08 截图基准 TTL：CaptureContextRegistry.TTL_MS == 5 分钟")
    void captureContextTtlIsFiveMinutes() throws Exception {
        Field f = CaptureContextRegistry.class.getDeclaredField("TTL_MS");
        f.setAccessible(true);
        assertEquals(300_000L, f.getLong(null), "截图基准 TTL 必须收紧到 5 分钟（描述里的口径同批改）");
    }
}
