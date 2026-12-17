package com.example.agentdeepseek.tool.desktop;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * P1 批次纯逻辑单元测试（desktop 包）。
 *
 * <p>覆盖：元素差量比较（+新增 / ~变化 / -消失）、检测结果的 unreadable 计数透传。</p>
 */
class DesktopP1Test {

    private static DetectedElement el(String name, String type, int x, int y, String aid, String caps, String value) {
        return new DetectedElement(name, type, x, y, 100, 30, true, aid, caps, value, false, null, null, 0);
    }

    @Test
    @DisplayName("差量：+新增 / ~变化 / -消失 各归位，未变的不出现")
    void diffReportsAddedChangedRemoved() {
        List<DetectedElement> previous = List.of(
                el("保存", "Button", 10, 10, "btnSave", "invoke", ""),
                el("文件名", "Edit", 100, 10, "", "value", "a"),
                el("取消", "Button", 300, 10, "btnCancel", "invoke", ""));
        List<DetectedElement> current = List.of(
                el("保存", "Button", 10, 10, "btnSave", "invoke", ""),
                el("文件名", "Edit", 100, 10, "", "value", "ab"),
                el("确定", "Button", 400, 10, "btnOk", "invoke", ""));

        DesktopElementDiff.Result diff = DesktopElementDiff.diff(previous, current);
        assertEquals(1, diff.added(), "新增 1 个");
        assertEquals(1, diff.changed(), "变化 1 个");
        assertEquals(1, diff.removed(), "消失 1 个");
        assertTrue(diff.text().contains("+ #3「确定」(Button)"), "新增项带新编号");
        assertTrue(diff.text().contains("~ #2「文件名」(Edit)"), "变化项带新编号");
        assertTrue(diff.text().contains("值 \"a\" → \"ab\""), "应给出值的前后对比");
        assertTrue(diff.text().contains("- 「取消」(Button)"), "消失项按旧清单展示");
        assertTrue(!diff.text().contains("「保存」"), "未变化的元素不应出现在差量里");
    }

    @Test
    @DisplayName("差量：没有基线 / 完全一致 → 空文本")
    void diffWithoutBaselineOrChangesIsEmpty() {
        List<DetectedElement> current = List.of(el("A", "Button", 0, 0, "", "", ""));
        assertEquals("", DesktopElementDiff.diff(null, current).text());
        assertEquals("", DesktopElementDiff.diff(List.of(), current).text());
        assertEquals("", DesktopElementDiff.diff(current, current).text());
    }

    @Test
    @DisplayName("差量：同名控件按出现顺序配对（列表里常见同名 ListItem）")
    void diffPairsSameNamedElementsByOrder() {
        List<DetectedElement> previous = List.of(
                el("项", "ListItem", 0, 0, "", "select", "1"),
                el("项", "ListItem", 0, 40, "", "select", "2"));
        List<DetectedElement> current = List.of(
                el("项", "ListItem", 0, 0, "", "select", "1"),
                el("项", "ListItem", 0, 40, "", "select", "3"));
        DesktopElementDiff.Result diff = DesktopElementDiff.diff(previous, current);
        assertEquals(0, diff.added());
        assertEquals(1, diff.changed(), "只有第二个同名项的值变了");
        assertEquals(0, diff.removed());
        assertTrue(diff.text().contains("~ #2「项」(ListItem)"));
    }

    @Test
    @DisplayName("检测结果：unreadable 计数透传（旧工厂仍为 0）")
    void detectionResultCarriesUnreadableCount() {
        ElementDetectionResult withUnreadable = ElementDetectionResult.of(
                List.of(el("A", "Button", 0, 0, "", "", "")), 10, 10, false, "", "snap", 3);
        assertEquals(3, withUnreadable.unreadable());
        assertEquals("snap", withUnreadable.snapshotId());
        assertEquals(0, ElementDetectionResult.of(List.of(), 0, 0, false, "").unreadable());
        assertEquals(0, ElementDetectionResult.failed("x").unreadable());
    }
}
