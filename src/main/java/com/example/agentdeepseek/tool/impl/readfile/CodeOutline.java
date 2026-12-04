package com.example.agentdeepseek.tool.impl.readfile;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 源码骨架解析：从源码行中提取「类 / 方法 / 函数」的结构，并按符号名定位定义范围。
 *
 * <p><b>为什么需要它</b>：读文件时模型最常遇到的两个浪费——</p>
 * <ol>
 *   <li>想读某个方法，只能先读全文、找到位置、再回头读一次（多次往返）；</li>
 *   <li>大文件一次读不完，只能一段段翻，翻到哪算哪。</li>
 * </ol>
 * <p>有了骨架，模型可以先看到「这个文件有哪些方法、各在第几行」，再用符号名精确取用，
 * 一次调用就能拿到完整方法体。</p>
 *
 * <p><b>支持范围</b>：</p>
 * <ul>
 *   <li><b>花括号语言</b>（Java / Kotlin / JS / TS / Go / Rust / C 系 / C# / PHP / Swift）：
 *       按 <code>{ }</code> 配对确定块范围；</li>
 *   <li><b>缩进语言</b>（Python）：按缩进层级确定范围。</li>
 * </ul>
 *
 * <p><b>已知局限</b>：这是基于文本的启发式解析，不是真正的语法分析。
 * 字符串里的花括号会被剔除、行注释会被忽略，但跨行块注释只做了简单跳过。
 * 对极端写法（如匿名类、Lambda 链、宏）可能少识别或多识别——因此骨架只用于"导航提示"，
 * 真正的读取仍以行号为准，不会因为解析偏差而读错内容。</p>
 */
public final class CodeOutline {

    private CodeOutline() {
    }

    /** 花括号语言扩展名 */
    private static final Set<String> BRACE_LANGUAGES = Set.of(
            ".java", ".kt", ".kts", ".groovy", ".scala",
            ".js", ".jsx", ".ts", ".tsx", ".mjs", ".cjs", ".vue",
            ".go", ".rs", ".c", ".cpp", ".cc", ".h", ".hpp",
            ".cs", ".php", ".swift", ".m", ".mm");

    /** 缩进语言扩展名 */
    private static final Set<String> INDENT_LANGUAGES = Set.of(".py");

    /** 会被误识别成方法名的控制结构关键字 */
    private static final Set<String> CONTROL_KEYWORDS = Set.of(
            "if", "for", "while", "switch", "catch", "else", "do", "try", "finally", "return", "new");

    /** 末尾标识符（方法名候选） */
    private static final Pattern TRAILING_IDENTIFIER =
            Pattern.compile("([A-Za-z_$][\\w$]*)\\s*$");

    /** 类型声明（class / interface / enum / record） */
    private static final Pattern TYPE_DECL =
            Pattern.compile("\\b(?:class|interface|enum|record)\\s+([A-Za-z_$][\\w$]*)");

    /** Python 定义：def / class */
    private static final Pattern PY_DEF =
            Pattern.compile("^(def|class)\\s+([A-Za-z_]\\w*)");

    /**
     * 骨架条目。
     *
     * @param kind      类型：class / interface / enum / record / method / def
     * @param name      符号名
     * @param startLine 起始行（1-based，含）
     * @param endLine   结束行（1-based，含）
     * @param signature 单行签名文本（含参数列表；骨架里用它让模型直接判断「是不是我要的方法」，
     *                  避免「看完骨架还不知道方法做什么 → 又去读正文」的多余往返）
     */
    public record Entry(String kind, String name, int startLine, int endLine, String signature) {

        /** 兼容无签名的调用方 */
        public Entry(String kind, String name, int startLine, int endLine) {
            this(kind, name, startLine, endLine, null);
        }

        public int lineCount() {
            return Math.max(0, endLine - startLine + 1);
        }
    }

    /**
     * 文件骨架。
     *
     * @param totalLines 文件总行数
     * @param language   语言标识（brace / python / unknown）
     * @param entries    结构条目（按起始行升序）
     */
    public record Outline(int totalLines, String language, List<Entry> entries) {

        public boolean isEmpty() {
            return entries == null || entries.isEmpty();
        }
    }

    /** 是否支持解析该文件类型 */
    public static boolean supports(String fileName) {
        String ext = extensionOf(fileName);
        return BRACE_LANGUAGES.contains(ext) || INDENT_LANGUAGES.contains(ext);
    }

    /**
     * 构建骨架。
     *
     * @param lines    文件全部行
     * @param fileName 文件名（用于判断语言）
     */
    public static Outline build(List<String> lines, String fileName) {
        if (lines == null || lines.isEmpty()) {
            return new Outline(0, "unknown", List.of());
        }
        String ext = extensionOf(fileName);
        if (INDENT_LANGUAGES.contains(ext)) {
            return new Outline(lines.size(), "python", buildIndent(lines));
        }
        if (BRACE_LANGUAGES.contains(ext)) {
            return new Outline(lines.size(), "brace", buildBrace(lines));
        }
        return new Outline(lines.size(), "unknown", List.of());
    }

