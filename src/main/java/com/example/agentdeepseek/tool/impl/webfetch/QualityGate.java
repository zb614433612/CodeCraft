package com.example.agentdeepseek.tool.impl.webfetch;

import com.example.agentdeepseek.config.NetworkToolConfig;

import java.util.ArrayList;
import java.util.List;

/**
 * 内容质量闸门：判断「这次抓回来的东西，到底算不算成功」。
 *
 * <p><b>为什么需要这一层</b>：旧实现只判断「内容是否为空」，于是一个 SPA 空壳页面
 * （HTML 有几百 KB 脚本、可见文本只有一句「加载中」）也会被当作成功返回。
 * 模型拿到这种内容会基于错误信息继续推理——这比明确失败更伤。</p>
 *
 * <p>本闸门把「抓到但不可用」显式识别为失败，并给出下一步方向（换浏览器渲染 /
 * 换具体文章页 / 换 JSON 接口）。失败不是终点，而是通道升级的信号。</p>
 *
 * <p>判据设计原则：宁可偶尔误判（把可用的判成不可用），也不要放过垃圾内容——
 * 误判的代价是多走一次通道，放过的代价是模型基于垃圾做判断。</p>
 */
public final class QualityGate {

    private QualityGate() {
    }

    /**
     * 判定结果。
     *
     * @param pass     是否通过
     * @param failures 未通过的判据说明（用于日志与输出，便于诊断）
     * @param hint     给模型的下一步建议（通过时为 null）
     */
    public record Verdict(boolean pass, List<String> failures, String hint) {

        public static Verdict ok() {
            return new Verdict(true, List.of(), null);
        }

        public static Verdict fail(List<String> failures, String hint) {
            return new Verdict(false, failures, hint);
        }
    }

    /**
     * 执行质量判定。
     *
     * @param content 提取结果
     * @param config  网络工具配置（阈值来源）
     */
    public static Verdict evaluate(ExtractedContent content, NetworkToolConfig config) {
        if (content == null || content.isEmpty()) {
            return Verdict.fail(List.of("未提取到任何文本内容"),
                    "页面没有可读文本。可能是纯 JavaScript 渲染的单页应用、需要登录、或内容在图片里；"
                            + "建议改用 browser 工具打开该页面读取渲染后内容，或用 http_request 直接请求其 JSON 接口");
        }

        List<String> failures = new ArrayList<>();

        int minChars = config.getFetchMinContentChars();
        if (minChars > 0 && content.charCount() < minChars) {
            failures.add("可视字符数 " + content.charCount() + " 低于阈值 " + minChars);
        }

        double maxLinkDensity = config.getFetchMaxLinkDensity();
        if (maxLinkDensity > 0 && content.linkDensity() > maxLinkDensity) {
            failures.add(String.format("链接密度 %.2f 高于阈值 %.2f（疑似导航页/列表页）",
                    content.linkDensity(), maxLinkDensity));
        }

        double minTextRatio = config.getFetchMinTextRatio();
        if (minTextRatio > 0 && !content.fallbackToFullText() && content.textRatio() < minTextRatio) {
            failures.add(String.format("正文占比 %.2f 低于阈值 %.2f（正文可能被截断）",
                    content.textRatio(), minTextRatio));
        }

        if (failures.isEmpty()) {
            return Verdict.ok();
        }
        return Verdict.fail(failures, buildHint(content));
    }

    /** 按失败特征给出针对性建议 */
    private static String buildHint(ExtractedContent content) {
        double linkDensity = content.linkDensity();
        boolean fallback = content.fallbackToFullText();

        if (linkDensity > 0.5) {
            return "抓到的页面以链接为主，更像是导航页/列表页而不是文章页。"
                    + "建议直接给出具体文章的 URL，或改用 browser 工具点击进入目标页面后再读取";
        }
        if (fallback) {
            return "未能从页面结构中识别出明确正文（可能是单页应用或非文章型页面）。"
                    + "建议改用 browser 工具渲染读取，或用 http_request 请求其 JSON 接口";
        }
        if (content.charCount() < 600) {
            return "提取到的正文过少，可能是单页应用、登录墙、付费墙，或正文被截断。"
                    + "建议改用 browser 工具打开该页面，确认内容是否真的存在";
        }
        return "内容质量未达阈值，建议换一个同类页面重试，或改用 browser 工具渲染读取";
    }
}
