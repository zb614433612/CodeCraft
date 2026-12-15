package com.example.agentdeepseek.tool.impl;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * FileWriterTool「项目外操作」标注测试（批次 11d：由 main 自检转为 JUnit）。
 *
 * <p>覆盖点：项目内不标注、项目外标注并保留原结果、项目根缺失时不标注、
 * 含 {@code ..} 的路径按规范化后判定（不会把项目内文件误标成项目外）。</p>
 */
class OutsideNoticeTest {

    private static final String RESULT = "✅ 写入成功：/some/file.txt\n大小：1 KB";

    private static final Path ROOT = Path.of("C:/work/proj");
    private static final Path INSIDE = Path.of("C:/work/proj/src/A.java");
    private static final Path OUTSIDE = Path.of("C:/Users/me/Desktop/a.txt");

    @Test
    @DisplayName("项目内文件不标注")
    void insideFileIsNotAnnotated() {
        String out = FileWriterTool.appendOutsideNotice(RESULT, INSIDE, ROOT);
        assertEquals(RESULT, out);
    }

    @Test
    @DisplayName("项目外文件加标注，且原结果完整保留")
    void outsideFileIsAnnotated() {
        String out = FileWriterTool.appendOutsideNotice(RESULT, OUTSIDE, ROOT);
        assertTrue(out.startsWith(RESULT), "原结果必须完整保留");
        assertTrue(out.contains("⚠️ 项目外操作"), "应包含标注");
        assertTrue(out.contains("a.txt"), "应包含目标路径");
    }

    @Test
    @DisplayName("项目根缺失时不标注（不影响主结果）")
    void noNoticeWhenRootMissing() {
        String out = FileWriterTool.appendOutsideNotice(RESULT, OUTSIDE, null);
        assertEquals(RESULT, out);
    }

    @Test
    @DisplayName("含 .. 的项目内路径判定为项目内")
    void dotDotPathIsNormalizedBeforeCheck() {
        Path messy = Path.of("C:/work/proj/sub/../src/A.java");
        String out = FileWriterTool.appendOutsideNotice(RESULT, messy, ROOT);
        assertEquals(RESULT, out);
    }

    @Test
    @DisplayName("项目外目录下的新文件加标注")
    void outsideNewFileIsAnnotated() {
        Path newFile = Path.of("D:/other-project/new.txt");
        String out = FileWriterTool.appendOutsideNotice(RESULT, newFile, ROOT);
        assertTrue(out.contains("⚠️ 项目外操作"), "应包含标注");
    }

    @Test
    @DisplayName("标注不覆盖原结果内容，且排在原结果之后")
    void noticeGoesAfterOriginalResult() {
        String out = FileWriterTool.appendOutsideNotice(RESULT, OUTSIDE, ROOT);
        assertTrue(out.contains("✅ 写入成功"), "原成功信息必须保留");
        assertTrue(out.indexOf("✅") < out.indexOf("⚠️"), "原结果应在标注之前");
    }
}
