package com.example.agentdeepseek.chat.support;

import com.example.agentdeepseek.llm.support.LLMClient;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * 对话请求字段读取的行为护栏（批次 12d-2）。
 *
 * <p>这批方法原本长在 DeepSeekServiceImpl 里，靠反射测；搬到
 * {@link ChatRequestFields} 后变成 public static，直接调用即可。</p>
 */
class ChatRequestFieldsTest {

    @DisplayName("三个 token 读取方法：null 或非数字一律返回 0，数字原样返回")
    @Test
    void tokenReaders() {
        assertEquals(0, ChatRequestFields.readEstimatedPromptTokens(null));
        assertEquals(1234, ChatRequestFields.readEstimatedPromptTokens(Map.of("_estimatedPromptTokens", 1234)));
        assertEquals(0, ChatRequestFields.readEstimatedPromptTokens(Map.of("_estimatedPromptTokens", "x")));

        assertEquals(0, ChatRequestFields.readToolsRawTokens(null));
        assertEquals(88, ChatRequestFields.readToolsRawTokens(Map.of("_toolsRawTokens", 88)));

        assertEquals(0, ChatRequestFields.readRequestChars(null));
        assertEquals(4096, ChatRequestFields.readRequestChars(Map.of("_requestChars", 4096)));
    }

    @DisplayName("resolveProviderCode：从请求里的 _llmClient 取 providerCode，缺省返回 null")
    @Test
    void resolveProviderCode() {
        assertNull(ChatRequestFields.resolveProviderCode(null));
        assertNull(ChatRequestFields.resolveProviderCode(Map.of()));

        LLMClient client = mock(LLMClient.class);
        when(client.getProviderCode()).thenReturn("deepseek");
        assertEquals("deepseek", ChatRequestFields.resolveProviderCode(Map.of("_llmClient", client)));
    }

    @DisplayName("extractImageBlocks：非空 List 原样返回，空/缺失/非 List 一律空列表")
    @Test
    void extractImageBlocks() {
        List<Map<String, Object>> blocks = List.of(Map.of("type", "image"));
        assertSame(blocks, ChatRequestFields.extractImageBlocks(Map.of("_imageBlocks", blocks)));

        assertEquals(List.of(), ChatRequestFields.extractImageBlocks(Map.of("_imageBlocks", List.of())));
        assertEquals(List.of(), ChatRequestFields.extractImageBlocks(Map.of()));
        assertEquals(List.of(), ChatRequestFields.extractImageBlocks(Map.of("_imageBlocks", "not-a-list")));
    }

    @DisplayName("extractToolsJsonForFingerprint：无 tools 返回空串，有则取 toString")
    @Test
    void extractToolsJsonForFingerprint() {
        assertEquals("", ChatRequestFields.extractToolsJsonForFingerprint(new HashMap<>()));

        Map<String, Object> withTools = new HashMap<>();
        withTools.put("tools", List.of("a", "b"));
        assertEquals("[a, b]", ChatRequestFields.extractToolsJsonForFingerprint(withTools));
    }
}
