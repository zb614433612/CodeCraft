package com.example.agentdeepseek.llm.support;

import org.springframework.web.reactive.function.client.WebClientResponseException;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Pattern;

/**
 * 视觉能力「自动探测 + 失败降级」支撑（2026-12-22，替代硬白名单拦截）。
 *
 * <p><b>为什么改成这样</b>：原先发图前要拿模型名去白名单里查一遍（{@code includeModels} /
 * 关键词），每上一个新模型都要改代码维护名单。现在改成：<b>带图照发</b>；如果上游以
 * 「不支持图文」为由报错（4xx + 文案命中），就把图片块剥掉重发一次，并把这个模型记下来，
 * 后续直接不再注入图片（省掉一次注定失败的往返）。</p>
 *
 * <p><b>适用边界</b>：只处理「显式报错型」上游（百炼 / OpenAI 系 / Anthropic 等 400 明确报错）。
 * 「静默丢弃型」（返回 200 但把图丢了）不在此列 —— 那是模型自己会说明的事，不做额外提示。</p>
 *
 * <p><b>缓存</b>：进程内 {@code ConcurrentHashMap}，key = provider|endpoint|model，
 * 重启即忘（下次发图再探测一次）。跟着模型名走，所以换模型 / 模型升级会自动重新探测。</p>
 */
public final class VisionFallbackSupport {

    /**
     * 报错里表示「这个模型吃不了图」的文案片段（小写包含匹配）。
     *
     * <p>只做「包含」匹配且要求出现在 400/415/422 的响应体里，避免把上下文超长、鉴权失败等
     * 其它 4xx 误判成视觉问题（误判会让请求白白重发一次，还可能掩盖真实错误）。</p>
     */
    private static final List<String> UNSUPPORTED_IMAGE_TEXTS = List.of(
            "unexpected item type in content",   // 百炼 Token Plan：纯文本模型收到 image_url 块（实测 2026-12-21）
            "does not support image",
            "do not support image",
            "does not accept image",
            "unsupported image",
            "image is not supported",
            "image_url is not supported",
            "image_url not supported",
            "vision is not supported",
            "invalid content type",              // OpenAI 系：content 类型不被接受
            "不支持图像",
            "不支持图片",
            "不支持多模态",
            "图片输入不支持"
    );

    /**
     * 兜底：文案里「图片类词」与「不支持类词」在 40 字以内同时出现（两种语序），
     * 覆盖未逐一登记的平台措辞；同样只在 400/415/422 的响应体上启用。
     */
    private static final List<Pattern> UNSUPPORTED_IMAGE_PATTERNS = List.of(
            Pattern.compile("(image|vision|multimodal|多模态|图片|图像)[^\\n]{0,40}?(not support|unsupported|not accept|不支持|不接受)"),
            Pattern.compile("(not support|unsupported|not accept|不支持|不接受)[^\\n]{0,40}?(image|vision|multimodal|多模态|图片|图像)")
    );

    /**
     * 否定守卫：这些词说明是「图片尺寸/格式」问题而不是「模型不吃图」——
     * 命中就不当成能力问题（否则会把一次格式错误误记为「这个模型永远不支持图片」）。
     */
    private static final List<String> IMAGE_ISSUE_GUARD_TEXTS = List.of(
            "length and width", "too large", "too big", "dimension", "resolution",
            "format", "mime", "media_type", "media type"
    );

    /** 已知「不吃图」的模型：key = provider|endpoint|model（发请求时用，值恒为 TRUE） */
    private static final Map<String, Boolean> UNSUPPORTED_IMAGE_MODELS = new ConcurrentHashMap<>();

    /**
     * 次要索引：key = provider|model。
     * 展示层（能力接口）只拿得到 provider 与模型名、拿不到 endpoint，故单独再记一份。
     */
    private static final Map<String, Boolean> UNSUPPORTED_BY_PROVIDER_MODEL = new ConcurrentHashMap<>();

    private VisionFallbackSupport() {
    }

    // ==================== 内存缓存 ====================

