package com.example.agentdeepseek.tool.impl.webfetch;

import org.jsoup.nodes.Element;
import org.jsoup.nodes.Node;
import org.jsoup.nodes.TextNode;

import java.util.Locale;

/**
 * HTML → Markdown 渲染器。
 *
 * <p>为什么输出 Markdown 而不是纯文本：标题层级、列表、表格、代码块、链接这些结构信息
 * 对模型理解内容价值很大。扁平化后会丢掉「哪部分是标题」「这段是代码」这类线索，
 * 长文档尤其明显。主流抓取工具（Jina Reader / Firecrawl / Crawl4AI）默认都返回 Markdown。</p>
 *
 * <p>实现策略：块级元素按结构输出（标题/段落/列表/代码块/引用），内联元素递归拼接
 * （加粗/斜体/链接/行内代码）。未知标签按其内容类型自动降级为「递归子节点」或「内联文本」。</p>
 */
public final class MarkdownRenderer {

    private MarkdownRenderer() {
    }

    /**
     * 渲染整个内容块。
     *
     * @param root  正文根节点（可为 null）
     * @param title 页面标题；非空时作为一级标题输出
     */
    public static String render(Element root, String title) {
        StringBuilder builder = new StringBuilder();
        if (title != null && !title.isBlank()) {
            builder.append("# ").append(oneLine(title)).append("\n\n");
        }
        if (root != null) {
            renderChildren(root, builder);
        }
        return tidy(builder.toString());
    }

    private static void renderChildren(Element parent, StringBuilder builder) {
        for (Node child : parent.childNodes()) {
            if (child instanceof TextNode textNode) {
                String text = normalize(textNode.text());
                if (!text.isBlank()) {
                    builder.append(text);
                }
            } else if (child instanceof Element element) {
                renderElement(element, builder);
            }
        }
    }

    private static void renderElement(Element element, StringBuilder builder) {
        String tag = element.tagName().toLowerCase(Locale.ROOT);

        switch (tag) {
            case "h1", "h2", "h3", "h4", "h5", "h6" -> {
                int level = Integer.parseInt(tag.substring(1));
                String text = inline(element).trim();
                if (!text.isBlank()) {
                    builder.append("#".repeat(level)).append(' ').append(text).append("\n\n");
                }
            }
            case "p" -> {
                String text = inline(element).trim();
                if (!text.isBlank()) {
                    builder.append(text).append("\n\n");
                }
            }
            case "pre" -> {
                String code = element.wholeText().strip();
                if (!code.isBlank()) {
                    builder.append("```\n").append(code).append("\n```\n\n");
                }
            }
            case "blockquote" -> {
                String text = inline(element).trim();
                if (!text.isBlank()) {
                    for (String line : text.split("\n")) {
                        builder.append("> ").append(line).append('\n');
                    }
                    builder.append('\n');
                }
            }
            case "ul", "ol" -> renderList(element, builder, false);
            case "table" -> renderTable(element, builder);
            case "hr" -> builder.append("---\n\n");
            case "br" -> builder.append('\n');
            case "div", "section", "article", "main", "body", "figure", "figcaption", "dl" ->
                    renderChildren(element, builder);
            default -> {
                // 未知标签：含块级子元素则递归，否则按内联处理
                if (hasBlockChild(element)) {
                    renderChildren(element, builder);
                } else {
                    String text = inline(element);
                    if (!text.isBlank()) {
                        builder.append(text).append("\n\n");
                    }
                }
            }
        }
    }

    private static void renderList(Element list, StringBuilder builder, boolean ordered) {
        boolean isOrdered = ordered || "ol".equalsIgnoreCase(list.tagName());
        int index = 1;
        for (Element item : list.children()) {
            if (!"li".equalsIgnoreCase(item.tagName())) {
                continue;
            }
            String marker = isOrdered ? (index++ + ". ") : "- ";
            String text = inline(item).trim();
            if (!text.isBlank()) {
                builder.append(marker).append(text).append('\n');
            }
        }
        builder.append('\n');
    }

