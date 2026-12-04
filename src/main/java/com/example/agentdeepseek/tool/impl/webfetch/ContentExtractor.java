package com.example.agentdeepseek.tool.impl.webfetch;

import org.jsoup.nodes.Document;
import org.jsoup.nodes.Element;
import org.jsoup.select.Elements;
import org.jsoup.Jsoup;

import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * 正文提取器：基于「文本密度 + 链接密度」的启发式主内容识别。
 *
 * <p><b>为什么不再用「删标签取全文」</b>：删掉固定几个标签后，正文区的推荐位、评论区、
 * 相关阅读、广告文案仍会全部混进结果——那是「去标签」，不是「正文识别」。
 * 主内容识别的关键在于判断哪一块 DOM 才是文章主体。</p>
 *
 * <p><b>算法来源</b>：核心思想对齐 Mozilla Readability 的段落评分模型
 * （段落级元素按文本长度与标点数量计基础分，分数累加到父/祖父容器，再按链接密度与
 * class/id 语义调整），并针对中文做了两点适配：</p>
 * <ol>
 *   <li>标点计数把中文全角标点（，。！？；：）计入——中文没有空格分隔，英文逗号规则会严重低估；</li>
 *   <li>段落最短长度阈值下调——中文段落字符密度更高，同样的信息量字符数更少。</li>
 * </ol>
 *
 * <p><b>失败处理</b>：找不到明确正文容器时退化为全文，并在结果里标记
 * {@code fallbackToFullText=true}——这不是「成功」，而是交给质量闸门判断可信度。</p>
 */
public class ContentExtractor {

    /** 硬移除的噪声标签（这些标签内几乎不可能是正文） */
    private static final String NOISE_TAGS =
            "script, style, noscript, iframe, svg, canvas, template, form, button, input, select, textarea, nav, object, embed";

    /** 容器候选标签 */
    private static final String CONTAINER_TAGS = "div, article, section, main, body, td, figure";

    /** class/id 语义正向词（命中则加分） */
    private static final Pattern POSITIVE = Pattern.compile(
            "article|content|post|entry|main|body|text|detail|markdown|prose|story");

    /** class/id 语义负向词（命中则减分） */
    private static final Pattern NEGATIVE = Pattern.compile(
            "comment|share|related|recommend|sidebar|footer|header|nav|menu|copyright|"
                    + "breadcrumb|pagination|pager|social|popup|modal|subscribe|newsletter|"
                    + "cookie|advert|ads?\\b|banner|promo|tag-?list|meta-?info|toolbar");

    /** 段落候选选择器 */
    private static final String PARAGRAPH_SELECTOR =
            "p, pre, td, blockquote, li, dd, h1, h2, h3, h4, h5, h6, figcaption";

    /** 识别为正文的最低分数；低于此值认为「页面不像文章页」 */
    private static final double MIN_CONTAINER_SCORE = 8.0d;

    /** 段落参与评分的最短字符数（中文密度高，取 20） */
    private static final int MIN_PARAGRAPH_CHARS = 20;

    /**
     * 从 HTML 提取正文。
     *
     * @param html 原始 HTML
     * @param baseUrl 用于解析相对链接（可为 null）
     */
    public ExtractedContent extract(String html, String baseUrl) {
        if (html == null || html.isBlank()) {
            return ExtractedContent.empty();
        }

        Document doc;
        try {
            doc = Jsoup.parse(html, baseUrl == null ? "" : baseUrl);
        } catch (Exception e) {
            return ExtractedContent.empty();
        }

        String title = extractTitle(doc);

        // 清洗前的全文长度 —— 正文占比的基数
        int baselineChars = doc.body() == null ? 0 : countChars(doc.body().text());

        removeNoiseNodes(doc);

        Element best = pickBestContainer(doc);
        boolean fallback = best == null;
        Element contentRoot = fallback ? doc.body() : best;
        if (contentRoot == null) {
            return ExtractedContent.empty();
        }

        String plainText = contentRoot.text();
        int charCount = countChars(plainText);
        double linkDensity = linkDensity(contentRoot);
        double textRatio = baselineChars == 0 ? 0d : (double) charCount / baselineChars;

        String markdown = MarkdownRenderer.render(contentRoot, title);

        return new ExtractedContent(
                title,
                markdown,
                plainText,
                charCount,
                linkDensity,
                textRatio,
                fallback,
                fallback ? "全文兜底（未识别出明确正文容器）" : "正文识别");
    }