    /** 缓存 key：provider + endpoint + model（都统一小写去空白） */
    public static String cacheKey(String providerCode, String endpoint, String model) {
        return normalize(providerCode) + "|" + normalize(endpoint) + "|" + normalize(model);
    }

    private static String normalize(String text) {
        return text == null ? "" : text.trim().toLowerCase(Locale.ROOT);
    }

    /** 是否已知该模型不吃图（发请求时用；命中后调用方应直接跳过图片注入） */
    public static boolean isKnownUnsupported(String providerCode, String endpoint, String model) {
        return UNSUPPORTED_IMAGE_MODELS.containsKey(cacheKey(providerCode, endpoint, model));
    }

    /** 松散判定：只按 provider + model 查（展示层用，它拿不到 endpoint） */
    public static boolean isKnownUnsupported(String providerCode, String model) {
        return UNSUPPORTED_BY_PROVIDER_MODEL.containsKey(looseKey(providerCode, model));
    }

    private static String looseKey(String providerCode, String model) {
        return normalize(providerCode) + "|" + normalize(model);
    }

    /** 记下「这个模型不吃图」（两份索引一起写） */
    public static void markUnsupported(String providerCode, String endpoint, String model) {
        UNSUPPORTED_IMAGE_MODELS.put(cacheKey(providerCode, endpoint, model), Boolean.TRUE);
        UNSUPPORTED_BY_PROVIDER_MODEL.put(looseKey(providerCode, model), Boolean.TRUE);
    }

    /** 清空缓存（仅测试用） */
    public static void clearCache() {
        UNSUPPORTED_IMAGE_MODELS.clear();
        UNSUPPORTED_BY_PROVIDER_MODEL.clear();
    }

    // ==================== 错误识别 ====================

    /**
     * 判断这个异常是不是「上游明确表示不收图」。
     *
     * <p>只认 400 / 415 / 422 的 {@link WebClientResponseException}（5xx / 超时 / 网络错误一律不算，
     * 那些换一个不带图的请求也一样会失败）。</p>
     */
    public static boolean isUnsupportedImageError(Throwable error) {
        if (!(error instanceof WebClientResponseException wcre)) {
            return false;
        }
        int status = wcre.getStatusCode().value();
        if (status != 400 && status != 415 && status != 422) {
            return false;
        }
        return matchesUnsupportedImageText(wcre.getResponseBodyAsString());
    }

    /**
     * 响应体文案是否命中「图像不支持」片段集合（包级可见，便于单测直接覆盖）。
     */
    static boolean matchesUnsupportedImageText(String responseBody) {
        if (responseBody == null || responseBody.isBlank()) {
            return false;
        }
        String lower = responseBody.toLowerCase(Locale.ROOT);
        // 尺寸/格式类错误不是能力问题，先排除（否则会把一次性失败记成模型永远不吃图）
        for (String guard : IMAGE_ISSUE_GUARD_TEXTS) {
            if (lower.contains(guard)) {
                return false;
            }
        }
        for (String marker : UNSUPPORTED_IMAGE_TEXTS) {
            if (lower.contains(marker)) {
                return true;
            }
        }
        for (Pattern pattern : UNSUPPORTED_IMAGE_PATTERNS) {
            if (pattern.matcher(lower).find()) {
                return true;
            }
        }
        return false;
    }

    // ==================== 剥图 ====================

