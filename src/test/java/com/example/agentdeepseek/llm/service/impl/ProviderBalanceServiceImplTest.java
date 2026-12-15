package com.example.agentdeepseek.llm.service.impl;

import com.example.agentdeepseek.llm.model.entity.ProviderConfig;
import com.example.agentdeepseek.llm.service.ProviderBalanceService;
import com.example.agentdeepseek.llm.support.AliyunBillingClient;
import com.example.agentdeepseek.llm.support.LLMClientManager;
import com.example.agentdeepseek.llm.support.LLMWebClientManager;
import com.example.agentdeepseek.llm.support.MiniMaxCodingPlanClient;
import com.example.agentdeepseek.llm.support.VolcengineBillingClient;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * 余额查询的失败路径测试（批次 7b 补）。
 *
 * <p>为什么不测成功路径：真实查询要打各平台签名接口，属外部依赖；
 * 而「不支持余额查询」和「Provider 不存在」这两条是用户天天会撞到的分支，
 * 文案直接影响用户能不能自己解决问题，必须锁住。</p>
 */
class ProviderBalanceServiceImplTest {

    private LLMClientManager llmClientManager;
    private ProviderBalanceService service;

    @BeforeEach
    void setUp() {
        llmClientManager = mock(LLMClientManager.class);
        service = new ProviderBalanceServiceImpl(
                llmClientManager,
                mock(LLMWebClientManager.class),
                new ObjectMapper(),
                mock(VolcengineBillingClient.class),
                mock(MiniMaxCodingPlanClient.class),
                mock(AliyunBillingClient.class));
    }

    @Test
    @DisplayName("Provider 不存在时给出明确提示，而不是抛空指针")
    void unknownProviderGivesClearMessage() {
        when(llmClientManager.getProviderConfig("ghost")).thenReturn(null);

        IllegalArgumentException ex = assertThrows(IllegalArgumentException.class,
                () -> service.queryBalance("ghost"));

        assertTrue(ex.getMessage().contains("不存在或未启用"), "实际文案：" + ex.getMessage());
    }

    @Test
    @DisplayName("平台不支持余额查询时，提示里要说明支持哪些平台")
    void unsupportedPlatformListsSupportedOnes() {
        ProviderConfig config = new ProviderConfig();
        config.setCode("some-custom");
        config.setBaseUrl("https://example.invalid");
        config.setRequestTemplate("custom");
        when(llmClientManager.getProviderConfig("some-custom")).thenReturn(config);

        IllegalArgumentException ex = assertThrows(IllegalArgumentException.class,
                () -> service.queryBalance("some-custom"));

        String msg = ex.getMessage();
        assertTrue(msg.contains("不支持余额"), "实际文案：" + msg);
        // 提示里列出可查询的平台，用户才知道该换哪个
        assertTrue(msg.contains("DeepSeek"), "应列出支持的平台，实际：" + msg);
    }
}