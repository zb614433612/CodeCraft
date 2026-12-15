package com.example.agentdeepseek.tool.impl;

import com.example.agentdeepseek.config.NetworkToolConfig;
import com.example.agentdeepseek.config.ProxyResolver;
import com.example.agentdeepseek.llm.support.BailianToolsApiClient;
import com.example.agentdeepseek.llm.support.DeepSeekToolsApiClient;
import com.example.agentdeepseek.llm.support.VolcengineSearchApiClient;
import com.example.agentdeepseek.tool.Tool;
import com.example.agentdeepseek.tool.impl.webfetch.ContentExtractor;
import com.example.agentdeepseek.tool.impl.webfetch.EmbeddedDataExtractor;
import com.example.agentdeepseek.tool.impl.webfetch.ExtractedContent;
import com.example.agentdeepseek.tool.impl.webfetch.FetchChannel;
import com.example.agentdeepseek.tool.impl.webfetch.FetchOutcome;
import com.example.agentdeepseek.tool.impl.webfetch.JinaChannel;
import com.example.agentdeepseek.tool.impl.webfetch.LocalHttpChannel;
import com.example.agentdeepseek.tool.impl.webfetch.OfficialApiChannel;
import com.example.agentdeepseek.tool.impl.webfetch.QualityGate;
import com.example.agentdeepseek.tool.impl.webfetch.UrlSafety;
import com.example.agentdeepseek.tool.permission.OperationCategory;
import com.example.agentdeepseek.tool.permission.ToolPermission;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import lombok.extern.slf4j.Slf4j;
import org.jsoup.Jsoup;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;

/**
 * 网页内容获取工具（编排器）。
 *
 * <p><b>职责边界</b>：本类只做四件事——参数校验、通道调度、内容提取、结果格式化。
 * 具体抓取策略在 {@link FetchChannel} 实现里，正文识别在 {@link ContentExtractor} 里，
 * 质量判定在 {@link QualityGate} 里。这样每一层都能独立测试与替换，
 * 不会再出现「改一个功能要动整条链路」的情况。</p>
 *
 * <p><b>通道编排顺序</b>（成本与效果的综合权衡）：</p>
 * <ol>
 *   <li>{@link OfficialApiChannel}：当前模型服务商自带的抓取能力，效果最好且零维护；</li>
 *   <li>{@link JinaChannel}：第三方渲染服务，能过 JS 渲染与基础反爬，但有代理/额度前提；</li>
 *   <li>{@link LocalHttpChannel}：自研兜底，覆盖绝大多数静态站点，永远可用。</li>
 * </ol>
 * 任一通道成功即终止；失败则记录原因并继续下一个，最终把「试过什么、为什么失败」
 * 完整告诉模型——让它能据此换策略，而不是拿到一句无信息量的错误码。</p>
 *
 * <p><b>内容处理管线</b>：HTML → 正文识别 → （质量不足时）内嵌数据补充 → 质量闸门 →
 * Markdown 输出。质量不合格不返回内容，而是返回诊断与升级建议。</p>
 */
@Slf4j
@Component
@ToolPermission(category = OperationCategory.NETWORK, description = "获取网页内容")
public class WebFetchTool implements Tool {

    private final ObjectMapper objectMapper;
    private final NetworkToolConfig config;
    private final ProxyResolver proxyResolver;

    private final List<FetchChannel> channels;
    private final ContentExtractor contentExtractor;
    private final EmbeddedDataExtractor embeddedDataExtractor;

    public WebFetchTool(ObjectMapper objectMapper,
                        ConnectivityChecker connectivityChecker,
                        NetworkToolConfig config,
                        ProxyResolver proxyResolver,
                        DeepSeekToolsApiClient deepSeekToolsApi,
                        VolcengineSearchApiClient volcengineSearchApi,
                        BailianToolsApiClient bailianToolsApi) {
        this.objectMapper = objectMapper;
        this.config = config;
        this.proxyResolver = proxyResolver;

        this.contentExtractor = new ContentExtractor();
        this.embeddedDataExtractor = new EmbeddedDataExtractor(objectMapper);

        // 通道顺序即优先级：官方 API → 第三方渲染 → 本地抓取
        this.channels = List.of(
                new OfficialApiChannel(deepSeekToolsApi, volcengineSearchApi, bailianToolsApi),
                new JinaChannel(config, proxyResolver),
                new LocalHttpChannel(config, proxyResolver, connectivityChecker));
    }

    // ============================================================
    // Tool 接口
    // ============================================================

    @Override
    public String getName() {
        return "web_fetch";
    }

