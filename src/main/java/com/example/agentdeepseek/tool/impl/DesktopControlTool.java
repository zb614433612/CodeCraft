package com.example.agentdeepseek.tool.impl;

import com.example.agentdeepseek.config.DesktopConfig;
import com.example.agentdeepseek.tool.InternalTool;
import com.example.agentdeepseek.tool.desktop.CaptureContext;
import com.example.agentdeepseek.tool.desktop.CaptureContextRegistry;
import com.example.agentdeepseek.tool.desktop.ClickFeedbackSupport;
import com.example.agentdeepseek.tool.desktop.DesktopActionSummary;
import com.example.agentdeepseek.tool.desktop.DesktopBackgroundInput;
import com.example.agentdeepseek.tool.desktop.DesktopDisplayCatalog;
import com.example.agentdeepseek.tool.desktop.DesktopElementDetector;
import com.example.agentdeepseek.tool.desktop.DesktopElementOperator;
import com.example.agentdeepseek.tool.desktop.DesktopElementRegistry;
import com.example.agentdeepseek.tool.desktop.DesktopHeldInputRegistry;
import com.example.agentdeepseek.tool.desktop.DesktopPlatformAdapter;
import com.example.agentdeepseek.tool.desktop.DesktopUserActivity;
import com.example.agentdeepseek.tool.desktop.DetectedElement;
import com.example.agentdeepseek.tool.desktop.ElementDetectionResult;
import com.example.agentdeepseek.tool.desktop.ElementOperationResult;
import com.example.agentdeepseek.tool.desktop.DesktopVerifyRegistry;
import com.example.agentdeepseek.tool.desktop.DesktopVerifySupport;
import com.example.agentdeepseek.tool.desktop.DesktopWindow;
import com.example.agentdeepseek.tool.desktop.DesktopWindowBaseline;
import com.example.agentdeepseek.tool.desktop.DesktopWindowEnumerator;
import com.example.agentdeepseek.tool.desktop.DesktopWindowRegistry;
import com.example.agentdeepseek.tool.desktop.VerifyPreviewRenderer;
import com.example.agentdeepseek.tool.permission.OperationCategory;
import com.example.agentdeepseek.tool.permission.SideEffectFreePreflight;
import com.example.agentdeepseek.tool.permission.ToolPermission;
import com.example.agentdeepseek.util.TaskContext;
import com.example.agentdeepseek.util.TaskContextRegistry;
import com.example.agentdeepseek.util.ToolContext;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.awt.Rectangle;
import java.awt.Robot;
import java.awt.Toolkit;
import java.awt.datatransfer.Clipboard;
import java.awt.datatransfer.DataFlavor;
import java.awt.datatransfer.StringSelection;
import java.awt.datatransfer.Transferable;
import java.awt.event.InputEvent;
import java.awt.event.KeyEvent;
import java.awt.image.BufferedImage;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * 桌面键鼠模拟工具（M6：Computer Use 组合能力之"手"）
 *
 * <p>能力链路：屏幕截图（M5）建立坐标基准 → 本工具按序执行批量动作（1~20 个/次）→
 * 归一化坐标换算回物理屏幕坐标 → Robot/剪贴板执行 → 建议截图验证。</p>
 *
 * <p>坐标约定（v2 归一化协议）：所有坐标使用 <b>0~1000 归一化值</b>（读最近一次 screen_capture
 * 截图的网格刻度；换算见 {@link CaptureContext}）；无截图基准时坐标类动作拒绝执行并引导先截图。</p>
 *
 * <p>hover 悬停探测（★ 新增）：移入目标坐标 → 等待 tooltip（waitMs，默认 800ms）→ 自动生成带准星的
 * 校验图（复用 {@link VerifyPreviewRenderer} 链路）并登记该点校验——用于点击前确认图标/按钮语义；
 * hover 不点击任何控件、不进预检拦截范围，走正常桌面授权。</p>
 *
 * <p>点击命中回执（★ 本次新增）：mouse_click 自动做"点击前后帧差分"——点击前抓基准帧、点击后等待
 * {@code desktop.control.click-feedback-wait-ms}（默认 400ms）再抓对比帧，由 {@link ClickFeedbackSupport}
 * 判定"检测到界面变化 / 未检测到明显变化"并随动作摘要返回；截图/差分失败时自动跳过回执，绝不阻断点击本身。</p>
 *
 * <p>安全机制：DESKTOP 高危权限（授权弹窗展示动作摘要）+ 单次动作数上限 + 动作间延迟 +
 * 每动作前取消检查（配合工具循环检查点）+ 红线约束（禁止密码/支付类输入，写入 description）。</p>
 *
 * <p>预检闸门（M6.2"先验证后执行"）：mouse_click / mouse_drag 的坐标若未经准星校验
 * （见 {@link DesktopVerifyRegistry}），本工具不执行动作，而是先返回一张带准星的校验图
 * （{@link VerifyPreviewRenderer} 生成），模型确认后再次调用即放行——预检轮无副作用，
 * 经 {@link SideEffectFreePreflight} 在授权层免弹窗。</p>
 */
@Slf4j
@Component
@ToolPermission(
        category = OperationCategory.DESKTOP,
        affectsData = true,
        highRisk = true,
        description = "桌面键鼠模拟（坐标基于最近截图，支持批量动作；点击前自动预检）"
)
public class DesktopControlTool implements InternalTool, SideEffectFreePreflight {

    /** 已知动作类型（hover=悬停探测：移入等待 tooltip 后自动出校验图；后三个为免坐标语义动作） */
    private static final Set<String> KNOWN_ACTIONS = Set.of(
            "mouse_move", "mouse_click", "mouse_drag", "mouse_scroll", "key", "type", "screen_size", "hover",
            "click_element", "set_value", "focus_element", "scroll_into_view", "wait_for",
            "key_down", "key_up", "release_held");

    /** 免坐标语义动作（走 UIA 控件能力直接触发，不需要坐标基准、不经过点击预检） */
    private static final Set<String> SEMANTIC_ACTIONS = Set.of(
            "click_element", "set_value", "focus_element", "scroll_into_view");

    /** type 动作文本长度上限（防超大文本刷剪贴板） */
    private static final int TYPE_TEXT_MAX_LENGTH = 10000;

    /** 双击/多击的点击间隔（毫秒） */
    private static final int CLICK_INTERVAL_MS = 80;

    /** 拖拽分步数（中间移动事件，提升画布类应用兼容性） */
    private static final int DRAG_STEPS = 10;

    /** 拖拽分步间隔（毫秒） */
    private static final int DRAG_STEP_INTERVAL_MS = 10;

    /** ★ hover 等待时长上限（毫秒；动作参数 waitMs 超出时 clamp，防止长时间阻塞） */
    private static final int HOVER_WAIT_MAX_MS = 3000;

    /** ★ 点击回执等待时长上限（毫秒；配置值超出时 clamp，防止点击后长时间阻塞） */
    private static final int CLICK_FEEDBACK_WAIT_MAX_MS = 3000;

    /** 粘贴后恢复原剪贴板的延迟（毫秒）：给应用异步读取剪贴板留时间 */
    private static final long CLIPBOARD_RESTORE_DELAY_MS = 250L;

    private final DesktopConfig config;
    private final CaptureContextRegistry captureContextRegistry;
    private final DesktopPlatformAdapter platformAdapter;
    private final TaskContextRegistry taskContextRegistry;
    private final ObjectMapper objectMapper;
    private final DesktopVerifyRegistry verifyRegistry;
    private final VerifyPreviewRenderer verifyPreviewRenderer;
    /** 会话级元素清单（screen_capture 写入；语义动作按 #N 编号取元素线索） */
    private final DesktopElementRegistry elementRegistry;
    /** 会话级窗口清单（windows 动作写入；窗口截屏与后台投递读） */
    private final DesktopWindowRegistry windowRegistry;
    /** 窗口枚举器（windows 动作；窗口基准校验用） */
    private final DesktopWindowEnumerator windowEnumerator;
    /** 免坐标语义操作执行器（UIA Control Pattern；不可用时传 null，语义动作会给出明确提示） */
    private final DesktopElementOperator elementOperator;
    /** 后台投递（PostMessage 到目标窗口子控件，不挪鼠标、不抢前台） */
    private final DesktopBackgroundInput backgroundInput;
    /** 用户活动检测（系统级键鼠前检查空闲间隔；可空=不做检查） */
    private final DesktopUserActivity userActivity;
    /** 元素检测器（wait_for 等条件等待用；可空=不支持 wait_for(until=element)） */
    private final DesktopElementDetector elementDetector;
    /** 按住不放的键账本（key_down/key_up/release_held 用；可空=不记账） */
    private final DesktopHeldInputRegistry heldInputs;
    /** 显示器几何（物理像素；win-display.ps1 + 60s 缓存 + 降级兜底）——不再用 AWT 取屏幕矩形 */
    private final DesktopDisplayCatalog displayCatalog;

    public DesktopControlTool(DesktopConfig config,
                              CaptureContextRegistry captureContextRegistry,
                              DesktopPlatformAdapter platformAdapter,
                              TaskContextRegistry taskContextRegistry,
                              ObjectMapper objectMapper,
                              DesktopVerifyRegistry verifyRegistry,
                              VerifyPreviewRenderer verifyPreviewRenderer,
                              DesktopElementRegistry elementRegistry,
                              DesktopWindowRegistry windowRegistry,
                              DesktopWindowEnumerator windowEnumerator,
                              DesktopElementOperator elementOperator,
                              DesktopBackgroundInput backgroundInput,
                              DesktopUserActivity userActivity,
                              DesktopElementDetector elementDetector,
                              DesktopHeldInputRegistry heldInputs,
                              DesktopDisplayCatalog displayCatalog) {
        this.config = config;
        this.captureContextRegistry = captureContextRegistry;
        this.platformAdapter = platformAdapter;
        this.taskContextRegistry = taskContextRegistry;
        this.objectMapper = objectMapper;
        this.verifyRegistry = verifyRegistry;
        this.verifyPreviewRenderer = verifyPreviewRenderer;
        this.elementRegistry = elementRegistry;
        this.windowRegistry = windowRegistry;
        this.windowEnumerator = windowEnumerator;
        this.elementOperator = elementOperator;
        this.backgroundInput = backgroundInput;
        this.userActivity = userActivity;
        this.elementDetector = elementDetector;
        this.heldInputs = heldInputs;
        this.displayCatalog = displayCatalog;
    }

    @Override
    public String getName() {
        return "desktop_control";
    }

