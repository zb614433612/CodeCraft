package com.example.agentdeepseek.tool.desktop;

/**
 * 一个可操作的桌面顶层窗口（窗口级抽象的坐标与身份锚点）。
 *
 * <p><b>为什么要有「窗口」这一层</b>：此前元素清单与截图都是「整个屏幕 / 一个矩形」，
 * 没有窗口对象。后果有三个：</p>
 * <ul>
 *   <li>模型没法表达「我刚打开的那个对话框里的保存按钮」——同名按钮在扁平清单里长得一模一样；</li>
 *   <li>窗口被挡住时截图全是别的窗口，只能反复重截全屏；</li>
 *   <li>坐标是相对「最近一次截图区域」的，模型得自己记住基准；窗口一挪就会点到别处。</li>
 * </ul>
 * <p>有了窗口对象后：截图可以只截这个窗口（{@code window=N}），坐标以窗口矩形为基准
 * （0=窗口左/上，1000=窗口右/下），并且窗口矩形变了就判为「基准已失效，请重新截图」。</p>
 *
 * <p><b>坐标系</b>：窗口矩形是物理像素、虚拟屏坐标系（与 {@link CaptureContext} 同源）。</p>
 *
 * @param hwnd        窗口句柄（Win32 HWND；窗口身份的最可靠标识）
 * @param title       窗口标题（UIA 读取；可能超长，展示时截断）
 * @param className   窗口类名（如 Chrome_WidgetWin_1 / Notepad；同进程多窗口时用来区分）
 * @param processId   进程 PID
 * @param processName 进程名（notepad / msedge…；取不到时为空串）
 * @param x           窗口左上角 X（物理像素）
 * @param y           窗口左上角 Y（物理像素）
 * @param width       窗口宽（物理像素）
 * @param height      窗口高（物理像素）
 * @param minimized   是否最小化（最小化窗口不可截图 / 不可后台投递，只能先还原）
 * @param foreground  是否当前前台窗口（后台投递时可能被它抢焦点影响）
 * @param dpi         窗口 DPI（GetDpiForWindow；0=未知）。窗口截图时记下它，动作前比对：
 *                    显示缩放变了但窗口矩形凑巧没变时，坐标依然会偏
 */
public record DesktopWindow(
        long hwnd,
        String title,
        String className,
        int processId,
        String processName,
        int x,
        int y,
        int width,
        int height,
        boolean minimized,
        boolean foreground,
        int dpi
) {

    /** 字段规范化：null → 空串；非法尺寸视为 0（由调用方判无效） */
    public DesktopWindow {
        title = title == null ? "" : title;
        className = className == null ? "" : className;
        processName = processName == null ? "" : processName;
    }

    /**
     * 兼容构造（无 DPI 信息，DPI 记为 0 = 未知）：供历史调用方与单测沿用 11 参形态。
     */
    public DesktopWindow(long hwnd, String title, String className, int processId, String processName,
                         int x, int y, int width, int height, boolean minimized, boolean foreground) {
        this(hwnd, title, className, processId, processName, x, y, width, height, minimized, foreground, 0);
    }

    /** 窗口矩形是否有效（非最小化、有面积）——无效时不可作为坐标基准 */
    public boolean usable() {
        return !minimized && width > 0 && height > 0;
    }

    /** 中心点 X（物理像素） */
    public int centerX() {
        return x + width / 2;
    }

    /** 中心点 Y（物理像素） */
    public int centerY() {
        return y + height / 2;
    }
}
