package com.example.agentdeepseek.tool.impl.webfetch;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
import org.jsoup.nodes.Element;

import java.util.HashSet;
import java.util.Locale;
import java.util.Set;

/**
 * 内嵌数据提取器：从 HTML 里直接挖出「本来要靠渲染才能拿到」的正文。
 *
 * <p><b>这是纯本地抓取最划算的一招</b>。现代前端框架普遍把数据在首屏就塞进 HTML：
 * Next.js 用 {@code __NEXT_DATA__}、结构化数据用 JSON-LD、部分站点在 {@code noscript}
 * 里放降级全文。这些内容不需要执行 JavaScript 就能拿到，纯字符串解析即可。</p>
 *
 * <p>典型价值：一个"看起来必须用浏览器渲染"的资讯站详情页，其完整正文往往就在
 * JSON-LD 的 articleBody 字段里——纯 HTTP + 解析就能拿到，比渲染快两个数量级。</p>
 *
 * <p>使用方式：作为主提取路径的补充——正文提取结果质量不足时再尝试本通道，
 * 避免对普通静态页做无谓的额外解析。</p>
 */
public class EmbeddedDataExtractor {

    /** 结果至少要有这么多字符才算「有效提取」，避免把一句描述当成正文 */
    private static final int MIN_VALID_CHARS = 200;

    /** 递归搜索 JSON 的最大深度，防止异常结构导致栈溢出 */
    private static final int MAX_DEPTH = 24;

    /** 视为「正文」的字段名白名单 */
    private static final Set<String> TEXT_FIELDS = new HashSet<>(Set.of(
            "articlebody", "content", "body", "html", "text", "markdown", "description", "summary"));

    private final ObjectMapper objectMapper;

    public EmbeddedDataExtractor(ObjectMapper objectMapper) {
        this.objectMapper = objectMapper;
    }

    /**
     * 依次尝试三种内嵌数据源，命中即返回。
     *
     * @return 提取结果；三种都没有有效内容时返回 null
     */
    public ExtractedContent extract(Document doc) {
        if (doc == null) {
            return null;
        }
        ExtractedContent fromLd = fromJsonLd(doc);
        if (isValid(fromLd)) {
            return fromLd;
        }
        ExtractedContent fromNext = fromNextData(doc);
        if (isValid(fromNext)) {
            return fromNext;
        }
        ExtractedContent fromNoscript = fromNoscript(doc);
        if (isValid(fromNoscript)) {
            return fromNoscript;
        }
        return null;
    }

    private boolean isValid(ExtractedContent content) {
        return content != null && content.charCount() >= MIN_VALID_CHARS;
    }

    /** JSON-LD（schema.org 结构化数据）：articleBody / description */
    private ExtractedContent fromJsonLd(Document doc) {
        for (Element script : doc.select("script[type=application/ld+json]")) {
            String json = script.data();
            if (json == null || json.isBlank()) {
                continue;
            }
            try {
                JsonNode root = objectMapper.readTree(json);
                JsonNode article = findArticleNode(root, 0);
                if (article == null) {
                    continue;
                }
                String body = textOf(article, "articleBody");
                if (body == null || body.isBlank()) {
                    body = textOf(article, "description");
                }
                if (body == null || body.isBlank()) {
                    continue;
                }
                String headline = textOf(article, "headline");
                String markdown = buildMarkdown(headline, body);
                return build(headline, markdown, body, "内嵌数据（JSON-LD）");
            } catch (Exception ignore) {
                // 单个 script 解析失败不影响后续尝试
            }
        }
        return null;
    }

    /** 在 JSON 树中查找 schema.org 文章类型节点（Article / NewsArticle / BlogPosting 等） */
    private JsonNode findArticleNode(JsonNode node, int depth) {
        if (node == null || depth > MAX_DEPTH) {
            return null;
        }
        if (node.isArray()) {
            for (JsonNode child : node) {
                JsonNode found = findArticleNode(child, depth + 1);
                if (found != null) {
                    return found;
                }
            }
            return null;
        }
        if (!node.isObject()) {
            return null;
        }
        JsonNode type = node.get("@type");
        if (type != null) {
            String typeText = type.isArray() && type.size() > 0 ? type.get(0).asText("") : type.asText("");
            String lower = typeText.toLowerCase(Locale.ROOT);
            if (lower.contains("article") || lower.contains("blogposting") || lower.contains("posting")) {
                return node;
            }
        }
        for (JsonNode child : node) {
            JsonNode found = findArticleNode(child, depth + 1);
            if (found != null) {
                return found;
            }
        }
        return null;
    }