    /**
     * 按符号名查找定义。
     *
     * <p>支持 {@code method}、{@code Class}、{@code Class.method} 三种写法。
     * 先精确匹配，再忽略大小写匹配。</p>
     *
     * @return 匹配的条目（重载方法会返回多条）；无匹配返回空列表
     */
    public static List<Entry> find(Outline outline, String symbol) {
        if (outline == null || outline.isEmpty() || symbol == null || symbol.isBlank()) {
            return List.of();
        }
        String target = symbol.trim();
        int dot = target.lastIndexOf('.');
        String simpleName = dot >= 0 ? target.substring(dot + 1) : target;

        List<Entry> exact = new ArrayList<>();
        List<Entry> ignoreCase = new ArrayList<>();
        for (Entry entry : outline.entries()) {
            if (entry.name().equals(simpleName)) {
                exact.add(entry);
            } else if (entry.name().equalsIgnoreCase(simpleName)) {
                ignoreCase.add(entry);
            }
        }
        if (!exact.isEmpty()) {
            return exact;
        }
        return ignoreCase;
    }

    // ==================== 花括号语言 ====================

    private static List<Entry> buildBrace(List<String> lines) {
        List<Entry> entries = new ArrayList<>();
        int i = 0;
        while (i < lines.size()) {
            String sanitized = sanitize(lines.get(i));
            int braceIndex = sanitized.indexOf('{');
            if (braceIndex < 0) {
                i++;
                continue;
            }
            // 找到块起始行后，向前回溯拼出完整签名（处理跨行签名）
            Signature signature = collectSignature(lines, i);
            String name = extractName(signature.text());
            if (name != null && !isControlKeyword(name)) {
                String kind = extractKind(signature.text());
                int end = findBlockEnd(lines, i);
                // 起始行取签名首行，而不是花括号所在行——跨行签名时两者不同
                entries.add(new Entry(kind, name, signature.startLine() + 1, end + 1,
                        compactSignature(signature.text(), name)));
            }
            i++;
        }
        return entries;
    }

    /** 拼接出的签名文本 + 其首行下标（0-based） */
    private record Signature(String text, int startLine) {
    }

    /**
     * 从块起始行向前回溯拼签名。
     *
     * <p>向上最多回溯 10 行，遇到空行或上一条语句边界（以 {@code ;} / {@code }} 结尾）停止。
     * 同时记录签名首行位置，供结果标注起始行号。</p>
     */
    private static Signature collectSignature(List<String> lines, int braceLine) {
        List<String> parts = new ArrayList<>();
        int start = braceLine;
        for (int k = braceLine; k >= 0 && parts.size() < 10; k--) {
            String line = sanitize(lines.get(k)).trim();
            if (line.isEmpty()) {
                break;
            }
            // 上一条语句 / 上层的块边界：不纳入签名。
            // 若先 add 再判断，会把上一行的「class X {」拼进来，导致方法起始行号整体偏移。
            if (k < braceLine && (line.endsWith(";") || line.endsWith("}") || line.endsWith("{"))) {
                break;
            }
            parts.add(0, line);
            start = k;
        }
        return new Signature(String.join(" ", parts), start);
    }

    /** 从签名中提取符号名：优先方法名，其次类型名 */
    private static String extractName(String signature) {
        int paren = signature.indexOf('(');
        if (paren >= 0) {
            String before = signature.substring(0, paren).trim();
            // 排除 new Foo(...) { —— 匿名类
            if (before.toLowerCase(Locale.ROOT).matches(".*\\bnew\\s+[\\w.$]+$")) {
                return null;
            }
            Matcher matcher = TRAILING_IDENTIFIER.matcher(before);
            if (!matcher.find()) {
                return null;
            }
            int nameStart = matcher.start(1);
            // 名字前紧邻 '.' → 是方法调用而非声明，如 list.forEach(x -> { ... })
            // （注意只判断紧邻的 '.'：`Map.Entry<K,V> foo()` 这类带点号的返回类型不应被误伤）
            if (nameStart > 0 && before.charAt(nameStart - 1) == '.') {
                return null;
            }
            return matcher.group(1);
        }
        // 无括号：可能是 class / interface / enum / record
        Matcher typeMatcher = TYPE_DECL.matcher(signature);
        return typeMatcher.find() ? typeMatcher.group(1) : null;
    }