    @Override
    public String getDescription() {
        return "桌面键鼠控制工具（Computer Use 之'手'）：对屏幕执行鼠标/键盘操作，配合 desktop(action=capture) 截图完成 GUI 自动化任务。"
                + "\n【使用流程】① 先调用 desktop(action=capture) 截图（图上叠加 10×10 网格与 0~1000 刻度）；"
                + "② 读取目标位置对应的网格刻度，以 0~1000 归一化坐标调用本工具执行动作（可批量）；"
                + "③ 点击/拖拽前建议先用 desktop(action=capture, mark={x,y}) 校验坐标（准星正中目标再执行）；"
                + "④ 操作后建议再截图验证结果，失败则修正后重试。"
                + "\n【坐标协议】所有坐标使用 0~1000 归一化值（相对最近一次截图）：x 横向（0=最左、1000=最右）、"
                + "y 纵向（0=最上、1000=最下）；系统自动换算为屏幕物理坐标，与图片缩放/分辨率无关，无需你折算像素。"
                + "目标较小时可先用 desktop(action=capture) 的 region 局部放大截图，再读格以提高定位精度。"
                + "\n【预检机制】mouse_click / mouse_drag 的坐标执行前需通过准星校验：未校验时系统会先返回一张带准星的校验图（本批动作不执行），"
                + "你确认准星落在目标上后再次调用即可执行；修正坐标后会自动重新预检。已用 desktop(action=capture, mark) 主动校验过的坐标（3 分钟内）直接执行。"
                + "\n【批量多动作】使用 actions 数组一次执行 1~" + config.getControl().getMaxActionsPerCall()
                + " 个动作（按序执行，减少往返）；也支持单动作形态（顶层直接传 action 与动作参数）。"
                + "\n【动作集】mouse_move(x,y) / mouse_click(x,y,button,clicks) / mouse_drag(fromX,fromY,toX,toY) / "
                + "mouse_scroll(x,y,amount 正上负下) / key(key,modifiers[]) / type(text 键入文本) / "
                + "key_down(key) / key_up(key) / release_held（按住不放 / 释放 / 全部释放） / "
                + "hover(x,y,waitMs?,capture?)（悬停探测：移入等待 tooltip 后自动生成校验图） / screen_size(查屏幕尺寸)。"
                + "\n【hover 悬停探测】对拿不准语义的图标/按钮：先 hover 到目标坐标 → 等待 waitMs 毫秒（默认 800，0~3000）"
                + "等 tooltip 出现 → 自动截图并在悬停点绘制准星（校验图，同时完成该点校验登记，之后点击同点直接放行）——"
                + "你确认图标/按钮语义后再决定是否点击；hover 本身只有鼠标移动+等待，不会点击任何控件。"
                + "\n【操作纪律（定位精度）】① 小目标先放大闭环：目标小于约 50px（小图标/小按钮）时，先用 region 放大到目标约占画面 5% 以上，"
                + "并在【放大图空间】内完成校验与点击——直接使用放大图坐标（系统按最近基准自动换算），绝不跨图心算；"
                + "② 先探测、后点击：图标类/语义不明的目标（任务栏图标、桌面图标、纯图标按钮）先 hover(x,y) 看 tooltip 确认语义，再决定是否点击；"
                + "③ 先标定、再批量：批量操作前先做单点标定（优先使用【元素清单】中的机器坐标），首个点击结合回执确认命中后再继续；"
                + "出现未检测到变化的回执时先停下重新校验坐标，不要盲目重试。"
                + "\n【重要约束】① 能用 API 级工具（command/file_writer/git 等）完成的事，不要用 GUI 自动化；"
                + "② 严禁用于输入密码、支付确认、验证码等敏感操作；③ 需要坐标基准（先截图），无基准时坐标类动作会被拒绝。"
                + "\n【系统边界】UAC 提权窗口、锁屏界面不可操控；部分全屏 DirectX 场景受限；Wayland 下可能不可用。"
                + "\n【免坐标语义动作（优先使用）】截图返回的【元素清单】里有编号时，优先用这三个动作代替坐标点击——"
                + "它们让控件自己响应，不移动鼠标，因此不怕窗口被挡住、被最小化，也不受分辨率/缩放影响："
                + "click_element(element=\"3\") 触发按钮/菜单项/列表项；"
                + "set_value(element=\"3\", value=\"文本\") 直接写入输入框；"
                + "focus_element(element=\"3\") 聚焦控件。"
                + "scroll_into_view(element=\"3\") 把列表/树里的项目滚到可见区（ScrollItemPattern；控件需支持 scrollitem 能力）。"
                + "element 可换成 name（如 name=\"保存\"，可加 elementType=\"Button\" 缩小范围）。"
                + "这三个动作不需要坐标基准、不经过点击预检；"
                + "若控件本身不支持程序化触发，返回文案会说明原因并提示改用 mouse_click 坐标点击兜底。"
                + "\n【批内条件执行】每个动作可带 when={name,elementType,aid}：执行前先读一次界面，条件命中才执行，否则跳过（摘要里写「跳过」）；"
                + "动作可带 onError=\"continue\"：失败了也继续后面的动作（默认 stop：立即停下并把已完成的列出来）。"
                + "\n【条件等待 wait_for】在 actions 里插一步「等」：wait_for(until=\"element\", name=\"确定\", elementType=\"Button\", timeoutMs=3000)"
                + " 等控件出现（命中后会刷新元素快照，可直接 click_element）；wait_for(until=\"change\", timeoutMs=3000) 等画面发生变化。"
                + "适合「点按钮 → 等弹窗 → 点确定」在一批里跑完，不用每步回一趟模型。";
    }

    @Override
    public JsonNode getParameters() {
        ObjectNode parameters = objectMapper.createObjectNode();
        parameters.put("type", "object");
        parameters.put("description", "桌面键鼠动作（批量 actions 数组，或单动作顶层 action）");

        ObjectNode properties = objectMapper.createObjectNode();

        // 动作对象字段说明（actions 数组元素与单动作共用）
        ObjectNode actions = objectMapper.createObjectNode();
        actions.put("type", "array");
        actions.put("description", "【推荐】按序执行的动作列表（1~" + config.getControl().getMaxActionsPerCall()
                + " 个）。每个元素形如 {\"action\":\"mouse_click\",\"x\":500,\"y\":500}。坐标为 0~1000 归一化值，"
                + "基于最近一次 desktop(action=capture) 截图（读图上的网格刻度）。");
        ObjectNode items = objectMapper.createObjectNode();
        items.put("type", "object");
        ObjectNode itemProps = objectMapper.createObjectNode();
        itemProps.set("action", enumNode("动作类型",
                "mouse_move / mouse_click / mouse_drag / mouse_scroll / key / type / screen_size / hover"
                        + " / click_element / set_value / focus_element / scroll_into_view / wait_for"
                        + " / key_down / key_up / release_held"));
        itemProps.set("x", intNode("X 归一化坐标（0~1000；读最近截图的网格刻度：0=最左、1000=最右）"));
        itemProps.set("y", intNode("Y 归一化坐标（0~1000；读最近截图的网格刻度：0=最上、1000=最下）"));
        itemProps.set("button", enumNode("鼠标按键（mouse_click/mouse_drag 用）", "left / right / middle"));
        itemProps.set("clicks", intNode("点击次数（1=单击，2=双击；mouse_click 用，默认 1）"));
        itemProps.set("fromX", intNode("拖拽起点 X 归一化坐标（0~1000，mouse_drag 用）"));
        itemProps.set("fromY", intNode("拖拽起点 Y 归一化坐标（0~1000，mouse_drag 用）"));
        itemProps.set("toX", intNode("拖拽终点 X 归一化坐标（0~1000，mouse_drag 用）"));
        itemProps.set("toY", intNode("拖拽终点 Y 归一化坐标（0~1000，mouse_drag 用）"));
        itemProps.set("amount", intNode("滚轮格数（mouse_scroll 用；正数向上、负数向下，如 3 / -3）"));
        itemProps.set("key", strNode("按键名（key 用）：字母/数字/enter/esc/tab/space/backspace/delete/"
                + "home/end/pageup/pagedown/up/down/left/right/f1~f12 等"));
        ObjectNode modifiers = objectMapper.createObjectNode();
        modifiers.put("type", "array");
        modifiers.put("description", "修饰键（key 用，可选）：如 [\"ctrl\"]、[\"ctrl\",\"shift\"]；可选值 ctrl/alt/shift/meta(win/cmd)");
        ObjectNode modifierItems = objectMapper.createObjectNode();
        modifierItems.put("type", "string");
        modifiers.set("items", modifierItems);
        itemProps.set("modifiers", modifiers);
        itemProps.set("text", strNode("要键入的文本（type 用；支持中文/任意字符，经剪贴板粘贴）"));
        itemProps.set("waitMs", intNode("悬停等待毫秒数（hover 用，可选；默认 800，0~3000——等待 tooltip 出现后再截图）"));
        itemProps.set("capture", boolNode("悬停后是否自动截图生成校验图（hover 用，可选；默认 true）"));
        itemProps.set("element", strNode("元素编号（click_element / set_value / focus_element 用；"
                + "取自最近一次 desktop(action=capture) 的【元素清单】，如 \"3\" 或 \"#3\"；优先于 name）"));
        itemProps.set("name", strNode("元素名称（语义动作用；element 未提供时按名称查找，如 \"保存\"）"));
        itemProps.set("elementType", strNode("控件类型过滤（语义动作用，可选；如 Button / MenuItem，"
                + "用于缩小同名元素范围）"));
        itemProps.set("value", strNode("要写入的文本（set_value 用；传空字符串表示清空输入框）"));
        ObjectNode whenNode = objectMapper.createObjectNode();
        whenNode.put("type", "object");
        whenNode.put("description", "【可选，批内条件执行】前置条件：命中才执行本动作，否则跳过（不影响后续动作）。字段与 wait_for 条件一致，都给了要同时满足");
        ObjectNode whenProps = objectMapper.createObjectNode();
        whenProps.set("name", strNode("控件名称（包含匹配）"));
        whenProps.set("elementType", strNode("控件类型（相等，如 Button）"));
        whenProps.set("aid", strNode("控件 AutomationId（相等）"));
        whenNode.set("properties", whenProps);
        itemProps.set("when", whenNode);
        itemProps.set("onError", strNode("【可选，批内条件执行】stop（默认：失败即停）或 continue（失败记下但继续后面的动作）"));
        itemProps.set("until", enumNode("wait_for 等待条件（wait_for 用）", "element / change"));
        itemProps.set("aid", strNode("控件 AutomationId（wait_for 条件，可选；与 name/elementType 都给时需同时满足）"));
        itemProps.set("timeoutMs", intNode("等待超时毫秒（wait_for 用，可选；默认 3000，最大 15000）"));
        itemProps.set("pollMs", intNode("轮询间隔毫秒（wait_for 用，可选；默认 250，最小 50）"));
        itemProps.set("targetWindow", intNode("【可选，鼠标/滚轮/key 用】目标窗口编号（取 windows 清单的 #N）：带上后优先走"
                + "后台投递（不移动鼠标、不抢前台）；投递失败自动回退系统级键鼠。"
                + "不写时：若最近一次截图是窗口级（capture window=N），默认就是那个窗口。"));
        items.set("properties", itemProps);
        items.set("required", objectMapper.createArrayNode().add("action"));
        actions.set("items", items);
        properties.set("actions", actions);

        // 单动作兼容：顶层字段
        properties.set("action", enumNode("单动作兼容模式：直接传一个动作类型 + 对应参数（等价于 actions 数组只含一个元素）",
                "mouse_move / mouse_click / mouse_drag / mouse_scroll / key / type / screen_size / hover"
                        + " / click_element / set_value / focus_element / scroll_into_view / wait_for"));
        properties.set("x", intNode("单动作模式：X 归一化坐标（0~1000）"));
        properties.set("y", intNode("单动作模式：Y 归一化坐标（0~1000）"));
        properties.set("button", enumNode("单动作模式：鼠标按键", "left / right / middle"));
        properties.set("clicks", intNode("单动作模式：点击次数"));
        properties.set("fromX", intNode("单动作模式：拖拽起点 X 归一化坐标（0~1000）"));
        properties.set("fromY", intNode("单动作模式：拖拽起点 Y 归一化坐标（0~1000）"));
        properties.set("toX", intNode("单动作模式：拖拽终点 X 归一化坐标（0~1000）"));
        properties.set("toY", intNode("单动作模式：拖拽终点 Y 归一化坐标（0~1000）"));
        properties.set("amount", intNode("单动作模式：滚轮格数（正上负下）"));
        properties.set("key", strNode("单动作模式：按键名"));
        ObjectNode topModifiers = objectMapper.createObjectNode();
        topModifiers.put("type", "array");
        topModifiers.put("description", "单动作模式：修饰键（key 用），如 [\"ctrl\"]");
        ObjectNode topModifierItems = objectMapper.createObjectNode();
        topModifierItems.put("type", "string");
        topModifiers.set("items", topModifierItems);
        properties.set("modifiers", topModifiers);
        properties.set("text", strNode("单动作模式：要键入的文本"));
        properties.set("waitMs", intNode("单动作模式：hover 等待毫秒数（可选；默认 800，0~3000）"));
        properties.set("capture", boolNode("单动作模式：hover 是否自动截图生成校验图（可选；默认 true）"));
        properties.set("element", strNode("单动作模式：元素编号（语义动作用；如 \"3\" 或 \"#3\"）"));
        properties.set("name", strNode("单动作模式：元素名称（语义动作用；element 未提供时按名称查找）"));
        properties.set("elementType", strNode("单动作模式：控件类型过滤（语义动作用，可选）"));
        properties.set("value", strNode("单动作模式：要写入的文本（set_value 用）"));
        properties.set("until", enumNode("单动作模式：wait_for 等待条件", "element / change"));
        properties.set("aid", strNode("单动作模式：控件 AutomationId（wait_for 条件，可选）"));
        properties.set("timeoutMs", intNode("单动作模式：wait_for 超时毫秒（可选，默认 3000）"));
        properties.set("pollMs", intNode("单动作模式：wait_for 轮询间隔毫秒（可选，默认 250）"));
        properties.set("targetWindow", intNode("单动作模式：目标窗口编号（取 windows 清单的 #N）—— 带上则优先后台投递（不挪鼠标）"));

        parameters.set("properties", properties);
        return parameters;
    }

    // ==================== 主流程 ====================

