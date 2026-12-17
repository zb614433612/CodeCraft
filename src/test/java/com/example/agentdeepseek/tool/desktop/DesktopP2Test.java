package com.example.agentdeepseek.tool.desktop;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * P2 批次纯逻辑单元测试（desktop 包）：按住不放账本 + 窗口变化提醒。
 */
class DesktopP2Test {

    private static DesktopWindow win(long hwnd, String title, int x, int y, int w, int h, boolean fg) {
        return new DesktopWindow(hwnd, title, "", 0, "p", x, y, w, h, false, fg);
    }

    @Test
    @DisplayName("按住账本：大小写归一化去重、按名释放、清空；null 会话不抛")
    void heldInputsRecordAndRelease() {
        DesktopHeldInputRegistry registry = new DesktopHeldInputRegistry();
        registry.hold(1L, "Shift");
        registry.hold(1L, "shift");
        registry.hold(1L, "ctrl");
        assertEquals(2, registry.heldKeys(1L).size(), "Shift 与 shift 归一化后是同一个键");
        assertTrue(registry.heldKeys(1L).contains("shift"));

        registry.release(1L, "SHIFT");
        assertEquals(List.of("ctrl"), registry.heldKeys(1L));

        registry.clear(1L);
        assertTrue(registry.heldKeys(1L).isEmpty());

        assertTrue(registry.heldKeys(null).isEmpty());
        registry.hold(null, "x");
        registry.release(null, "x");
        registry.clear(null);
    }

    @Test
    @DisplayName("窗口变化提醒：首次无基线，之后报标题/位置变化；新窗口不算变化")
    void windowWatchReportsChangesAndIgnoresNewWindows() {
        DesktopWindowWatchRegistry registry = new DesktopWindowWatchRegistry();
        DesktopWindow a = win(11L, "记事本", 0, 0, 800, 600, false);
        DesktopWindow b = win(22L, "计算器", 10, 10, 300, 400, true);
        assertTrue(registry.diffAndUpdate(1L, List.of(a, b)).isEmpty(), "第一次没有基线 → 无变化");

        DesktopWindow a2 = win(11L, "new - 记事本", 50, 60, 800, 600, false);
        DesktopWindow c = win(33L, "新窗口", 0, 0, 100, 100, false);
        List<String> changes = registry.diffAndUpdate(1L, List.of(a2, c));
        assertTrue(changes.stream().anyMatch(s -> s.contains("标题")), "标题变化应被指出");
        assertTrue(changes.stream().anyMatch(s -> s.contains("位置")), "位置变化应被指出");
        assertTrue(changes.stream().noneMatch(s -> s.contains("新窗口")), "新出现的窗口不算变化");

        assertTrue(registry.diffAndUpdate(1L, List.of(a2, c)).isEmpty(), "基线已更新 → 再传同一清单无变化");
        assertTrue(registry.diffAndUpdate(null, List.of(a2)).isEmpty(), "null 会话 → 空");
    }
}
