package com.example.agentdeepseek.config;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.context.annotation.Configuration;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 网络工具统一配置
 * 涵盖 web_search / web_fetch / http_request / check_network 四个网络工具
 * web_search 采用「多源聚合」策略（全球版/中国版 Bing + 百度，HTML 抓取，无需 API Key）
 */
@Configuration
@ConfigurationProperties(prefix = "network-tool")
@Data
public class NetworkToolConfig {


    /** 搜索结果最大条数 */
    private int searchMaxResults = 8;

    /**
     * 搜索源优先级（有代理时使用）。
     *
     * <p>各源说明：</p>
     * <ul>
     *   <li>{@code bing-global} / {@code bing-cn}：走 Bing 的 <b>RSS 机器可读端点</b>
     *       （{@code /search?q=...&format=rss}），与 HTML 结果页共用同一索引，
     *       但结构稳定、不会弹人机验证——这是无密钥场景下最可靠的形式；</li>
     *   <li>{@code duckduckgo}：走 {@code html.duckduckgo.com} 静态结果页，
     *       无 JS、可普通 HTTP 请求；仅在有代理时启用（国内直连不稳定）；</li>
     *   <li>{@code baidu}：走 HTML 结果页解析，仅在国内直连时启用（走海外代理易被风控）。</li>
     * </ul>
     */
    private List<String> searchEngines = new ArrayList<>(
            List.of("bing-global", "duckduckgo", "bing-cn", "baidu"));

    /** 搜索结果缓存 TTL（秒），<=0 表示禁用缓存 */
    private int searchCacheTtlSeconds = 300;

    /** 搜索结果缓存最大条目数 */
    private int searchCacheMaxEntries = 100;

    // ==================== 搜索结果融合（RRF） ====================

    /**
     * RRF（倒数排名融合）常数 k。
     *
     * <p>公式为 {@code Σ 引擎权重 / (k + 原始排名)}。k 越大，排名差异越被抹平。
     * 论文用的 60 是在「上千候选」场景下调出来的；搜索引擎单页只有 10~30 条结果，
     * 取 60 会让第 1 名与第 30 名的差距压缩到 1.48 倍，相关性信号基本消失。
     * 因此这里默认取 20。</p>
     */
    private int searchRrfK = 20;

    /**
     * 文本相关性分量权重（0 = 关闭）。
     *
     * <p>把「查询词在标题/摘要中的命中程度」单独排一次序，用同样的 RRF 公式融合。
     * 它是辅助信号，不能盖过引擎排名，因此默认 0.5。</p>
     */
    private double searchTextRelevanceWeight = 0.5;

    /**
     * 单域名最多保留的结果数（软限制）。
     *
     * <p>「软」的含义：只在结果总量充足时生效；总量不足时不会为了凑数而丢弃同域结果。</p>
     * <p>设为 0 表示不限制。</p>
     */
    private int searchMaxPerDomain = 2;

    /**
     * 域名权重乘数（作用于融合分）。
     *
     * <p>大于 1 提权、小于 1 降权、0 直接沉底。键为域名子串（不区分大小写），
     * 例如 {@code github.com: 1.2}、{@code csdn.net: 0.6}。</p>
     *
     * <p>为什么用乘数而不是加减分：加减分会把排名靠后的结果直接顶到第一，
     * 等于推翻搜索引擎的相关性排序；乘数只在同分区间内做微调。</p>
     */
    private Map<String, Double> searchDomainMultipliers = new LinkedHashMap<>();

    /**
     * 各搜索源的权重（用于 RRF 融合）。
     *
     * <p>默认为空 = 所有源权重相同。键为源标识（bing-global / bing-cn / duckduckgo / baidu），
     * 例如想让 Bing 结果更占优势可设 {@code bing-global: 1.5}。</p>
     */
    private Map<String, Double> searchEngineWeights = new LinkedHashMap<>();

