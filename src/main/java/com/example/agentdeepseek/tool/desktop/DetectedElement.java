package com.example.agentdeepseek.tool.desktop;

/**
 * 检测到的 UI 元素（SoM 编号元素；物理像素坐标系，与截图链一致）。
 *
 * <p>由 {@link DesktopElementDetector} 产出，供 screen_capture 绘制"#N"编号徽标并在返回文本中
 * 输出【元素清单】（编号 → 名称/类型/中心点归一化坐标），同时登记到
 * {@link DesktopElementRegistry} 供 desktop_control 的语义动作（click_element / set_value /
 * focus_element）按编号二次定位——语义动作走 UIA 控件能力直接触发，不产生任何鼠标移动。</p>
 *
 * <p>{@code capabilities} 为该控件支持的<b>免坐标操作能力</b>（逗号分隔短名，来自 UIA
 * Control Pattern 探测）：</p>
 * <ul>
 *   <li>{@link #CAP_INVOKE} —— 可直接触发（InvokePattern，最接近"点一下"）</li>
 *   <li>{@link #CAP_VALUE} —— 可直接填入文本（ValuePattern）</li>
 *   <li>{@link #CAP_SELECT} —— 可选中（SelectionItemPattern，列表项/单选）</li>
 *   <li>{@link #CAP_EXPAND} —— 可展开/折叠（ExpandCollapsePattern，菜单/树节点）</li>
 *   <li>{@link #CAP_TOGGLE} —— 可切换（TogglePattern，复选框）</li>
 * </ul>
 * <p>能力为空表示该控件只能靠坐标点击（传统 Win32/WinForms 自绘控件常见）。</p>
 *
 * @param name         元素名称（UIA Name；中文正常；可能为空字符串——如无名输入框）
 * @param type         控件类型短名（UIA ControlType，如 Button / Pane / Edit / Window）
 * @param x            左上角 X（物理像素）
 * @param y            左上角 Y（物理像素）
 * @param width        宽度（物理像素）
 * @param height       高度（物理像素）
 * @param enabled      是否可用（UIA IsEnabled；false 表示控件被禁用，操作会失败）
 * @param automationId 程序级稳定标识（UIA AutomationId；部分应用为空字符串，非空时定位最可靠）
 * @param capabilities 免坐标操作能力（逗号分隔短名；空字符串表示不支持任何语义操作）
 */
public record DetectedElement(
        String name,
        String type,
        int x,
        int y,
        int width,
        int height,
        boolean enabled,
        String automationId,
        String capabilities
) {

    /** 能力：直接触发（InvokePattern） */
    public static final String CAP_INVOKE = "invoke";

    /** 能力：填入文本（ValuePattern） */
    public static final String CAP_VALUE = "value";

    /** 能力：选中（SelectionItemPattern） */
    public static final String CAP_SELECT = "select";

    /** 能力：展开/折叠（ExpandCollapsePattern） */
    public static final String CAP_EXPAND = "expand";

    /** 能力：切换（TogglePattern） */
    public static final String CAP_TOGGLE = "toggle";

    /** 字段规范化：null → 空字符串（脚本侧可能输出 null，避免下游 NPE） */
    public DetectedElement {
        name = name == null ? "" : name;
        type = type == null ? "" : type;
        automationId = automationId == null ? "" : automationId;
        capabilities = capabilities == null ? "" : capabilities;
    }

    /**
     * 兼容构造（无能力信息）：等价于"可用、无 AutomationId、不支持任何语义操作"。
     * 供历史调用方与单测沿用 6 参形态。
     */
    public DetectedElement(String name, String type, int x, int y, int width, int height) {
        this(name, type, x, y, width, height, true, "", "");
    }

    /** 中心点 X（物理像素；点击优先使用中心点，容错率最高） */
    public int centerX() {
        return (int) Math.round(x + width / 2.0);
    }

    /** 中心点 Y（物理像素；点击优先使用中心点，容错率最高） */
    public int centerY() {
        return (int) Math.round(y + height / 2.0);
    }

    /**
     * 是否支持指定语义能力（精确匹配逗号分隔的任一项；null/空白安全）。
     *
     * @param ability 能力短名，见 {@code CAP_*} 常量
     */
    public boolean supports(String ability) {
        if (ability == null || ability.isBlank() || capabilities.isBlank()) {
            return false;
        }
        String wanted = ability.trim();
        for (String item : capabilities.split(",")) {
            if (item.trim().equalsIgnoreCase(wanted)) {
                return true;
            }
        }
        return false;
    }

    /** 是否支持"点击类"语义触发（invoke / select / toggle / expand 任一） */
    public boolean supportsClickSemantics() {
        return supports(CAP_INVOKE) || supports(CAP_SELECT) || supports(CAP_TOGGLE) || supports(CAP_EXPAND);
    }
}
