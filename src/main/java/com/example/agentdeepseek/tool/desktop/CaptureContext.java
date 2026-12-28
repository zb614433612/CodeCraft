package com.example.agentdeepseek.tool.desktop;

/**
 * 最近一次桌面截图的坐标映射上下文（会话级，M5 截图工具写入 / M6 键鼠工具读取）。
 *
 * <p>坐标空间关系（v2 归一化协议）：截图经"分辨率标准化"缩放（长边 ≤ max-long-edge）上传后，
 * 视觉服务端还可能对图片二次压缩——模型对"绝对像素"的感知不可靠。因此对外统一采用
 * <b>0~1000 归一化坐标</b>（相对位置）：模型读截图上的网格刻度给出归一化坐标，
 * 系统按物理尺寸直接换算，与所有中间缩放层解耦。</p>
 *
 * <p>换算规则（v2，全屏与局部区域统一）：</p>
 * <pre>
 * screenX = physicalX + round(normX / 1000 × physicalWidth)
 * screenY = physicalY + round(normY / 1000 × physicalHeight)
 * </pre>
 *
 * <p>兼容保留（v1）：{@link #toScreenX(int)}/{@link #toScreenY(int)} 提供"标准化图像素空间"
 * 换算（与 v2 同构，供历史诊断用）。</p>
 *
 * <p><b>窗口级基准</b>（batch6）：当本次截图是 {@code window=N} 窗口截图 时，
 * {@code windowHwnd / windowX / windowY / windowWidth / windowHeight} 记录当时那个窗口的
 * 身份与矩形。两件事靠它：</p>
 * <ul>
 *   <li><b>坐标语义</b>：窗口截图的坐标空间已经以窗口矩形为基准（physicalX/Y/Width/Height
 *       就是窗口矩形），模型读的是 0~1000 的窗口内坐标，无需另做换算；</li>
 *   <li><b>基准失效判定</b>：窗口被拖动/改尺寸后，旧截图的坐标映射就指向了别的地方。
 *       执行动作前重新枚举窗口，由 {@link DesktopWindowBaseline#check(CaptureContext, java.util.List)}
 *       对比当时的窗口矩形；变了就让模型重新截图，而不是把点打到错误位置。</li>
 * </ul>
 * <p>{@code windowHwnd=0} 表示普通（全屏/区域/显示器）截图，不做窗口校验。</p>
 *
 * @param physicalX        截取区域左上角 X（物理屏幕坐标系；全屏时为 0）
 * @param physicalY        截取区域左上角 Y（物理屏幕坐标系；全屏时为 0）
 * @param physicalWidth    截取区域宽（物理像素）
 * @param physicalHeight   截取区域高（物理像素）
 * @param standardWidth    标准化图像宽（模型所见像素）
 * @param standardHeight   标准化图像高（模型所见像素）
 * @param fileId           截图关联的远端 file_id（展示/排查用，可空）
 * @param capturedAtEpochMs 截图时间戳（毫秒；过期判定用）
 * @param windowHwnd       窗口级截图对应的窗口句柄（0=非窗口截图）
 * @param windowTitle      窗口标题（展示用；窗口截图时非空）
 * @param windowX          窗口截图时的窗口左上角 X（失效校验用）
 * @param windowY          窗口截图时的窗口左上角 Y（失效校验用）
 * @param windowWidth      窗口截图时的窗口宽（失效校验用）
 * @param windowHeight     窗口截图时的窗口高（失效校验用）
 * @param dpi              窗口截图时的窗口 DPI（GetDpiForWindow；0=未知/不做校验）。
 *                         显示缩放变了但窗口矩形又凑巧没变时，坐标依然会偏，靠它兜住。
 * @param windowFrame      窗口矩形的取值口径：{@code "dwm"} = DWM 扩展边框（可见区）；
 *                         {@code "rect"} = GetWindowRect；空串/未知一律视作 {@code "rect"}。
 *                         基准校验要比它（不能只比数值）：两种矩形的数值可能碰巧相等，
 *                         但口径已经变了，基准就不一样了。
 */
