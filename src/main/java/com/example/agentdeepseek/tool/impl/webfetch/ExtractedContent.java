package com.example.agentdeepseek.tool.impl.webfetch;

/**
 * 内容提取结果：同时保留「结构化 Markdown」与「纯文本」两个视图。
 *
 * <p>为什么要两份：</p>
 * <ul>
 *   <li>Markdown 给模型读——标题层级、列表、表格、代码块得以保留，理解质量显著优于扁平文本；</li>
 *   <li>纯文本用于质量判定与兜底——字符数、链接密度等指标在扁平文本上计算更稳定，
 *       且当 Markdown 渲染异常时可以退化返回纯文本。</li>
 * </ul>
 *
 * <p>{@code fallbackToFullText} 标记本次是否「没找到明确正文块、退回全文」，
 * 这是提取可信度的重要信号：为 true 时说明页面结构不像文章页（可能是列表页/导航页）。</p>
 */
public record ExtractedContent(
        /** 页面标题 */
        String title,
        /** 结构化正文（Markdown） */
        String markdown,
        /** 纯文本正文 */
        String plainText,
        /** 可视字符数（纯文本去空白后） */
        int charCount,
        /** 链接密度：链接文字长度 / 总文字长度（0~1） */
        double linkDensity,
        /** 正文占比：选中块字符数 / 清洗前全文字符数（0~1） */
        double textRatio,
        /** 是否退化为全文（未识别出明确正文块） */
        boolean fallbackToFullText,
        /** 提取方式说明，如「正文识别」「内嵌数据」「全文兜底」 */
        String method
) {

    public static ExtractedContent empty() {
        return new ExtractedContent(null, "", "", 0, 1.0d, 0d, true, "无内容");
    }

    public boolean isEmpty() {
        return charCount == 0 || plainText == null || plainText.isBlank();
    }
}
