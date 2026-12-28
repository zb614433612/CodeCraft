package com.example.agentdeepseek.tool.impl;

import com.example.agentdeepseek.tool.Tool;
import com.example.agentdeepseek.tool.permission.OperationCategory;
import com.example.agentdeepseek.tool.permission.ToolPermission;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

/**
 * 桌面统一工具 —— 合并原 screen_capture（看）与 desktop_control（动）
 * <p>
 * <b>为什么合并</b>：两个工具的坐标体系完全同源（0~1000 归一化 + 10×10 网格刻度 + 元素清单 + 点击前校验），
 * 这套说明在原来的两个工具描述里<b>各写了一遍</b>；合并后只保留一份，
 * 同时把"先看再动"的固定流程写进同一个描述里，减少"截图工具和键鼠工具分两次理解"的认知负担。
 * </p>
 * <p>
 * <b>实现策略</b>：纯委托。{@code action=capture} 走 screen_capture，其余动作（mouse_click / key / type …）
 * 与批量 {@code actions} 数组走 desktop_control，参数原样透传，行为与合并前完全一致。
 * 两者已改为实现 {@code InternalTool}（不再是 {@code Tool}），因此不会注册进 ToolRegistry，
 * 只作为本工具的内部执行单元。
 * </p>
 */
@Slf4j
@Component
@ToolPermission(category = OperationCategory.DESKTOP, affectsData = true,
        description = "桌面自动化：截图（capture）与键鼠控制（click/type/key 等）")
public class DesktopTool implements Tool {

    private final ScreenCaptureTool screenCaptureTool;
    private final DesktopControlTool desktopControlTool;
    private final DesktopWindowTool desktopWindowTool;
    private final ObjectMapper objectMapper = new ObjectMapper();

    public DesktopTool(ScreenCaptureTool screenCaptureTool,
                      DesktopControlTool desktopControlTool,
                      DesktopWindowTool desktopWindowTool) {
        this.screenCaptureTool = screenCaptureTool;
        this.desktopControlTool = desktopControlTool;
        this.desktopWindowTool = desktopWindowTool;
    }

    @Override
    public String getName() {
        return "desktop";
    }