public record CaptureContext(
        int physicalX,
        int physicalY,
        int physicalWidth,
        int physicalHeight,
        int standardWidth,
        int standardHeight,
        String fileId,
        long capturedAtEpochMs,
        long windowHwnd,
        String windowTitle,
        int windowX,
        int windowY,
        int windowWidth,
        int windowHeight,
        int dpi,
        String windowFrame
) {

    /** 字段规范化：null → 空串 */
    public CaptureContext {
        windowTitle = windowTitle == null ? "" : windowTitle;
        windowFrame = windowFrame == null ? "" : windowFrame;
    }

    /**
     * 兼容构造（无矩形口径信息）：沿用 DPI 但不带 {@code windowFrame} 的 15 参形态，
     * {@code windowFrame} 记为空串（→ 视作 rect）。
     */
    public CaptureContext(int physicalX, int physicalY, int physicalWidth, int physicalHeight,
                          int standardWidth, int standardHeight, String fileId, long capturedAtEpochMs,
                          long windowHwnd, String windowTitle,
                          int windowX, int windowY, int windowWidth, int windowHeight, int dpi) {
        this(physicalX, physicalY, physicalWidth, physicalHeight, standardWidth, standardHeight,
                fileId, capturedAtEpochMs, windowHwnd, windowTitle, windowX, windowY, windowWidth, windowHeight,
                dpi, "");
    }

    /**
     * 兼容构造（无 DPI / 无矩形口径记录）：窗口级字段照旧，DPI 记为 0（未知，不做 DPI 校验）。
     */
    public CaptureContext(int physicalX, int physicalY, int physicalWidth, int physicalHeight,
                          int standardWidth, int standardHeight, String fileId, long capturedAtEpochMs,
                          long windowHwnd, String windowTitle,
                          int windowX, int windowY, int windowWidth, int windowHeight) {
        this(physicalX, physicalY, physicalWidth, physicalHeight, standardWidth, standardHeight,
                fileId, capturedAtEpochMs, windowHwnd, windowTitle, windowX, windowY, windowWidth, windowHeight, 0, "");
    }

    /**
     * 兼容构造（全屏/区域/显示器截图）：窗口相关字段全部为 0 / 空串。
     */
    public CaptureContext(int physicalX, int physicalY, int physicalWidth, int physicalHeight,
                          int standardWidth, int standardHeight, String fileId, long capturedAtEpochMs) {
        this(physicalX, physicalY, physicalWidth, physicalHeight, standardWidth, standardHeight,
                fileId, capturedAtEpochMs, 0L, "", 0, 0, 0, 0);
    }

    /** 本次截图是否为窗口级截图（坐标基准绑定到某个窗口） */
    public boolean isWindowScoped() {
        return windowHwnd != 0L;
    }

    /** 窗口矩形的取值口径：只有 {@code "dwm"} 例外，其余（含空串/未知）一律 {@code "rect"} */
    public String windowFrameKind() {
        return "dwm".equals(windowFrame) ? "dwm" : "rect";
    }

    /** 当时的窗口矩形（非窗口截图时退化为截图区域本身） */
    public java.awt.Rectangle windowBounds() {
        if (isWindowScoped() && windowWidth > 0 && windowHeight > 0) {
            return new java.awt.Rectangle(windowX, windowY, windowWidth, windowHeight);
        }
        return new java.awt.Rectangle(physicalX, physicalY, physicalWidth, physicalHeight);
    }

    /**
     * 标准化图像 X 坐标 → 物理屏幕 X 坐标（M6 desktop_control 反变换）
     */
    public int toScreenX(int imageX) {
        return physicalX + (int) Math.round(imageX * (double) physicalWidth / standardWidth);
    }

    /**
     * 标准化图像 Y 坐标 → 物理屏幕 Y 坐标（M6 desktop_control 反变换）
     */
    public int toScreenY(int imageY) {
        return physicalY + (int) Math.round(imageY * (double) physicalHeight / standardHeight);
    }

    /**
     * 归一化坐标（0~1000）→ 物理屏幕 X 坐标（v2 协议：模型读网格刻度给出的横向坐标）
     *
     * <p>normX=0 → 区域左边界（physicalX）；normX=1000 → 区域右边界内侧（physicalX + physicalWidth - 1）——
     * 1000 不能真的落到右边界外侧（+width 是屏幕/窗口之外一个像素，点击会落空）。输入合法性（0~1000）
     * 由调用方校验。</p>
     */
    public int normToScreenX(int normX) {
        return clampSpan(physicalX + (int) Math.round(normX * (double) physicalWidth / 1000.0),
                physicalX, physicalWidth);
    }

    /**
     * 归一化坐标（0~1000）→ 物理屏幕 Y 坐标（v2 协议：模型读网格刻度给出的纵向坐标）
     *
     * <p>normY=0 → 区域上边界（physicalY）；normY=1000 → 区域下边界内侧（physicalY + physicalHeight - 1）。
     * 输入合法性（0~1000）由调用方校验。</p>
     */
    public int normToScreenY(int normY) {
        return clampSpan(physicalY + (int) Math.round(normY * (double) physicalHeight / 1000.0),
                physicalY, physicalHeight);
    }

    /** 把换算结果夹到区域内（区域宽/高非正时返回起点） */
    private static int clampSpan(int value, int start, int length) {
        if (length <= 0) {
            return start;
        }
        int last = start + length - 1;
        return Math.min(Math.max(value, start), last);
    }

    /**
     * 标准化图像 → 物理屏幕的 X 缩放比（物理/标准；≈1.0 表示未缩放；展示用）
     */
    public double scaleX() {
        return (double) physicalWidth / standardWidth;
    }

    /**
     * 标准化图像 → 物理屏幕的 Y 缩放比（物理/标准；≈1.0 表示未缩放；展示用）
     */
    public double scaleY() {
        return (double) physicalHeight / standardHeight;
    }
}
