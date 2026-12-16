package com.example.agentdeepseek.chat.service;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 工具结果展示截断护栏（2026-12-17）。
 *
 * <p>与模型侧统一截断（ToolResultBudget：去尾保留头部 + 剩余字符数提示）保持同一语义：
 * 不再「保头又保尾」制造「中间省略」的错觉；只有两个尾部特殊块
 * （{@code [TOOL_RESULT]} 差异块与 {@code ---TASK_JSON---} 任务清单）保留完整。</p>
 */
class ToolLoopManagerClipTest {

    @DisplayName("超长内容：只保留头部 + 截断提示，不再保留尾部中间截断")
    @Test
    void clipsHeadOnlyForPlainContent() {
        String content = "HEAD-" + "x".repeat(10_000) + "-TAIL";
        String clipped = ToolLoopManager.clipForEvent(content);

        assertTrue(clipped.length() <= 8_000, "展示文本不得超过事件预算：实际 " + clipped.length());
        assertTrue(clipped.startsWith("HEAD-"), "必须保留开头");
        assertTrue(clipped.contains("显示已截断"), "必须带截断提示");
        assertTrue(clipped.contains("原文共 " + content.length() + " 字符"), "必须写明原文长度");
        assertFalse(clipped.contains("-TAIL"), "普通内容的尾部不应保留（与统一去尾截断一致）");
        assertFalse(clipped.contains("中间省略"), "不得再出现旧的「中间省略」形态");
    }

    @DisplayName("尾部特殊块（[TOOL_RESULT] / ---TASK_JSON---）必须保留，供差异卡片与任务看板解析")
    @Test
    void preservesSpecialTailBlocks() {
        String toolBlock = "[TOOL_RESULT]{\"added\":3,\"removed\":1}[/TOOL_RESULT]";
        String content = "说明".repeat(5_000) + "\n" + toolBlock;
        String clipped = ToolLoopManager.clipForEvent(content);
        assertTrue(clipped.length() <= 8_000);
        assertTrue(clipped.endsWith(toolBlock), "差异块必须完整留在尾部");

        String taskJson = "---TASK_JSON---\n[{\"id\":\"T1\",\"content\":\"做点事\"}]\n---TASK_JSON_END---";
        String taskContent = "正文".repeat(5_000) + "\n" + taskJson;
        String clippedTask = ToolLoopManager.clipForEvent(taskContent);
        assertTrue(clippedTask.length() <= 8_000);
        assertTrue(clippedTask.endsWith(taskJson), "任务 JSON 块必须完整留在尾部");
    }

    @DisplayName("未超预算原样返回；空值不炸")
    @Test
    void shortContentUnchanged() {
        assertEquals("hello", ToolLoopManager.clipForEvent("hello"));
        assertEquals("", ToolLoopManager.clipForEvent(""));
        assertEquals(null, ToolLoopManager.clipForEvent(null));
    }
}
