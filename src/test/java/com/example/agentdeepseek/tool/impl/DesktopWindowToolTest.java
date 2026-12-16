package com.example.agentdeepseek.tool.impl;

import com.example.agentdeepseek.tool.desktop.DesktopWindow;
import com.example.agentdeepseek.tool.desktop.DesktopWindowEnumerator;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 窗口清单文本渲染的单元测试（模型读到的"说明书"，写错了会直接导致选错窗口）。
 */
class DesktopWindowToolTest {

    private static DesktopWindow w(long hwnd, String title, String proc,
                                   int x, int y, int width, int height,
                                   boolean minimized, boolean foreground) {
        return new DesktopWindow(hwnd, title, "", 0, proc, x, y, width, height, minimized, foreground);
    }

    @Test
    @DisplayName("窗口清单：编号从 1 开始、带标题/进程/矩形，前台与最小化有标注")
    void rendersWindowList() {
        DesktopWindowEnumerator.WindowList list = new DesktopWindowEnumerator.WindowList(List.of(
                w(11, "对话 · CodeCraft", "CodeCraft", 1912, -8, 1936, 1056, false, true),
                w(22, "key - 记事本", "notepad", 595, 98, 873, 751, false, false),
                w(33, "钉钉", "DingTalk", -32000, -32000, 160, 28, true, false)),
                315, false, "");

        String text = DesktopWindowTool.buildWindowListText(list, 1L);
        assertTrue(text.contains("【窗口清单】共 3 个可操作窗口"), "应给出窗口总数");
        assertTrue(text.contains("#1「对话 · CodeCraft」(CodeCraft)"), "编号 1 + 标题 + 进程");
        assertTrue(text.contains("#2「key - 记事本」(notepad)"), "编号 2");
        assertTrue(text.contains("595,98 873×751"), "应给出窗口矩形（物理像素）");
        assertTrue(text.contains("[前台]"), "前台窗口应标注");
        assertTrue(text.contains("[已最小化：先用 focus_window 还原再截图]"), "最小化窗口应标注并给出下一步");
        assertTrue(text.contains("desktop(action=capture, window=N)"), "应给出窗口截图用法");
    }

    @Test
    @DisplayName("窗口清单：超长标题截断、无标题占位、空进程占位")
    void handlesLongAndBlankFields() {
        StringBuilder longTitle = new StringBuilder();
        for (int i = 0; i < 60; i++) {
            longTitle.append('长');
        }
        DesktopWindowEnumerator.WindowList list = new DesktopWindowEnumerator.WindowList(List.of(
                w(1, longTitle.toString(), "", 0, 0, 100, 100, false, false),
                w(2, "", "x", 0, 0, 100, 100, false, false)), 2, false, "");

        String text = DesktopWindowTool.buildWindowListText(list, 1L);
        assertTrue(text.contains("…"), "超长标题应截断");
        assertTrue(text.contains("（无标题）"), "空标题应有占位");
        assertTrue(text.contains("未知进程"), "空进程名应有占位");
    }

    @Test
    @DisplayName("窗口清单：被截断时说明总数（不假装只有列出的这些）")
    void explainsCappedList() {
        DesktopWindowEnumerator.WindowList capped = new DesktopWindowEnumerator.WindowList(
                List.of(w(1, "A", "p", 0, 0, 10, 10, false, false)), 40, true, "");
        String text = DesktopWindowTool.buildWindowListText(capped, 1L);
        assertTrue(text.contains("共枚举到 40 个顶层窗口"), "应说明未列出的总量");
        assertTrue(text.contains("只列出最靠前的 1 个"), "应说明只列出部分");
    }

    @Test
    @DisplayName("窗口清单：非前台窗口不出现 [前台] 标注")
    void noForegroundTagForBackgroundWindows() {
        DesktopWindowEnumerator.WindowList list = new DesktopWindowEnumerator.WindowList(
                List.of(w(1, "A", "p", 0, 0, 10, 10, false, false)), 1, false, "");
        String text = DesktopWindowTool.buildWindowListText(list, 1L);
        assertFalse(text.contains("[前台]"));
    }
}
