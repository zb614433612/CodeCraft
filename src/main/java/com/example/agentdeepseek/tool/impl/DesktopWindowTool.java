package com.example.agentdeepseek.tool.impl;

import com.example.agentdeepseek.config.DesktopConfig;
import com.example.agentdeepseek.tool.InternalTool;
import com.example.agentdeepseek.tool.desktop.DesktopWindow;
import com.example.agentdeepseek.tool.desktop.DesktopWindowEnumerator;
import com.example.agentdeepseek.tool.desktop.DesktopWindowFocuser;
import com.example.agentdeepseek.tool.desktop.DesktopWindowRegistry;
import com.example.agentdeepseek.util.ToolContext;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.util.List;

/**
 * 桌面窗口工具（窗口级抽象：列出窗口 + 把窗口切到前台）。
 *
 * <p>作为 {@code desktop} 统一工具的内部执行单元（不注册进 ToolRegistry），
 * 承载 {@code action=windows} 与 {@code action=focus_window}。窗口清单写入
 * {@link DesktopWindowRegistry}，供后续 {@code capture(window=N)} 与
 * {@code desktop_control(targetWindow=N)} 按编号使用。</p>
 *
 * <p><b>为什么窗口清单要带序号</b>：模型不擅长复制句柄（几百位的数字），用 {@code #1..#N}
 * 编号与「窗口清单」文本一致，模型说 {@code window=2} 就行；编号背后是完整
 * {@link DesktopWindow}（句柄 + 矩形 + 进程），后续所有窗口级操作都用它。</p>
 */
@Slf4j
@Component
public class DesktopWindowTool implements InternalTool {

    private final DesktopConfig config;
    private final DesktopWindowEnumerator windowEnumerator;
    private final DesktopWindowRegistry windowRegistry;
    private final DesktopWindowFocuser windowFocuser;
    private final ObjectMapper objectMapper;

    public DesktopWindowTool(DesktopConfig config,
                             DesktopWindowEnumerator windowEnumerator,
                             DesktopWindowRegistry windowRegistry,
                             DesktopWindowFocuser windowFocuser,
                             ObjectMapper objectMapper) {
        this.config = config;
        this.windowEnumerator = windowEnumerator;
        this.windowRegistry = windowRegistry;
        this.windowFocuser = windowFocuser;
        this.objectMapper = objectMapper;
    }

    @Override
    public String getName() {
        return "desktop_window";
    }

    @Override
    public String getDescription() {
        return "窗口级操作（windows=列窗口清单 / focus_window=把窗口切到前台），"
                + "配合 desktop(action=capture, window=N) 的窗口截图使用";
    }

    @Override
    public JsonNode getParameters() {
        ObjectNode parameters = objectMapper.createObjectNode();
        parameters.put("type", "object");
        ObjectNode props = objectMapper.createObjectNode();
        ObjectNode action = objectMapper.createObjectNode();
        action.put("type", "string");
        action.put("description", "windows=列出当前可操作窗口（写回窗口登记表，编号 #1..#N）；"
                + "focus_window=把某个窗口还原并切到前台（用 window 参数指定编号）");
        props.set("action", action);
        ObjectNode window = objectMapper.createObjectNode();
        window.put("type", "integer");
        window.put("description", "窗口编号（1-based，取最近一次 windows 清单的 #N）");
        props.set("window", window);
        parameters.set("properties", props);
        return parameters;
    }

    @Override
    public String execute(JsonNode arguments) {
        if (!config.isEnabled()) {
            return "【错误类型】【功能未启用】桌面自动化功能已关闭（配置项 desktop.enabled=false）。";
        }
        String action = arguments.path("action").asText("").trim().toLowerCase(java.util.Locale.ROOT);
        if ("focus_window".equals(action)) {
            return focusWindow(arguments);
        }
        return listWindows();
    }

    /**
     * 列出窗口并写入会话登记表，返回给模型看的清单文本。
     */
    private String listWindows() {
        DesktopWindowEnumerator.WindowList list = windowEnumerator.list();
        if (!list.ok()) {
            return "【错误类型】【窗口枚举失败】" + list.error()
                    + "。桌面自动化仍可用全屏截图与坐标动作（窗口级功能仅在 Windows 生效）。";
        }
        Long conversationId = ToolContext.getConversationId();
        if (conversationId != null) {
            windowRegistry.put(conversationId, list.windows());
        }
        if (list.windows().isEmpty()) {
            return "当前没有可操作窗口（未找到可见的顶层窗口）。可能是桌面被锁屏或处在 UAC 提权界面。";
        }
        return buildWindowListText(list, conversationId);
    }

