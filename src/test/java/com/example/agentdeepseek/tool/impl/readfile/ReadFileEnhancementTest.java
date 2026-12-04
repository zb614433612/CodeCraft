package com.example.agentdeepseek.tool.impl.readfile;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

/**
 * 文件读取增强（骨架 / 按符号读取 / 真实总行数）的回归测试。
 *
 * <p>覆盖：花括号语言的骨架提取与行号范围、跨行签名、控制结构排除、字符串与注释干扰、
 * 符号查找（精确/大小写/重载）、Python 缩进骨架、真实总行数统计、输出格式（剩余量与续读参数）。</p>
 *
 * <p>运行方式（main 方法，非 JUnit）：</p>
 * <pre>
 * mvn -q -DskipTests -DskipFrontend=true test-compile &amp;&amp;
 * mvn -q org.codehaus.mojo:exec-maven-plugin:3.1.0:java \
 *   -Dexec.mainClass=com.example.agentdeepseek.tool.impl.readfile.ReadFileEnhancementTest \
 *   -Dexec.classpathScope=test -DskipFrontend=true
 * </pre>
 */
public class ReadFileEnhancementTest {

    static int passed = 0;
    static int failed = 0;

    public static void main(String[] args) {
        System.out.println("=== 文件读取增强 回归测试 ===\n");

        outlineTests();
        symbolTests();
        pythonTests();
        lineCountTests();
        formatterTests();

        System.out.println("\n=== 结果: " + passed + " 通过 / " + failed + " 失败 ===");
        if (failed > 0) {
            System.exit(1);
        }
    }

    // ==================== 骨架提取 ====================

    static void outlineTests() {
        List<String> javaLines = List.of(
                "package com.example;",                                   // 1
                "",                                                       // 2
                "public class Foo {",                                     // 3
                "    private int count;",                                 // 4
                "",                                                       // 5
                "    public void doA() {",                                // 6
                "        if (true) {",                                    // 7
                "            System.out.println(\"hi\");",                // 8
                "        }",                                              // 9
                "    }",                                                  // 10
                "",                                                       // 11
                "    public String doB(int a,",                           // 12
                "                      String b) {",                      // 13
                "        return b;",                                      // 14
                "    }",                                                  // 15
                "}",                                                      // 16
                ""                                                        // 17
        );

        CodeOutline.Outline outline = CodeOutline.build(javaLines, "Foo.java");

        test("骨架: 识别出类型与方法", () ->
                outline.entries().stream().anyMatch(e -> "Foo".equals(e.name()) && "class".equals(e.kind()))
                        && outline.entries().stream().anyMatch(e -> "doA".equals(e.name()))
                        && outline.entries().stream().anyMatch(e -> "doB".equals(e.name())));

        test("骨架: 方法行号范围正确（doA 第 6-10 行）", () ->
                outline.entries().stream().anyMatch(e ->
                        "doA".equals(e.name()) && e.startLine() == 6 && e.endLine() == 10));

        test("骨架: 跨行签名的起始行取签名首行（doB 第 12-15 行）", () ->
                outline.entries().stream().anyMatch(e ->
                        "doB".equals(e.name()) && e.startLine() == 12 && e.endLine() == 15));

        test("骨架: 控制结构 if/for 不被当成方法", () ->
                outline.entries().stream().noneMatch(e ->
                        "if".equals(e.name()) || "for".equals(e.name()) || "while".equals(e.name())));

        // 字符串里的花括号不应干扰块配对
        List<String> stringBrace = List.of(
                "public class S {",
                "    public void x() {",
                "        String s = \"}\";",
                "    }",
                "}"
        );
        CodeOutline.Outline sOutline = CodeOutline.build(stringBrace, "S.java");
        test("骨架: 字符串内的花括号不影响块配对", () ->
                sOutline.entries().stream().anyMatch(e ->
                        "x".equals(e.name()) && e.startLine() == 2 && e.endLine() == 4));

        // 注释里的假方法名不应被识别
        List<String> withComment = List.of(
                "public class C {",
                "    // public void fake() { 这是注释",
                "    public void real() {",
                "    }",
                "}"
        );
        CodeOutline.Outline cOutline = CodeOutline.build(withComment, "C.java");
        test("骨架: 行注释里的假方法名不被识别", () ->
                cOutline.entries().stream().noneMatch(e -> "fake".equals(e.name()))
                        && cOutline.entries().stream().anyMatch(e -> "real".equals(e.name())));

        test("骨架: 不支持的语言返回空骨架", () -> {
            CodeOutline.Outline unknown = CodeOutline.build(List.of("hello", "world"), "a.txt");
            return unknown.isEmpty() && "unknown".equals(unknown.language());
        });

        test("骨架: supports 判定正确", () ->
                CodeOutline.supports("A.java") && CodeOutline.supports("a.ts")
                        && CodeOutline.supports("x.py") && !CodeOutline.supports("a.txt"));

        // 方法调用 / Lambda 不应被当成方法声明
        List<String> lambdaCode = List.of(
                "public class L {",
                "    public void go() {",
                "        list.forEach(x -> {",
                "            System.out.println(x);",
                "        });",
                "    }",
                "}"
        );
        CodeOutline.Outline lOutline = CodeOutline.build(lambdaCode, "L.java");
        test("骨架: 方法调用/Lambda 不被识别为方法定义", () ->
                lOutline.entries().stream().noneMatch(e -> "forEach".equals(e.name()))
                        && lOutline.entries().stream().anyMatch(e -> "go".equals(e.name())));

        // 返回类型里的点号（Map.Entry）不应把正常方法误判为调用
        List<String> dottedCode = List.of(
                "public class D {",
                "    public Map.Entry<String, String> first() {",
                "        return null;",
                "    }",
                "}"
        );
        CodeOutline.Outline dOutline = CodeOutline.build(dottedCode, "D.java");
        test("骨架: 带点号的返回类型仍能识别方法名", () ->
                dOutline.entries().stream().anyMatch(e -> "first".equals(e.name())));
    }

