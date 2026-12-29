package com.example.agentdeepseek.llm.support;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.web.reactive.function.client.WebClientResponseException;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 视觉「自动探测 + 失败降级」支撑类的护栏（2026-12-22）。
 *
 * <p>守三件事：① 只把「图像不被支持」的 4xx 认成视觉问题（别把超长/鉴权/5xx 误判成视觉问题，
 * 误判会让请求白白重发一次）；② 剥图只剥 image_url 块、保留文本，且不改传进来的原对象；
 * ③ 内存缓存按 provider|endpoint|model 隔离，换模型要重新探测。</p>
 */
class VisionFallbackSupportTest {

    @AfterEach
    void clearCacheAfterEach() {
        VisionFallbackSupport.clearCache();
    }

    @Test
    @DisplayName("报错文案识别：命中「图像不支持」片段为 true，其它错误为 false")
    void matchesUnsupportedImageText() {
        assertTrue(VisionFallbackSupport.matchesUnsupportedImageText(
                "{\"error\":{\"code\":\"invalid_parameter_error\",\"message\":\"Unexpected item type in content.\"}}"));
        assertTrue(VisionFallbackSupport.matchesUnsupportedImageText("Invalid content type"));
        assertTrue(VisionFallbackSupport.matchesUnsupportedImageText("该模型不支持图像"));
        assertFalse(VisionFallbackSupport.matchesUnsupportedImageText("Range of input length should be [1, 200000]"));
        assertFalse(VisionFallbackSupport.matchesUnsupportedImageText(null));
        assertFalse(VisionFallbackSupport.matchesUnsupportedImageText(""));
    }

    @Test
    @DisplayName("异常识别：只认 400/415/422 且文案命中；其它状态码与非 HTTP 异常一律 false")
    void isUnsupportedImageError() {
        assertTrue(VisionFallbackSupport.isUnsupportedImageError(httpError(400, "Unexpected item type in content")));
        assertTrue(VisionFallbackSupport.isUnsupportedImageError(httpError(422, "image_url not supported")));
        assertTrue(VisionFallbackSupport.isUnsupportedImageError(httpError(415, "unsupported image")));
        assertFalse(VisionFallbackSupport.isUnsupportedImageError(httpError(500, "Unexpected item type in content")));
        assertFalse(VisionFallbackSupport.isUnsupportedImageError(httpError(400, "context length exceeded")));
        assertFalse(VisionFallbackSupport.isUnsupportedImageError(
                new IllegalStateException("Unexpected item type in content")));
    }

    @Test
    @DisplayName("兜底正则：未逐一登记的措辞也能识别（两种语序），且不误伤尺寸/下载类错误")
    void regexFallbackCoversUnregisteredWording() {
        assertTrue(VisionFallbackSupport.matchesUnsupportedImageText(
                "This model does not accept images in the request"), "不支持在前、图片在后");
        assertTrue(VisionFallbackSupport.matchesUnsupportedImageText(
                "model qwen-vl-max: multimodal input not support"), "图片在前、不支持在后");
        // 不误伤：尺寸限制 / 下载失败 都不能当成「不吃图」
        assertFalse(VisionFallbackSupport.matchesUnsupportedImageText(
                "The image length and width do not meet the model restrictions"));
        assertFalse(VisionFallbackSupport.matchesUnsupportedImageText("failed to download image from url"));
        // 否定守卫：图片格式/体积类错误（即使字样带了 unsupported image）也不能把模型记成「永远不吃图」
        assertFalse(VisionFallbackSupport.matchesUnsupportedImageText("unsupported image format: webp"));
        assertFalse(VisionFallbackSupport.matchesUnsupportedImageText("image too large, max 10MB"));
    }

    @Test
    @DisplayName("剥图副本：image_url 块被剔除、文本块保留（只剩单文本时折回字符串），且不改原请求体")
    void copyWithImagesStripped() {
        Map<String, Object> body = bodyWithImage();

        Map<String, Object> stripped = VisionFallbackSupport.copyWithImagesStripped(body);

        assertNotNull(stripped);
        assertEquals("看看这张图", messagesOf(stripped).get(0).get("content"),
                "剥完只剩单文本块 → 折回字符串，与注入前的原文一致（前缀缓存不抖）");
        // 原请求体不受影响
        List<?> originParts = (List<?>) messagesOf(body).get(0).get("content");
        assertEquals(2, originParts.size(), "原请求体不应被就地改写");
    }

    @Test
    @DisplayName("Anthropic 形态：content 里的 {type:image,source:...} 块也能剥（AnthropicClient 已将 image_url 转换）")
    void stripsAnthropicImageBlocks() {
        Map<String, Object> body = new HashMap<>();
        List<Map<String, Object>> messages = new ArrayList<>();
        Map<String, Object> user = new HashMap<>();
        user.put("role", "user");
        List<Object> parts = new ArrayList<>();
        parts.add(Map.of("type", "text", "text", "这张图是什么"));
        Map<String, Object> imageBlock = new HashMap<>();
        imageBlock.put("type", "image");
        imageBlock.put("source", Map.of("type", "base64", "media_type", "image/png", "data", "AAA"));
        parts.add(imageBlock);
        user.put("content", parts);
        messages.add(user);
        body.put("messages", messages);

        Map<String, Object> stripped = VisionFallbackSupport.copyWithImagesStripped(body);

        assertNotNull(stripped, "Anthropic 的 image/source 块必须能被识别（否则自动探测降级不生效）");
        assertEquals("这张图是什么", messagesOf(stripped).get(0).get("content"));
    }