    @Override
    public String execute(JsonNode arguments) {
        // 1. 总开关
        if (!config.isEnabled()) {
            return "【错误类型】【功能未启用】桌面自动化功能已关闭（配置项 desktop.enabled=false）。"
                    + "请在应用配置中启用后重试。";
        }

        // 2. 环境检查
        if (!platformAdapter.isEnvironmentReady()) {
            return "【错误类型】【环境不支持】当前运行环境为无图形界面（Headless）模式，无法进行桌面键鼠控制。"
                    + "桌面自动化功能仅支持有图形界面的桌面环境。";
        }

        // 3. 解析动作列表
        List<JsonNode> actions = DesktopActionSummary.extractActions(arguments);
        if (actions.isEmpty()) {
            return "【错误类型】【参数错误】缺少动作定义：请使用 actions 数组（批量形态）或顶层 action 字段"
                    + "（单动作形态）。示例：{\"actions\": [{\"action\": \"mouse_click\", \"x\": 640, \"y\": 360}]}";
        }

        // 4. 数量上限
        int maxActions = Math.max(1, config.getControl().getMaxActionsPerCall());
        if (actions.size() > maxActions) {
            return "【错误类型】【动作数超限】单次调用最多 " + maxActions + " 个动作（收到 " + actions.size()
                    + " 个）。请拆分为多次调用，或先执行关键动作后再继续。";
        }

        // 5. 动作合法性 + 坐标基准检查
        Long conversationId = ToolContext.getConversationId();
        CaptureContext captureContext = conversationId == null ? null : captureContextRegistry.get(conversationId);
        boolean needsBase = false;
        for (int i = 0; i < actions.size(); i++) {
            String type = DesktopActionSummary.actionType(actions.get(i));
            if (!KNOWN_ACTIONS.contains(type)) {
                return "【错误类型】【参数错误】第 " + (i + 1) + " 个动作类型非法：'"
                        + (type.isBlank() ? "缺少 action" : type) + "'。可选值："
                        + String.join(" / ", KNOWN_ACTIONS);
            }
            if (DesktopActionSummary.needsCoordinateBase(type)) {
                needsBase = true;
            }
        }
        if (needsBase && captureContext == null) {
            return "【错误类型】【缺少坐标基准】使用坐标类动作（鼠标移动/点击/拖拽/滚轮）前，请先调用一次 "
                    + "desktop(action=capture) 截取整屏建立坐标基准（本工具坐标使用 0~1000 归一化值，读最近截图的网格刻度，"
                    + "系统自动换算为屏幕物理坐标）。";
        }

        // 5.4 窗口级基准校验（batch6）：窗口截图后窗口被拖动/改尺寸/关闭时，旧坐标就指到别处了。
        // 宁可拒执行并让重截图，也不能拿旧坐标误点。
        if (needsBase && captureContext != null && captureContext.isWindowScoped()) {
            String baselineError = checkWindowBaseline(captureContext);
            if (baselineError != null) {
                return baselineError;
            }
        }

        // 5.45 应用黑名单（按窗口进程名）：命中就拒整批（坐标动作与后台投递都拦）
        String blockedError = checkBlockedApps(actions, captureContext);
        if (blockedError != null) {
            return blockedError;
        }

        // 5.5 预检闸门（先验证后执行）：click/drag 坐标未经准星校验时，先生成校验图（不执行任何动作）
        if (verifyRegistry != null && verifyPreviewRenderer != null) {
            List<int[]> pending = DesktopVerifySupport.pendingVerifyPoints(
                    config.getControl().isVerifyBeforeClick(), captureContext,
                    snapshotOf(conversationId), actions, conversationId, verifyRegistry);
            if (!pending.isEmpty()) {
                String renderError = verifyPreviewRenderer.renderVerifyPreview(
                        conversationId, ToolContext.getUserId(), pending);
                if (renderError != null) {
                    return "【错误类型】【预检失败】无法生成坐标校验图：" + renderError
                            + "。可先手动调用 desktop(action=capture, mark={x,y}) 校验坐标后重试。";
                }
                // 校验图已注入（模型下一轮可见）→ 登记记录：模型确认后重发同坐标即放行执行
                for (int[] p : pending) {
                    verifyRegistry.record(conversationId, p[0], p[1]);
                }
                log.info("桌面预检拦截: conversationId={}, pendingPoints={}", conversationId, pending.size());
                return DesktopVerifySupport.buildPrecheckText(pending);
            }
        }

        // 6. 创建 Robot（一次性，全批次复用）
        Robot robot;
        try {
            robot = new Robot();
        } catch (Exception e) {
            log.warn("Robot 初始化失败: {}", e.getMessage());
            return "【错误类型】【环境不支持】键鼠控制初始化失败：" + e.getMessage()
                    + "。（macOS 需要'辅助功能'权限；Wayland 环境可能受限）请检查系统权限后重试。";
        }

        // 7. 逐动作执行（每动作前取消检查 + 动作间延迟）
        boolean hadContexts = hasActiveContexts(conversationId);
        int delayMs = Math.max(0, config.getControl().getActionDelayMs());
        List<String> doneSummaries = new ArrayList<>();
        for (int i = 0; i < actions.size(); i++) {
            JsonNode act = actions.get(i);

            // 取消检查（任务取消后立即停止后续动作）
            if (isCancelled(conversationId, hadContexts)) {
                log.info("桌面控制检测到任务取消，停止后续动作: conversationId={}, done={}/{}",
                        conversationId, i, actions.size());
                releaseHeldInputsQuietly(robot);
                return buildCancelledText(doneSummaries, i, actions.size());
            }

            String type = DesktopActionSummary.actionType(act);
            String summary = DesktopActionSummary.summarize(act);

            // ★ when 守卫（批内条件执行）：条件不满足就跳过本动作，不影响后续
            String skipReason = evaluateWhen(act);
            if (skipReason != null) {
                doneSummaries.add(summary + "：（跳过）" + skipReason);
                log.info("桌面动作被 when 条件跳过 [{}/{}]: {} - {}", i + 1, actions.size(), summary, skipReason);
                continue;
            }

            try {
                // ★ 动作附加说明（如 hover 的校验图生成结果；其余动作为 null）
                String actionNote = executeAction(robot, act, type, captureContext);
                doneSummaries.add(actionNote == null || actionNote.isEmpty()
                        ? summary : summary + "：" + actionNote);
                log.info("桌面动作已执行 [{}/{}]: {}", i + 1, actions.size(), summary);
            } catch (ActionFailedException e) {
                log.warn("桌面动作失败 [{}/{}] {}: {}", i + 1, actions.size(), summary, e.getMessage());
                // ★ onError=continue：记下失败但继续后面的动作（默认 stop：立即停下并返回部分成功）
                if ("continue".equalsIgnoreCase(act.path("onError").asText(""))) {
                    doneSummaries.add(summary + "：失败（onError=continue，继续后面的动作）— " + e.getMessage());
                    if (i < actions.size() - 1 && delayMs > 0) {
                        sleepQuietly(delayMs);
                    }
                    continue;
                }
                releaseHeldInputsQuietly(robot);
                return buildPartialFailureText(doneSummaries, i, actions.size(), summary, e.getMessage());
            }

            // 动作间延迟（最后一个动作后不延迟）
            if (i < actions.size() - 1 && delayMs > 0) {
                try {
                    Thread.sleep(delayMs);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    releaseHeldInputsQuietly(robot);
                    return buildCancelledText(doneSummaries, i + 1, actions.size());
                }
            }
        }

        // 8. 成功返回（还有按住未放的键要提醒：它们会持续影响后续输入）
        return buildSuccessText(doneSummaries, actions.size()) + buildHeldInputsNote();
    }

    // ==================== 授权豁免（预检轮无副作用） ====================

    /**
     * 授权层钩子：判定本次调用是否会被预检闸门拦截（=无副作用，仅出校验图）。
     *
     * <p><b>与 execute 内闸门严格同源</b>（同一 {@link DesktopVerifySupport#pendingVerifyPoints}
     * 判定 + 同类前置条件），保证"免授权执行的调用"确实不会产生键鼠副作用；判定异常/不确定时
     * 返回 false（保守走正常授权）。同会话工具调用串行执行，判定与执行之间无并发写入。</p>
     */
    @Override
    public boolean isSideEffectFreePreflight(JsonNode arguments) {
        try {
            if (!config.isEnabled() || verifyRegistry == null || verifyPreviewRenderer == null) {
                return false;
            }
            if (!config.getControl().isVerifyBeforeClick()) {
                return false;
            }
            Long conversationId = ToolContext.getConversationId();
            if (conversationId == null) {
                return false;
            }
            CaptureContext ctx = captureContextRegistry.get(conversationId);
            if (ctx == null) {
                return false;
            }
            List<JsonNode> actions = DesktopActionSummary.extractActions(arguments);
            if (actions.isEmpty()) {
                return false;
            }
            // ctx 已是「有截图坐标基准」的等价条件（:516 取到，:517-519 已拦掉 null），
            // 所以把原来的硬编码 hasBaseline=true 换成 ctx 后行为不变：无基准时本方法早已 return false。
            return !DesktopVerifySupport.pendingVerifyPoints(true, ctx, snapshotOf(conversationId),
                    actions, conversationId, verifyRegistry).isEmpty();
        } catch (Exception e) {
            log.debug("预检免授权判定异常（走正常授权）: {}", e.getMessage());
            return false;
        }
    }

    /**
     * 取会话最近一次元素快照（无则 null）。
     *
     * <p><b>为什么收在这里</b>：预检闸门与授权豁免两个调用点<b>必须传同一组</b> ctx / 快照
     * （见 {@link DesktopVerifySupport} 类注释「判定严格同源」）——一处把清单坐标放行、
     * 另一处仍当无副作用拦截，会让授权层与实际执行不一致。共用本方法，避开两处各写一遍取值表达式。</p>
     */
    private DesktopElementRegistry.ElementSnapshot snapshotOf(Long conversationId) {
        if (elementRegistry == null || conversationId == null) {
            return null;
        }
        return elementRegistry.get(conversationId);
    }

    // ==================== 动作执行 ====================

