package com.example.agentdeepseek.tool.impl;

import com.example.agentdeepseek.tool.desktop.DesktopAppCatalog;
import com.example.agentdeepseek.tool.desktop.DetectedElement;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.awt.image.BufferedImage;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * P1 批次纯逻辑单元测试（impl 包：工具内部的静态判定）。
 *
 * <p>覆盖：wait_for 的条件匹配、画面变化判定、应用清单文本。</p>
 */
class DesktopP1ToolTest {

    // ==================== wait_for 匹配 ====================

    @Test
    @DisplayName("wait_for 匹配：name 包含、elementType 相等、aid 相等，都给时要同时满足")
    void waitForMatchesNameTypeAndAid() {
        DetectedElement el = new DetectedElement("确定", "Button", 0, 0, 10, 10, true, "btnOk", "invoke");

        assertTrue(DesktopControlTool.matchesWait(el, "确定", "Button", ""));
        assertTrue(DesktopControlTool.matchesWait(el, "确", "Button", ""), "名称按包含匹配");
        assertTrue(DesktopControlTool.matchesWait(el, "", "button", "btNok"), "大小写不敏感");
        assertTrue(DesktopControlTool.matchesWait(el, "", "", ""), "无条件 = 匹配（调用方会先拒绝全空条件）");

        assertFalse(DesktopControlTool.matchesWait(el, "取消", "", ""));
        assertFalse(DesktopControlTool.matchesWait(el, "确定", "Edit", ""), "类型不符不匹配");
        assertFalse(DesktopControlTool.matchesWait(el, "", "", "other"), "aid 不符不匹配");
        assertFalse(DesktopControlTool.matchesWait(null, "确定", "", ""));
    }

    // ==================== 画面变化判定 ====================

    @Test
    @DisplayName("变化判定：同样的两帧不算变，画面上出现色块算变")
    void framesDifferDetectsChangeOnSample() {
        BufferedImage a = new BufferedImage(160, 90, BufferedImage.TYPE_INT_RGB);
        BufferedImage b = new BufferedImage(160, 90, BufferedImage.TYPE_INT_RGB);
        for (int y = 0; y < 90; y++) {
            for (int x = 0; x < 160; x++) {
                a.setRGB(x, y, 0x000000);
                b.setRGB(x, y, 0x000000);
            }
        }
        assertFalse(DesktopControlTool.framesDiffer(a, b), "完全一致 → 没变化");

        for (int y = 0; y < 45; y++) {
            for (int x = 0; x < 80; x++) {
                b.setRGB(x, y, 0xFFFFFF);
            }
        }
        assertTrue(DesktopControlTool.framesDiffer(a, b), "出现大片色块 → 有变化");

        // 尺寸不同直接算变化（窗口被缩放时）
        BufferedImage smaller = new BufferedImage(80, 45, BufferedImage.TYPE_INT_RGB);
        assertTrue(DesktopControlTool.framesDiffer(a, smaller));
    }

    // ==================== 应用清单文本 ====================

    @Test
    @DisplayName("应用清单：编号 + 名称 + target，附启动用法；空/失败都有明确文案")
    void appListTextRendersAndHandlesEmpty() {
        DesktopAppCatalog.ListResult list = new DesktopAppCatalog.ListResult(true,
                List.of(new DesktopAppCatalog.AppEntry("记事本", "C:\\Windows\\notepad.exe"),
                        new DesktopAppCatalog.AppEntry("计算器", "Microsoft.WindowsCalculator_8wekyb3d8bbwe!App")),
                383, false, "");
        String text = DesktopWindowTool.buildAppListText(list, "");
        assertTrue(text.contains("【应用清单】共 2 个"));
        assertTrue(text.contains("#1 记事本 → C:\\Windows\\notepad.exe"));
        assertTrue(text.contains("#2 计算器 → Microsoft.WindowsCalculator_8wekyb3d8bbwe!App"));
        assertTrue(text.contains("desktop(action=launch"));

        String filtered = DesktopWindowTool.buildAppListText(list, "记事");
        assertTrue(filtered.contains("匹配「记事」的 2 个") || filtered.contains("匹配「记事」的"));

        DesktopAppCatalog.ListResult empty = new DesktopAppCatalog.ListResult(true, List.of(), 0, false, "");
        assertTrue(DesktopWindowTool.buildAppListText(empty, "不存在").contains("没有找到"));
        assertTrue(DesktopWindowTool.buildAppListText(empty, "").contains("没有枚举到"));

        DesktopAppCatalog.ListResult failed = new DesktopAppCatalog.ListResult(false, List.of(), 0, false, "脚本超时");
        assertTrue(DesktopWindowTool.buildAppListText(failed, "").contains("应用目录不可用"));
    }
}
