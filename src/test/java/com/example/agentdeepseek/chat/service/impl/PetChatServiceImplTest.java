package com.example.agentdeepseek.chat.service.impl;

import com.example.agentdeepseek.chat.model.dto.PetChatRequest;
import com.example.agentdeepseek.chat.model.vo.PetChatResponseVO;
import com.example.agentdeepseek.cost.model.entity.LlmTokenUsage;
import com.example.agentdeepseek.cost.service.TokenUsageService;
import com.example.agentdeepseek.llm.model.dto.QuickAskCommand;
import com.example.agentdeepseek.llm.model.vo.QuickAskResultVO;
import com.example.agentdeepseek.llm.model.vo.QuickAskUsageVO;
import com.example.agentdeepseek.llm.service.LlmQuickAskService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * {@code PetChatServiceImpl} 单测（05 §10.1 第 2 个新类 / V5-06）。
 */
class PetChatServiceImplTest {

    private LlmQuickAskService llmQuickAskService;
    private TokenUsageService tokenUsageService;
    private PetChatServiceImpl service;

    @BeforeEach
    void setUp() {
        llmQuickAskService = mock(LlmQuickAskService.class);
        tokenUsageService = mock(TokenUsageService.class);
        service = new PetChatServiceImpl(llmQuickAskService, tokenUsageService);
    }

    private QuickAskResultVO ok(String content) {
        QuickAskResultVO res = new QuickAskResultVO();
        res.setSuccess(true);
        res.setContent(content);
        res.setProvider("deepseek");
        res.setModel("deepseek-v4-pro");
        QuickAskUsageVO usage = new QuickAskUsageVO();
        usage.setPromptTokens(142);
        usage.setCompletionTokens(16);
        usage.setTotalTokens(158);
        res.setUsage(usage);
        return res;
    }

    private PetChatRequest req(String text) {
        PetChatRequest r = new PetChatRequest();
        r.setText(text);
        r.setScene("chat");
        return r;
    }

    @Test
    @DisplayName("① 成功 → 记 1 条 LlmTokenUsage（turnId=pet:chat、conversationId=null）")
    void successRecordsUsage() {
        when(llmQuickAskService.ask(any())).thenReturn(ok("在的，随时叫我～"));

        PetChatResponseVO vo = service.chat(req("在吗"));

        assertFalse(vo.isDegraded());
        assertEquals("在的，随时叫我～", vo.getReply());
        assertEquals(142, vo.getTokens().getPrompt());

        ArgumentCaptor<LlmTokenUsage> captor = ArgumentCaptor.forClass(LlmTokenUsage.class);
        verify(tokenUsageService, times(1)).recordUsage(captor.capture());
        LlmTokenUsage e = captor.getValue();
        assertEquals("pet:chat", e.getTurnId());
        assertEquals(null, e.getConversationId());
        assertEquals(0, e.getIteration());
        assertEquals(null, e.getMessageId());
        assertEquals("deepseek", e.getProvider());
        assertEquals(158, e.getTotalTokens());
    }

    @Test
    @DisplayName("② proactive 场景 → turnId=pet:proactive")
    void proactiveTurnId() {
        when(llmQuickAskService.ask(any())).thenReturn(ok("主人回来啦～"));
        PetChatRequest r = req("随便说说");
        r.setScene("proactive");

        service.chat(r);

        ArgumentCaptor<LlmTokenUsage> captor = ArgumentCaptor.forClass(LlmTokenUsage.class);
        verify(tokenUsageService).recordUsage(captor.capture());
        assertEquals("pet:proactive", captor.getValue().getTurnId());
    }

    @Test
    @DisplayName("③ degraded 5 种情形都不记账")
    void degradedNeverRecords() {
        for (String reason : new String[]{"NO_PROVIDER", "TIMEOUT", "EMPTY_REPLY", "UPSTREAM_ERROR", null}) {
            when(llmQuickAskService.ask(any())).thenReturn(QuickAskResultVO.fail(reason, null, null, 10L));
            PetChatResponseVO vo = service.chat(req("在吗"));
            assertTrue(vo.isDegraded(), "应降级: " + reason);
            assertEquals("", vo.getReply());
        }
        // 门面返回 null 也算降级
        when(llmQuickAskService.ask(any())).thenReturn(null);
        assertTrue(service.chat(req("在吗")).isDegraded());

        verify(tokenUsageService, never()).recordUsage(any());
    }

