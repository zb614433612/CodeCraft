package com.example.agentdeepseek.workspace.service;

import com.example.agentdeepseek.workspace.service.impl.CodeFormatServiceImpl;

/**
 * Java 格式化器冒烟验证（不依赖 Spring / JUnit，直接 main 跑）。
 *
 * <p>验证两件事：</p>
 * <ol>
 *   <li>palantir-java-format 在当前 JDK 上能正常初始化并格式化；</li>
 *   <li>输出是 AOSP 风格（类体 4 空格、方法体 8 空格），和本项目代码风格一致。</li>
 * </ol>
 *
 * <p>跑法：{@code mvn test-compile} 后
 * {@code mvn exec:java -Dexec.mainClass=... -Dexec.classpathScope=test}</p>
 */
public final class FormatSmokeTest {

    public static void main(String[] args) {
        CodeFormatService service = new CodeFormatServiceImpl();

        // 一行挤在一起的代码：格式化后应该被规整成标准缩进
        String source = "package com.demo;\n"
                + "public class A{private int x;public int get(){return x;}public void set(int v){this.x=v;}}\n";

        System.out.println("=== 输入 ===");
        System.out.println(source);

        String formatted;
        try {
            formatted = service.formatJava(source);
        } catch (Exception e) {
            System.out.println("[FAIL] 格式化抛异常: " + e);
            e.printStackTrace();
            System.exit(1);
            return;
        }

        System.out.println("=== 输出 ===");
        System.out.println(formatted);

        boolean classBodyIndented = formatted.contains("    private int x;");
        boolean methodBodyIndented = formatted.contains("        return x;");
        if (classBodyIndented && methodBodyIndented) {
            System.out.println("[OK] 缩进符合 AOSP（类体 4 空格 / 方法体 8 空格）");
        } else {
            System.out.println("[FAIL] 缩进不符合预期（类体4空格=" + classBodyIndented
                    + ", 方法体8空格=" + methodBodyIndented + "）");
            System.exit(1);
        }

        // Eclipse JDT 是「容错格式化」：语法不完整的代码也会尽力排版（和 Eclipse 编辑器一致），
        // 所以这里只要求「不崩溃、有输出」，不要求抛错 —— 边写边格式化的体验更好。
        try {
            String partial = service.formatJava("public class B { void f( }");
            if (partial == null || partial.isBlank()) {
                System.out.println("[FAIL] 语法不完整时代码返回空");
                System.exit(1);
            }
            System.out.println("[OK] 语法不完整时容错格式化，未中断");
        } catch (IllegalArgumentException e) {
            // 少数完全无法解析的输入会走到这条分支，也属于合理行为
            System.out.println("[OK] 无法解析的输入按要求抛出: " + e.getMessage());
        }

        System.out.println("\n=== 全部通过 ===");
    }

    private FormatSmokeTest() {
    }
}
