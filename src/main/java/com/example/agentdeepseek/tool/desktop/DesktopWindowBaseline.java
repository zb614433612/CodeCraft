package com.example.agentdeepseek.tool.desktop;

import java.awt.Rectangle;
import java.util.List;

/**
 * 窗口级坐标基准的校验与文案（纯函数工具类）。
 *
 * <p><b>为什么需要它</b>：窗口级截图把坐标基准绑到了某个窗口（窗口矩形 = 截图区域）。
 * 但窗口随时可能被拖动 / 改尺寸 / 关闭——那时旧截图上的 0~1000 坐标映射到的屏幕位置
 * 已经完全不是模型以为的地方，继续执行就会点错。<b>执行坐标动作前必须重验窗口。</b></p>
 *
 * <p>判定分三种结果：</p>
 * <ul>
 *   <li><b>有效</b>——窗口还在、矩形没变（±{@link #GEOMETRY_TOLERANCE} 像素）：直接执行；</li>
 *   <li><b>已移动</b>——窗口被拖动/改尺寸：坐标基准失效，要求重新截图（不要拿旧坐标硬点）；</li>
 *   <li><b>已关闭 / 最小化</b>——窗口不见了或最小化了：窗口截不到、也投递不了，要求重新窗口清单。</li>
 * </ul>
 */
public final class DesktopWindowBaseline {

    /** 窗口矩形容差（像素）：轻微抖动/窗口阴影差异不算变化，避免误判失效 */
    public static final int GEOMETRY_TOLERANCE = 8;

    private DesktopWindowBaseline() {
    }

    /** 基准校验结果 */
    public enum Status {
        /** 不是窗口级截图（全屏/区域）——无需窗口校验 */
        NOT_WINDOW_SCOPED,
        /** 窗口还在且矩形未变 */
        VALID,
        /** 窗口还在但被移动/改尺寸——旧坐标已指向别处 */
        MOVED,
        /** 窗口已关闭或已最小化——无法截图/无法后台投递 */
        GONE
    }

    /** 校验结果 + 对应当前窗口（可能为 null） */
    public record CheckResult(Status status, DesktopWindow current) {

        public boolean valid() {
            return status == Status.NOT_WINDOW_SCOPED || status == Status.VALID;
        }
    }

    /**
     * 校验窗口级基准：拿「当时的窗口身份（hwnd）+ 矩形」与当前窗口清单对照。
     *
     * @param ctx     最近一次截图上下文（可空）
     * @param windows 当前窗口清单（可空/空列表时只能判出 NOT_WINDOW_SCOPED）
     */
    public static CheckResult check(CaptureContext ctx, List<DesktopWindow> windows) {
        if (ctx == null || !ctx.isWindowScoped()) {
            return new CheckResult(Status.NOT_WINDOW_SCOPED, null);
        }
        DesktopWindow current = null;
        if (windows != null) {
            for (DesktopWindow window : windows) {
                if (window.hwnd() == ctx.windowHwnd()) {
                    current = window;
                    break;
                }
            }
        }
        if (current == null) {
            // 清单是刚枚举的：里面没有这个 hwnd，说明窗口已关闭
            return new CheckResult(Status.GONE, null);
        }
        if (current.minimized() || current.width() <= 0 || current.height() <= 0) {
            return new CheckResult(Status.GONE, current);
        }
        Rectangle was = new Rectangle(ctx.windowX(), ctx.windowY(), ctx.windowWidth(), ctx.windowHeight());
        Rectangle now = new Rectangle(current.x(), current.y(), current.width(), current.height());
        // DPI 也一起比：显示缩放变了但窗口矩形凑巧没变时，坐标依然会偏
        boolean dpiChanged = ctx.dpi() > 0 && current.dpi() > 0 && ctx.dpi() != current.dpi();
        return new CheckResult(sameBounds(was, now) && !dpiChanged ? Status.VALID : Status.MOVED, current);
    }

    /** 两个矩形是否在容差内一致 */
    static boolean sameBounds(Rectangle a, Rectangle b) {
        if (a == null || b == null) {
            return false;
        }
        return Math.abs(a.x - b.x) <= GEOMETRY_TOLERANCE
                && Math.abs(a.y - b.y) <= GEOMETRY_TOLERANCE
                && Math.abs(a.width - b.width) <= GEOMETRY_TOLERANCE
                && Math.abs(a.height - b.height) <= GEOMETRY_TOLERANCE;
    }

    /**
     * 校验失败时的引导文案（给模型看的「为什么不行 + 下一步怎么做」）。
     *
     * @param ctx    截图上下文（用于带出窗口标题）
     * @param result 校验结果
     * @return 文案；{@code result.valid()} 时返回 null
     */
    public static String buildInvalidText(CaptureContext ctx, CheckResult result) {
        if (result == null || result.valid()) {
            return null;
        }
        String title = ctx == null || ctx.windowTitle().isBlank() ? "目标窗口" : "「" + ctx.windowTitle() + "」";
        if (result.status() == Status.MOVED) {
            DesktopWindow now = result.current();
            boolean dpiChanged = ctx != null && now != null
                    && ctx.dpi() > 0 && now.dpi() > 0 && ctx.dpi() != now.dpi();
            StringBuilder sb = new StringBuilder();
            sb.append("【窗口已变化】").append(title)
                    .append(dpiChanged ? "的显示缩放（DPI）和上次窗口截图时不一样了"
                            : "的窗口位置或尺寸和上次窗口截图时不一样了");
            if (now != null && ctx != null) {
                sb.append("（截图时 ").append(ctx.windowX()).append(",").append(ctx.windowY())
                        .append(" ").append(ctx.windowWidth()).append("×").append(ctx.windowHeight());
                if (ctx.dpi() > 0) {
                    sb.append(", dpi=").append(ctx.dpi());
                }
                sb.append(" → 现在 ").append(now.x()).append(",").append(now.y())
                        .append(" ").append(now.width()).append("×").append(now.height());
                if (now.dpi() > 0) {
                    sb.append(", dpi=").append(now.dpi());
                }
                sb.append("）");
            }
            sb.append("——上次窗口截图里的 0~1000 坐标已经对应不到原来的位置了，为避免点错，本批动作未执行。\n")
                    .append("下一步：重新调用 desktop(action=capture, window=N) 截图建立新基准，再按新图读数执行。");
            return sb.toString();
        }
        return "【窗口不可用】" + title + "已关闭或已最小化——窗口截不到，也无法后台投递输入。\n"
                + "下一步：调用 desktop(action=windows) 取最新窗口清单，必要时用 desktop(action=windows, focus=N) "
                + "把它切到前台后再截图。";
    }
}
