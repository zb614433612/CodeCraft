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
 * <p>判定分四种结果：</p>
 * <ul>
 *   <li><b>有效</b>——窗口还在、矩形没变（±{@link #GEOMETRY_TOLERANCE} 像素）：直接执行；</li>
 *   <li><b>已移动</b>——窗口被拖动/改尺寸：坐标基准失效，要求重新截图（不要拿旧坐标硬点）；</li>
 *   <li><b>已关闭 / 最小化</b>——窗口不见了或最小化了：窗口截不到、也投递不了，要求重新窗口清单；</li>
 *   <li><b>校验不可用</b>——窗口枚举失败 / 脚本异常：<b>不是</b>窗口被关掉，而是系统没法确认窗口状态，同样拒执行。</li>
 * </ul>
 */
public final class DesktopWindowBaseline {

    /**
     * 窗口矩形容差（像素）：DWM / UIA 两侧取整允许的偏差。
     *
     * <p><b>为什么是 1 而不是 0</b>：DWM 扩展边框在不同 DPI/主题/窗口状态下会出现 ±1px 的取整抖动，
     * 写 0 会把「没动过的窗口」判成已移动 → 退化成频繁重截；1px 仍远小于本次要消灭的 7~8px 系统性偏差。
     * <b>不得写回旧值 8</b>：旧容差会掩盖新矩形口径的边界差异（早先 8px 内的位移全被判有效）。</p>
     */
    public static final int GEOMETRY_TOLERANCE = 1;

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
        GONE,
        /** 窗口枚举失败 / 校验不可用——<b>不是</b>窗口被关掉，而是系统没法确认窗口状态（不能报成 GONE） */
        UNAVAILABLE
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
        // 矩形口径（dwm / rect）不一致 → 直接判 MOVED。
        // 两种矩形每边差 7~8px，通常本来就超容差；这条短路的真正价值是：
        // 两边数值**碰巧相等**时（窄边框窗口等），仍能强制拒掉一个口径已经变了的基准。
        if (!ctx.windowFrameKind().equals(current.frameKind())) {
            return new CheckResult(Status.MOVED, current);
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
        // 显式分支（不得依赖兜底支）：UNAVAILABLE 是「校验不可用」，与 GONE（窗口真的没了）不是一回事；
        // 落进兜底支会拼出「已关闭或已最小化」，把枚举失败错报成窗口被关掉。
        if (result.status() == Status.UNAVAILABLE) {
            return buildUnavailableText(ctx, "");
        }
        String title = ctx == null || ctx.windowTitle().isBlank() ? "目标窗口" : "「" + ctx.windowTitle() + "」";
        if (result.status() == Status.MOVED) {
            DesktopWindow now = result.current();
            // 第三类原因：矩形取值口径变了（截图时 dwm / 现在 rect，或相反）
            boolean frameChanged = ctx != null && now != null
                    && !ctx.windowFrameKind().equals(now.frameKind());
            boolean dpiChanged = ctx != null && now != null
                    && ctx.dpi() > 0 && now.dpi() > 0 && ctx.dpi() != now.dpi();
            StringBuilder sb = new StringBuilder();
            sb.append("【窗口已变化】").append(title)
                    .append(frameChanged
                            ? "的窗口矩形取值口径变了（截图时 " + ctx.windowFrameKind()
                                    + " / 现在 " + now.frameKind() + "）"
                            : dpiChanged ? "的显示缩放（DPI）和上次窗口截图时不一样了"
                            : "的窗口位置或尺寸和上次窗口截图时不一样了");
            // 口径变化时不打印数值对比行：两侧数值往往完全相同，
            // 拼出「截图时 100,100 800×600 → 现在 100,100 800×600」是自相矛盾的模型可见文案。
            if (!frameChanged && now != null && ctx != null) {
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

    /** error 摘要长度上限（字符）：异常摘要常带堆栈式长文本，太长会把「下一步」出口挤到看不见 */
    private static final int ERROR_SUMMARY_MAX_LEN = 120;

    /**
     * 「窗口基准校验失败」（校验不可用）的拒绕文案——与「窗口已变化」「窗口不可用」并列的第三种原因。
     *
     * <p><b>为什么单独一条</b>：枚举失败（脚本异常 / 非 Windows）时无法确认窗口状态，直接放行等于拿旧坐标赌一把；
     * 但也不能说「窗口已关闭或已最小化」（那是 GONE，会把模型引得去重开窗口）。三段式：
     * 原因 → 为什么拒绕 → 下一步三选一（第三条「改用全屏」必须有，否则枚举长期失效时窗口级动作成死路）。</p>
     *
     * @param ctx   截图上下文（用于带出窗口标题；可空）
     * @param error 枚举失败原因摘要（可空；会自动去换行并截断）
     * @return 文案（永不为 null）
     */
    public static String buildUnavailableText(CaptureContext ctx, String error) {
        String title = ctx == null || ctx.windowTitle().isBlank() ? "目标窗口" : "「" + ctx.windowTitle() + "」";
        String summary = cleanError(error);
        StringBuilder sb = new StringBuilder();
        sb.append("【窗口基准校验失败】无法确认").append(title).append("当前的位置与尺寸（窗口枚举失败：")
                .append(summary).append("）——无法确认窗口是否被挪动或改尺寸，为避免点错，本批动作未执行。\n");
        sb.append("下一步三选一：① 调用 desktop(action=windows) 重新枚举窗口后重试；")
                .append("② 调用 desktop(action=capture, window=N) 重新截图建立新基准；")
                .append("③ 或改用全屏 desktop(action=capture) 后按全屏坐标操作。");
        return sb.toString();
    }

    /** 把错误摘要压成单行并截断（空则给一句人话，不留空白） */
    private static String cleanError(String error) {
        if (error == null || error.isBlank()) {
            return "未知原因";
        }
        String oneLine = error.replace('\r', ' ').replace('\n', ' ').replaceAll("\\s+", " ").trim();
        if (oneLine.isEmpty()) {
            return "未知原因";
        }
        if (oneLine.length() > ERROR_SUMMARY_MAX_LEN) {
            // 留一个省略号的位置，保证截断后的摘要本身也不超过上限
            oneLine = oneLine.substring(0, ERROR_SUMMARY_MAX_LEN - 1) + "…";
        }
        return oneLine;
    }
}