    @Override
    public String getDescription() {
        return "【适用场景】桌面（非网页）自动化：截屏 + 鼠标键盘。网页内操作请用 browser。\n"
                + "【坐标】一律 0~1000 归一化（读截图上的 10×10 网格与四边刻度：0=最左/最上，1000=最右/最下），"
                + "系统自动换算成物理坐标，不要传像素值。基准 = 最近一次 capture 的坐标空间。坐标来源见【定位路线】。\n"
                + "【定位路线】按下面顺序选，不要跳过：\n"
                + "  ① 策略动作（免坐标）：能 click_element / set_value / focus_element / scroll_into_view 就直接用，不用坐标；\n"
                + "  ② 【元素清单】坐标：目标在清单里（按 name / elementType / aid 命中）→ 直接用它给的 (x,y)（机器算的，比目测准）；\n"
                + "  ③ 网格兜底：目标不在【元素清单】里（自绘区 / 画布 / elements=false）才读网格刻度（或先 region 放大再读）。\n"
                + "【标准流程】capture →（语义动作 / 元素清单坐标 / 网格兜底，按【定位路线】顺序）→ 清单未覆盖时 mark 校验 → 键鼠动作 → 再 capture 验结果。\n"
                + "【action】\n"
                + "  capture：截屏。可选 region={x,y,w,h} 局部放大、mark={x,y} / marks=[…] 准星校验、"
                + "screen=显示器序号、window=N 只截某窗口、elements=false 跳过元素识别、showDiff=true 输出与上次清单的变化。\n"
                + "  windows：列窗口清单（#1..#N，含标题/进程/矩形/是否前台/是否最小化）；"
                + "focus_window(window=N)：还原并切到前台。\n"
                + "  apps：列已安装应用（可选 query 过滤名称）；launch(app=\"名称或 target\")：启动应用。\n"
                + "  mouse_move / mouse_click / mouse_drag / mouse_scroll / key / type / screen_size / hover：键鼠动作。\n"
                + "  key_down(key) / key_up(key) / release_held：按住不放 / 释放 / 全部释放（按住不放会粘住后续输入，用完记得释放）。\n"
                + "  click_element / set_value / focus_element / scroll_into_view：免坐标语义动作（让控件自己响应，不移动鼠标）。\n"
                + "  read_tree：只读界面元素树（不截图、不上传图片、不消耗图片上下文）——只是想知道某控件/弹窗出了没、"
                + "或想要最新【元素清单】时用它，比重新截图快得多（默认沿用最近一次截图的坐标基准区域，也可传 window=N 只读某窗口）。\n"
                + "  任选多个动作可用 actions 数组一次批量执行（按序执行、减少往返，单次上限见 schema）。\n"
                + "  批内条件：动作可带 when={name,elementType,aid}（命中才执行，否则跳过）与 onError=\"continue\"（失败也继续，默认 stop）；"
                + "wait_for(until=\"element\", name=..., elementType=..., timeoutMs=3000) 等控件出现、wait_for(until=\"change\", timeoutMs=3000) 等画面变化。\n"
                + "【窗口级（对话框/多窗口场景优先）】windows 拿编号 → capture(window=N)。坐标刻度变成窗口内坐标（不再换算出屏）；"
                + "窗口截图优先「逐窗口抓取」（PrintWindow，不含遮挡窗口与光标），不可用时才回退屏幕矩形抓取（会在返回里说明）。"
                + "窗口被挪动/改尺寸/显示缩放变了时系统会拒执行并提醒重截（不会点错位置）。\n"
                + "键鼠动作带 targetWindow=N 优先走后台投递（PostMessage，不挪鼠标不抢前台），失败自动回退系统级；"
                + "若刚做过 window 截图，不写 targetWindow 也默认投给那个窗口。\n"
                + "【预检】mouse_click / mouse_drag 的坐标若取自【元素清单】里机器算出的 (x,y)，系统直接放行、不做准星校验；"
                + "清单未覆盖的坐标（自绘区域 / 画布 / elements=false）系统仍会先返回一张带准星的校验图（本批不执行）——"
                + "目测准星正中目标后重发即可；capture(mark) 主动校验过的坐标（准星校验 3 分钟内有效）直接放行。"
                + "截图基准 5 分钟内有效，超时请重新 capture。\n"
                + "【定位纪律】① 清单未覆盖的小目标（<50px）先 region 放大到占画面 5% 以上，在放大图空间内校验与点击，绝不跨图心算；"
                + "② 语义不明的图标先 hover(x,y) 看 tooltip；③ 批量前先单点标定，回执显示“未检测到变化”就停下重校，不盲目重试。\n"
                + "【何时不要用】① 网页内 → browser；② 能用 API/命令的（command / file_writer / git 等）→ 不用 GUI；"
                + "③ 严禁输密码/支付确认/验证码。\n"
                + "【边界】UAC 提权窗口、锁屏不可操控；DirectX 全屏可能受限；Wayland 可能不可用；坐标类动作需先截图建基准。";
    }