    @Override
    public String getDescription() {
        return "【适用场景】获取单个 URL 的完整网页内容，用于阅读完整文章、技术文档、API 返回正文等需要深入了解的场景。"
                + "【与 web_search 的区别】web_search 返回搜索结果的标题+摘要列表（概览），本工具读取某一个具体 URL 的完整内容（深入）。两个工具配合使用：先搜后读。"
                + "【与 http_request 的区别】http_request 用于调用 API 获取 JSON 数据，本工具用于抓取网页并提取正文。"
                + "【抓取策略】按成本从低到高依次尝试：当前模型服务商的官方抓取接口（返回 Markdown 正文，反爬/JS 页更稳）"
                + "→ Jina Reader 渲染抓取（需本机代理可用，能过 JS 渲染与基础反爬）"
                + "→ 本地抓取（多浏览器身份轮换 + 正文识别算法 + 内嵌数据提取）。任一通道成功即返回。"
                + "【内容质量】返回前会做质量闸门校验（字符数/链接密度/正文占比）。若判定内容不可靠（如单页应用空壳、"
                + "导航列表页），不会返回垃圾内容，而是说明原因并给出下一步建议（改用 browser 渲染 / 改用 http_request 取 JSON）。"
                + "【输出格式】正文以 Markdown 呈现，保留标题层级、列表、表格与代码块。"
                + "【失败时怎么办】通道内部已做降级与重试，**不要用相同 URL 反复调用本工具**（结果不会变）；"
                + "按返回的诊断换路：需要执行 JS / 点击 / 登录后才有内容 → 改用 browser；目标是 JSON 接口 → 改用 http_request；"
                + "页面失效或结果不相关 → 回到 web_search 换结果。"
                + "【限制】内容上限 " + config.getFetchMaxContentLength() + " 字符（约 "
                + (config.getFetchMaxContentLength() / 1024) + "K 英文文本），超出部分截断。";
    }

    @Override
    public JsonNode getParameters() {
        ObjectNode parameters = objectMapper.createObjectNode();
        parameters.put("type", "object");
        parameters.put("description", "获取网页内容");

        ObjectNode properties = objectMapper.createObjectNode();
        ObjectNode urlProperty = objectMapper.createObjectNode();
        urlProperty.put("type", "string");
        urlProperty.put("description", "【必填】要获取的完整网页 URL，必须包含协议前缀。示例：https://www.baidu.com/s?wd=Java 或 https://docs.spring.io/spring-boot/docs/current/reference/html/");
        properties.set("url", urlProperty);

        parameters.set("properties", properties);
        parameters.putArray("required").add("url");
        return parameters;
    }

    @Override
    public String execute(JsonNode arguments) {
        String rawUrl = arguments.path("url").asText("");

        // ---- 参数与安全校验 ----
        UrlSafety.CheckResult check = UrlSafety.check(rawUrl);
        if (!check.ok()) {
            return "【参数错误】" + check.error();
        }
        String url = check.uri().toString();
        boolean privateTarget = check.privateHost();

        long start = System.currentTimeMillis();
        List<FetchOutcome> attempts = new ArrayList<>();

        // ---- 通道调度 ----
        // 关键设计：抓取失败「或」内容质量不合格，都继续降级到下一个通道。
        // 早期实现一旦某个通道返回内容就跳出循环，导致官方接口/Jina 返回了短内容时
        // 直接判失败，白白放弃后面还有机会的通道。
        for (FetchChannel channel : channels) {
            if (!channel.isApplicable(privateTarget)) {
                log.debug("跳过通道 {}（前置条件不满足）", channel.name());
                continue;
            }

            FetchOutcome result = channel.fetch(url, privateTarget);
            if (!result.isSuccess()) {
                if (result.status() == FetchOutcome.Status.FAILED) {
                    attempts.add(result);
                }
                continue;
            }

            ProcessedContent processed = process(result, url);
            if (!processed.verdict().pass()) {
                log.warn("通道 {} 的内容质量未达标，继续降级: url={}, failures={}",
                        result.channel(), url, processed.verdict().failures());
                attempts.add(FetchOutcome.failed(
                        result.channel(),
                        "内容质量不足：" + String.join("；", processed.verdict().failures()),
                        processed.verdict().hint(),
                        result.costMs()));
                continue;
            }

            log.info("网页获取完成: {} | 通道={} | 耗时={}ms | 输出={} 字符",
                    url, processed.source(), System.currentTimeMillis() - start,
                    processed.content().length());
            return formatResult(url, processed.source(), processed.content());
        }

        return buildFailureOutput(url, attempts, System.currentTimeMillis() - start);
    }

