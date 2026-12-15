package com.example.agentdeepseek.tool.impl.webfetch;

import com.example.agentdeepseek.llm.support.BailianToolsApiClient;
import com.example.agentdeepseek.llm.support.DeepSeekToolsApiClient;
import com.example.agentdeepseek.llm.support.VolcengineSearchApiClient;
import lombok.extern.slf4j.Slf4j;

/**
 * 官方抓取 API 通道：优先使用「当前模型服务商」自带的网页抓取能力。
 *
 * <p>存在价值：服务商侧的抓取节点通常具备更强的反爬能力与更好的渲染支持，
 * 返回的已经是干净正文（Markdown），省掉本地提取环节。因此在有可用官方接口时，
 * 应该排在所有自研通道之前——成本更低、效果更好。</p>
 *
 * <p>三条子通道的适用条件不同：</p>
 * <ul>
 *   <li><b>火山引擎联网搜索正文</b>：当会话使用火山方舟且配置了联网搜索密钥时可用；</li>
 *   <li><b>DeepSeek 官方抓取</b>：当会话使用 DeepSeek 官方 API 时可用；</li>
 *   <li><b>阿里百炼内置网页抓取</b>：当会话使用阿里百炼（Token Plan / 按量付费）时可用
 *       （Responses API 的 web_extractor 内置工具，要求同时带 web_search + 思考模式）。</li>
 * </ul>
 * 三者互斥（取决于当前 Provider），因此按「谁可用就用谁」的顺序尝试。</p>
 *
 * <p>失败处理：任一子通道抛异常或返回空内容时，记录日志并继续下一个子通道或返回失败，
 * 由编排器降级到下一通道——<b>官方接口不可用绝不能导致整个工具不可用</b>。</p>
 */
@Slf4j
public class OfficialApiChannel implements FetchChannel {

    private static final String NAME = "官方抓取 API";

    private final DeepSeekToolsApiClient deepSeekToolsApi;
    private final VolcengineSearchApiClient volcengineSearchApi;
    private final BailianToolsApiClient bailianToolsApi;

    public OfficialApiChannel(DeepSeekToolsApiClient deepSeekToolsApi,
                              VolcengineSearchApiClient volcengineSearchApi,
                              BailianToolsApiClient bailianToolsApi) {
        this.deepSeekToolsApi = deepSeekToolsApi;
        this.volcengineSearchApi = volcengineSearchApi;
        this.bailianToolsApi = bailianToolsApi;
    }

    @Override
    public String name() {
        return NAME;
    }

    @Override
    public boolean isApplicable(boolean privateTarget) {
        if (privateTarget) {
            return false;   // 内网地址不得发送给第三方服务
        }
        return volcengineAvailable() || deepSeekAvailable() || bailianAvailable();
    }

    @Override
    public FetchOutcome fetch(String url, boolean privateTarget) {
        long start = System.currentTimeMillis();

        if (volcengineAvailable()) {
            try {
                VolcengineSearchApiClient.FetchResult result = volcengineSearchApi.fetchByUrl(url);
                if (result != null && result.content() != null && !result.content().isBlank()) {
                    return FetchOutcome.success(
                            "火山引擎联网搜索（正文）",
                            compose(result.title(), result.content()),
                            FetchOutcome.ContentKind.MARKDOWN,
                            result.title(),
                            System.currentTimeMillis() - start);
                }
                log.info("火山引擎联网搜索未命中正文，继续尝试其他通道: {}", url);
            } catch (Exception e) {
                log.warn("火山引擎联网搜索正文失败，回退后续通道: url={}, error={}", url, e.getMessage());
            }
        }

        if (deepSeekAvailable()) {
            try {
                DeepSeekToolsApiClient.FetchResult result = deepSeekToolsApi.fetch(url);
                if (result != null && result.content() != null && !result.content().isBlank()) {
                    return FetchOutcome.success(
                            "DeepSeek 官方网页抓取 API",
                            compose(result.title(), result.content()),
                            FetchOutcome.ContentKind.MARKDOWN,
                            result.title(),
                            System.currentTimeMillis() - start);
                }
                log.info("DeepSeek 官方抓取返回空内容，回退后续通道: {}", url);
            } catch (Exception e) {
                log.warn("DeepSeek 官方抓取失败，回退后续通道: url={}, error={}", url, e.getMessage());
            }
        }

        if (bailianAvailable()) {
            try {
                BailianToolsApiClient.FetchResult result = bailianToolsApi.fetch(url);
                if (result != null && result.content() != null && !result.content().isBlank()) {
                    return FetchOutcome.success(
                            "阿里百炼内置网页抓取（Responses API）",
                            compose(result.title(), result.content()),
                            FetchOutcome.ContentKind.MARKDOWN,
                            result.title(),
                            System.currentTimeMillis() - start);
                }
                log.info("阿里百炼内置抓取返回空内容，回退后续通道: {}", url);
            } catch (Exception e) {
                log.warn("阿里百炼内置抓取失败，回退后续通道: url={}, error={}", url, e.getMessage());
            }
        }

        return FetchOutcome.failed(NAME,
                "官方抓取接口未返回有效内容",
                "官方接口本次未命中，已自动尝试其它抓取方式", System.currentTimeMillis() - start);
    }

    private boolean volcengineAvailable() {
        return volcengineSearchApi != null && volcengineSearchApi.isAvailable();
    }

    private boolean deepSeekAvailable() {
        return deepSeekToolsApi != null && deepSeekToolsApi.isOfficialProvider();
    }

    private boolean bailianAvailable() {
        return bailianToolsApi != null && bailianToolsApi.isAvailable();
    }

    /** 标题与正文拼装为 Markdown，标题非空时作为一级标题 */
    private String compose(String title, String content) {
        if (title == null || title.isBlank()) {
            return content.strip();
        }
        return "# " + title.trim() + "\n\n" + content.strip();
    }
}