    /** 从 <title> 或 og:title 取页面标题 */
    private String extractTitle(Document doc) {
        String title = doc.title();
        if (title != null && !title.isBlank()) {
            return title.trim();
        }
        Element ogTitle = doc.selectFirst("meta[property=og:title]");
        if (ogTitle != null) {
            String content = ogTitle.attr("content");
            if (!content.isBlank()) {
                return content.trim();
            }
        }
        Element h1 = doc.selectFirst("h1");
        return h1 == null ? null : h1.text().trim();
    }

    /** 移除噪声标签，并清掉注释节点 */
    private void removeNoiseNodes(Document doc) {
        doc.select(NOISE_TAGS).remove();
        doc.select("[aria-hidden=true]").remove();
        doc.select("[style*=display:none]").remove();
        doc.select("[style*=display: none]").remove();
        doc.select(".hidden, .d-none, .sr-only").remove();
    }

    /**
     * 选出得分最高的正文容器。
     *
     * <p>实现要点：只对段落级元素计分，分数累加到父节点与祖父节点——
     * 这样「包裹整篇文章的 div」会累积大量分数，而「只有一两个段落的侧栏」分数很低。</p>
     */
    Element pickBestContainer(Document doc) {
        Map<Element, Double> scores = new IdentityHashMap<>();
        Elements paragraphs = doc.select(PARAGRAPH_SELECTOR);

        for (Element paragraph : paragraphs) {
            String text = paragraph.text();
            int len = text.length();
            if (len < MIN_PARAGRAPH_CHARS) {
                continue;
            }
            double base = 1.0d + countPunctuation(text) + Math.min(len / 100.0d, 3.0d);

            Element parent = paragraph.parent();
            if (parent == null) {
                continue;
            }
            scores.merge(parent, base, Double::sum);

            Element grandParent = parent.parent();
            if (grandParent != null) {
                scores.merge(grandParent, base * 0.5d, Double::sum);
            }
        }

        Element best = null;
        double bestScore = 0d;
        for (Map.Entry<Element, Double> entry : scores.entrySet()) {
            Element element = entry.getKey();
            if (!isContainer(element)) {
                continue;
            }
            double score = entry.getValue();

            // 链接密度惩罚：导航/列表页的链接文字占比极高
            score *= (1.0d - linkDensity(element));

            String signature = (element.className() + " " + element.id()).toLowerCase(Locale.ROOT);
            if (POSITIVE.matcher(signature).find()) {
                score += 25d;
            }
            if (NEGATIVE.matcher(signature).find()) {
                score -= 25d;
            }

            if (score > bestScore) {
                bestScore = score;
                best = element;
            }
        }

        return bestScore >= MIN_CONTAINER_SCORE ? best : null;
    }

    private boolean isContainer(Element element) {
        String tag = element.tagName().toLowerCase(Locale.ROOT);
        for (String candidate : CONTAINER_TAGS.split(",\\s*")) {
            if (candidate.equals(tag)) {
                return true;
            }
        }
        return false;
    }

    /** 链接密度：锚文本字符数 / 全部字符数（0~1，无文本时按 1 处理） */
    static double linkDensity(Element element) {
        if (element == null) {
            return 1.0d;
        }
        int total = countChars(element.text());
        if (total == 0) {
            return 1.0d;
        }
        int linkChars = 0;
        for (Element link : element.select("a")) {
            linkChars += countChars(link.text());
        }
        return Math.min(1.0d, (double) linkChars / total);
    }

    /** 统计中英文标点数量，作为「像不像正文」的信号 */
    static int countPunctuation(String text) {
        if (text == null || text.isEmpty()) {
            return 0;
        }
        int count = 0;
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c == ',' || c == '.' || c == '!' || c == '?' || c == ';' || c == ':'
                    || c == '\uFF0C' || c == '\u3002' || c == '\uFF01' || c == '\uFF1F'
                    || c == '\uFF1B' || c == '\uFF1A' || c == '\u3001') {
                count++;
            }
        }
        return count;
    }

    /** 统计可视字符数（去掉所有空白） */
    static int countChars(String text) {
        if (text == null) {
            return 0;
        }
        int count = 0;
        for (int i = 0; i < text.length(); i++) {
            if (!Character.isWhitespace(text.charAt(i))) {
                count++;
            }
        }
        return count;
    }
}