    /**
     * 返回「剥掉图片块」的请求体副本（不改入参）。
     *
     * <p>图片块有三种形态，都要处理：OpenAI 系（{@code content} 里的 {@code image_url} 块）、
     * Anthropic（{@code content} 里的 {@code image/source} 块，{@code type=image}，由 AnthropicClient 转换而来）、
     * Ollama（消息级 {@code images[]} 数组）。</p>
     *
     * @param body 完整请求体（含 {@code messages}）
     * @return 剥图后的副本；若消息里本来就没有图片则返回 {@code null}（说明不是视觉问题）
     */
    @SuppressWarnings("unchecked")
    public static Map<String, Object> copyWithImagesStripped(Map<String, Object> body) {
        if (body == null) {
            return null;
        }
        Object rawMessages = body.get("messages");
        if (!(rawMessages instanceof List<?> list) || list.isEmpty()) {
            return null;
        }
        List<Object> strippedMessages = new ArrayList<>(list.size());
        boolean changed = false;
        for (Object item : list) {
            if (!(item instanceof Map<?, ?> rawMsg)) {
                strippedMessages.add(item);
                continue;
            }
            Map<String, Object> msg = (Map<String, Object>) rawMsg;
            Map<String, Object> stripped = stripMessageImageBlocks(msg);
            if (stripped == null) {
                strippedMessages.add(msg);
                continue;
            }
            changed = true;
            strippedMessages.add(stripped);
        }
        if (!changed) {
            return null;
        }
        Map<String, Object> copyBody = new HashMap<>(body);
        copyBody.put("messages", strippedMessages);
        return copyBody;
    }

    /**
     * 就地剥掉消息列表里所有图片块（用于共享请求体：工具循环后续迭代 / 压缩模板都从它复制）。
     *
     * @param messages 消息列表（真实类型为 {@code List<Map<String, Object>>}）
     * @return 是否发生过改动
     */
    @SuppressWarnings("unchecked")
    public static boolean stripImageBlocksFromMessages(Object messages) {
        if (!(messages instanceof List<?> list) || list.isEmpty()) {
            return false;
        }
        boolean changed = false;
        for (Object item : list) {
            if (!(item instanceof Map<?, ?> rawMsg)) {
                continue;
            }
            Map<String, Object> msg = (Map<String, Object>) rawMsg;
            Map<String, Object> stripped = stripMessageImageBlocks(msg);
            if (stripped == null) {
                continue;
            }
            msg.clear();
            msg.putAll(stripped);
            changed = true;
        }
        return changed;
    }

    /**
     * 剥掉单条消息里的图片（三种形态都处理）。
     *
     * @return 有改动时返回剥完后的副本（不改原消息）；无改动返回 {@code null}
     */
    private static Map<String, Object> stripMessageImageBlocks(Map<String, Object> msg) {
        Map<String, Object> copy = null;
        Object content = msg.get("content");
        if (content instanceof List<?> parts) {
            List<Object> kept = new ArrayList<>(parts.size());
            boolean removed = false;
            for (Object part : parts) {
                if (part instanceof Map<?, ?> partMap && isImageBlockType(partMap.get("type"))) {
                    removed = true;
                    continue;
                }
                kept.add(part);
            }
            if (removed) {
                copy = new HashMap<>(msg);
                copy.put("content", collapseToTextIfSingle(kept));
            }
        }
        // Ollama 形态：消息级 images 数组（纯 base64）
        if (msg.get("images") instanceof List<?> images && !images.isEmpty()) {
            if (copy == null) {
                copy = new HashMap<>(msg);
            }
            copy.remove("images");
        }
        return copy;
    }

    /** 是否图片块类型：OpenAI 的 image_url 与 Anthropic 的 image 都是图片 */
    private static boolean isImageBlockType(Object type) {
        return "image_url".equals(type) || "image".equals(type);
    }

    /**
     * 剥完只剩一个文本块时折回字符串形态 —— 与注入前的原文（以及数据库里存的纯文本占位）
     * 逐字一致，避免「注入-剥离」留下的数组形态把前缀缓存打断。
     */
    private static Object collapseToTextIfSingle(List<Object> kept) {
        if (kept.isEmpty()) {
            // 纯图片消息：剥完不能留空 content（部分平台会 400「content 不能为空」），补一个空文本块
            Map<String, Object> placeholder = new HashMap<>();
            placeholder.put("type", "text");
            placeholder.put("text", "");
            List<Object> single = new ArrayList<>(1);
            single.add(placeholder);
            return single;
        }
        if (kept.size() == 1 && kept.get(0) instanceof Map<?, ?> only
                && "text".equals(only.get("type")) && only.get("text") instanceof String text) {
            return text;
        }
        return kept;
    }
}