    @Override
    public JsonNode getParameters() {
        ObjectNode parameters = objectMapper.createObjectNode();
        parameters.put("type", "object");

        ObjectNode properties = objectMapper.createObjectNode();

        // ===== 共用：action =====
        ObjectNode action = objectMapper.createObjectNode();
        action.put("type", "string");
        action.put("description", "【必填（或用 actions 数组）】动作类型：capture=截图（可加 elements=false 跳过元素识别）；read_tree=只读元素树不截图；windows=列窗口清单；focus_window=窗口切前台(window=编号)；mouse_move/mouse_click/mouse_drag/mouse_scroll=鼠标；key=按键；type=键入文本；screen_size=查屏幕尺寸；hover=悬停探测；click_element/set_value/focus_element/scroll_into_view=免坐标语义动作；wait_for=条件等待（等元素出现/等画面变化）。");
        ArrayNode actionEnum = action.putArray("enum");
        for (String a : new String[]{"capture", "read_tree", "mouse_move", "mouse_click", "mouse_drag", "mouse_scroll",
                "key", "type", "screen_size", "hover", "click_element", "set_value", "focus_element",
                "scroll_into_view", "windows", "focus_window", "apps", "launch"}) {
            actionEnum.add(a);
        }
        properties.set("action", action);

        // ===== capture 专属参数 =====
        ObjectNode region = objectMapper.createObjectNode();
        region.put("type", "object");
        region.put("description", "【可选，仅 capture】局部放大截图区域 {x,y,width,height}，均为 0~1000 归一化值（读最近一次截图的刻度值；x+width ≤ 1000、y+height ≤ 1000）。小区域会自动放大便于看清细节。");
        ObjectNode regionProps = objectMapper.createObjectNode();
        regionProps.set("x", intNode("区域左上角 X 归一化坐标（0~1000）"));
        regionProps.set("y", intNode("区域左上角 Y 归一化坐标（0~1000）"));
        regionProps.set("width", intNode("区域宽度 归一化值（1~1000）"));
        regionProps.set("height", intNode("区域高度 归一化值（1~1000）"));
        region.set("properties", regionProps);
        region.set("required", objectMapper.createArrayNode().add("x").add("y").add("width").add("height"));
        properties.set("region", region);

        ObjectNode mark = objectMapper.createObjectNode();
        mark.put("type", "object");
        mark.put("description", "【可选，仅 capture】单点准星校验标记 {x,y}（0~1000）。在截图上绘制洋红十字，用于目测校验坐标是否准确（估坐标 → 带 mark 截图 → 目测偏差 → 修正 → 点击）。");
        ObjectNode markProps = objectMapper.createObjectNode();
        markProps.set("x", intNode("标记位置 X 归一化坐标（0~1000）"));
        markProps.set("y", intNode("标记位置 Y 归一化坐标（0~1000）"));
        mark.set("properties", markProps);
        mark.set("required", objectMapper.createArrayNode().add("x").add("y"));
        properties.set("mark", mark);

        ObjectNode marks = objectMapper.createObjectNode();
        marks.put("type", "array");
        marks.put("description", "【可选，仅 capture】多准星对比：2~5 个候选点 [{x,y}, ...]（0~1000），按序绘制 A/B/C/D/E 五色准星并各附放大窗，供对比挑选最佳点位。与 mark 二选一。");
        ObjectNode marksItems = objectMapper.createObjectNode();
        marksItems.put("type", "object");
        ObjectNode marksItemProps = objectMapper.createObjectNode();
        marksItemProps.set("x", intNode("候选点 X 归一化坐标（0~1000）"));
        marksItemProps.set("y", intNode("候选点 Y 归一化坐标（0~1000）"));
        marksItems.set("properties", marksItemProps);
        marksItems.set("required", objectMapper.createArrayNode().add("x").add("y"));
        marks.set("items", marksItems);
        properties.set("marks", marks);

        properties.set("screen", intNode("【可选，仅 capture】显示器序号（从 0 开始）。多屏时截取指定显示器；缺省截取全虚拟屏。与 region 互斥。"));

        // ===== 窗口级参数（batch6） =====
        properties.set("window", intNode("【可选，capture / focus_window 用】窗口编号（1-based，取最近一次 action=windows 清单的 #N）。"
                + "capture 带 window=N 时只截这个窗口（坐标以窗口矩形为基准）；focus_window 用它指定要切到前台的窗口。"));

        // ===== 键鼠动作参数 =====
        properties.set("x", intNode("【键鼠动作】X 归一化坐标（0~1000）"));
        properties.set("y", intNode("【键鼠动作】Y 归一化坐标（0~1000）"));
        properties.set("button", enumNode("【可选，mouse_click/drag】鼠标按键", "left", "right", "middle"));
        properties.set("clicks", intNode("【可选，mouse_click】点击次数（1=单击，2=双击；默认 1）"));
        properties.set("fromX", intNode("【mouse_drag 必填】拖拽起点 X 归一化坐标（0~1000）"));
        properties.set("fromY", intNode("【mouse_drag 必填】拖拽起点 Y 归一化坐标（0~1000）"));
        properties.set("toX", intNode("【mouse_drag 必填】拖拽终点 X 归一化坐标（0~1000）"));
        properties.set("toY", intNode("【mouse_drag 必填】拖拽终点 Y 归一化坐标（0~1000）"));
        properties.set("amount", intNode("【mouse_scroll 必填】滚轮格数（正数向上、负数向下，如 3 / -3）"));
        properties.set("key", strNode("【key 必填】按键名：字母/数字/enter/esc/tab/space/backspace/delete/home/end/pageup/pagedown/up/down/left/right/f1~f12 等"));
        ObjectNode modifiers = objectMapper.createObjectNode();
        modifiers.put("type", "array");
        modifiers.put("description", "【可选，配合 key】修饰键：ctrl / alt / shift / meta（win/cmd）。示例：[\"ctrl\"]、[\"ctrl\",\"shift\"]");
        ObjectNode modifierItems = objectMapper.createObjectNode();
        modifierItems.put("type", "string");
        modifiers.set("items", modifierItems);
        properties.set("modifiers", modifiers);
        properties.set("text", strNode("【type 必填】要键入的文本（支持中文/任意字符，经剪贴板粘贴）"));

        // ===== hover 悬停探测参数 =====
        ObjectNode waitMs = objectMapper.createObjectNode();
        waitMs.put("type", "integer");
        waitMs.put("description", "【可选，仅 hover】悬停等待毫秒数（默认 800，0~3000——等待 tooltip 出现后再自动截图）");
        properties.set("waitMs", waitMs);
        ObjectNode hoverCapture = objectMapper.createObjectNode();
        hoverCapture.put("type", "boolean");
        hoverCapture.put("description", "【可选，仅 hover】悬停后是否自动截图生成校验图（默认 true）");
        properties.set("capture", hoverCapture);

        // ===== 免坐标语义动作参数（click_element / set_value / focus_element） =====
        properties.set("element", strNode("【click_element / set_value / focus_element 用】元素编号，取自最近一次 capture 的【元素清单】，如 \"3\" 或 \"#3\"；优先于 name"));
        properties.set("name", strNode("【click_element / set_value / focus_element 用】元素名称（element 未提供时按名称查找，如 \"保存\"）"));
        properties.set("elementType", strNode("【可选，语义动作】控件类型过滤（如 Button / MenuItem），用于缩小同名元素范围"));
        properties.set("value", strNode("【set_value 必填】要写入的文本（传空字符串表示清空输入框）"));

        // ===== 后台投递目标窗口（batch6） =====
        properties.set("targetWindow", intNode("【可选，鼠标/滚轮/key 用】目标窗口编号（取 windows 清单的 #N）："
                + "带上后优先走后台投递（不移动鼠标、不抢前台），投递失败自动回退系统级键鼠；"
                + "不写时若最近一次截图是窗口级（capture window=N）默认就是那个窗口。找不到该编号会直接报错，不会静默回退。"));

        // ===== 批量模式 =====
        ObjectNode actions = objectMapper.createObjectNode();
        actions.put("type", "array");
        actions.put("description", "【可选，批量模式】一次执行最多 20 个动作（实际上限由配置项控制；按序执行，减少往返），每个元素形如 {\"action\":\"mouse_click\",\"x\":500,\"y\":500}。与顶层 action 二选一。");
        ObjectNode actionsItems = objectMapper.createObjectNode();
        actionsItems.put("type", "object");
        actionsItems.set("required", objectMapper.createArrayNode().add("action"));
        actions.set("items", actionsItems);
        properties.set("actions", actions);

        parameters.set("properties", properties);
        return parameters;
    }