    /**
     * 表格渲染为 Markdown 表格。
     *
     * <p>只在列数一致且行数不多时才渲染成表格语法——表格语法对列数敏感，
     * 行列不齐会渲染成乱码，这种场景退化为「每行一段文本」更稳。</p>
     */
    private static void renderTable(Element table, StringBuilder builder) {
        Element firstRow = table.selectFirst("tr");
        if (firstRow == null) {
            return;
        }
        int columns = firstRow.children().size();
        int rows = table.select("tr").size();
        if (columns < 2 || columns > 6 || rows > 30) {
            // 复杂表格退化为逐行文本
            for (Element row : table.select("tr")) {
                String line = inline(row).trim();
                if (!line.isBlank()) {
                    builder.append(line).append("\n\n");
                }
            }
            return;
        }

        boolean headerDone = false;
        for (Element row : table.select("tr")) {
            StringBuilder line = new StringBuilder("|");
            for (Element cell : row.children()) {
                line.append(' ').append(inline(cell).trim().replace("|", "\\|")).append(" |");
            }
            builder.append(line).append('\n');
            if (!headerDone) {
                builder.append("|");
                for (int i = 0; i < columns; i++) {
                    builder.append(" --- |");
                }
                builder.append('\n');
                headerDone = true;
            }
        }
        builder.append('\n');
    }

    /** 内联渲染：递归拼接文本，处理加粗/斜体/链接/行内代码 */
    private static String inline(Element element) {
        StringBuilder builder = new StringBuilder();
        appendInline(element, builder);
        return builder.toString();
    }

    private static void appendInline(Node node, StringBuilder builder) {
        for (Node child : node.childNodes()) {
            if (child instanceof TextNode textNode) {
                String text = normalize(textNode.text());
                builder.append(text);
            } else if (child instanceof Element element) {
                String tag = element.tagName().toLowerCase(Locale.ROOT);
                switch (tag) {
                    case "a" -> {
                        String text = inline(element).trim();
                        String href = element.absUrl("href");
                        if (href == null || href.isBlank()) {
                            href = element.attr("href");
                        }
                        if (text.isBlank()) {
                            break;
                        }
                        if (href == null || href.isBlank()) {
                            builder.append(text);
                        } else {
                            builder.append('[').append(text).append("](").append(href).append(')');
                        }
                    }
                    case "img" -> {
                        String alt = element.attr("alt");
                        String src = element.absUrl("src");
                        if (src != null && !src.isBlank()) {
                            builder.append("![").append(alt == null ? "" : alt).append("](").append(src).append(')');
                        }
                    }
                    case "strong", "b" -> builder.append("**").append(inline(element).trim()).append("**");
                    case "em", "i" -> builder.append('*').append(inline(element).trim()).append('*');
                    case "code" -> builder.append('`').append(element.wholeText().strip()).append('`');
                    case "br" -> builder.append('\n');
                    case "script", "style", "noscript" -> {
                        // 内联场景下噪声标签直接跳过
                    }
                    default -> appendInline(element, builder);
                }
            }
        }
    }

    private static boolean hasBlockChild(Element element) {
        for (Element child : element.children()) {
            String tag = child.tagName().toLowerCase(Locale.ROOT);
            if (tag.equals("div") || tag.equals("p") || tag.equals("section") || tag.equals("article")
                    || tag.equals("ul") || tag.equals("ol") || tag.equals("table") || tag.equals("pre")
                    || tag.startsWith("h")) {
                return true;
            }
        }
        return false;
    }

    /** 压缩连续空白，保留单个空格 */
    private static String normalize(String text) {
        if (text == null) {
            return "";
        }
        return text.replaceAll("[\\t\\x0B\\f\\r]+", " ").replaceAll(" +", " ");
    }

    private static String oneLine(String text) {
        return normalize(text).replace('\n', ' ').trim();
    }

    /** 收尾整理：去除行尾空格、压缩连续空行 */
    private static String tidy(String markdown) {
        String result = markdown.replaceAll("(?m)[ \\t]+$", "");
        result = result.replaceAll("\\n{3,}", "\n\n");
        return result.strip();
    }
}