    // ==================== 符号查找 ====================

    static void symbolTests() {
        List<String> lines = List.of(
                "public class Demo {",                       // 1
                "    public void run() {",                   // 2
                "    }",                                     // 3
                "    public void run(String mode) {",        // 4
                "    }",                                     // 5
                "    public void Run() {",                   // 6
                "    }",                                     // 7
                "}"                                          // 8
        );
        CodeOutline.Outline outline = CodeOutline.build(lines, "Demo.java");

        test("符号: 精确匹配多重重载全部返回", () -> {
            List<CodeOutline.Entry> found = CodeOutline.find(outline, "run");
            return found.size() == 2 && found.get(0).startLine() == 2 && found.get(1).startLine() == 4;
        });
        test("符号: 大小写不同时降级忽略大小写匹配", () -> {
            List<CodeOutline.Entry> found = CodeOutline.find(outline, "RUN");
            return !found.isEmpty();
        });
        test("符号: 支持 Class.method 写法", () -> {
            List<CodeOutline.Entry> found = CodeOutline.find(outline, "Demo.run");
            return found.size() == 2;
        });
        test("符号: 不存在的符号返回空列表", () ->
                CodeOutline.find(outline, "notExist").isEmpty());
        test("符号: 空输入安全返回", () ->
                CodeOutline.find(outline, "").isEmpty()
                        && CodeOutline.find(null, "run").isEmpty());
    }

    // ==================== Python ====================

    static void pythonTests() {
        List<String> py = List.of(
                "def foo(a):",           // 1
                "    return a",          // 2
                "",                      // 3
                "class Bar:",            // 4
                "    def baz(self):",    // 5
                "        pass",          // 6
                ""                       // 7
        );
        CodeOutline.Outline outline = CodeOutline.build(py, "m.py");

        test("Python: 识别 def 与 class", () ->
                outline.entries().stream().anyMatch(e -> "foo".equals(e.name()))
                        && outline.entries().stream().anyMatch(e -> "Bar".equals(e.name()))
                        && outline.entries().stream().anyMatch(e -> "baz".equals(e.name())));

        test("Python: 函数范围按缩进确定（foo 第 1-2 行）", () ->
                outline.entries().stream().anyMatch(e ->
                        "foo".equals(e.name()) && e.startLine() == 1 && e.endLine() == 2));
    }

