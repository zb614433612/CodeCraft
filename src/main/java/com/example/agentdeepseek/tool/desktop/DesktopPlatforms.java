package com.example.agentdeepseek.tool.desktop;

import java.util.Locale;

/**
 * 桌面自动化平台判定（唯一入口）。
 *
 * <p><b>为什么要收拢</b>：desktop 包下 UIA 元素检测/语义操作/OCR/窗口枚举/窗口聚焦/后台投递
 * 六个类各自写了一份一模一样的 {@code isWindows()}，6 份副本迟早会改岔（有地方用 contains("win")、
 * 有地方用 startsWith("windows")）。平台是一个事实，只应有一个来源。</p>
 */
public final class DesktopPlatforms {

    private DesktopPlatforms() {
    }

    /** 当前系统是否为 Windows */
    public static boolean isWindows() {
        return System.getProperty("os.name", "").toLowerCase(Locale.ROOT).contains("win");
    }
}