    @Test
    @DisplayName("Ollama 形态：消息级 images 数组也能剥掉")
    void stripsOllamaMessageImages() {
        Map<String, Object> body = new HashMap<>();
        List<Map<String, Object>> messages = new ArrayList<>();
        Map<String, Object> user = new HashMap<>();
        user.put("role", "user");
        user.put("content", "这张图是什么");
        user.put("images", new ArrayList<>(List.of("AAA")));
        messages.add(user);
        body.put("messages", messages);

        Map<String, Object> stripped = VisionFallbackSupport.copyWithImagesStripped(body);

        assertNotNull(stripped);
        assertFalse(messagesOf(stripped).get(0).containsKey("images"));
        assertEquals("这张图是什么", messagesOf(stripped).get(0).get("content"), "content 保持纯文本");
    }

    @Test
    @DisplayName("剥图副本：本来就没图片块时返回 null（调用方据此判定「不是视觉问题」）")
    void copyWithImagesStrippedReturnsNullWhenNoImage() {
        Map<String, Object> body = new HashMap<>();
        List<Map<String, Object>> messages = new ArrayList<>();
        Map<String, Object> message = new HashMap<>();
        message.put("role", "user");
        message.put("content", "纯文本消息");
        messages.add(message);
        body.put("messages", messages);

        assertNull(VisionFallbackSupport.copyWithImagesStripped(body));
    }

    @Test
    @DisplayName("就地剥图：共享请求体剥离后不再带 image_url，且重复调用幂等")
    void stripImageBlocksFromMessages() {
        Map<String, Object> body = bodyWithImage();

        assertTrue(VisionFallbackSupport.stripImageBlocksFromMessages(body.get("messages")));
        assertEquals("看看这张图", messagesOf(body).get(0).get("content"));
        assertFalse(VisionFallbackSupport.stripImageBlocksFromMessages(body.get("messages")),
                "幂等：再剥一次没有改动应返回 false");
    }

    @Test
    @DisplayName("内存缓存：标记后命中；key 按 provider|endpoint|model 隔离，换模型/换 provider 不串")
    void cacheKeyScopedByProviderEndpointModel() {
        VisionFallbackSupport.markUnsupported("bailian", "https://e/chat", "auto");

        assertTrue(VisionFallbackSupport.isKnownUnsupported("bailian", "https://e/chat", "auto"));
        assertTrue(VisionFallbackSupport.isKnownUnsupported(" BAILIAN ", "https://E/CHAT", " Auto "),
                "大小写/空白不敏感");
        assertFalse(VisionFallbackSupport.isKnownUnsupported("bailian", "https://e/chat", "qwen4-max"),
                "换模型要重新探测");
        assertFalse(VisionFallbackSupport.isKnownUnsupported("deepseek", "https://e/chat", "auto"),
                "换 provider 要重新探测");
    }

    @Test
    @DisplayName("展示层松散索引：只给 provider + model 也能查到（能力接口拿不到 endpoint）")
    void looseIndexWorksWithoutEndpoint() {
        VisionFallbackSupport.markUnsupported("bailian", "https://e/chat", "deepseek-v4-pro");

        assertTrue(VisionFallbackSupport.isKnownUnsupported("bailian", "deepseek-v4-pro"));
        assertTrue(VisionFallbackSupport.isKnownUnsupported(" BAILIAN ", " DeepSeek-V4-Pro "));
        assertFalse(VisionFallbackSupport.isKnownUnsupported("bailian", "qwen4-max"));

        VisionFallbackSupport.clearCache();
        assertFalse(VisionFallbackSupport.isKnownUnsupported("bailian", "deepseek-v4-pro"),
                "clearCache 要同时清两份索引");
    }

    // ==================== 构造辅助 ====================

    private static WebClientResponseException httpError(int status, String body) {
        return WebClientResponseException.create(status, "error", HttpHeaders.EMPTY,
                body.getBytes(StandardCharsets.UTF_8), StandardCharsets.UTF_8);
    }

    private static Map<String, Object> bodyWithImage() {
        Map<String, Object> body = new HashMap<>();
        List<Map<String, Object>> messages = new ArrayList<>();
        Map<String, Object> user = new HashMap<>();
        user.put("role", "user");
        List<Object> parts = new ArrayList<>();
        parts.add(Map.of("type", "text", "text", "看看这张图"));
        parts.add(Map.of("type", "image_url", "image_url", Map.of("url", "data:image/png;base64,AAA")));
        user.put("content", parts);
        messages.add(user);
        body.put("messages", messages);
        return body;
    }

    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> messagesOf(Map<String, Object> body) {
        return (List<Map<String, Object>>) body.get("messages");
    }
}