    /**
     * 低质量域名列表（融合时按 0.3 降权），留空则关闭；示例：baijiahao.baidu.com
     *
     * <p>注意：这里已从「排序时减分」改为「融合分乘 0.3」，不会再出现
     * «一条排第 10 的低质结果因为减分反而被排到前面» 的反直觉情况。</p>
     */
    private List<String> searchLowQualityDomains = new ArrayList<>(List.of("baijiahao.baidu.com"));

    /**
     * 未检测到可用代理（走国内直连）时使用的搜索源优先级。
     * 直连场景下全球版 Bing 往往不可达 / 被强制重定向，故默认只保留国内可达源。
     */
    private List<String> searchEnginesNoProxy = new ArrayList<>(List.of("bing-cn", "baidu"));

    /** web_fetch 连接超时（毫秒） */
    private int fetchConnectTimeout = 5000;

    /** web_fetch 读取超时（毫秒） */
    private int fetchReadTimeout = 15000;

    /** web_fetch 内容最大长度（字符） */
    private int fetchMaxContentLength = 100_000;

    /** web_fetch 兜底 User-Agent（出网验证、UA 池为空时使用） */
    private String fetchUserAgent = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Safari/537.36";

    /**
     * web_fetch 抓取 User-Agent 池。
     * 同一域名稳定选择同一条（避免 UA 频繁变化触发风控），失败重试时按次序轮换；
     * sec-ch-ua 等客户端提示头由代码从 UA 字符串自动推导，保证与 UA 版本/平台相互匹配。
     */
    private List<String> fetchUserAgents = new ArrayList<>(List.of(
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36",
            "Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15_7) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36",
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36 Edg/131.0.0.0",
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64; rv:133.0) Gecko/20100101 Firefox/133.0",
            "Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15_7) AppleWebKit/605.1.15 (KHTML, like Gecko) Version/17.6 Safari/605.1.15",
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Safari/537.36"
    ));

    /** web_fetch 本地抓取失败重试次数（403/429/503/5xx/超时/拦截页等可恢复错误时换 UA 重试），0 = 不重试 */
    private int fetchRetryCount = 2;

    /** web_fetch 重试之间的等待（毫秒）；HTTP 429 时优先遵循响应头的 Retry-After */
    private int fetchRetryDelayMs = 500;

    /** 反爬拦截页识别开关（页面命中风控关键词且正文极短时判定为拦截页，换 UA 重试） */
    private boolean fetchBlockDetectionEnabled = true;

    /** 反爬拦截页关键词（大小写不敏感；需与「正文极短」双重条件同时满足才判定） */
    private List<String> fetchBlockKeywords = new ArrayList<>(List.of(
            "just a moment", "cf-browser-verification", "cf_chl_", "checking your browser",
            "attention required", "enable javascript and cookies to continue",
            "verify you are human", "security check", "zse-ck",
            "安全验证", "访问验证", "滑动验证"
    ));

    /** 拦截页判定阈值：正文长度低于该值且命中关键词才判为拦截页（避免误伤正常页面） */
    private int fetchBlockMinTextLength = 1500;

    /**
     * web_fetch 抓取策略开关：本机有可用代理时优先走 Jina Reader 渲染抓取（更擅长反爬/JS 页面），
     * Jina 不可用（配额受限/请求失败）或本机无代理时自动降级为本地抓取。
     */
    private boolean fetchJinaEnabled = true;

    /** Jina Reader 服务地址（作为前缀拼接目标 URL，形如 https://r.jina.ai/https://example.com） */
    private String fetchJinaReaderUrl = "https://r.jina.ai/";

    /** Jina Reader 请求读取超时（毫秒）；渲染型页面较慢，通常放宽于本地抓取 */
    private int fetchJinaTimeoutMs = 20000;

    /** Jina Reader 配额受限（HTTP 429）后的冷却时长（秒）；冷却期内直接走本地抓取，不再消耗 Jina 额度 */
    private int fetchJinaCooldownSeconds = 120;

    /** Jina Reader API Key（可选；留空则匿名调用，免费额度约 20 次/分钟） */
    private String fetchJinaApiKey = "";

    /**
     * Jina Reader 请求 User-Agent。
     * ⚠️ 实测 Jina 会对「浏览器 UA」的自动化请求返回 403（反爬保护），必须使用工具型 UA（非 Mozilla 风格）。
     */
    private String fetchJinaUserAgent = "CodeCraft-WebFetch/2.0";

    // ==================== web_fetch 内容质量闸门 ====================
    //
    // 设计意图：把「抓到了但不可用」显式判为失败。旧实现只判断内容是否为空，
    // 导致 SPA 空壳页（HTML 很大、可见文本只有一句「加载中」）被当作成功返回，
    // 模型会基于垃圾内容继续推理——这比明确失败危害更大。
    //
    // 阈值调优建议：先按默认值跑一段时间，观察日志中各类失败占比再调整。
    // 阈值过严会让正常短页面频繁降级，过松则失去拦截意义。

    /**
     * 正文可视字符数下限；低于此值判为「内容不可用」。
     * 取 300 与主流 agent 工具的门槛一致——低于 300 字的网页正文，绝大多数是空壳或错误页。
     */
    private int fetchMinContentChars = 300;

    /**
     * 通道直出内容（官方抓取 API / Jina Reader 返回的已提取正文）的最小字符数。
     *
     * <p>为什么与 {@link #fetchMinContentChars} 分开：本地提取需要 300 字阈值来拦截
     * 「HTML 很大但正文是空壳」的情形；而官方接口/Jina 返回的本就是干净正文，
     * 一个合法的短页面（如只有 150 字的 API 说明）用 300 字判定会被误杀。</p>
     */
    private int fetchChannelMinContentChars = 100;

    /**
     * 链接密度上限（0~1，链接文字长度 / 全部文字长度）。
     * 超过此值说明页面以链接为主，更像导航页/列表页而非文章页。
     * 设为 0 可关闭该校验。
     */
    private double fetchMaxLinkDensity = 0.5;

    /**
     * 正文占比下限（0~1，识别出的正文 / 清洗前全文）。
     * 只对「成功识别出正文容器」的结果生效；全文兜底场景不参与判定（占比必然接近 1）。
     * 设为 0 可关闭该校验。
     */
    private double fetchMinTextRatio = 0.15;

    // ==================== web_fetch 提取行为 ====================

    /**
     * 内嵌数据提取开关。
     * 开启后，当常规正文识别结果偏弱时，会尝试从 JSON-LD / Next.js 数据 / noscript
     * 中提取正文——这类数据在首屏 HTML 里就有，无需渲染即可获得，是纯本地抓取
     * 覆盖单页应用场景的关键手段。
     */
    private boolean fetchEmbeddedDataEnabled = true;

    /**
     * 是否以 Markdown 输出正文。
     * true = 保留标题层级/列表/表格/代码块结构（模型理解更好）；
     * false = 输出纯文本（token 更省，但丢失结构）。
     */
    private boolean fetchMarkdownOutput = true;

    // ==================== web_fetch 本地抓取请求策略 ====================

    /**
     * 同域名最小请求间隔（毫秒），加 0~33% 随机抖动。
     * 固定节奏的请求是典型的机器人特征，适当间隔能显著降低被风控概率。
     * 设为 0 关闭限速。
     */
    private int fetchDomainMinIntervalMs = 1200;

    /** 重定向最多跟随次数 */
    private int fetchMaxRedirects = 5;

    /**
     * 是否只跟随同源重定向（协议+端口+主机一致，忽略 www 前缀）。
     * 开启后跨源跳转会被中止并把新地址回报给模型——避免被悄悄引到登录页/广告页后
     * 「抓取成功但内容不对」。关闭则允许跨源跟随（不推荐）。
     */
    private boolean fetchSameOriginRedirectOnly = true;

    /** http_request 连接超时（毫秒） */
    private int httpRequestConnectTimeout = 10_000;

    /** http_request 读取超时（毫秒） */
    private int httpRequestReadTimeout = 30_000;

    /** http_request 响应体上限（字节） */
    private int httpRequestMaxResponseBytes = 50 * 1024;

    /** http_request 允许的 HTTP 方法白名单 */
    private List<String> httpRequestAllowedMethods = new ArrayList<>(
            List.of("GET", "POST", "PUT", "DELETE")
    );

    /** check_network 默认检测站点列表 */
    private List<String> networkCheckSites = new ArrayList<>(
            List.of(
                    "https://www.google.com",
                    "https://github.com",
                    "https://huggingface.co",
                    "https://api.deepseek.com"
            )
    );

    /** 连通性检测超时（毫秒） */
    private int connectivityCheckTimeout = 5000;

    /** HTTP 代理配置（支持自动探测本地代理，探测不到则直连兜底） */
    private ProxyConfig proxy = new ProxyConfig();

    /**
     * 代理配置。
     *
     * <p>工作模式由 {@link #mode} 决定：</p>
     * <ul>
     *   <li>{@code AUTO}（默认）：自动探测本机代理端口，探测到就走代理，探测不到则直连（国内网络兜底）；</li>
     *   <li>{@code ALWAYS}：强制使用 {@link #host}:{@link #port}，不探测；</li>
     *   <li>{@code NEVER}：始终直连，不使用代理。</li>
     * </ul>
     *
     * <p>兼容旧配置：{@code enabled: true} 等价于 {@code mode: ALWAYS}。</p>
     */
    @Data
    public static class ProxyConfig {
        /** 是否启用代理（兼容旧配置；true 等价于 mode=ALWAYS） */
        private boolean enabled = false;

        /**
         * 代理模式：AUTO（自动探测，默认）/ ALWAYS（强制使用）/ NEVER（不使用）。
         * 留空表示未配置，此时按 {@link #enabled} 回退判断（true → ALWAYS，false → AUTO），以兼容旧配置。
         */
        private String mode;

        /** 代理主机地址 */
        private String host = "127.0.0.1";

        /** 代理端口（AUTO 模式下作为首个探测目标） */
        private int port = 7890;

        /** AUTO 模式下的候选探测端口（依次探测，命中即用） */
        private List<Integer> candidatePorts = new ArrayList<>(List.of(7890, 7897, 7891, 10809));

        /** 单端口探测超时（毫秒），过大会拖慢工具调用，建议 100~500 */
        private int detectTimeoutMs = 250;

        /**
         * 探测到「可用代理」时的缓存时长（秒），避免每次请求都重新探测。
         * 代理状态相对稳定，可缓存久一些；<=0 表示不缓存。
         */
        private int detectCacheSeconds = 300;

        /**
         * 探测结果为「直连」时的缓存时长（秒），比 {@link #detectCacheSeconds} 短得多。
         * 这样用户中途启动代理软件（Clash 等）后最多几十秒即可自动切换，无需重启应用。
         */
        private int directCacheSeconds = 30;

        /**
         * 是否在端口探测通过后，进一步验证「代理真的能出网」。
         * 开启后可识别「端口在监听但代理不可用（节点全挂/规则异常）」的情形，避免误用死代理。
         */
        private boolean verifyEgress = true;

        /** 出网验证目标（应选择一个必须经代理才能访问的轻量地址） */
        private String egressCheckUrl = "https://www.google.com/generate_204";

        /**
         * 出网验证超时（毫秒）。
         * 需覆盖「经代理建隧道 + TLS 握手」的首次开销（实测冷启动约 2~3s、热连接约 0.1~0.5s），过小会误判代理不可用。
         */
        private int egressTimeoutMs = 6000;
    }
}