    // ==================== 真实总行数 ====================

    static void lineCountTests() {
        test("总行数: 统计结果准确", () -> {
            Path tmp = Files.createTempFile("codecraft-lines-", ".txt");
            try {
                Files.write(tmp, List.of("a", "b", "c", "d", "e"));
                FileReadEngine.clearLineCountCache();
                return FileReadEngine.countTotalLines(tmp, StandardCharsets.UTF_8) == 5L;
            } finally {
                Files.deleteIfExists(tmp);
            }
        });

        test("总行数: 第二次走缓存且结果一致", () -> {
            Path tmp = Files.createTempFile("codecraft-lines2-", ".txt");
            try {
                Files.write(tmp, List.of("1", "2", "3"));
                FileReadEngine.clearLineCountCache();
                long first = FileReadEngine.countTotalLines(tmp, StandardCharsets.UTF_8);
                long second = FileReadEngine.countTotalLines(tmp, StandardCharsets.UTF_8);
                return first == 3L && second == 3L;
            } finally {
                Files.deleteIfExists(tmp);
            }
        });

        test("总行数: 文件不存在时返回 -1", () -> {
            FileReadEngine.clearLineCountCache();
            return FileReadEngine.countTotalLines(
                    Path.of("definitely-not-exists-12345.txt"), StandardCharsets.UTF_8) == -1L;
        });
    }

    // ==================== 输出格式 ====================

    static void formatterTests() {
        Path fakePath = Path.of("Foo.java");

        test("格式: 输出真实总行数、剩余量与续读参数", () -> {
            FileReadResult result = new FileReadResult(fakePath, StandardCharsets.UTF_8,
                    List.of("line1", "line2"),
                    1, 2, 320, 858,
                    true, false, true);
            String out = FileOutputFormatter.format(result);
            return out.contains("总行数: 858")
                    && out.contains("本次显示: 第 1 - 2 行")
                    && out.contains("剩余: 第 3 - 858 行")
                    && out.contains("856 行未读")
                    && out.contains("start_line=3");
        });

        test("格式: 已读到末尾时不显示剩余量", () -> {
            FileReadResult result = new FileReadResult(fakePath, StandardCharsets.UTF_8,
                    List.of("line1"), 1, 1, 1, 1, false, false, false);
            String out = FileOutputFormatter.format(result);
            return out.contains("总行数: 1") && !out.contains("剩余:");
        });

        test("格式: 总行数统计失败时降级为「至少 N 行」", () -> {
            FileReadResult result = new FileReadResult(fakePath, StandardCharsets.UTF_8,
                    List.of("line1"), 1, 1, 320, -1,
                    true, false, true);
            String out = FileOutputFormatter.format(result);
            return out.contains("行数: 至少 320 行");
        });

        test("格式: 骨架响应包含结构与读取指引", () -> {
            CodeOutline.Outline outline = CodeOutline.build(List.of(
                    "public class Demo {",
                    "    public void run() {",
                    "    }",
                    "}"), "Demo.java");
            String out = FileOutputFormatter.formatOutline(fakePath, 45000, outline, 4);
            return out.contains("结构骨架")
                    && out.contains("Demo")
                    && out.contains("run")
                    && out.contains("symbol=")
                    && out.contains("start_line=");
        });

        test("格式: 骨架为空时给出替代方案", () -> {
            CodeOutline.Outline empty = CodeOutline.build(List.of("hello"), "a.txt");
            String out = FileOutputFormatter.formatOutline(fakePath, 45000, empty, 1);
            return out.contains("未识别出结构");
        });
    }

    // ==================== 断言辅助 ====================

    interface Assertion {
        boolean check() throws Exception;
    }

    static void test(String name, Assertion assertion) {
        try {
            if (assertion.check()) {
                passed++;
                System.out.println("  [PASS] " + name);
            } else {
                failed++;
                System.out.println("  [FAIL] " + name);
            }
        } catch (Exception e) {
            failed++;
            System.out.println("  [ERROR] " + name + " → " + e.getClass().getSimpleName() + ": " + e.getMessage());
        }
    }
}
