package com.example.agentdeepseek.llm.service.impl;

import com.example.agentdeepseek.llm.model.dto.QuickAskCommand;
import com.example.agentdeepseek.llm.model.entity.ProviderConfig;
import com.example.agentdeepseek.llm.model.vo.QuickAskResultVO;
import com.example.agentdeepseek.llm.model.vo.QuickAskUsageVO;
import com.example.agentdeepseek.llm.support.LLMClient;
import com.example.agentdeepseek.llm.support.LLMClientManager;
import com.example.agentdeepseek.llm.support.TokenUsageParser;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * {@code LlmQuickAskServiceImpl} 单测（05 §10.1 第 3 个新类 / V5-07）。
 */
class LlmQuickAskServiceImplTest {

    private LLMClientManager manager;
    private LLMClient client;
    private TokenUsageParser parser;
    private LlmQuickAskServiceImpl service;

    @BeforeEach
    void setUp() {
        manager = mock(LLMClientManager.class);
        client = mock(LLMClient.class);
        parser = mock(TokenUsageParser.class);
        service = new LlmQuickAskServiceImpl(manager, parser);
    }

    private QuickAskCommand cmd() {
        QuickAskCommand c = new QuickAskCommand();
        c.setSystemPrompt("sys");
        c.setUserText("在吗");
        return c;
    }

    private void wireOk() {
        when(manager.getFirstProviderCode()).thenReturn("deepseek");
        when(manager.getDefaultModel("deepseek")).thenReturn("deepseek-v4-pro");
        when(manager.resolveClientByCode("deepseek")).thenReturn(client);
        when(client.buildRequestBody(any(), anyString(), any(), anyString(), org.mockito.ArgumentMatchers.eq(false),
                org.mockito.ArgumentMatchers.isNull())).thenReturn(new java.util.HashMap<>());
        when(client.blockingChat(any(), any())).thenReturn("{\"choices\":[{\"message\":{\"content\":\"在的\"}}]}");
        when(client.getUsageProtocol()).thenReturn("openai");
        when(client.extractContentFromBlockingResponse(anyString())).thenReturn(" 在的 ");
    }

    @Test
    @DisplayName("① 无 provider → success=false, error=NO_PROVIDER（不抛）")
    void noProvider() {
        when(manager.getFirstProviderCode()).thenReturn(null);
        QuickAskResultVO vo = service.ask(cmd());
        assertFalse(vo.isSuccess());
        assertEquals("NO_PROVIDER", vo.getError());
    }

    @Test
    @DisplayName("①-b provider 无默认模型也按 NO_PROVIDER")
    void noDefaultModel() {
        when(manager.getFirstProviderCode()).thenReturn("deepseek");
        when(manager.getDefaultModel("deepseek")).thenReturn("  ");
        QuickAskResultVO vo = service.ask(cmd());
        assertEquals("NO_PROVIDER", vo.getError());
    }

    @Test
    @DisplayName("② blockingChat 抛异常 → UPSTREAM_ERROR，且不外抛")
    void upstreamErrorNotThrown() {
        wireOk();
        when(client.blockingChat(any(), any())).thenThrow(new RuntimeException("connection refused"));
        QuickAskResultVO vo = service.ask(cmd());
        assertFalse(vo.isSuccess());
        assertEquals("UPSTREAM_ERROR", vo.getError());
    }

    @Test
    @DisplayName("②-b 超时异常 → TIMEOUT")
    void timeoutMapped() {
        wireOk();
        when(client.blockingChat(any(), any())).thenThrow(new RuntimeException("request timeout after 8000ms"));
        QuickAskResultVO vo = service.ask(cmd());
        assertEquals("TIMEOUT", vo.getError());
    }

    @Test
    @DisplayName("③ max_tokens 写入请求体；④ 请求体不含 tools")
    @SuppressWarnings("unchecked")
    void maxTokensWrittenAndNoTools() {
        when(manager.getFirstProviderCode()).thenReturn("deepseek");
        when(manager.getDefaultModel("deepseek")).thenReturn("m1");
        when(manager.resolveClientByCode("deepseek")).thenReturn(client);
        Map<String, Object> body = new java.util.HashMap<>();
        when(client.buildRequestBody(any(), anyString(), any(), anyString(),
                org.mockito.ArgumentMatchers.eq(false), org.mockito.ArgumentMatchers.isNull())).thenReturn(body);
        when(client.blockingChat(any(), any())).thenReturn("{}");
        when(client.extractContentFromBlockingResponse(anyString())).thenReturn("hi");

        QuickAskCommand c = cmd();
        c.setMaxTokens(123);
        service.ask(c);

        assertEquals(123, body.get("max_tokens"));
        assertFalse(body.containsKey("tools"), "请求体不得带 tools（桌宠不能调工具）");
        // 第 6 个参数（tools）必须恒为 null
        org.mockito.Mockito.verify(client).buildRequestBody(any(), anyString(), any(), anyString(),
                org.mockito.ArgumentMatchers.eq(false), org.mockito.ArgumentMatchers.isNull());
    }

    @Test
    @DisplayName("⑤ 空回复 → EMPTY_REPLY")
    void emptyReply() {
        wireOk();
        when(client.extractContentFromBlockingResponse(anyString())).thenReturn("   ");
        QuickAskResultVO vo = service.ask(cmd());
        assertEquals("EMPTY_REPLY", vo.getError());
    }

