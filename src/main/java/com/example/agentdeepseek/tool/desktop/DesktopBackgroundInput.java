package com.example.agentdeepseek.tool.desktop;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 后台输入投递（PostMessage 到目标窗口的子控件）——不移动鼠标、不抢前台。
 *
 * <p><b>为什么需要它</b>：坐标点击走 {@code java.awt.Robot} 的全局键鼠模拟，会挪走用户的
 * 鼠标、可能打断用户输入，并且要求窗口在当前前台；窗口被遮挡或最小化时只能失败。
 * 后台投递把鼠标/键盘消息直接发给窗口的子控件，<b>不产生任何全局输入事件</b>。</p>
 *
 * <p><b>边界（什么时候投递会失败，必须回退系统级）</b>：</p>
 * <ul>
 *   <li>点不在目标窗口内（窗口被别的窗口挡住时 WindowFromPoint 会返回挡在前面的那个）→
 *       {@code point_not_in_window}；</li>
 *   <li>目标窗口的子控件不接受投递消息（部分自绘控件、DirectX 画布、UWP 不响应合成消息）→
 *       消息发出去了但界面没反应，调用方靠「点击后界面是否变化」自行判断是否需要重试；</li>
 *   <li>快捷键依赖 GetKeyState()（而不是消息流）时，投递的修饰键不会被看到。</li>
 * </ul>
 *
 * <p><b>返回即真话</b>：{@link Result#ok()} 只代表「消息已被投递到一个真实的目标控件」，
 * 不代表「应用一定响应了」。失败时调用方回退到系统级键鼠。</p>
 */
@Slf4j
@Component
public class DesktopBackgroundInput {

    /** 投递脚本资源路径 */
    private static final String SCRIPT_RESOURCE = "/tool/desktop/win-post.ps1";

    /** 失败短码：落点最上层窗口不是目标窗口（被遮挡，或坐标超出目标窗口范围） */
    public static final String REASON_POINT_NOT_IN_WINDOW = "point_not_in_window";

    /** 失败短码：落点处没有任何窗口 */
    public static final String REASON_NO_TARGET_CONTROL = "no_target_control";

    /**
     * 落点遮挡判定：这两种失败说明“这个点现在不属于目标窗口”——
     * 再回退系统级键鼠就是把点击甩到别的窗口上，调用方应拒执行而不是硬点。
     */
    public static boolean isOccluded(String reason) {
        return REASON_POINT_NOT_IN_WINDOW.equals(reason) || REASON_NO_TARGET_CONTROL.equals(reason);
    }

    /** 脚本超时（毫秒；PostMessage 很快，给余量） */
    private static final long TIMEOUT_MS = 6000L;

    private final ObjectMapper objectMapper;
    private final UiaScriptRunner scriptRunner;

    public DesktopBackgroundInput(ObjectMapper objectMapper, UiaScriptRunner scriptRunner) {
        this.objectMapper = objectMapper;
        this.scriptRunner = scriptRunner;
    }

    /**
     * 投递结果。
     *
     * @param ok     消息是否成功投递到目标控件
     * @param reason 短码：ok / bad_hwnd / point_not_in_window / no_target_control / bad_action / bad_key / bad_amount / 异常消息
     * @param target 实际收到消息的控件句柄（子控件；0 表示无）
     * @param clientX 投递点在该控件内的客户坐标 X
     * @param clientY 投递点在该控件内的客户坐标 Y
     */
    public record Result(boolean ok, String reason, long target, int clientX, int clientY) {

        public Result {
            reason = reason == null ? "" : reason;
        }
    }

    /**
     * 后台点击（支持左/右/中键、单击/双击）。
     *
     * @param window  目标窗口（取 hwnd）
     * @param screenX 点击点物理屏幕 X（已由坐标基准换算）
     * @param screenY 点击点物理屏幕 Y
     * @param button  left / right / middle
     * @param clicks  1~3
     */
    public Result click(DesktopWindow window, int screenX, int screenY, String button, int clicks) {
        Map<String, String> params = baseParams(window, "click", screenX, screenY);
        params.put("Button", button == null ? "left" : button.toLowerCase(java.util.Locale.ROOT));
        params.put("Clicks", String.valueOf(Math.max(1, Math.min(3, clicks))));
        return run(params);
    }

    /**
     * 后台滚轮（正数向上、负数向下，与工具协议一致）。
     */
    public Result scroll(DesktopWindow window, int screenX, int screenY, int amount) {
        Map<String, String> params = baseParams(window, "scroll", screenX, screenY);
        params.put("Amount", String.valueOf(amount));
        return run(params);
    }

    /**
     * 后台按键（投递到窗口线程当前焦点的子控件；无焦点信息时回退到窗口本身）。
     *
     * <p><b>参数是虚拟键码而不是键名</b>：键名→键码的映照表只存一份（在
     * {@code DesktopControlTool#resolveKeyCode}，系统级与后台投递共用）。早先脚本里又写了一份，
     * 结果数字键算错了（'5' 得到 VK 5 而不是 0x35）且 f7-f12 缺失。</p>
     *
     * @param vkCode        虚拟键码（如 VK_A=65、VK_ENTER=13）
     * @param modifierCodes 修饰键的虚拟键码（如 17=ctrl、16=shift、18=alt）；可空
     */
    public Result key(DesktopWindow window, int vkCode, int[] modifierCodes) {
        if (vkCode <= 0) {
            return new Result(false, "bad_key", 0, 0, 0);
        }
        Map<String, String> params = baseParams(window, "key", 0, 0);
        params.put("Key", String.valueOf(vkCode));
        StringBuilder mods = new StringBuilder();
        if (modifierCodes != null) {
            for (int code : modifierCodes) {
                if (code <= 0) {
                    continue;
                }
                if (mods.length() > 0) {
                    mods.append(',');
                }
                mods.append(code);
            }
        }
        params.put("Modifiers", mods.toString());
        return run(params);
    }

    private Map<String, String> baseParams(DesktopWindow window, String action, int screenX, int screenY) {
        Map<String, String> params = new LinkedHashMap<>();
        params.put("Hwnd", String.valueOf(window == null ? 0L : window.hwnd()));
        params.put("Action", action);
        params.put("ScreenX", String.valueOf(screenX));
        params.put("ScreenY", String.valueOf(screenY));
        return params;
    }

    private Result run(Map<String, String> params) {
        if (!DesktopPlatforms.isWindows()) {
            return new Result(false, "当前系统不是 Windows（后台投递仅在 Windows 生效）", 0, 0, 0);
        }
        Path outFile = null;
        try {
            outFile = Files.createTempFile("codecraft-win-post-", ".json");
            params.put("OutFile", outFile.toString());
            UiaScriptRunner.Result run = scriptRunner.execute(
                    "winpost", SCRIPT_RESOURCE, "codecraft-win-post-", params, TIMEOUT_MS);
            if (!run.ok()) {
                return new Result(false, run.error(), 0, 0, 0);
            }
            if (!Files.isRegularFile(outFile) || Files.size(outFile) == 0) {
                return new Result(false, "投递脚本未产出结果文件", 0, 0, 0);
            }
            JsonNode root = objectMapper.readTree(Files.readAllBytes(outFile));
            return new Result(
                    root.path("ok").asBoolean(false),
                    root.path("reason").asText(""),
                    root.path("target").asLong(0L),
                    root.path("x").asInt(0),
                    root.path("y").asInt(0));
        } catch (Exception e) {
            log.debug("后台投递异常: {}", e.getMessage());
            return new Result(false, e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage(), 0, 0, 0);
        } finally {
            if (outFile != null) {
                try {
                    Files.deleteIfExists(outFile);
                } catch (Exception ignored) {
                    // 清理失败不影响主链
                }
            }
        }
    }
}