    /** Next.js 的 __NEXT_DATA__：递归找最长正文文本字段 */
    private ExtractedContent fromNextData(Document doc) {
        Element script = doc.selectFirst("script#__NEXT_DATA__");
        if (script == null) {
            return null;
        }
        try {
            JsonNode root = objectMapper.readTree(script.data());
            String longest = findLongestText(root, 0);
            if (longest == null || longest.isBlank()) {
                return null;
            }
            String cleaned = stripHtml(longest);
            return build(null, cleaned, cleaned, "内嵌数据（Next.js）");
        } catch (Exception ignore) {
            return null;
        }
    }

    /** 递归查找白名单字段名中最长的文本值 */
    private String findLongestText(JsonNode node, int depth) {
        if (node == null || depth > MAX_DEPTH) {
            return null;
        }
        String best = null;
        if (node.isObject()) {
            var fields = node.fields();
            while (fields.hasNext()) {
                var entry = fields.next();
                String name = entry.getKey().toLowerCase(Locale.ROOT);
                JsonNode value = entry.getValue();
                if (value.isTextual() && TEXT_FIELDS.contains(name)) {
                    String text = value.asText("");
                    if (best == null || text.length() > best.length()) {
                        best = text;
                    }
                }
                String nested = findLongestText(value, depth + 1);
                if (nested != null && (best == null || nested.length() > best.length())) {
                    best = nested;
                }
            }
        } else if (node.isArray()) {
            for (JsonNode child : node) {
                String nested = findLongestText(child, depth + 1);
                if (nested != null && (best == null || nested.length() > best.length())) {
                    best = nested;
                }
            }
        }
        return best;
    }

    /** noscript 降级全文：部分站点在此放无 JS 版本的正文 */
    private ExtractedContent fromNoscript(Document doc) {
        Element best = null;
        int bestLength = 0;
        for (Element noscript : doc.select("noscript")) {
            String html = noscript.html();
            if (html == null || html.isBlank()) {
                continue;
            }
            Document inner;
            try {
                inner = Jsoup.parse(html);
            } catch (Exception ignore) {
                continue;
            }
            String text = inner.body() == null ? "" : inner.body().text();
            int length = text.replaceAll("\\s+", "").length();
            if (length > bestLength) {
                bestLength = length;
                best = inner.body();
            }
        }
        if (best == null || bestLength < MIN_VALID_CHARS) {
            return null;
        }
        String plain = best.text();
        return build(null, MarkdownRenderer.render(best, null), plain, "内嵌数据（noscript）");
    }

    // ==================== 辅助 ====================

    private String textOf(JsonNode node, String field) {
        JsonNode value = node.get(field);
        return value == null || !value.isTextual() ? null : value.asText("");
    }

    private String stripHtml(String text) {
        if (text.indexOf('<') < 0) {
            return text;
        }
        try {
            Document parsed = Jsoup.parse(text);
            return MarkdownRenderer.render(parsed.body(), null);
        } catch (Exception ignore) {
            return text;
        }
    }

    private String buildMarkdown(String title, String body) {
        StringBuilder builder = new StringBuilder();
        if (title != null && !title.isBlank()) {
            builder.append("# ").append(title.trim()).append("\n\n");
        }
        builder.append(body);
        return builder.toString().strip();
    }

    private ExtractedContent build(String title, String markdown, String plainText, String method) {
        int charCount = 0;
        if (plainText != null) {
            for (int i = 0; i < plainText.length(); i++) {
                if (!Character.isWhitespace(plainText.charAt(i))) {
                    charCount++;
                }
            }
        }
        return new ExtractedContent(
                title == null ? null : title.trim(),
                markdown == null ? "" : markdown.strip(),
                plainText == null ? "" : plainText.strip(),
                charCount,
                0.0d,       // 内嵌数据是纯内容，无导航链接，链接密度按 0 处理
                1.0d,       // 本身就是正文，占比视为 100%
                false,
                method);
    }
}
