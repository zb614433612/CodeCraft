package com.example.agentdeepseek.workspace.service;

import com.example.agentdeepseek.workspace.service.impl.CodeFormatServiceImpl;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Java 格式化器冒烟测试（批次 11d：由 main 自检转为 JUnit）。
 *
 * <p>验证两件事：</p>
 * <ol>
 *   <li>palantir-java-format 在当前 JDK 上能正常初始化并格式化；</li>
 *   <li>输出是 AOSP 风格（类体 4 空格、方法体 8 空格），和本项目代码风格一致。</li>
 * </ol>
 */
class FormatSmokeTest {

    private final CodeFormatService service = new CodeFormatServiceImpl();

    @Test
    @DisplayName("挤压的代码格式化后输出 AOSP 缩进（类体 4 空格 / 方法体 8 空格）")
    void formatJavaProducesAospIndentation() {
        // 一行挤在一起的代码：格式化后应该被规整成标准缩进
        String source = "package com.demo;\n"
                + "public class A{private int x;public int get(){return x;}public void set(int v){this.x=v;}}\n";

        String formatted = service.formatJava(source);
        assertNotNull(formatted, "格式化结果不应为 null");
        assertTrue(formatted.contains("    private int x;"),
                "类体成员应为 4 空格缩进，实际输出：\n" + formatted);
        assertTrue(formatted.contains("        return x;"),
                "方法体应为 8 空格缩进，实际输出：\n" + formatted);
    }

    @Test
    @DisplayName("语法不完整的代码：容错格式化，不崩且有输出")
    void incompleteCodeIsFormattedTolerantly() {
        /*
          Eclipse JDT 是「容错格式化」：语法不完整的代码也会尽力排版（和 Eclipse 编辑器一致），
          所以这里只要求「不崩溃、有输出」，不要求抛错 —— 边写边格式化的体验更好。
          少数完全无法解析的输入会抛 IllegalArgumentException，也属于合理行为。
        */
        try {
            String partial = service.formatJava("public class B { void f( }");
            assertNotNull(partial, "容错格式化不应返回 null");
            assertFalse(partial.isBlank(), "容错格式化应尽力产出内容，而不是空串");
        } catch (IllegalArgumentException e) {
            // 无法解析的输入按约定抛错，同样是可接受的结果
        }
    }
}
