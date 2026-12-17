package com.example.agentdeepseek.config;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.context.annotation.Configuration;

import java.util.ArrayList;
import java.util.List;

/**
 * 桌面自动化配置（screen_capture 桌面截图 / desktop_control 键鼠模拟）
 *
 * <p>对应 application.yml 的 desktop.* 配置块：总开关、截图标准化与频率限制、键鼠控制上限。</p>
 */
@Data
@Configuration
@ConfigurationProperties(prefix = "desktop")
public class DesktopConfig {

    /** 总开关：关闭后桌面工具直接返回"功能未启用"提示 */
    private boolean enabled = true;

    /** 截图配置 */
    private Capture capture = new Capture();

    /** 键鼠控制配置（M6 实施使用） */
    private Control control = new Control();

    @Data
    public static class Capture {
        /** 截图标准化长边上限（像素）：截图统一缩放至模型友好尺寸（v2 归一化坐标协议下与坐标换算解耦，仅影响清晰度） */
        private int maxLongEdge = 1280;

        /** region 局部截图自动放大上限（放大镜；≤1 = 禁用放大。仅 region 请求生效，全屏/显示器截图只缩不放） */
        private double maxZoom = 3.0;

        /** 截图频率限制：同一会话每分钟上限（0 = 不限制；防模型死循环截图刷爆配额） */
        private int maxPerMinute = 0;

        /** 截图频率限制：同一会话最小间隔（毫秒；0 = 不限制） */
        private int minIntervalMs = 0;

        /** ★ 本次新增：截图时自动检测 UI 元素并编号（SoM / Set-of-Mark：图上#编号徽标 + 返回文本【元素清单】；
         *  Windows UIAutomation，检测失败静默降级为空清单，绝不影响截图主链；非 Windows 自动跳过） */
        private boolean elementDetection = true;

        /** ★ 本次新增：看图识字兜底——UIA 一个控件都认不出时（自绘界面/游戏/提权程序），用系统 OCR
         *  识别界面文字作为可点的锚点。默认开；关闭后该场景降级为纯网格坐标估算，可省约 1~1.5 秒/次 */
        private boolean ocrFallback = true;

        /** ★ 本次新增：窗口级截图优先逐窗口抓取（PrintWindow：不含遮挡窗口与光标）。
         *  关掉后一律按屏幕矩形抓取（可能截到遮挡物），退回旧行为 */
        private boolean windowCapture = true;
    }

    @Data
    public static class Control {
        /** 单次批量动作上限（desktop_control；M6 实施） */
        private int maxActionsPerCall = 20;

        /** 动作间延迟（毫秒；M6 实施，模拟人类节奏让 UI 有响应时间） */
        private int actionDelayMs = 150;

        /** 预检闸门（先验证后执行；M6.2）：mouse_click/mouse_drag 坐标未经准星校验时先返回校验图（不执行动作），确认后再次调用执行 */
        private boolean verifyBeforeClick = true;

        /** hover 悬停探测默认等待时长（毫秒；★ 新增：动作参数 waitMs 未提供时使用，0~3000 内 clamp） */
        private int hoverWaitMs = 800;

        /** ★ 本次新增：点击命中回执——mouse_click 前后帧差分检测界面变化并以 note 返回回执；失败/尺寸不一致自动跳过，绝不阻断点击 */
        private boolean clickFeedback = true;

        /** ★ 本次新增：点击回执等待时长（毫秒；点击后等待界面渲染再采集对比帧；0~3000 内 clamp） */
        private int clickFeedbackWaitMs = 400;

        /** ★ 本次新增：用户空闲门禁——系统级键鼠（Robot）派发前检查用户是否刚在操作电脑
         *  （读不到空闲时长时一律放行，不阻断主链） */
        private boolean userActivityCheck = true;

        /** ★ 本次新增：用户空闲门禁——要求的最小空闲间隔（毫秒；最近这么久内无用户键鼠输入才派发） */
        private int userActivityQuietMs = 500;

        /** ★ 本次新增：用户空闲门禁——最多等多久（毫秒；等到仍不空闲则不派发系统输入） */
        private int userActivityMaxWaitMs = 1000;

        /** ★ 本次新增：允许系统级键鼠（java.awt.Robot：会移动真实鼠标、抢前台）。
         *  设为 false 后系统级输入一律拒绝，只能用后台投递（targetWindow）或免坐标语义动作 */
        private boolean allowSystemInput = true;

        /** ★ 本次新增：禁止操作的应用（窗口进程名，不区分大小写）——命中窗口的桌面操作一律拒绝。
         *  默认拦下常见密码管理器（与 harness 「不碰密码管理器」规则一致） */
        private List<String> blockedApps = new ArrayList<>(List.of(
                "1password", "keepass", "keepassxc", "bitwarden", "lastpass", "dashlane", "protonpass"));
    }
}
