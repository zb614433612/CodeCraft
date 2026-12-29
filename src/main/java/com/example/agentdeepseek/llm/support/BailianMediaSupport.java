package com.example.agentdeepseek.llm.support;

import com.example.agentdeepseek.llm.model.entity.ProviderConfig;
import lombok.extern.slf4j.Slf4j;

import java.net.URI;
import java.util.Base64;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * 阿里百炼「图像 / 视频生成」能力判定与公共工具（唯一入口）。
 *
 * <h3>为什么需要单独一层</h3>
 * <p>图像生成（{@code qwen-image-3.0-pro}）与视频生成（{@code happywan}）是百炼原生扩展能力，
 * <b>不在 OpenAI / Anthropic 兼容协议里</b>，只能走百炼原生 {@code /api/v1/...} 接口；
 * 换到 DeepSeek / 火山 / OpenAI 等 Provider 上调用必然报错。因此需要统一判定
 * 「当前 Provider 是否具备该能力」，供两处共用：</p>
 * <ol>
 *   <li><b>请求级过滤</b>（{@code DeepSeekServiceImpl}）：非百炼 Provider 时把媒体工具从本轮工具集剔除
 *       （模型看不到 schema，且 {@code _allowedToolNames} 同步不含它 → 执行白名单硬拦）；</li>
 *   <li><b>执行级兜底</b>（工具 {@code execute} 首行）：防止子 Agent / 技能 / 历史旧 tool_call 绕过。</li>
 * </ol>
 *
 * <h3>判定口径</h3>
 * <ul>
 *   <li>baseUrl 主机属于百炼官方域名：{@code *.aliyuncs.com}（dashscope / maas / token-plan / coding）
 *       或 {@code *.qianwenaiapi.com}（千问AI平台镜像，实测 {@code /api/v1} 路由一致）；</li>
 *   <li>API Key 非空且不是占位符。</li>
 * </ul>
 * <p><b>为什么不强依赖 ProviderRegistry 的模板档案判定</b>：百炼镜像域名不在档案的
 * hostDetection 兜底里，而且用户可能把 code / template 起成识别不出百炼的自定义名
 * （如千问AI平台起名 {@code my-qwen}）；官方域名由阿里控制，本身就是最可靠的
 * 「当前是百炼平台」判据（媒体接口也只在这些官方域名下可用）。</p>
 *
 * <h3>原生端点推导</h3>
 * <p>Provider 配的通常是兼容模式地址 {@code https://host/compatible-mode/v1}，而媒体接口在
 * {@code https://host/api/v1/...}，所以要先剥掉兼容路径尾巴再拼 {@code /api/v1}。</p>
 */
@Slf4j
public final class BailianMediaSupport {

    /** 图像生成工具名 */
    public static final String IMAGE_TOOL = "image_generate";
    /** 视频生成工具名 */
    public static final String VIDEO_TOOL = "video_generate";
    /** 固定的图像生成模型（能力最强：qwen-image-3.0-pro 支持文生图 + 图生图/编辑） */
    public static final String IMAGE_MODEL = "qwen-image-3.0-pro";
    /** 固定的视频生成模型（能力最全：happywan 支持文/图/视频/音频参考 + 编辑/延长 + 有声） */
    public static final String VIDEO_MODEL = "happywan";

    private static final Set<String> MEDIA_TOOLS = Set.of(IMAGE_TOOL, VIDEO_TOOL);

    /** Provider 未配置 Key 时的占位符（与 LLMWebClientManager 保持一致） */
    private static final String MUST_CONFIGURE_PLACEHOLDER = "__MUST_CONFIGURE_API_KEY__";

    /** 兼容协议常见尾缀（按先长后短剥） */
    private static final List<String> COMPAT_SUFFIXES = List.of(
            "/chat/completions", "/responses", "/messages", "/completions");
    /** 版本 / 兼容路径尾缀（按先长后短剥） */
    private static final List<String> VERSION_SUFFIXES = List.of(
            "/compatible-mode/v1", "/compatible-mode", "/api/v1", "/api", "/v1");

    private BailianMediaSupport() {
        // 工具类，禁止实例化
    }

    /** 是否属于媒体生成工具（仅这两个工具受 Provider 门控约束） */
    public static boolean isMediaTool(String toolName) {
        return toolName != null && MEDIA_TOOLS.contains(toolName.trim().toLowerCase(Locale.ROOT));
    }

    /**
     * 当前 Provider 是否具备百炼媒体生成能力。
     */
    public static boolean isAvailable(LLMClientManager llmClientManager, String providerCode) {
        return resolveConfig(llmClientManager, providerCode) != null;
    }

    /**
     * 解析当前 providerCode 对应的百炼 Provider 配置；不满足条件返回 null。
     */
    public static ProviderConfig resolveConfig(LLMClientManager llmClientManager, String providerCode) {
        if (llmClientManager == null || providerCode == null || providerCode.isBlank()) {
            return null;
        }
        ProviderConfig config = llmClientManager.getProviderConfig(providerCode);
        if (config == null) {
            return null;
        }
        String baseUrl = (config.getBaseUrl() == null || config.getBaseUrl().isBlank())
                ? BailianClient.DEFAULT_BASE_URL : config.getBaseUrl().trim();
        String host;
        try {
            host = URI.create(baseUrl).getHost();
        } catch (Exception e) {
            log.debug("Provider [{}] baseUrl 无法解析，跳过百炼媒体能力判定: {}", providerCode, baseUrl);
            return null;
        }
        if (host == null || host.isBlank()) {
            return null;
        }
        // 判定只认「百炼官方域名」：*.aliyuncs.com（dashscope / maas / token-plan / coding）
        // 与千问AI平台镜像 *.qianwenaiapi.com。
        // 不依赖模板档案：镜像域名不在档案 hostDetection 兜底里，且自定义 code/template 可能识别不出百炼；
        // 官方域名由阿里控制，是最可靠的「当前是百炼平台」判据（媒体接口也只在这些域名下可用）。
        if (!isBailianOfficialHost(host)) {
            return null;
        }
        String apiKey = config.getApiKey();
        if (apiKey == null || apiKey.isBlank() || MUST_CONFIGURE_PLACEHOLDER.equals(apiKey)) {
            log.debug("Provider [{}] 是百炼域名但未配置 API Key，跳过媒体能力", providerCode);
            return null;
        }
        return config;
    }

    /** 百炼官方域名判定（按点边界，避免 fakealiyuncs.com 这类误命中） */
    public static boolean isBailianOfficialHost(String host) {
        if (host == null || host.isBlank()) {
            return false;
        }
        String h = host.trim().toLowerCase(Locale.ROOT);
        return h.equals("aliyuncs.com") || h.endsWith(".aliyuncs.com")
                || h.equals("qianwenaiapi.com") || h.endsWith(".qianwenaiapi.com");
    }

    /**
     * 当前 Provider 不支持媒体生成时，从工具名列表里剔除媒体工具（原地修改）。
     *
     * @return 被移除的数量（0 表示无需处理）
     */
    public static int removeUnsupportedMediaTools(List<String> toolNames,
                                                  LLMClientManager llmClientManager,
                                                  String providerCode) {
        if (toolNames == null || toolNames.isEmpty()) {
            return 0;
        }
        if (isAvailable(llmClientManager, providerCode)) {
            return 0;
        }
        int before = toolNames.size();
        toolNames.removeIf(BailianMediaSupport::isMediaTool);
        return before - toolNames.size();
    }

    /**
     * 由 Provider 的 OpenAI 兼容 baseUrl 推导原生 API 根地址（不含 {@code /api/v1}）。
     *
     * <p>例：{@code https://token-plan.cn-beijing.maas.aliyuncs.com/compatible-mode/v1}
     * → {@code https://token-plan.cn-beijing.maas.aliyuncs.com}。</p>
     */
    public static String resolveNativeRoot(String baseUrl) {
        String base = (baseUrl == null || baseUrl.isBlank()) ? BailianClient.DEFAULT_BASE_URL : baseUrl.trim();
        base = stripTrailingSlashes(base);
        for (String suffix : COMPAT_SUFFIXES) {
            if (base.endsWith(suffix)) {
                base = stripTrailingSlashes(base.substring(0, base.length() - suffix.length()));
                break;
            }
        }
        for (String suffix : VERSION_SUFFIXES) {
            if (base.endsWith(suffix)) {
                base = stripTrailingSlashes(base.substring(0, base.length() - suffix.length()));
                break;
            }
        }
        return base;
    }

    /** 原生接口前缀：{@code https://host/api/v1} */
    public static String resolveApiV1Base(String baseUrl) {
        return resolveNativeRoot(baseUrl) + "/api/v1";
    }

    private static String stripTrailingSlashes(String s) {
        String out = s;
        while (out.endsWith("/")) {
            out = out.substring(0, out.length() - 1);
        }
        return out;
    }

    // ==================== 图片 → Base64 Data URI ====================

    /** 把图片字节转成 data URI（MIME 按魔数识别，仅支持 JPEG/PNG/GIF/WebP） */
    public static String toImageDataUri(byte[] bytes) {
        String mime = detectImageMime(bytes);
        if (mime == null) {
            throw new IllegalArgumentException("不支持的图片格式（仅支持 JPEG/PNG/GIF/WebP）");
        }
        return "data:" + mime + ";base64," + Base64.getEncoder().encodeToString(bytes);
    }

    /** 魔数识别图片 MIME；识别不了返回 null */
    public static String detectImageMime(byte[] b) {
        if (b == null || b.length < 12) {
            return null;
        }
        if ((b[0] & 0xFF) == 0x89 && b[1] == 0x50 && b[2] == 0x4E && b[3] == 0x47) {
            return "image/png";
        }
        if ((b[0] & 0xFF) == 0xFF && (b[1] & 0xFF) == 0xD8) {
            return "image/jpeg";
        }
        if (b[0] == 'G' && b[1] == 'I' && b[2] == 'F') {
            return "image/gif";
        }
        if (b[0] == 'R' && b[1] == 'I' && b[2] == 'F' && b[3] == 'F'
                && b[8] == 'W' && b[9] == 'E' && b[10] == 'B' && b[11] == 'P') {
            return "image/webp";
        }
        return null;
    }

    /** 按 MIME 推断图片文件扩展名（落盘用） */
    public static String imageExtension(String mime) {
        if ("image/jpeg".equals(mime)) return ".jpg";
        if ("image/gif".equals(mime)) return ".gif";
        if ("image/webp".equals(mime)) return ".webp";
        return ".png";
    }
}
