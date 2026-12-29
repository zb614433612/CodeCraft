package com.example.agentdeepseek.llm.support;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Base64;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 百炼媒体能力判定与端点推导测试。
 */
class BailianMediaSupportTest {

    private static final String TOKEN_PLAN_URL =
            "https://token-plan.cn-beijing.maas.aliyuncs.com/compatible-mode/v1";

    @Test
    void resolveNativeRootStripsCompatAndVersionSuffixes() {
        assertEquals("https://token-plan.cn-beijing.maas.aliyuncs.com",
                BailianMediaSupport.resolveNativeRoot(TOKEN_PLAN_URL));
        assertEquals("https://dashscope.aliyuncs.com",
                BailianMediaSupport.resolveNativeRoot("https://dashscope.aliyuncs.com/compatible-mode/v1/"));
        assertEquals("https://coding.dashscope.aliyuncs.com",
                BailianMediaSupport.resolveNativeRoot("https://coding.dashscope.aliyuncs.com/v1"));
        assertEquals("https://dashscope.aliyuncs.com",
                BailianMediaSupport.resolveNativeRoot("https://dashscope.aliyuncs.com/api/v1"));
        assertEquals("https://token-plan.maas.qianwenaiapi.com",
                BailianMediaSupport.resolveNativeRoot("https://token-plan.maas.qianwenaiapi.com/compatible-mode/v1"));
        assertEquals("https://dashscope.aliyuncs.com",
                BailianMediaSupport.resolveNativeRoot(
                        "https://dashscope.aliyuncs.com/compatible-mode/v1/chat/completions"));
        // 空值回退默认 baseUrl
        assertEquals("https://dashscope.aliyuncs.com", BailianMediaSupport.resolveNativeRoot(""));
    }

    @Test
    void resolveApiV1BaseAppendsApiPrefix() {
        assertEquals("https://token-plan.cn-beijing.maas.aliyuncs.com/api/v1",
                BailianMediaSupport.resolveApiV1Base(TOKEN_PLAN_URL));
    }

    @Test
    void officialHostDetectionIsBoundaryAware() {
        assertTrue(BailianMediaSupport.isBailianOfficialHost("dashscope.aliyuncs.com"));
        assertTrue(BailianMediaSupport.isBailianOfficialHost("token-plan.cn-beijing.maas.aliyuncs.com"));
        assertTrue(BailianMediaSupport.isBailianOfficialHost("token-plan.maas.qianwenaiapi.com"));
        assertFalse(BailianMediaSupport.isBailianOfficialHost("fakealiyuncs.com"));
        assertFalse(BailianMediaSupport.isBailianOfficialHost("evilqianwenaiapi.com"));
        assertFalse(BailianMediaSupport.isBailianOfficialHost("api.openai.com"));
        assertFalse(BailianMediaSupport.isBailianOfficialHost(""));
    }

    @Test
    void removeUnsupportedMediaToolsOnlyAffectsMediaTools() {
        List<String> tools = new ArrayList<>(List.of(
                "file_explorer", BailianMediaSupport.IMAGE_TOOL, "command", BailianMediaSupport.VIDEO_TOOL));
        // manager=null → 无法判定为百炼 → 两个媒体工具都应被剔除
        int removed = BailianMediaSupport.removeUnsupportedMediaTools(tools, null, "deepseek");
        assertEquals(2, removed);
        assertFalse(tools.contains(BailianMediaSupport.IMAGE_TOOL));
        assertFalse(tools.contains(BailianMediaSupport.VIDEO_TOOL));
        assertTrue(tools.contains("file_explorer"));
        assertTrue(tools.contains("command"));
    }

    @Test
    void isMediaToolMatchesOnlyKnownNames() {
        assertTrue(BailianMediaSupport.isMediaTool("image_generate"));
        assertTrue(BailianMediaSupport.isMediaTool(" VIDEO_GENERATE "));
        assertFalse(BailianMediaSupport.isMediaTool("web_search"));
        assertFalse(BailianMediaSupport.isMediaTool(null));
    }

    @Test
    void imageMimeDetectionAndDataUri() {
        byte[] png = Base64.getDecoder().decode(
                "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVR42mP8z8BQDwAEhQGAhKmMIQAAAABJRU5ErkJggg==");
        assertEquals("image/png", BailianMediaSupport.detectImageMime(png));
        String uri = BailianMediaSupport.toImageDataUri(png);
        assertTrue(uri.startsWith("data:image/png;base64,"));
        assertEquals(".png", BailianMediaSupport.imageExtension("image/png"));
        assertNull(BailianMediaSupport.detectImageMime(new byte[]{1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12}));
        assertThrows(IllegalArgumentException.class,
                () -> BailianMediaSupport.toImageDataUri(new byte[]{1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12}));
    }
}