    /**
     * 执行单个动作（坐标类动作经 CaptureContext 归一化换算回物理屏幕坐标）。
     *
     * @return 动作附加说明（★ 如 hover 的校验图生成结果；其余动作返回 null，不改变原有行为）
     */
    private String executeAction(Robot robot, JsonNode act, String type, CaptureContext ctx)
            throws ActionFailedException {
        String note = null;
        switch (type) {
            case "mouse_move" -> {
                int x = toScreenX(ctx, act, "x");
                int y = toScreenY(ctx, act, "y");
                requireUserIdle();
                robot.mouseMove(x, y);
            }
            case "mouse_click" -> {
                int x = toScreenX(ctx, act, "x");
                int y = toScreenY(ctx, act, "y");
                int buttonMask = resolveButtonMask(act.path("button").asText("left"));
                int clicks = Math.max(1, Math.min(3, act.path("clicks").asInt(1)));
                // ★ 后台投递（batch6）：有目标窗口时先试 PostMessage（不挪鼠标、不抢前台）
                DesktopWindow target = resolveTargetWindow(act, ctx);
                String bgNote = tryBackgroundClick(target, x, y, act.path("button").asText("left"), clicks, ctx);
                if (bgNote == null) {
                    requireUserIdle();
                    robot.mouseMove(x, y);
                    // ★ 点击命中回执：点击前抓基准帧 F0（在 mouseMove 之后抓取——隔离 hover 视觉变化，
                    //   避免"未命中"场景因 hover 变色误报；配置关闭/抓取失败返回 null → 自动跳过回执）
                    BufferedImage feedbackBefore = captureClickBeforeFrame(ctx);
                    for (int i = 0; i < clicks; i++) {
                        robot.mousePress(buttonMask);
                        robot.mouseRelease(buttonMask);
                        if (i < clicks - 1) {
                            sleepQuietly(CLICK_INTERVAL_MS);
                        }
                    }
                    // ★ 点击后：等待渲染 → 抓对比帧 F1 → 差分 → 回执 note（失败自动降级，不阻断点击）
                    note = buildClickFeedbackNote(ctx, feedbackBefore);
                } else {
                    note = bgNote;
                }
            }
            case "mouse_drag" -> {
                int fromX = toScreenX(ctx, act, "fromX");
                int fromY = toScreenY(ctx, act, "fromY");
                int toX = toScreenX(ctx, act, "toX");
                int toY = toScreenY(ctx, act, "toY");
                int buttonMask = resolveButtonMask(act.path("button").asText("left"));
                requireUserIdle();
                robot.mouseMove(fromX, fromY);
                sleepQuietly(CLICK_INTERVAL_MS);
                robot.mousePress(buttonMask);
                try {
                    // 分步移动（中间移动事件，提升画布/列表拖拽兼容性）
                    for (int i = 1; i <= DRAG_STEPS; i++) {
                        int mx = fromX + (toX - fromX) * i / DRAG_STEPS;
                        int my = fromY + (toY - fromY) * i / DRAG_STEPS;
                        robot.mouseMove(mx, my);
                        sleepQuietly(DRAG_STEP_INTERVAL_MS);
                    }
                } finally {
                    robot.mouseRelease(buttonMask);
                }
            }
            case "mouse_scroll" -> {
                int x = toScreenX(ctx, act, "x");
                int y = toScreenY(ctx, act, "y");
                int amount = act.path("amount").asInt(0);
                if (amount == 0) {
                    throw new ActionFailedException("mouse_scroll 的 amount 不能为 0");
                }
                DesktopWindow target = resolveTargetWindow(act, ctx);
                String bgNote = tryBackgroundScroll(target, x, y, amount, ctx);
                if (bgNote == null) {
                    requireUserIdle();
                    robot.mouseMove(x, y);
                    // 约定：正数向上、负数向下；Robot.mouseWheel 正数向下 → 取反
                    robot.mouseWheel(-amount);
                } else {
                    note = bgNote;
                }
            }
            case "key" -> {
                String keyName = act.path("key").asText("");
                if (keyName.isBlank()) {
                    throw new ActionFailedException("key 动作缺少 key 参数（如 \"c\"、\"enter\"、\"f5\"）");
                }
                int keyCode = resolveKeyCode(keyName);
                int[] modifierCodes = resolveModifiers(act.path("modifiers"));
                // ★ 后台投递（batch6）：有目标窗口时先试 PostMessage 到窗口焦点控件。
                //   注意键码两套体系：PostMessage 要 Win32 虚拟键码，Robot 要 KeyEvent 常量。
                DesktopWindow keyTarget = resolveTargetWindow(act, ctx);
                String keyBgNote = tryBackgroundKey(keyTarget, keyName,
                        resolveWin32KeyCode(keyName), resolveWin32ModifierCodes(act.path("modifiers")));
                if (keyBgNote != null) {
                    note = keyBgNote;
                } else {
                    requireUserIdle();
                    for (int mod : modifierCodes) {
                        robot.keyPress(mod);
                    }
                    try {
                        robot.keyPress(keyCode);
                        robot.keyRelease(keyCode);
                    } finally {
                        for (int i = modifierCodes.length - 1; i >= 0; i--) {
                            robot.keyRelease(modifierCodes[i]);
                        }
                    }
                }
            }
            case "type" -> {
                String text = act.path("text").asText("");
                if (text.isEmpty()) {
                    throw new ActionFailedException("type 动作缺少 text 参数（要键入的文本）");
                }
                if (text.length() > TYPE_TEXT_MAX_LENGTH) {
                    throw new ActionFailedException("type 文本过长（" + text.length() + " 字符，上限 "
                            + TYPE_TEXT_MAX_LENGTH + "）");
                }
                requireUserIdle();
                pasteViaClipboard(robot, text);
            }
            case "key_down" -> {
                String keyName = act.path("key").asText("").trim();
                if (keyName.isEmpty()) {
                    throw new ActionFailedException("key_down 缺少 key 参数（如 \"shift\"、\"ctrl\"）。");
                }
                int keyCode = resolveKeyCode(keyName);
                requireUserIdle();
                robot.keyPress(keyCode);
                if (heldInputs != null) {
                    heldInputs.hold(ToolContext.getConversationId(), keyName);
                }
                note = "已按住 " + keyName + "（未释放）——请稍后用 key_up(key=\"" + keyName
                        + "\") 放开，或 release_held 一次释放全部";
            }
            case "key_up" -> {
                String keyName = act.path("key").asText("").trim();
                if (keyName.isEmpty()) {
                    throw new ActionFailedException("key_up 缺少 key 参数（要与 key_down 的 key 一致）。");
                }
                int keyCode = resolveKeyCode(keyName);
                robot.keyRelease(keyCode);
                if (heldInputs != null) {
                    heldInputs.release(ToolContext.getConversationId(), keyName);
                }
                note = "已释放 " + keyName;
            }
            case "release_held" -> {
                Long heldConversationId = ToolContext.getConversationId();
                List<String> keys = heldInputs == null ? List.of() : heldInputs.heldKeys(heldConversationId);
                for (String key : keys) {
                    try {
                        robot.keyRelease(resolveKeyCode(key));
                    } catch (Exception ignored) {
                        // 键名解析失败也要继续释放其它键
                    }
                }
                if (heldInputs != null) {
                    heldInputs.clear(heldConversationId);
                }
                note = keys.isEmpty() ? "当前没有按住未放的键"
                        : "已释放仍按住的键：" + String.join("、", keys);
            }
            case "hover" -> {
                // ★ hover 悬停探测：移入 → 等待 tooltip → 自动截图出校验图（复用预检图链路，无点击副作用）
                int normX = requireNormCoordinate(act, "x");
                int normY = requireNormCoordinate(act, "y");
                if (ctx == null) {
                    throw new ActionFailedException("缺少坐标基准，请先调用 desktop(action=capture) 截图（坐标使用 0~1000 归一化值）");
                }
                requireUserIdle();
                robot.mouseMove(ctx.normToScreenX(normX), ctx.normToScreenY(normY));
                int waitMs = resolveHoverWaitMs(act);
                sleepQuietly(waitMs);
                boolean capture = act.path("capture").asBoolean(true);
                if (!capture) {
                    note = "已悬停 " + waitMs + " 毫秒（capture=false，未自动截图）";
                } else {
                    Long conversationId = ToolContext.getConversationId();
                    String renderError = (verifyPreviewRenderer == null || conversationId == null)
                            ? "当前上下文不支持自动校验图（仅完成悬停）"
                            : verifyPreviewRenderer.renderVerifyPreview(
                                    conversationId, ToolContext.getUserId(), List.of(new int[]{normX, normY}));
                    if (renderError == null) {
                        // 顺带完成该点校验登记：后续点击/拖拽同点（±容差内）直接放行
                        if (verifyRegistry != null) {
                            verifyRegistry.record(conversationId, normX, normY);
                        }
                        note = "已悬停并生成校验图；如 tooltip 未出现可增大 waitMs 重试";
                    } else {
                        note = "已悬停，但校验图生成失败：" + renderError + "；可手动调用 desktop(action=capture) 截图确认";
                    }
                }
            }
            case "screen_size" -> {
                // 无副作用：仅作为信息型动作（实际尺寸在结果文本中统一返回）
            }
            // ★ 免坐标语义动作（batch4）：走 UIA 控件能力直接触发，不移动鼠标、不经过点击预检
            case "click_element" -> note = executeSemanticAction(act, "click");
            case "set_value" -> note = executeSemanticAction(act, "setvalue");
            case "focus_element" -> note = executeSemanticAction(act, "focus");
            case "scroll_into_view" -> note = executeSemanticAction(act, "scrollintoview");
            case "wait_for" -> note = executeWaitFor(act);
            default -> throw new ActionFailedException("未知动作类型: " + type);
        }
        return note;
    }

    // ==================== when 守卫（批内条件执行） ====================

    /**
     * when 守卫：动作带 {@code when={name, elementType, aid}} 时，先读一次界面元素树，
     * 只有条件命中才执行本动作，否则跳过（不报错、不阻断后面的动作）。
     *
     * <p>给「不确定按钮在不在」这类步骤用：放一个带 when 的 click_element，不在就跳过，
     * 不用回一趟模型判断。</p>
     *
     * @return null = 继续执行；非 null = 跳过原因（直接写进动作摘要）
     */
    private String evaluateWhen(JsonNode act) {
        JsonNode when = act.path("when");
        if (!when.isObject()) {
            return null;
        }
        String name = when.path("name").asText("").trim();
        String type = when.path("elementType").asText("").trim();
        String aid = when.path("aid").asText("").trim();
        if (name.isEmpty() && type.isEmpty() && aid.isEmpty()) {
            return null;
        }
        if (elementDetector == null) {
            return null;
        }
        ElementDetectionResult result = elementDetector.detect(currentReadArea());
        for (DetectedElement element : result.elements()) {
            if (matchesWait(element, name, type, aid)) {
                return null;
            }
        }
        return "当前界面没有匹配条件的控件（name=\"" + name + "\""
                + (type.isEmpty() ? "" : ", elementType=" + type)
                + (aid.isEmpty() ? "" : ", aid=" + aid) + "）";
    }

    // ==================== 条件等待（wait_for：等控件出现 / 等画面变化） ====================

    /** wait_for 默认超时（毫秒） */
    private static final int WAIT_FOR_DEFAULT_TIMEOUT_MS = 3000;

    /** wait_for 超时上限（毫秒）——等待是阻塞的，别让一次调用挂太久 */
    private static final int WAIT_FOR_MAX_TIMEOUT_MS = 15000;

    /** wait_for 默认轮询间隔（毫秒） */
    private static final int WAIT_FOR_DEFAULT_POLL_MS = 250;

    /** wait_for 轮询间隔下限（毫秒） */
    private static final int WAIT_FOR_MIN_POLL_MS = 50;

    /**
     * 条件等待（wait_for）：等某个控件出现，或等画面发生变化。
     *
     * <p>解决「点一下按钮 → 得回一趟模型再截图看弹窗出来没有」这种一步一往返的慢：
     * 放进 actions 批量里就能写「点按钮 → 等「确定」出现 → 点确定」一个批次跑完。</p>
     */
    private String executeWaitFor(JsonNode act) throws ActionFailedException {
        String until = act.path("until").asText("element").trim().toLowerCase(Locale.ROOT);
        if (until.isEmpty()) {
            until = "element";
        }
        int timeoutMs = clampInt(act.path("timeoutMs").asInt(WAIT_FOR_DEFAULT_TIMEOUT_MS),
                100, WAIT_FOR_MAX_TIMEOUT_MS);
        int pollMs = clampInt(act.path("pollMs").asInt(WAIT_FOR_DEFAULT_POLL_MS),
                WAIT_FOR_MIN_POLL_MS, 2000);
        if ("change".equals(until)) {
            return waitForChange(timeoutMs, pollMs);
        }
        if (!"element".equals(until)) {
            throw new ActionFailedException("wait_for 的 until 只支持 element（等控件出现）或 change（等画面变化），"
                    + "收到：" + until);
        }
        return waitForElement(act, timeoutMs, pollMs);
    }

    /**
     * 等某个控件出现（每 pollMs 读一次界面元素树）。
     *
     * <p>命中后会把这次读到的清单写回会话快照（编号与 snapshotId 一起刷新），
     * 所以后续可以直接 click_element(element="#N")。</p>
     */
    private String waitForElement(JsonNode act, int timeoutMs, int pollMs) throws ActionFailedException {
        if (elementDetector == null) {
            throw new ActionFailedException("当前环境未装配元素检测器，wait_for(until=element) 不可用；可改用 until=change 等画面变化。");
        }
        String wantedName = act.path("name").asText("").trim();
        String wantedType = act.path("elementType").asText("").trim();
        String wantedAid = act.path("aid").asText("").trim();
        if (wantedName.isEmpty() && wantedType.isEmpty() && wantedAid.isEmpty()) {
            throw new ActionFailedException("wait_for(until=element) 至少需要 name / elementType / aid 之一，"
                    + "用来描述要等的控件（如 {\"action\":\"wait_for\",\"name\":\"确定\",\"elementType\":\"Button\"}）。");
        }
        Rectangle area = currentReadArea();
        Long conversationId = ToolContext.getConversationId();
        long started = System.currentTimeMillis();
        long deadline = started + timeoutMs;
        while (true) {
            ElementDetectionResult result = elementDetector.detect(area);
            if (result.status() == ElementDetectionResult.Status.UNSUPPORTED) {
                return "wait_for(until=element) 当前不可用：" + result.detail()
                        + "（元素检测仅 Windows 生效）。可改用 wait_for(until=change) 等画面变化。";
            }
            List<DetectedElement> elements = result.elements();
            int index = 0;
            for (DetectedElement element : elements) {
                index++;
                if (!matchesWait(element, wantedName, wantedType, wantedAid)) {
                    continue;
                }
                if (elementRegistry != null && conversationId != null) {
                    elementRegistry.put(conversationId, result.snapshotId(), elements);
                }
                long cost = System.currentTimeMillis() - started;
                return "已等到控件 " + describeElement(element) + " 出现（元素 #" + index + "，用时 " + cost
                        + " ms）；元素清单已刷新，可直接 click_element(element=\"" + index + "\") 或按坐标点击。";
            }
            if (System.currentTimeMillis() >= deadline) {
                return "等待 " + timeoutMs + " ms 超时：没有出现匹配的控件（name=\"" + wantedName + "\""
                        + (wantedType.isEmpty() ? "" : ", elementType=" + wantedType)
                        + (wantedAid.isEmpty() ? "" : ", aid=" + wantedAid) + "）。\n"
                        + "可 desktop(action=read_tree) 看当前有哪些控件，或把 timeoutMs 调大些重试。";
            }
            // 取消检查：wait_for 会阻塞最多 15 秒，取消时要能尽快退出（不能只等超时）
            if (isCancelled(conversationId, false)) {
                return "等待被取消（已等 " + (System.currentTimeMillis() - started) + " ms）。";
            }
            // 用可中断的 sleep：sleepQuietly 会把 InterruptedException 吃掉重设中断标志，
            // 在循环里会变成「每轮 sleep 立即抛」的忙等，直到 deadline
            try {
                Thread.sleep(pollMs);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new ActionFailedException("等待被中断。");
            }
        }
    }