    @Override
    public String execute(JsonNode arguments) {
        String action = arguments.has("action") ? arguments.get("action").asText("").trim() : "";
        boolean hasBatchActions = arguments.has("actions")
                && arguments.get("actions").isArray()
                && !arguments.get("actions").isEmpty();

        // capture，或（既没 action 也没 actions）→ 统一按截图处理（兼容原 screen_capture 的无参调用习惯）
        if ("capture".equals(action) || (action.isEmpty() && !hasBatchActions)) {
            log.info("desktop action=capture（委托 screen_capture）");
            return screenCaptureTool.execute(arguments);
        }
        // 只读元素树（不截图）：目标内容与 capture 同源（UIA + 元素清单）
        if ("read_tree".equals(action)) {
            log.info("desktop action=read_tree（委托 screen_capture）");
            return screenCaptureTool.execute(arguments);
        }
        // 窗口与应用级动作（windows / focus_window / apps / launch）→ 窗口工具
        if ("windows".equals(action) || "focus_window".equals(action)
                || "apps".equals(action) || "launch".equals(action)) {
            log.info("desktop action={}（委托 desktop_window）", action);
            return desktopWindowTool.execute(arguments);
        }

        log.info("desktop action={}（委托 desktop_control）", action);
        return desktopControlTool.execute(arguments);
    }

    // ==================== schema 构造小工具 ====================

    private ObjectNode intNode(String description) {
        ObjectNode node = objectMapper.createObjectNode();
        node.put("type", "integer");
        node.put("description", description);
        return node;
    }

    private ObjectNode strNode(String description) {
        ObjectNode node = objectMapper.createObjectNode();
        node.put("type", "string");
        node.put("description", description);
        return node;
    }

    private ObjectNode enumNode(String description, String... values) {
        ObjectNode node = objectMapper.createObjectNode();
        node.put("type", "string");
        node.put("description", description);
        ArrayNode array = node.putArray("enum");
        for (String value : values) {
            array.add(value);
        }
        return node;
    }
}
