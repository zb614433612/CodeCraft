package com.example.agentdeepseek.tool.desktop;

import java.util.List;

/**
 * 坐标「已被元素清单覆盖」判定（纯函数：无 Spring、无 IO、无副作用、不抛异常）。
 *
 * <p><b>为什么需要它</b>：元素清单里打印的坐标是系统按元素矩形中心算出来的（物理像素 → 0~1000 归一化），
 * 模型照抄这种坐标时，点本来就精确落在机器算出的位置上，不必再目测准星校验。本类负责回答
 * 「这个归一化坐标是否已经落在清单里某个元素的中心邻域 / 小元素整块里」，命中即免预检。</p>
 *
 * <p><b>不变量：豁免依据不得比坐标基准旧</b>。放行判定要比较元素快照与
 * {@link CaptureContext} 的时间戳，要求 {@code snapshot.capturedAtEpochMs() >= ctx.capturedAtEpochMs()}；
 * 同一次 capture 内该方向由 {@code ScreenCaptureTool} 保证（ctx 的时间戳取自元素快照写入<b>之前</b>的那一刻），
 * 所以同一次 capture 的清单必然可用，跨 capture 的旧快照一律不放行。</p>
 *
 * <p><b>方向保守</b>：任何 null / 非法 / 越界输入都返回 {@code false}（回退原准星预检）。只有两条强约束
 * 命中才放行：① 落在元素中心 ±{@link #CENTER_TOL_NORM} 归一化单位内；② 落在最长边
 * ≤ {@link #SMALL_TARGET_PX}px 的小元素矩形内（闭区间，<b>不外扩</b>——外扩会让相邻控件互相吞并）。</p>
 */
public final class DesktopElementCoverage {

    /**
     * 命中元素中心点的归一化容差（±2 单位 ≈ ±0.2% 基准宽；1920 宽下约 ±4px）。
     *
     * <p>清单里打印的是归一化整数：物理中心 → 归一化的取整误差 ≤0.5 个单位，模型照抄误差 0~1 个单位，
     * 取 2 个单位既能容纳「照抄 + 取整 + 微调 1 格」，又不会把网格目测的随机读数吸进来。</p>
     */
    public static final int CENTER_TOL_NORM = 2;

    /** 「小目标」最长边阈值（物理像素；与模型可见描述里的「小目标（&lt;50px）」口径一致） */
    public static final int SMALL_TARGET_PX = 50;

    private DesktopElementCoverage() {
    }

    /**
     * 坐标是否已被元素清单覆盖（= 机器算出的坐标，无需准星预检）。
     *
     * @param ctx      最近一次截图上下文（可空）
     * @param snapshot 最近一次元素快照（可空；空清单视为未覆盖）
     * @param normX    归一化 X（0~1000；<b>越界在这里兜底</b>：直接判未覆盖）
     * @param normY    归一化 Y（0~1000）
     * @return true = 放行（免预检）；false = 未覆盖，交回原预检
     */
    public static boolean isCovered(CaptureContext ctx,
                                    DesktopElementRegistry.ElementSnapshot snapshot,
                                    int normX, int normY) {
        // 步 0：非法/越界坐标一律不放行。
        // 必须在换算之前拦：CaptureContext.normToScreenX/Y 会把越界值 clamp 到区域边缘，
        // 若边缘处恰好有元素（或贴着边界的小元素），"夹过去"的点会被误判为已覆盖 → 放行，
        // 那时方向就不保守了。合法性只能在这里兜底，不能推给调用方。
        if (normX < 0 || normX > 1000 || normY < 0 || normY > 1000) {
            return false;
        }
        if (ctx == null || snapshot == null) {
            return false;
        }
        List<DetectedElement> elements = snapshot.elements();
        if (elements == null || elements.isEmpty()) {
            return false;
        }
        // 步 2：豁免依据不得比坐标基准旧（跨 capture 的旧快照不放行）
        if (snapshot.capturedAtEpochMs() < ctx.capturedAtEpochMs()) {
            return false;
        }
        int sx = ctx.normToScreenX(normX);
        int sy = ctx.normToScreenY(normY);
        // X / Y 各用本维容差（不共用同一个像素值：区域可能不是正方形）
        int tolX = Math.max(1, (int) Math.ceil(CENTER_TOL_NORM * ctx.physicalWidth() / 1000.0));
        int tolY = Math.max(1, (int) Math.ceil(CENTER_TOL_NORM * ctx.physicalHeight() / 1000.0));
        for (DetectedElement element : elements) {
            if (element == null || element.width() <= 0 || element.height() <= 0) {
                continue;
            }
            // 4a 中心邻域：巨型容器（覆盖全屏的 Pane/Window）只有中心邻域能命中，
            // 所以"容器覆盖全屏"不会把整屏都算成已覆盖
            if (Math.abs(sx - element.centerX()) <= tolX && Math.abs(sy - element.centerY()) <= tolY) {
                return true;
            }
            // 4b 小目标整块：最长边 ≤ SMALL_TARGET_PX 时，矩形内任意一点都离中心足够近
            if (Math.max(element.width(), element.height()) <= SMALL_TARGET_PX
                    && sx >= element.x() && sx <= element.x() + element.width()
                    && sy >= element.y() && sy <= element.y() + element.height()) {
                return true;
            }
        }
        return false;
    }
}