    /**
     * 处理单个通道返回的内容：HTML 走提取管线，已是纯正文的做长度校验。
     *
     * <p>两类内容用不同阈值：本地提取需要严格门槛（拦截空壳页），
     * 而官方接口/Jina 返回的本就是干净正文，短页面是合法内容，用宽松阈值。</p>
     */
    private ProcessedContent process(FetchOutcome outcome, String url) {
        String source = outcome.channel();

        if (outcome.kind() == FetchOutcome.ContentKind.HTML) {
            ExtractedContent extracted = contentExtractor.extract(outcome.body(), url);
            extracted = maybeSupplementWithEmbeddedData(outcome.body(), extracted);

            QualityGate.Verdict verdict = QualityGate.evaluate(extracted, config);
            if (!verdict.pass()) {
                return new ProcessedContent(source, null, verdict);
            }
            String content = config.isFetchMarkdownOutput() ? extracted.markdown() : extracted.plainText();
            return new ProcessedContent(source + " · " + extracted.method(), content, verdict);
        }

        // 通道直出：官方抓取 API / Jina Reader 返回的已是干净正文
        String body = outcome.body();
        int chars = countNonWhitespace(body);
        int min = config.getFetchChannelMinContentChars();
        if (min > 0 && chars < min) {
            QualityGate.Verdict verdict = QualityGate.Verdict.fail(
                    List.of("通道返回正文过短（" + chars + " 字符，阈值 " + min + "）"),
                    "本次通道返回的内容过少，可能命中了无效页面。"
                            + "建议换一个同类页面重试，或改用 browser 工具确认页面实际内容");
            return new ProcessedContent(source, null, verdict);
        }
        return new ProcessedContent(source, body, QualityGate.Verdict.ok());
    }

    /** 单通道处理结果：通过校验时 content 非空；未通过时 verdict 携带失败原因与建议 */
    private record ProcessedContent(String source, String content, QualityGate.Verdict verdict) {
    }

    // ============================================================
    // 内容补充与格式化
    // ============================================================

    /**
     * 正文质量偏弱时，尝试从内嵌数据（JSON-LD / Next.js 数据 / noscript）补充。
     *
     * <p>很多「看起来必须渲染」的页面，完整内容其实就在首屏 HTML 的脚本里。
     * 这条路径零额外网络开销，却能把相当一部分 SPA 页面救回来。</p>
     */
    private ExtractedContent maybeSupplementWithEmbeddedData(String html, ExtractedContent current) {
        if (!config.isFetchEmbeddedDataEnabled()) {
            return current;
        }
        if (!isWeakContent(current)) {
            return current;
        }
        try {
            ExtractedContent embedded = embeddedDataExtractor.extract(Jsoup.parse(html));
            if (embedded != null && embedded.charCount() > current.charCount()) {
                log.info("内嵌数据补充成功：{} 字符（原正文 {} 字符）",
                        embedded.charCount(), current.charCount());
                return embedded;
            }
        } catch (Exception e) {
            log.debug("内嵌数据提取失败，忽略: {}", e.getMessage());
        }
        return current;
    }

    /** 判定内容是否弱到值得尝试内嵌数据 */
    private boolean isWeakContent(ExtractedContent content) {
        if (content == null || content.isEmpty()) {
            return true;
        }
        int minChars = config.getFetchMinContentChars();
        if (minChars > 0 && content.charCount() < minChars) {
            return true;
        }
        return content.fallbackToFullText() && content.charCount() < minChars * 2L;
    }

    /**
     * 统一输出格式：标注抓取方式与内容，超长截断。
     *
     * <p>「抓取方式」必须出现在输出里——模型据此判断内容来源的可靠性
     * （官方接口返回 vs 本地抓取，可信度不同）。</p>
     */
    public String formatResult(String url, String source, String content) {
        String text = content == null ? "" : content;
        int maxLen = config.getFetchMaxContentLength();
        if (maxLen > 0 && text.length() > maxLen) {
            text = text.substring(0, maxLen)
                    + "\n\n...（内容过长，仅显示前 " + maxLen + " 字符）";
        }
        return "--- 网页内容: " + url + " ---\n"
                + "[抓取方式] " + source + "\n\n"
                + text;
    }

    /** 全部通道失败：把「试过什么、为什么失败、下一步怎么办」完整交代清楚 */
    private String buildFailureOutput(String url, List<FetchOutcome> attempts, long costMs) {
        StringBuilder builder = new StringBuilder();
        builder.append("【抓取失败】无法获取网页内容：").append(url).append('\n');
        builder.append("当前网络模式：").append(proxyResolver.describe()).append('\n');

        if (!attempts.isEmpty()) {
            builder.append("\n[已尝试的通道]\n");
            for (FetchOutcome attempt : attempts) {
                builder.append("- ").append(attempt.channel()).append("：")
                        .append(attempt.failureReason() == null ? "失败" : attempt.failureReason())
                        .append('\n');
            }
        }

        String hint = null;
        for (int i = attempts.size() - 1; i >= 0; i--) {
            if (attempts.get(i).failureHint() != null && !attempts.get(i).failureHint().isBlank()) {
                hint = attempts.get(i).failureHint();
                break;
            }
        }
        if (hint != null) {
            builder.append("\n[建议] ").append(hint).append('\n');
        }

        builder.append("\n[耗时] ").append(costMs).append("ms\n");
        return builder.toString();
    }

    private static int countNonWhitespace(String text) {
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