    @Test
    @DisplayName("④ 无 provider → reason=NO_PROVIDER（直接透传）")
    void noProviderReason() {
        when(llmQuickAskService.ask(any())).thenReturn(QuickAskResultVO.fail("NO_PROVIDER", null, null, 3L));
        PetChatResponseVO vo = service.chat(req("在吗"));
        assertEquals("NO_PROVIDER", vo.getReason());
    }

    @Test
    @DisplayName("⑤ 回复 >60 字被截断 + …")
    void longReplyTruncated() {
        String longText = "字".repeat(80);
        when(llmQuickAskService.ask(any())).thenReturn(ok(longText));

        PetChatResponseVO vo = service.chat(req("说点长的"));

        assertEquals(61, vo.getReply().length());
        assertTrue(vo.getReply().endsWith("…"));
    }

    @Test
    @DisplayName("⑥ history 超 20 条被截到最近 20 条")
    void historyTrimmedTo20() {
        when(llmQuickAskService.ask(any())).thenReturn(ok("好"));
        PetChatRequest r = req("在吗");
        List<PetChatRequest.PetChatTurn> hist = new ArrayList<>();
        for (int i = 0; i < 30; i++) {
            PetChatRequest.PetChatTurn t = new PetChatRequest.PetChatTurn();
            t.setRole(i % 2 == 0 ? "user" : "pet");
            t.setText("m" + i);
            hist.add(t);
        }
        r.setHistory(hist);

        service.chat(r);

        ArgumentCaptor<QuickAskCommand> captor = ArgumentCaptor.forClass(QuickAskCommand.class);
        verify(llmQuickAskService).ask(captor.capture());
        assertEquals(20, captor.getValue().getHistory().size());
        assertEquals("m10", captor.getValue().getHistory().get(0).getContent());
        assertEquals("m29", captor.getValue().getHistory().get(19).getContent());
        // system prompt 必须带 01 §6.8 的关键约束
        assertNotNull(captor.getValue().getSystemPrompt());
        assertTrue(captor.getValue().getSystemPrompt().contains("60 字"));
        assertTrue(captor.getValue().getSystemPrompt().contains("不要输出代码块"));
    }

    @Test
    @DisplayName("⑦ 无 usage 时不落记录（不造 0 值脏数据）")
    void noUsageNoRecord() {
        QuickAskResultVO res = ok("嗯");
        res.setUsage(null);
        when(llmQuickAskService.ask(any())).thenReturn(res);

        PetChatResponseVO vo = service.chat(req("在吗"));

        assertFalse(vo.isDegraded());
        verify(tokenUsageService, never()).recordUsage(any());
    }

    @Test
    @DisplayName("⑧ 服务层永不抛异常（门面抛异常也转 degraded）")
    void neverThrows() {
        when(llmQuickAskService.ask(any())).thenThrow(new IllegalStateException("boom"));
        PetChatResponseVO vo = service.chat(req("在吗"));
        assertTrue(vo.isDegraded());
        assertEquals("UPSTREAM_ERROR", vo.getReason());
    }

    @Test
    @DisplayName("⑨ text 超 200 字被截断后再发")
    void textTruncated() {
        when(llmQuickAskService.ask(any())).thenReturn(ok("好"));
        service.chat(req("字".repeat(300)));
        ArgumentCaptor<QuickAskCommand> captor = ArgumentCaptor.forClass(QuickAskCommand.class);
        verify(llmQuickAskService).ask(captor.capture());
        assertEquals(200, captor.getValue().getUserText().length());
    }

    @Test
    @DisplayName("⑩ 桌宠设置选中的 provider / model 透传到快速问答命令")
    void providerAndModelForwarded() {
        when(llmQuickAskService.ask(any())).thenReturn(ok("好"));
        PetChatRequest r = req("在吗");
        r.setProvider("bailian");
        r.setModel("qwen-max");

        service.chat(r);

        ArgumentCaptor<QuickAskCommand> captor = ArgumentCaptor.forClass(QuickAskCommand.class);
        verify(llmQuickAskService).ask(captor.capture());
        assertEquals("bailian", captor.getValue().getProvider());
        assertEquals("qwen-max", captor.getValue().getModel());
    }

    @Test
    @DisplayName("⑪ 未选模型（provider/model 为空）→ 命令里也是 null（后端沿用默认）")
    void providerModelAbsentStaysNull() {
        when(llmQuickAskService.ask(any())).thenReturn(ok("好"));

        service.chat(req("在吗"));

        ArgumentCaptor<QuickAskCommand> captor = ArgumentCaptor.forClass(QuickAskCommand.class);
        verify(llmQuickAskService).ask(captor.capture());
        assertEquals(null, captor.getValue().getProvider());
        assertEquals(null, captor.getValue().getModel());
    }
}