    private static String extractKind(String signature) {
        String lower = signature.toLowerCase(Locale.ROOT);
        if (lower.matches(".*\\binterface\\b.*")) {
            return "interface";
        }
        if (lower.matches(".*\\benum\\b.*")) {
            return "enum";
        }
        if (lower.matches(".*\\brecord\\b.*")) {
            return "record";
        }
        if (lower.matches(".*\\bclass\\b.*")) {
            return "class";
        }
        return "method";
    }

    private static boolean isControlKeyword(String name) {
        return CONTROL_KEYWORDS.contains(name.toLowerCase(Locale.ROOT));
    }

    /** 从块起始行开始做花括号配对，返回块结束行下标（0-based） */
    private static int findBlockEnd(List<String> lines, int startLine) {
        int depth = 0;
        boolean started = false;
        for (int i = startLine; i < lines.size(); i++) {
            String sanitized = sanitize(lines.get(i));
            for (int c = 0; c < sanitized.length(); c++) {
                char ch = sanitized.charAt(c);
                if (ch == '{') {
                    depth++;
                    started = true;
                } else if (ch == '}') {
                    depth--;
                    if (started && depth == 0) {
                        return i;
                    }
                }
            }
        }
        return lines.size() - 1;
    }

    // ==================== 缩进语言（Python） ====================

    private static List<Entry> buildIndent(List<String> lines) {
        List<Entry> entries = new ArrayList<>();
        for (int i = 0; i < lines.size(); i++) {
            String raw = lines.get(i);
            String trimmed = raw.trim();
            if (trimmed.isEmpty() || trimmed.startsWith("#")) {
                continue;
            }
            Matcher matcher = PY_DEF.matcher(trimmed);
            if (!matcher.find()) {
                continue;
            }
            int indent = countIndent(raw);
            int end = findIndentBlockEnd(lines, i, indent);
            entries.add(new Entry(matcher.group(1), matcher.group(2), i + 1, end + 1,
                    compactSignature(trimmed, matcher.group(2))));
        }
        return entries;
    }

    /** 缩进块结束：下一个缩进不大于当前行且非空的行之前（跳过尾部空行） */
    private static int findIndentBlockEnd(List<String> lines, int startLine, int startIndent) {
        int lastNonEmpty = startLine;
        for (int i = startLine + 1; i < lines.size(); i++) {
            String line = lines.get(i);
            if (line.trim().isEmpty()) {
                continue;   // 空行不构成块边界，也不应算进块范围
            }
            if (countIndent(line) <= startIndent) {
                return lastNonEmpty;
            }
            lastNonEmpty = i;
        }
        return lastNonEmpty;
    }

    private static int countIndent(String line) {
        int count = 0;
        for (int i = 0; i < line.length(); i++) {
            char ch = line.charAt(i);
            if (ch == ' ') {
                count++;
            } else if (ch == '\t') {
                count += 4;
            } else {
                break;
            }
        }
        return count;
    }

    // ==================== 通用工具 ====================

    /**
     * 把多行签名压成单行并截断到可读长度。
     *
     * <p>骨架里的签名只承担一个职责：让模型判断「这个方法是不是我要找的」。
     * 因此保留参数列表（最能区重载），过长的泛型/注解直接截断。</p>
     */
    private static String compactSignature(String text, String fallbackName) {
        if (text == null || text.isBlank()) {
            return fallbackName;
        }
        String s = text.replaceAll("\\s+", " ").trim();
        if (s.length() > 110) {
            s = s.substring(0, 107) + "...";
        }
        return s;
    }

    /**
     * 清洗一行：去掉字符串字面量、行注释与块注释行。
     *
     * <p>目的是避免把字符串里的花括号、注释里的假方法名当成真实结构。</p>
     */
    static String sanitize(String line) {
        if (line == null || line.isEmpty()) {
            return "";
        }
        String trimmed = line.trim();
        if (trimmed.startsWith("/*") || trimmed.startsWith("*")) {
            return "";
        }
        String result = line;
        // 只在确实含引号时才做正则替换：骨架解析会对整个文件逐行调用本方法，
        // 无差别 replaceAll 在几千行以上的文件里开销明显
        if (result.indexOf('"') >= 0) {
            result = result.replaceAll("\"([^\"\\\\]|\\\\.)*\"", "\"\"");
        }
        if (result.indexOf('\'') >= 0) {
            result = result.replaceAll("'([^'\\\\]|\\\\.)*'", "''");
        }
        int comment = result.indexOf("//");
        if (comment >= 0) {
            result = result.substring(0, comment);
        }
        return result;
    }

    private static String extensionOf(String fileName) {
        if (fileName == null) {
            return "";
        }
        int dot = fileName.lastIndexOf('.');
        return dot < 0 ? "" : fileName.substring(dot).toLowerCase(Locale.ROOT);
    }
}