    @Test
    @DisplayName("⑥ 成功路径返回同域 usage 快照（QuickAskUsageVO）")
    void successCarriesUsage() {
        wireOk();
        TokenUsageParser.UsageSnapshot snap = new TokenUsageParser.UsageSnapshot();
        when(parser.parseFrame(org.mockito.ArgumentMatchers.isNull(), anyString(), anyString())).thenReturn(snap);
        QuickAskUsageVO usage = new QuickAskUsageVO();
        usage.setPromptTokens(10);
        usage.setCompletionTokens(2);
        usage.setTotalTokens(12);
        when(parser.toQuickAskUsage(anyString(), anyString(), any(), any())).thenReturn(usage);

        QuickAskResultVO vo = service.ask(cmd());

        assertTrue(vo.isSuccess());
        assertEquals("在的", vo.getContent());
        assertEquals("deepseek", vo.getProvider());
        assertEquals("deepseek-v4-pro", vo.getModel());
        assertNotNull(vo.getUsage());
        assertEquals(12, vo.getUsage().getTotalTokens());
    }

    @Test
    @DisplayName("⑦ 无 usage（parseFrame 返回 null）时 usage=null，但正文照常返回")
    void noUsageStillOk() {
        wireOk();
        when(parser.parseFrame(any(), anyString(), anyString())).thenReturn(null);
        QuickAskResultVO vo = service.ask(cmd());
        assertTrue(vo.isSuccess());
        assertNull(vo.getUsage());
    }

    @Test
    @DisplayName("⑧ userText 为空 → BAD_REQUEST")
    void emptyUserText() {
        QuickAskCommand c = cmd();
        c.setUserText("   ");
        assertEquals("BAD_REQUEST", service.ask(c).getError());
    }

    /** 给指定 provider 接上客户端与模型（第一个 provider 不 stub → 走错分支会直接 NO_PROVIDER） */
    private void wireProvider(String provider, String defaultModel) {
        when(manager.getProviderConfig(provider)).thenReturn(new ProviderConfig());
        when(manager.getDefaultModel(provider)).thenReturn(defaultModel);
        when(manager.resolveClientByCode(provider)).thenReturn(client);
        when(client.buildRequestBody(any(), anyString(), any(), anyString(), org.mockito.ArgumentMatchers.eq(false),
                org.mockito.ArgumentMatchers.isNull())).thenReturn(new java.util.HashMap<>());
        when(client.blockingChat(any(), any())).thenReturn("{\"choices\":[{\"message\":{\"content\":\"在的\"}}]}");
        when(client.getUsageProtocol()).thenReturn("openai");
        when(client.extractContentFromBlockingResponse(anyString())).thenReturn("在的");
    }

    @Test
    @DisplayName("⑨ 指定 Provider（已启用）→ 用它，而不是第一个 Provider；模型用它的默认模型")
    void explicitProviderUsed() {
        wireProvider("bailian", "qwen-max");
        QuickAskCommand c = cmd();
        c.setProvider(" bailian ");          // 前后空白要 trim

        QuickAskResultVO vo = service.ask(c);

        assertTrue(vo.isSuccess());
        assertEquals("bailian", vo.getProvider());
        assertEquals("qwen-max", vo.getModel());
        org.mockito.Mockito.verify(manager).getDefaultModel("bailian");
        org.mockito.Mockito.verify(manager, org.mockito.Mockito.never()).getFirstProviderCode();
    }

    @Test
    @DisplayName("⑩ 指定模型 → 覆盖该 Provider 的默认模型")
    void explicitModelUsed() {
        wireProvider("bailian", "qwen-max");
        QuickAskCommand c = cmd();
        c.setProvider("bailian");
        c.setModel(" qwen-plus ");

        QuickAskResultVO vo = service.ask(c);

        assertTrue(vo.isSuccess());
        assertEquals("qwen-plus", vo.getModel());
        org.mockito.Mockito.verify(manager, org.mockito.Mockito.never()).getDefaultModel("bailian");
    }

    @Test
    @DisplayName("⑪ 指定 Provider 未启用/已删除 → 回退到第一个可用 Provider（行为同改动前）")
    void unknownProviderFallsBack() {
        when(manager.getProviderConfig("ghost")).thenReturn(null);
        when(manager.getFirstProviderCode()).thenReturn("deepseek");
        when(manager.getDefaultModel("deepseek")).thenReturn("deepseek-v4-pro");
        when(manager.resolveClientByCode("deepseek")).thenReturn(client);
        when(client.buildRequestBody(any(), anyString(), any(), anyString(), org.mockito.ArgumentMatchers.eq(false),
                org.mockito.ArgumentMatchers.isNull())).thenReturn(new java.util.HashMap<>());
        when(client.blockingChat(any(), any())).thenReturn("{}");
        when(client.getUsageProtocol()).thenReturn("openai");
        when(client.extractContentFromBlockingResponse(anyString())).thenReturn("在的");

        QuickAskCommand c = cmd();
        c.setProvider("ghost");
        c.setModel("ghost-model");

        QuickAskResultVO vo = service.ask(c);

        assertTrue(vo.isSuccess());
        assertEquals("deepseek", vo.getProvider());
        assertEquals("deepseek-v4-pro", vo.getModel());
    }

    @Test
    @DisplayName("⑫ 模型串全是空白 → 当作未指定，用默认模型")
    void blankModelFallsBackToDefault() {
        wireProvider("bailian", "qwen-max");
        QuickAskCommand c = cmd();
        c.setProvider("bailian");
        c.setModel("   ");

        assertEquals("qwen-max", service.ask(c).getModel());
    }
}