    /**
     * 等画面发生变化（每 pollMs 截一次当前区域，与基准帧抽样比较）。
     *
     * <p>适合等那些「没有控件可等」的变化：加载完成、页面切换、进度条消失（后者靠元素等不到）。</p>
     */
    private String waitForChange(int timeoutMs, int pollMs) throws ActionFailedException {
        Rectangle area = currentReadArea();
        BufferedImage before;
        try {
            before = new Robot().createScreenCapture(area);
        } catch (Exception e) {
            throw new ActionFailedException("wait_for(until=change) 截图失败：" + e.getMessage());
        }
        long started = System.currentTimeMillis();
        long deadline = started + timeoutMs;
        try {
            Robot robot = new Robot();
            while (true) {
                Thread.sleep(pollMs);
                BufferedImage now = robot.createScreenCapture(area);
                if (framesDiffer(before, now)) {
                    return "画面已发生变化（用时 " + (System.currentTimeMillis() - started) + " ms）——"
                            + "可 desktop(action=read_tree, showDiff=true) 或再截图确认现在的界面。";
                }
                if (System.currentTimeMillis() >= deadline) {
                    return "等待 " + timeoutMs + " ms 超时：画面没有明显变化。"
                            + "可 desktop(action=capture) 看当前界面，或改用 wait_for(until=element) 等特定控件。";
                }
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new ActionFailedException("等待被中断。");
        } catch (Exception e) {
            throw new ActionFailedException("wait_for(until=change) 执行失败：" + e.getMessage());
        }
    }

    /** 控件是否匹配 wait_for 的等待条件（null/空白参数不参与比较） */
    static boolean matchesWait(DetectedElement element, String name, String type, String aid) {
        if (element == null) {
            return false;
        }
        if (aid != null && !aid.isEmpty() && !aid.equalsIgnoreCase(element.automationId())) {
            return false;
        }
        if (type != null && !type.isEmpty() && !type.equalsIgnoreCase(element.type())) {
            return false;
        }
        if (name != null && !name.isEmpty()) {
            String elementName = element.name() == null ? "" : element.name();
            if (!elementName.equalsIgnoreCase(name) && !elementName.contains(name)) {
                return false;
            }
        }
        return true;
    }

    /**
     * 两帧是否「有变化」：在抽样网格上比较像素（每信道差 > 30 算变），变化占比 ≥ 0.2% 即算变化。
     *
     * <p>抽样而不是逐像素：一帧 1920x1080 逐像素比要几十毫秒，抽样到 128x72 点只要 1ms 左右，
     * 而「弹窗弹出 / 页面切换」这类变化的面积远大于 0.2%。</p>
     */
    static boolean framesDiffer(BufferedImage a, BufferedImage b) {
        if (a == null || b == null) {
            return false;
        }
        if (a.getWidth() != b.getWidth() || a.getHeight() != b.getHeight()) {
            return true;
        }
        int stepX = Math.max(1, a.getWidth() / 128);
        int stepY = Math.max(1, a.getHeight() / 72);
        long total = 0;
        long changed = 0;
        for (int y = 0; y < a.getHeight(); y += stepY) {
            for (int x = 0; x < a.getWidth(); x += stepX) {
                total++;
                if (pixelDiff(a.getRGB(x, y), b.getRGB(x, y)) > 30) {
                    changed++;
                }
            }
        }
        // 0.2% ≈ total / 500
        return total > 0 && changed * 500L >= total;
    }

    /** 两个像素的最大单信道差异（0~255） */
    private static int pixelDiff(int p1, int p2) {
        int dr = Math.abs(((p1 >> 16) & 0xFF) - ((p2 >> 16) & 0xFF));
        int dg = Math.abs(((p1 >> 8) & 0xFF) - ((p2 >> 8) & 0xFF));
        int db = Math.abs((p1 & 0xFF) - (p2 & 0xFF));
        return Math.max(dr, Math.max(dg, db));
    }

    /** wait_for 读屏/读树用的区域：最近一次截图的坐标基准区域；没有时用全虚拟屏并集 */
    private Rectangle currentReadArea() {
        Long conversationId = ToolContext.getConversationId();
        CaptureContext ctx = conversationId == null ? null : captureContextRegistry.get(conversationId);
        if (ctx != null && ctx.physicalWidth() > 0 && ctx.physicalHeight() > 0) {
            return new Rectangle(ctx.physicalX(), ctx.physicalY(), ctx.physicalWidth(), ctx.physicalHeight());
        }
        // 无基准时用全虚拟屏并集（数据源：DesktopDisplayCatalog，内建 AWT 主屏 → 1920×1080 三级兜底）
        return displayCatalog.virtualScreen();
    }

    /** 把整数夹到 [min, max] */
    private static int clampInt(int value, int min, int max) {
        return Math.min(Math.max(value, min), max);
    }

    // ==================== 按住不放的键（held inputs） ====================

    /** 成功回执里的「仍按住的键」提醒（没有则空串） */
    private String buildHeldInputsNote() {
        if (heldInputs == null) {
            return "";
        }
        List<String> keys = heldInputs.heldKeys(ToolContext.getConversationId());
        if (keys.isEmpty()) {
            return "";
        }
        return "\n· 【仍按住的键】" + String.join("、", keys)
                + "——它们现在还处于按下状态（会持续影响后续输入）。请尽快用 key_up(key=\"…\") 释放，"
                + "或 release_held 一次释放全部。";
    }

    /** 取消/失败时把仍按住的键放开（best-effort，不抛） */
    private void releaseHeldInputsQuietly(Robot robot) {
        if (heldInputs == null) {
            return;
        }
        Long conversationId = ToolContext.getConversationId();
        List<String> keys = heldInputs.heldKeys(conversationId);
        for (String key : keys) {
            try {
                robot.keyRelease(resolveKeyCode(key));
            } catch (Exception ignored) {
                // 释不掉就继续试下一个（不阻断取消/失败返回）
            }
        }
        heldInputs.clear(conversationId);
    }

    // ==================== 用户空闲门禁（系统级键鼠前） ====================

    /**
     * 系统级键鼠输入前的「用户空闲」门禁。
     *
     * <p>Robot 的键鼠走真实桌面输入队列：用户正在打字 / 挪鼠标时点下去，既打断用户，
     * 也可能被用户的下一次输入覆盖。这里等一个短暂的空闲间隔；等不到就不派发本次系统输入
     * （后台投递与免坐标语义动作不走这条路径，不受影响）。</p>
     *
     * @throws ActionFailedException 用户在 maxWait 内仍在操作 → 本批停止执行
     */
    private void requireUserIdle() throws ActionFailedException {
        // 系统级输入总开关：关掉后只能用后台投递（targetWindow）或免坐标语义动作
        if (!config.getControl().isAllowSystemInput()) {
            throw new ActionFailedException("系统级键鼠输入已被关闭（desktop.control.allow-system-input=false）——"
                    + "本次没有移动真实鼠标/键盘。\n"
                    + "下一步：改用带 targetWindow 的后台投递（不挪鼠标、不抢前台）或免坐标语义动作"
                    + "（click_element / set_value / scroll_into_view 等）；或在应用配置里打开系统输入开关。");
        }
        if (userActivity == null || !config.getControl().isUserActivityCheck()) {
            return;
        }
        DesktopUserActivity.WaitResult wait = userActivity.awaitQuiet(
                config.getControl().getUserActivityQuietMs(),
                config.getControl().getUserActivityMaxWaitMs());
        if (!wait.ok()) {
            throw new ActionFailedException("用户正在操作这台电脑（最近 " + wait.idleMs()
                    + " 毫秒内有键盘/鼠标输入），为避免打断用户，本批已停止执行（没有发出系统级输入）。\n"
                    + "下一步：稍后重试；或改用带 targetWindow 的后台投递 / 免坐标语义动作"
                    + "（click_element / set_value 等，不动鼠标、不抢前台）。");
        }
    }

    // ==================== 窗口级基准校验（batch6） ====================

    /**
     * 校验窗口级坐标基准是否仍有效（窗口没被挪/改尺寸/关掉）。
     *
     * <p>重新枚举一次当前窗口（常驻进程，约 0.3s），拿「截图时的窗口矩形」与「现在的矩形」
     * 对比；变了就返回拒绝文案（指引重新截图），没变返回 null（放行）。</p>
     *
     * @param ctx 最近一次截图上下文（窗口级）
     * @return null=基准有效；非 null=可直接返回给模型的拒绝文案
     */
    private String checkWindowBaseline(CaptureContext ctx) {
        if (windowEnumerator == null) {
            return null;   // 未装配校验器：不阻断主链（宁可行旧行为，不静默卡死）
        }
        try {
            DesktopWindowEnumerator.WindowList current = windowEnumerator.list();
            if (!current.ok()) {
                // 枚举失败（脚本异常 / 非 Windows）：无法确认窗口是否被挪动 → 拒执行，而不是放行。
                // 拒绝不消耗状态（基准不失效），重枚举或重截即可恢复；文案里保留「改用全屏 capture」出口，
                // 避免枚举长期失效时窗口级动作变成死路。
                log.warn("窗口基准校验时窗口枚举失败（拒绝执行）: {}", current.error());
                return DesktopWindowBaseline.buildUnavailableText(ctx, current.error());
            }
            DesktopWindowBaseline.CheckResult result =
                    DesktopWindowBaseline.check(ctx, current.windows());
            if (result.valid()) {
                return null;
            }
            log.info("窗口级基准失效: hwnd={}, status={}", ctx.windowHwnd(), result.status());
            return DesktopWindowBaseline.buildInvalidText(ctx, result);
        } catch (Exception e) {
            log.error("窗口基准校验异常（拒绝执行）", e);
            return DesktopWindowBaseline.buildUnavailableText(ctx, e.getMessage());
        }
    }

    // ==================== 应用黑名单（按窗口进程名） ====================

    /**
     * 应用黑名单检查：被点名（targetWindow / 窗口级截图基准）的窗口，若其进程在黑名单里，整批拒执行。
     *
     * @return null = 放行；非 null = 可直接返回给模型的拒绝文案
     */
    private String checkBlockedApps(List<JsonNode> actions, CaptureContext ctx) {
        if (config.getControl().getBlockedApps() == null || config.getControl().getBlockedApps().isEmpty()) {
            return null;
        }
        Long conversationId = ToolContext.getConversationId();
        for (JsonNode act : actions) {
            int number = act.path("targetWindow").asInt(0);
            if (number > 0 && windowRegistry != null) {
                DesktopWindow w = windowRegistry.byNumber(conversationId, number);
                if (isBlockedApp(w == null ? "" : w.processName(), config.getControl().getBlockedApps())) {
                    return blockedAppMessage(w);
                }
            }
        }
        if (ctx != null && ctx.isWindowScoped() && windowRegistry != null && conversationId != null) {
            DesktopWindowRegistry.WindowSnapshot snapshot = windowRegistry.get(conversationId);
            if (snapshot != null) {
                for (DesktopWindow w : snapshot.windows()) {
                    if (w.hwnd() == ctx.windowHwnd()) {
                        if (isBlockedApp(w.processName(), config.getControl().getBlockedApps())) {
                            return blockedAppMessage(w);
                        }
                        break;
                    }
                }
            }
        }
        return null;
    }

    /** 窗口进程名是否命中黑名单（不区分大小写；空进程名不参与匹配） */
    static boolean isBlockedApp(String processName, List<String> blocked) {
        if (processName == null || processName.isBlank() || blocked == null || blocked.isEmpty()) {
            return false;
        }
        String proc = processName.trim();
        for (String item : blocked) {
            if (item != null && !item.isBlank() && proc.equalsIgnoreCase(item.trim())) {
                return true;
            }
        }
        return false;
    }

    private static String blockedAppMessage(DesktopWindow window) {
        return "【拒绝操作】「" + windowTitleOf(window, null) + "」（" + window.processName()
                + "）在禁止操作的应用名单里（desktop.control.blocked-apps），本次没有执行任何动作。\n"
                + "密码管理器等敏感应用不应由自动操作触碰；确需处理请用户手动完成，"
                + "或在应用配置的 desktop.control.blocked-apps 里调整名单。";
    }

    // ==================== 后台投递（batch6） ====================

    /**
     * 解析本动作的「目标窗口」（后台投递用）。两种来源：
     * <ol>
     *   <li>动作级 {@code targetWindow}：窗口编号（1-based，取 windows 清单）；</li>
     *   <li>窗口级截图基准：本次截的是某个窗口，但动作没写 targetWindow → 默认就是那个窗口。</li>
     * </ol>
     * <p>宁可不投也不猜：{@code targetWindow} 给了但找不到对应窗口时直接报错（抛出带指引的异常），
     * 而不是把数字当 hwnd 造个假窗口——那会静默投递失败、回退系统级键鼠抢掉用户鼠标，
     * 模型完全看不出自己参数写错了。</p>
     *
     * @return 目标窗口；null = 本动作不指定窗口（→ 走系统级键鼠）
     */
    private DesktopWindow resolveTargetWindow(JsonNode act, CaptureContext ctx) throws ActionFailedException {
        JsonNode node = act.path("targetWindow");
        if (!node.isMissingNode() && !node.isNull()) {
            int number = node.asInt(0);
            if (number <= 0) {
                throw new ActionFailedException("targetWindow 需为正整数窗口编号（取自最近一次 desktop(action=windows) "
                        + "清单的 #N），收到：" + node.asText() + "。");
            }
            Long conversationId = ToolContext.getConversationId();
            DesktopWindow window = windowRegistry == null
                    ? null : windowRegistry.byNumber(conversationId, number);
            if (window == null) {
                throw new ActionFailedException("targetWindow=" + number + " 找不到对应窗口："
                        + "最近一次 desktop(action=windows) 清单里没有这个编号（可能已过期，或编号超出范围）。"
                        + "请先重新调用 desktop(action=windows) 取最新清单；或去掉 targetWindow 动作（走系统级键鼠）。");
            }
            return window;
        }
        // 窗口级截图基准：默认投递给该窗口
        if (ctx != null && ctx.isWindowScoped()) {
            return new DesktopWindow(ctx.windowHwnd(), ctx.windowTitle(), "", 0, "",
                    ctx.windowX(), ctx.windowY(), ctx.windowWidth(), ctx.windowHeight(), false, false);
        }
        return null;
    }

    /**
     * 尝试后台点击（PostMessage）。
     *
     * <p><b>基准帧必须在投递之前抓</b>：早先的写法是投递完再抓「前」帧，于是前后两帧
     * 都是去点击后的画面，差分恒为 0——每次后台点击都误报「未检测到明显变化」，
     * 模型会以为没点中而重复点击。现在复用系统级那条路径的 {@link #captureClickBeforeFrame}
     * 与 {@link #buildClickFeedbackNote}（同一套基准/对比/文案，不另写一份）。</p>
     *
     * @return 成功=回执文案（含“不挪鼠标”说明）；null=未走后台（调用方回退系统级键鼠）
     */
    private String tryBackgroundClick(DesktopWindow target, int screenX, int screenY,
                                      String button, int clicks, CaptureContext ctx)
            throws ActionFailedException {
        if (target == null || backgroundInput == null) {
            return null;
        }
        // 先抓基准帧（失败/配置关闭 → null，回执自动跳过，不阻断投递）
        BufferedImage before = captureClickBeforeFrame(ctx);
        DesktopBackgroundInput.Result result = backgroundInput.click(target, screenX, screenY, button, clicks);
        if (!result.ok()) {
            if (DesktopBackgroundInput.isOccluded(result.reason())) {
                // 落点最上层不是目标窗口（被遮挡 / 坐标越出窗口）：不回退系统级硬点——
                // 那样会把点击打到遮住它的窗口上，模型根本看不出点错了地方
                throw new ActionFailedException(occlusionMessage(target, ctx));
            }
            log.debug("后台点击未命中（回退系统级键鼠）: reason={}", result.reason());
            return null;
        }
        log.info("后台点击投递成功: hwnd={}, target={}", target.hwnd(), result.target());
        String base = "已后台投递点击到「" + windowTitleOf(target, ctx) + "」（不移动鼠标、不抢前台）";
        // 回执：等渲染 → 抓对比帧 → 差分（与系统级点击同一套逻辑）
        String feedback = buildClickFeedbackNote(ctx, before);
        return feedback == null ? base : base + "；" + feedback;
    }

    /** 尝试后台滚轮；成功返回回执，null=回退系统级；落点被遮挡时拒执行（同 click） */
    private String tryBackgroundScroll(DesktopWindow target, int screenX, int screenY, int amount, CaptureContext ctx)
            throws ActionFailedException {
        if (target == null || backgroundInput == null) {
            return null;
        }
        DesktopBackgroundInput.Result result = backgroundInput.scroll(target, screenX, screenY, amount);
        if (!result.ok()) {
            if (DesktopBackgroundInput.isOccluded(result.reason())) {
                throw new ActionFailedException(occlusionMessage(target, ctx));
            }
            log.debug("后台滚轮未命中（回退系统级键鼠）: reason={}", result.reason());
            return null;
        }
        return "已后台投递滚轮 " + amount + " 格到「" + windowTitleOf(target, ctx) + "」（不移动鼠标）";
    }

    /** 尝试后台按键；成功返回回执，null=回退系统级。
     *
     * <p>直接用已经算好的键码（系统级路径也要用它们）：键名→键码的映照表只存一份，
     * 避免脚本里那份副本算错（它曾把数字键算成 VK 5）。</p> */
    private String tryBackgroundKey(DesktopWindow target, String keyName, int keyCode, int[] modifierCodes) {
        if (target == null || backgroundInput == null || keyCode <= 0) {
            return null;
        }
        DesktopBackgroundInput.Result result = backgroundInput.key(target, keyCode, modifierCodes);
        if (!result.ok()) {
            log.debug("后台按键未命中（回退系统级键鼠）: reason={}", result.reason());
            return null;
        }
        return "已后台投递按键 " + keyName + " 到「" + windowTitleOf(target, null)
                + "」（不抢前台；若快捷键依赖系统键态可能无效，可改用不带 targetWindow 重试）";
    }

    /** 窗口标题（空时回退到 hwnd 展示） */
    private static String windowTitleOf(DesktopWindow target, CaptureContext ctx) {
        if (target == null) {
            return "目标窗口";
        }
        if (!target.title().isBlank()) {
            return target.title().length() > 30 ? target.title().substring(0, 30) + "…" : target.title();
        }
        if (ctx != null && !ctx.windowTitle().isBlank()) {
            return ctx.windowTitle();
        }
        return "hwnd=" + target.hwnd();
    }

    /**
     * 落点被遮挡 / 越出目标窗口时的拒绝文案。
     *
     * <p>宁可拒执行，也不能回退系统级硬点：那种情况下最上层命中的是遮挡它的窗口，
     * 点下去会把点击甩到别的程序上，模型却以为操作了目标窗口。</p>
     */
    private static String occlusionMessage(DesktopWindow target, CaptureContext ctx) {
        return "落点被遮挡或不在目标窗口内——该坐标最上层命中的不是「" + windowTitleOf(target, ctx)
                + "」的窗口/控件（被别的窗口挡住了，或坐标已超出该窗口范围）。\n"
                + "为避免把点击甩到遮挡它的窗口上，本批已停止执行（没有发出任何输入）。\n"
                + "下一步：先 desktop(action=windows, focus_window=N) 把目标窗口切到前台（或移开遮挡窗口），"
                + "再用 desktop(action=capture, window=N) 重新截图确认后执行；"
                + "若本来就不需要指定窗口，可去掉 targetWindow 改用全屏截图坐标。";
    }

    // ==================== 免坐标语义动作（batch4） ====================

    /**
     * 元素定位线索（元素本身 + 来源提示 + 截图清单编号，用于失败文案与快照直引）。
     *
     * @param element 目标元素（截图清单里的，或调用方按名称临时构造的）
     * @param hint    来源附加说明（可空）
     * @param number  1-based 元素编号（与【元素清单】的 #N 一致；0 = 未知 / 按名称定位）
     */
    private record ElementRef(DetectedElement element, String hint, int number) {
    }

    /**
     * 执行免坐标语义动作：把动作交给控件自身的能力去完成（UIA Control Pattern），
     * <b>不移动鼠标、不产生键鼠事件</b>——因此不受窗口遮挡、最小化、DPI 缩放影响。
     *
     * <p>元素定位优先级：{@code element}（截图元素清单编号，如 3 / "#3"）&gt; {@code name}（+ 可选
     * {@code elementType}）。编号定位最快最准（背后带着 AutomationId + 矩形）；按名称定位由脚本
     * 侧全量扫描兜底。</p>
     *
     * @return 动作附加说明（成功回执，含实际使用的控件能力）
     * @throws ActionFailedException 定位失败 / 控件不支持该操作 / 执行异常（文案含明确的下一步指引）
     */
    private String executeSemanticAction(JsonNode act, String action) throws ActionFailedException {
        if (elementOperator == null) {
            throw new ActionFailedException("当前环境未装配免坐标操作执行器，请改用 mouse_click + 【元素清单】坐标点击。");
        }
        Long conversationId = ToolContext.getConversationId();
        ElementRef ref = resolveElementRef(act, conversationId);

        // OCR 兜底产生的"文字块"不是真实控件：提前拦截，省掉一次约 1 秒的脚本往返。
        // （OCR 只给出像素位置，没有 AutomationId / 控件能力，语义操作必然失败）
        if (ref.element() != null && "OcrText".equalsIgnoreCase(ref.element().type())) {
            throw new ActionFailedException("「" + ref.element().name()
                    + "」是 OCR 识别出的文字块，不是真实控件，无法语义操作。"
                    + "请改用 mouse_click 点它在【元素清单】里给出的坐标。");
        }

        String value = null;
        if (DesktopElementOperator.ACTION_SET_VALUE.equals(action)) {
            if (!act.hasNonNull("value")) {
                throw new ActionFailedException("set_value 需要 value 参数（要写入输入框的文本）。");
            }
            value = act.path("value").asText("");
        }

        // 快照直引：带上当前元素的 UIA 快照标识 + 编号，worker 直接用保留的原生控件引用
        // （不再全量扫描打分，同名控件不会撞车）；无快照 / 按名称定位时编号为 0，退回按线索匹配
        String snapshotId = elementRegistry == null ? "" : elementRegistry.snapshotIdOf(conversationId);
        ElementOperationResult result = elementOperator.perform(action, ref.element(), value,
                snapshotId, ref.number());
        if (result.ok()) {
            DetectedElement actual = result.element() == null ? ref.element() : result.element();
            StringBuilder sb = new StringBuilder();
            sb.append("已通过控件能力【").append(patternLabel(result.usedPattern())).append("】直接操作 ")
                    .append(describeElement(actual)).append("（全程未移动鼠标，不受窗口遮挡/最小化影响）");
            if (DesktopElementOperator.ACTION_SET_VALUE.equals(action)) {
                sb.append("；写入 ").append(value == null ? 0 : value.length()).append(" 个字符");
            }
            if (!ref.hint().isEmpty()) {
                sb.append("；").append(ref.hint());
            }
            return sb.toString();
        }
        throw new ActionFailedException(buildSemanticFailureHint(ref, result));
    }

    /**
     * 解析目标元素：优先用截图元素清单的 {@code #N} 编号，其次用 {@code name}（+ 可选 {@code elementType}）。
     *
     * @throws ActionFailedException 两个参数都缺失 / 编号非法 / 编号在清单里找不到
     */
    private ElementRef resolveElementRef(JsonNode act, Long conversationId) throws ActionFailedException {
        String rawRef = act.path("element").asText("").trim();
        if (!rawRef.isEmpty()) {
            int number = parseElementNumber(rawRef);
            if (number <= 0) {
                throw new ActionFailedException("element 参数格式不正确：" + rawRef
                        + "（应为最近一次截图的【元素清单】编号，如 3 或 \"#3\"）。");
            }
            DetectedElement element = elementRegistry == null ? null : elementRegistry.byNumber(conversationId, number);
            if (element == null) {
                throw new ActionFailedException("找不到元素 #" + number
                        + "：最近一次截图的元素清单里没有这个编号（可能已过期，或编号超出范围）。"
                        + "请先重新调用 desktop(action=capture)，再按新清单的编号调用；也可以改用坐标点击。");
            }
            return new ElementRef(element, "", number);
        }

        String name = act.path("name").asText("").trim();
        if (name.isEmpty()) {
            throw new ActionFailedException("语义动作需要 element（截图元素清单编号，如 3）或 name（控件名称）参数之一。");
        }
        String elementType = act.path("elementType").asText("").trim();
        List<DetectedElement> candidates = elementRegistry == null
                ? List.of()
                : elementRegistry.byName(conversationId, name, elementType);
        if (!candidates.isEmpty()) {
            return new ElementRef(candidates.get(0), "", 0);
        }
        // 清单里没有（或清单已过期）：交给脚本侧全量扫描按名称查找
        return new ElementRef(new DetectedElement(name, elementType, 0, 0, 0, 0),
                "名称由调用方指定，未经截图清单确认", 0);
    }

    /**
     * 解析元素编号（容忍 {@code 3}、{@code #3}、{@code "# 3"} 三种写法）。
     *
     * @return 1-based 编号；非法返回 0
     */
    private static int parseElementNumber(String raw) {
        String cleaned = raw.trim();
        if (cleaned.startsWith("#")) {
            cleaned = cleaned.substring(1).trim();
        }
        try {
            return Integer.parseInt(cleaned);
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    /**
     * 构造语义动作失败文案（★ 明确说明"为什么不行 + 下一步怎么做"，而不是静默失败）。
     *
     * @param ref    目标元素线索（脚本未回填元素时用它兜底描述）
     * @param result 执行结果（失败短码决定文案分支）
     */
    private String buildSemanticFailureHint(ElementRef ref, ElementOperationResult result) {
        DetectedElement actual = result.element() == null ? ref.element() : result.element();
        StringBuilder sb = new StringBuilder();
        if (result.isStaleSnapshot()) {
            sb.append("元素编号 #").append(ref.number()).append(" 已失效：它属于上一次读到的界面快照，")
                    .append("那次快照保存的控件引用已经不在了（界面变化、进程重启，或已被新一次截图 / 读树顶掉）。\n")
                    .append("下一步：重新 desktop(action=capture) 或 desktop(action=read_tree) 取最新【元素清单】后按新编号调用；")
                    .append("也可以改用 name=\"控件名\" 或 mouse_click 坐标点击。本次没有发出任何输入。");
            return sb.toString();
        }
        if (result.isNotFound()) {
            sb.append("没找到要操作的控件").append(describeElement(actual))
                    .append("（界面可能已变化，或该名称/编号已失效）。\n")
                    .append("下一步：重新 desktop(action=capture) 取最新【元素清单】后按新编号调用；或改用 mouse_click 点击坐标。");
            return sb.toString();
        }
        if (result.isNoPattern()) {
            sb.append("控件").append(describeElement(actual)).append("不支持免坐标操作");
            String caps = actual == null ? "" : actual.capabilities().trim();
            sb.append("（它支持的能力：").append(caps.isEmpty() ? "无——属于自绘/传统控件，只能用坐标点击" : caps).append("）。\n")
                    .append("这不是故障：该控件没有暴露程序化触发接口。下一步请改用 mouse_click 点它的中心");
            if (actual != null && actual.width() > 0 && actual.height() > 0) {
                sb.append("（该控件物理矩形 x=").append(actual.x()).append(", y=").append(actual.y())
                        .append(", 宽=").append(actual.width()).append(", 高=").append(actual.height())
                        .append("；换算成截图的 0~1000 归一化坐标后再点）");
            }
            sb.append("。");
            return sb.toString();
        }
        sb.append("免坐标操作执行失败");
        if (!result.message().isEmpty()) {
            sb.append("：").append(result.message());
        }
        sb.append("。可改用 mouse_click 坐标点击兜底。");
        return sb.toString();
    }

    /** 控件能力短名 → 人话（用于成功回执） */
    private static String patternLabel(String pattern) {
        return switch (pattern == null ? "" : pattern) {
            case "invoke" -> "直接触发";
            case "value" -> "直接写入";
            case "focus" -> "聚焦";
            case "select" -> "选中";
            case "toggle" -> "切换";
            case "expand" -> "展开";
            case "collapse" -> "折叠";
            case "scrollintoview" -> "滚动到可见";
            default -> pattern == null || pattern.isBlank() ? "未知" : pattern;
        };
    }

    /** 元素人话描述：「名称」(类型)，名称缺失时给占位 */
    private static String describeElement(DetectedElement element) {
        if (element == null) {
            return "（未知控件）";
        }
        String name = element.name() == null || element.name().isBlank() ? "（无名）" : "「" + element.name() + "」";
        String type = element.type() == null || element.type().isBlank() ? "Unknown" : element.type();
        return name + "(" + type + ")";
    }

    /**
     * 文本输入（统一走剪贴板 + 粘贴快捷键）：
     * Robot 键盘对 IME/中文/特殊符号不可靠，剪贴板方案覆盖全字符集且与业界 Computer Use 工具一致。
     * macOS 粘贴快捷键为 Cmd+V（VK_META），其余平台为 Ctrl+V。
     *
     * <p><b>粘贴后会把用户原来的剪贴板文本放回去</b>（best-effort）：不恢复的话等于替用户把
     * 剪贴板清空成我们刚输入的那段文本。原内容是图片或其他类型时备份为空，此时只能不恢复</p>
     */
    private void pasteViaClipboard(Robot robot, String text) throws ActionFailedException {
        Clipboard clipboard;
        ClipboardBackup backup = null;
        try {
            clipboard = Toolkit.getDefaultToolkit().getSystemClipboard();
            backup = ClipboardBackup.capture(clipboard);
            clipboard.setContents(new StringSelection(text), null);
        } catch (Exception e) {
            throw new ActionFailedException("写入剪贴板失败: " + e.getMessage());
        }
        int pasteModifier = "macos".equals(platformAdapter.getPlatform())
                ? KeyEvent.VK_META : KeyEvent.VK_CONTROL;
        try {
            robot.keyPress(pasteModifier);
            try {
                robot.keyPress(KeyEvent.VK_V);
                robot.keyRelease(KeyEvent.VK_V);
            } finally {
                robot.keyRelease(pasteModifier);
            }
        } finally {
            restoreClipboard(clipboard, backup);
        }
    }

    /**
     * 粘贴前的剪贴板备份（只备份能原样放回的文本）。
     *
     * @param text 原剪贴板的文本内容；null = 原剪贴板为空 / 不是文本 / 读不到
     */
    private record ClipboardBackup(String text) {

        static ClipboardBackup capture(Clipboard clipboard) {
            try {
                Transferable current = clipboard.getContents(null);
                if (current == null || !current.isDataFlavorSupported(DataFlavor.stringFlavor)) {
                    return new ClipboardBackup(null);
                }
                Object data = current.getTransferData(DataFlavor.stringFlavor);
                return new ClipboardBackup(data == null ? null : String.valueOf(data));
            } catch (Exception ignored) {
                // 剪贴板可能被别的程序独占，或内容不可读 —— 当作没有备份
                return new ClipboardBackup(null);
            }
        }

        boolean hasText() {
            return text != null;
        }
    }

    /**
     * 恢复粘贴前的剪贴板文本（best-effort：不支持的类型 / 恢复失败只记日志，不影响已完成的输入）。
     */
    private void restoreClipboard(Clipboard clipboard, ClipboardBackup backup) {
        if (clipboard == null || backup == null || !backup.hasText()) {
            return;
        }
        try {
            // 应用在 Ctrl+V 后可能异步读取剪贴板，稍等一会儿再恢复
            Thread.sleep(CLIPBOARD_RESTORE_DELAY_MS);
            clipboard.setContents(new StringSelection(backup.text()), null);
        } catch (Exception e) {
            log.debug("粘贴后恢复剪贴板失败（忽略）: {}", e.getMessage());
        }
    }

    // ==================== 坐标反变换（v2 归一化协议） ====================

    private int toScreenX(CaptureContext ctx, JsonNode act, String field) throws ActionFailedException {
        if (ctx == null) {
            throw new ActionFailedException("缺少坐标基准，请先调用 desktop(action=capture) 截图（坐标使用 0~1000 归一化值）");
        }
        return ctx.normToScreenX(requireNormCoordinate(act, field));
    }

    private int toScreenY(CaptureContext ctx, JsonNode act, String field) throws ActionFailedException {
        if (ctx == null) {
            throw new ActionFailedException("缺少坐标基准，请先调用 desktop(action=capture) 截图（坐标使用 0~1000 归一化值）");
        }
        return ctx.normToScreenY(requireNormCoordinate(act, field));
    }

    /**
     * 读取并校验归一化坐标参数（0~1000；v2 协议）
     *
     * <p>缺失 / 非数字 / 越界均抛出带引导信息的异常——校验发生在任何真实键鼠操作之前。</p>
     */
    private int requireNormCoordinate(JsonNode act, String field) throws ActionFailedException {
        JsonNode node = act.path(field);
        if (node.isMissingNode() || node.isNull()) {
            throw new ActionFailedException("缺少坐标参数 " + field + "（应为 0~1000 的归一化坐标）");
        }
        if (!node.isNumber()) {
            throw new ActionFailedException("坐标参数 " + field + " 必须为数字（0~1000 归一化坐标，收到："
                    + node.asText() + "）");
        }
        int value = node.asInt();
        if (value < 0 || value > 1000) {
            throw new ActionFailedException("坐标参数 " + field + "=" + value + " 超出归一化范围（0~1000）；"
                    + "请读取最近截图上的网格刻度：x 横向 0=最左、1000=最右；y 纵向 0=最上、1000=最下");
        }
        return value;
    }

    // ==================== 按键映射 ====================

    private int resolveButtonMask(String button) throws ActionFailedException {
        return switch (button.toLowerCase(Locale.ROOT)) {
            case "left" -> InputEvent.BUTTON1_DOWN_MASK;
            case "right" -> InputEvent.BUTTON3_DOWN_MASK;
            case "middle" -> InputEvent.BUTTON2_DOWN_MASK;
            default -> throw new ActionFailedException("无法识别的鼠标按键: " + button + "（可选 left/right/middle）");
        };
    }

    private int resolveKeyCode(String key) throws ActionFailedException {
        String k = key.trim().toLowerCase(Locale.ROOT);
        if (k.isEmpty()) {
            throw new ActionFailedException("key 参数为空");
        }
        // 已知特殊键
        Integer special = switch (k) {
            case "enter", "return" -> KeyEvent.VK_ENTER;
            case "esc", "escape" -> KeyEvent.VK_ESCAPE;
            case "tab" -> KeyEvent.VK_TAB;
            case "space", "spacebar" -> KeyEvent.VK_SPACE;
            case "backspace" -> KeyEvent.VK_BACK_SPACE;
            case "delete", "del" -> KeyEvent.VK_DELETE;
            case "insert", "ins" -> KeyEvent.VK_INSERT;
            case "home" -> KeyEvent.VK_HOME;
            case "end" -> KeyEvent.VK_END;
            case "pageup", "pgup" -> KeyEvent.VK_PAGE_UP;
            case "pagedown", "pgdn", "pgdown" -> KeyEvent.VK_PAGE_DOWN;
            case "up", "arrowup" -> KeyEvent.VK_UP;
            case "down", "arrowdown" -> KeyEvent.VK_DOWN;
            case "left", "arrowleft" -> KeyEvent.VK_LEFT;
            case "right", "arrowright" -> KeyEvent.VK_RIGHT;
            case "capslock" -> KeyEvent.VK_CAPS_LOCK;
            case "printscreen", "prtsc" -> KeyEvent.VK_PRINTSCREEN;
            case "ctrl", "control" -> KeyEvent.VK_CONTROL;
            case "alt", "option" -> KeyEvent.VK_ALT;
            case "shift" -> KeyEvent.VK_SHIFT;
            case "win", "meta", "cmd", "command", "super" -> KeyEvent.VK_META;
            case "f1" -> KeyEvent.VK_F1;
            case "f2" -> KeyEvent.VK_F2;
            case "f3" -> KeyEvent.VK_F3;
            case "f4" -> KeyEvent.VK_F4;
            case "f5" -> KeyEvent.VK_F5;
            case "f6" -> KeyEvent.VK_F6;
            case "f7" -> KeyEvent.VK_F7;
            case "f8" -> KeyEvent.VK_F8;
            case "f9" -> KeyEvent.VK_F9;
            case "f10" -> KeyEvent.VK_F10;
            case "f11" -> KeyEvent.VK_F11;
            case "f12" -> KeyEvent.VK_F12;
            default -> null;
        };
        if (special != null) {
            return special;
        }
        // 单字符：字母/数字
        if (k.length() == 1) {
            char c = k.charAt(0);
            if (c >= 'a' && c <= 'z') {
                return KeyEvent.VK_A + (c - 'a');
            }
            if (c >= '0' && c <= '9') {
                return KeyEvent.VK_0 + (c - '0');
            }
        }
        // 其它单字符：尝试 VK 常量语义（常见符号按 US 布局映射）
        if (k.length() == 1) {
            int code = resolveSymbolKeyCode(k.charAt(0));
            if (code != 0) {
                return code;
            }
        }
        throw new ActionFailedException("无法识别的按键: " + key
                + "（支持字母/数字/特殊键名，如需输入文本请改用 type 动作）");
    }

    // ==================== Win32 虚拟键码（后台投递专用） ====================

    /**
     * 把键名翻译成 <b>Win32 虚拟键码</b>（供后台投递 PostMessage 使用）。
     *
     * <p><b>为什么不能直接用 {@link #resolveKeyCode} 的返回值</b>：{@code KeyEvent} 常量
     * 并不等于 Win32 虚拟键码——实测回车 Java=10 / Win32=13，Delete Java=127 / Win32=46，
     * 小键盘与功能键也不一致。两个是不同体系，不能互用，必须各自查表。</p>
     *
     * <p>键名支持与 {@link #resolveKeyCode} 一致（字母、数字、特殊键名、f1~f12）；
     * 不认识的返回 0（调用方据此回退系统级键鼠）。</p>
     */
    static int resolveWin32KeyCode(String key) {
        if (key == null) {
            return 0;
        }
        String k = key.trim().toLowerCase(Locale.ROOT);
        if (k.isEmpty()) {
            return 0;
        }
        switch (k) {
            case "enter": case "return": return 0x0D;
            case "esc": case "escape": return 0x1B;
            case "tab": return 0x09;
            case "space": case "spacebar": return 0x20;
            case "backspace": return 0x08;
            case "delete": case "del": return 0x2E;
            case "insert": case "ins": return 0x2D;
            case "home": return 0x24;
            case "end": return 0x23;
            case "pageup": case "pgup": return 0x21;
            case "pagedown": case "pgdn": case "pgdown": return 0x22;
            case "up": case "arrowup": return 0x26;
            case "down": case "arrowdown": return 0x28;
            case "left": case "arrowleft": return 0x25;
            case "right": case "arrowright": return 0x27;
            case "capslock": return 0x14;
            case "printscreen": case "prtsc": return 0x2C;
            case "ctrl": case "control": return 0x11;
            case "alt": case "option": return 0x12;
            case "shift": return 0x10;
            case "win": case "meta": case "cmd": case "command": case "super": return 0x5B;
            default: break;
        }
        // f1~f12 -> 0x70~0x7B
        if (k.length() >= 2 && k.charAt(0) == 'f') {
            try {
                int n = Integer.parseInt(k.substring(1));
                if (n >= 1 && n <= 12) {
                    return 0x70 + (n - 1);
                }
            } catch (NumberFormatException ignored) {
                // 不是功能键，继续走单字符分支
            }
        }
        if (k.length() == 1) {
            char c = k.charAt(0);
            if (c >= 'a' && c <= 'z') {
                return 0x41 + (c - 'a');
            }
            if (c >= '0' && c <= '9') {
                return 0x30 + (c - '0');
            }
            // 符号键（US 布局 OEM 键）
            return switch (c) {
                case ' ' -> 0x20;
                case '-' -> 0xBD;
                case '=' -> 0xBB;
                case '[' -> 0xDB;
                case ']' -> 0xDD;
                case ';' -> 0xBA;
                case '\'' -> 0xDE;
                case ',' -> 0xBC;
                case '.' -> 0xBE;
                case '/' -> 0xBF;
                case '\\' -> 0xDC;
                case '`' -> 0xC0;
                default -> 0;
            };
        }
        return 0;
    }

    /**
     * 把修饰键名列表翻译成 <b>Win32 虚拟键码</b>（供后台投递使用）；无法识别的跳过。
     */
    private static int[] resolveWin32ModifierCodes(JsonNode modifiersNode) {
        if (modifiersNode == null || !modifiersNode.isArray() || modifiersNode.isEmpty()) {
            return new int[0];
        }
        int[] tmp = new int[modifiersNode.size()];
        int n = 0;
        for (JsonNode m : modifiersNode) {
            String name = m.asText("").trim().toLowerCase(Locale.ROOT);
            int code = switch (name) {
                case "ctrl", "control" -> 0x11;
                case "alt", "option" -> 0x12;
                case "shift" -> 0x10;
                case "meta", "win", "cmd", "command", "super" -> 0x5B;
                default -> 0;
            };
            if (code > 0) {
                tmp[n++] = code;
            }
        }
        return java.util.Arrays.copyOf(tmp, n);
    }

    /** 常见符号键（US 布局；含 Shift 符号时仅返回主键码，调用方不自动加 Shift——符号输入建议用 type） */
    private int resolveSymbolKeyCode(char c) {
        return switch (c) {
            case ' ' -> KeyEvent.VK_SPACE;
            case '-' -> KeyEvent.VK_MINUS;
            case '=' -> KeyEvent.VK_EQUALS;
            case '[' -> KeyEvent.VK_OPEN_BRACKET;
            case ']' -> KeyEvent.VK_CLOSE_BRACKET;
            case ';' -> KeyEvent.VK_SEMICOLON;
            case '\'' -> KeyEvent.VK_QUOTE;
            case ',' -> KeyEvent.VK_COMMA;
            case '.' -> KeyEvent.VK_PERIOD;
            case '/' -> KeyEvent.VK_SLASH;
            case '\\' -> KeyEvent.VK_BACK_SLASH;
            case '`' -> KeyEvent.VK_BACK_QUOTE;
            default -> 0;
        };
    }

    private int[] resolveModifiers(JsonNode modifiers) throws ActionFailedException {
        if (modifiers == null || !modifiers.isArray() || modifiers.isEmpty()) {
            return new int[0];
        }
        int[] result = new int[modifiers.size()];
        int i = 0;
        for (JsonNode m : modifiers) {
            String name = m.asText("").trim().toLowerCase(Locale.ROOT);
            result[i++] = switch (name) {
                case "ctrl", "control" -> KeyEvent.VK_CONTROL;
                case "alt", "option" -> KeyEvent.VK_ALT;
                case "shift" -> KeyEvent.VK_SHIFT;
                case "meta", "win", "cmd", "command", "super" -> KeyEvent.VK_META;
                default -> throw new ActionFailedException("无法识别的修饰键: " + name
                        + "（可选 ctrl/alt/shift/meta(win/cmd)）");
            };
        }
        return result;
    }

    // ==================== 取消检查 ====================

    /**
     * 会话是否存在活跃任务上下文（工具开始执行时的快照；辅助取消推断）
     */
    private boolean hasActiveContexts(Long conversationId) {
        // taskContextRegistry 可空（构造调用 / 单测可能不注入）：无注册表即视为「没有活跃任务上下文」，
        // 不得因此 NPE 把整个 execute() 打挂（BUG-02）。
        if (conversationId == null || taskContextRegistry == null) {
            return false;
        }
        return !taskContextRegistry.getByConversationId(conversationId).isEmpty();
    }

    /**
     * 任务取消检查（尽力而为，工具循环检查点兜底）：
     * <ol>
     *   <li>任一上下文 cancelFlag=true（取消置位窗口内）；</li>
     *   <li>开始时有上下文、执行中变空——工具执行期间任务不会正常结束，视为取消路径的注销。</li>
     * </ol>
     */
    private boolean isCancelled(Long conversationId, boolean hadContextsAtStart) {
        // 同 hasActiveContexts：注册表为空时视为「无取消信号」（BUG-02；不判空的话 NPE 只是从 :436 挪到下一行）。
        if (conversationId == null || taskContextRegistry == null) {
            return false;
        }
        Set<TaskContext> contexts = taskContextRegistry.getByConversationId(conversationId);
        if (contexts.stream().anyMatch(TaskContext::isCancelled)) {
            return true;
        }
        return hadContextsAtStart && contexts.isEmpty();
    }

    private void sleepQuietly(int millis) {
        if (millis <= 0) {
            return;
        }
        try {
            Thread.sleep(millis);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    /**
     * 解析 hover 等待时长（★ 新增）：动作参数 waitMs 优先，缺省用配置
     * desktop.control.hover-wait-ms（默认 800）；统一 clamp 到 [0, {@link #HOVER_WAIT_MAX_MS}]。
     */
    private int resolveHoverWaitMs(JsonNode act) {
        int defaultMs = Math.max(0, config.getControl().getHoverWaitMs());
        int waitMs = act.path("waitMs").asInt(defaultMs);
        return Math.max(0, Math.min(HOVER_WAIT_MAX_MS, waitMs));
    }

    // ==================== 点击命中回执（★ 本次新增：前后帧差分） ====================

    /**
     * 点击前抓取基准帧 F0（★ 新增）：截取 captureContext 物理区域（clamp 到屏幕范围）。
     *
     * <p>配置关闭（desktop.control.click-feedback=false）、无坐标基准、区域无效或截图异常时
     * 返回 null = 跳过回执——回执采集失败绝不影响点击本身。</p>
     */
    private BufferedImage captureClickBeforeFrame(CaptureContext ctx) {
        if (!config.getControl().isClickFeedback() || ctx == null) {
            return null;
        }
        Rectangle area = resolveClickFeedbackArea(ctx);
        if (area == null) {
            return null;
        }
        try {
            return new Robot().createScreenCapture(area);
        } catch (Exception e) {
            log.debug("点击回执基准帧采集失败（跳过回执）: {}", e.getMessage());
            return null;
        }
    }

    /**
     * 点击后生成回执 note（★ 新增）：等待配置时长（clamp）→ 抓对比帧 F1 → 差分 → 文案。
     *
     * <p>降级策略（任一环节失败均返回 null = note 保持原样，不阻断点击、不输出误导文案）：
     * F0 缺失、无坐标基准、区域无效、截图异常、帧尺寸不一致（分辨率突变时
     * {@link ClickFeedbackSupport#compare} 返回 null）。</p>
     */
    private String buildClickFeedbackNote(CaptureContext ctx, BufferedImage before) {
        if (before == null || ctx == null) {
            return null;
        }
        Rectangle area = resolveClickFeedbackArea(ctx);
        if (area == null) {
            return null;
        }
        sleepQuietly(resolveClickFeedbackWaitMs());
        BufferedImage after;
        try {
            after = new Robot().createScreenCapture(area);
        } catch (Exception e) {
            log.debug("点击回执对比帧采集失败（跳过回执）: {}", e.getMessage());
            return null;
        }
        return describeClickFeedbackNote(ClickFeedbackSupport.compare(before, after));
    }

    /**
     * 差分结果 → 回执文案（★ 静态纯函数，便于独立验证；null = 降级不输出）。
     *
     * <p>文案谨慎：无变化时不做"点击失败"的断言（元素可能本就无视觉反馈/异步响应）。</p>
     */
    static String describeClickFeedbackNote(ClickFeedbackSupport.Result result) {
        if (result == null) {
            return null;
        }
        if (result.changed()) {
            return String.format(Locale.ROOT, "检测到界面变化（差异 %.1f%%）", result.diffRatio() * 100);
        }
        return "未检测到明显变化（可能未命中，或该元素无视觉反馈——可作校准信号：建议先重新用 mark 校验坐标，确认映射后再继续批量操作）";
    }

    /**
     * 回执捕获区域：captureContext 物理区域 clamp 到全虚拟屏范围（★ 新增）。
     *
     * <p>防御显示器拔插/分辨率变化导致基准区域越界（此时 Robot 截图可能异常）；
     * 与屏幕完全不相交时返回 null = 跳过回执。</p>
     */
    private Rectangle resolveClickFeedbackArea(CaptureContext ctx) {
        if (ctx.physicalWidth() <= 0 || ctx.physicalHeight() <= 0) {
            return null;
        }
        Rectangle virtualBounds = displayCatalog.virtualScreen();
        Rectangle area = new Rectangle(ctx.physicalX(), ctx.physicalY(),
                ctx.physicalWidth(), ctx.physicalHeight());
        if (!virtualBounds.intersects(area)) {
            return null;
        }
        return area.intersection(virtualBounds);
    }

    /**
     * 解析点击回执等待时长（★ 新增）：配置 desktop.control.click-feedback-wait-ms（默认 400），
     * 统一 clamp 到 [0, {@link #CLICK_FEEDBACK_WAIT_MAX_MS}]。
     */
    private int resolveClickFeedbackWaitMs() {
        int waitMs = Math.max(0, config.getControl().getClickFeedbackWaitMs());
        return Math.min(CLICK_FEEDBACK_WAIT_MAX_MS, waitMs);
    }

    // ==================== 结果文本 ====================

    private String buildSuccessText(List<String> doneSummaries, int total) {
        StringBuilder sb = new StringBuilder();
        long failed = doneSummaries.stream().filter(s -> s.contains("失败（onError=continue")).count();
        if (failed > 0) {
            sb.append("⚠️ 桌面操作已执行（").append(total).append(" 个动作，其中 ").append(failed)
                    .append(" 个失败但按 onError=continue 继续）：\n");
        } else {
            sb.append("✅ 桌面操作已执行完成（").append(total).append(" 个动作）：\n");
        }
        for (int i = 0; i < doneSummaries.size(); i++) {
            sb.append(i + 1).append(". ").append(doneSummaries.get(i)).append("\n");
        }
        sb.append("\n建议调用 desktop(action=capture) 截图验证操作结果；如需继续操作，可基于最新截图给出下一批动作。");
        List<String> notes = platformAdapter.getPermissionNotes();
        if (!notes.isEmpty() && "macos".equals(platformAdapter.getPlatform())) {
            // macOS 仅在首用体验中提示（避免日志噪音）：不附加到每次返回
        }
        return sb.toString();
    }

    private String buildPartialFailureText(List<String> doneSummaries, int failedIndex,
                                           int total, String failedSummary, String error) {
        StringBuilder sb = new StringBuilder();
        sb.append("❌ 第 ").append(failedIndex + 1).append("/").append(total).append(" 个动作执行失败：")
                .append(failedSummary).append("\n原因：").append(error).append("\n");
        if (!doneSummaries.isEmpty()) {
            sb.append("\n已完成的动作（").append(doneSummaries.size()).append(" 个）：\n");
            for (int i = 0; i < doneSummaries.size(); i++) {
                sb.append(i + 1).append(". ").append(doneSummaries.get(i)).append("\n");
            }
        }
        sb.append("\n请根据失败原因修正后重试（坐标为 0~1000 归一化值，读最近截图网格刻度；必要时先重新截图）。");
        return sb.toString();
    }

    private String buildCancelledText(List<String> doneSummaries, int doneCount, int total) {
        StringBuilder sb = new StringBuilder();
        sb.append("⛔ 任务已取消：已执行 ").append(doneCount).append("/").append(total).append(" 个动作后停止。\n");
        if (!doneSummaries.isEmpty()) {
            sb.append("\n已完成的动作：\n");
            for (int i = 0; i < doneSummaries.size(); i++) {
                sb.append(i + 1).append(". ").append(doneSummaries.get(i)).append("\n");
            }
        }
        return sb.toString();
    }

    // ==================== 辅助 ====================

    private ObjectNode strNode(String description) {
        ObjectNode node = objectMapper.createObjectNode();
        node.put("type", "string");
        node.put("description", description);
        return node;
    }

    private ObjectNode intNode(String description) {
        ObjectNode node = objectMapper.createObjectNode();
        node.put("type", "integer");
        node.put("description", description);
        return node;
    }

    /** 布尔参数节点（★ 新增：hover 的 capture 等） */
    private ObjectNode boolNode(String description) {
        ObjectNode node = objectMapper.createObjectNode();
        node.put("type", "boolean");
        node.put("description", description);
        return node;
    }

    private ObjectNode enumNode(String description, String slashSeparated) {
        ObjectNode node = objectMapper.createObjectNode();
        node.put("type", "string");
        node.put("description", description);
        // enum 仅用于提示（保留 string 类型，避免模型因 enum 误判）
        return node;
    }

    /** 动作执行失败（带用户可读消息） */
    private static class ActionFailedException extends Exception {
        ActionFailedException(String message) {
            super(message);
        }
    }
}