    /**
     * 窗口清单文本（★ 纯文本拼装，便于单测）。
     *
     * <p>每行形如：{@code #1「记事本」(notepad) → 595,98 873×751 [前台] [可截图]}。
     * 最小化的窗口标注「已最小化」，并给「先用 focus_window 还原」的指引——
     * 最小化窗口停在屏幕外 (−32000,−32000)，直接截图会截到一片黑。</p>
     */
    static String buildWindowListText(DesktopWindowEnumerator.WindowList list, Long conversationId) {
        StringBuilder sb = new StringBuilder();
        List<DesktopWindow> windows = list.windows();
        sb.append("【窗口清单】共 ").append(windows.size()).append(" 个可操作窗口（#编号用于 capture(window=N) 与 focus_window）：");
        for (int i = 0; i < windows.size(); i++) {
            DesktopWindow w = windows.get(i);
            sb.append("\n  #").append(i + 1).append("「").append(shortTitle(w.title())).append("」(")
                    .append(w.processName().isBlank() ? "未知进程" : w.processName())
                    .append(") → ").append(w.x()).append(",").append(w.y())
                    .append(" ").append(w.width()).append("×").append(w.height());
            if (w.foreground()) {
                sb.append(" [前台]");
            }
            if (w.minimized()) {
                sb.append(" [已最小化：先用 focus_window 还原再截图]");
            }
        }
        sb.append("\n  用法：desktop(action=capture, window=N) 只截这个窗口（坐标以窗口矩形为基准；若被其他窗口遮挡，先 focus_window）；"
                + "desktop(action=focus_window, window=N) 把它还原并切到前台。");
        if (list.capped()) {
            sb.append("\n  （共枚举到 ").append(list.total()).append(" 个顶层窗口，只列出最靠前的 ")
                    .append(windows.size()).append(" 个）");
        }
        return sb.toString();
    }

    /** 标题过长截断（防超长标题撑爆清单） */
    private static String shortTitle(String title) {
        if (title == null || title.isBlank()) {
            return "（无标题）";
        }
        String cleaned = title.replaceAll("\\s+", " ").trim();
        if (cleaned.length() > 40) {
            return cleaned.substring(0, 40) + "…";
        }
        return cleaned;
    }

    /**
     * 把指定窗口还原并切到前台。
     *
     * <p>用 PowerShell 的 Win32 调用（ShowWindow + SetForegroundWindow + AttachThreadInput）：
     * 前台窗口是 OS 级概念，Java 的 Robot 改不了。失败时如实告知（不假装成功）。</p>
     */
    private String focusWindow(JsonNode arguments) {
        int number = arguments.path("window").asInt(0);
        if (number <= 0) {
            return "【错误类型】【参数错误】focus_window 需要 window 参数（窗口编号，取自最近一次 windows 清单的 #N）。";
        }
        Long conversationId = ToolContext.getConversationId();
        DesktopWindow target = (windowRegistry == null) ? null : windowRegistry.byNumber(conversationId, number);
        if (target == null) {
            return "【错误类型】【窗口不存在】找不到窗口 #" + number
                    + "：最近一次 windows 清单里没有这个编号（可能已过期）。请先调用 "
                    + "desktop(action=windows) 刷新窗口清单。";
        }
        DesktopWindowFocuser.FocusResult result = windowFocuser.focus(target);
        if (result.ok()) {
            DesktopWindow after = result.window();
            StringBuilder sb = new StringBuilder();
            sb.append("已把「").append(shortTitle(target.title())).append("」切到前台");
            if (after != null) {
                sb.append("（当前矩形 ").append(after.x()).append(",").append(after.y())
                        .append(" ").append(after.width()).append("×").append(after.height()).append("）");
            }
            sb.append("。接下来可调用 desktop(action=capture, window=").append(number)
                    .append(") 截取该窗口（坐标以窗口为基准）。");
            return sb.toString();
        }
        if ("not_found".equals(result.reason())) {
            return "【错误类型】【窗口已关闭】窗口 #" + number + "「" + shortTitle(target.title())
                    + "」已不存在。请重新调用 desktop(action=windows) 刷新窗口清单。";
        }
        if ("focus_refused".equals(result.reason())) {
            return "【窗口未切到前台】系统拒绝了前台切换（受前台锁定策略限制）：「"
                    + shortTitle(target.title()) + "」。可重试一次；若仍不行，"
                    + "改用 desktop(action=capture) 全屏截图确认当前前台窗口，或直接对该窗口用 "
                    + "targetWindow=" + number + " 的后台投递动作（不依赖前台）。";
        }
        return "【错误类型】【聚焦失败】" + result.reason();
    }
}
