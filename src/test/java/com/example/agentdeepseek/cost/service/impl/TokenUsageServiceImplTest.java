package com.example.agentdeepseek.cost.service.impl;

import com.example.agentdeepseek.llm.support.TokenPricingConfig;
import com.example.agentdeepseek.llm.support.pricing.PeakPeriodPolicy;
import com.example.agentdeepseek.cost.mapper.LlmTokenUsageMapper;
import com.example.agentdeepseek.cost.model.entity.LlmTokenUsage;
import com.example.agentdeepseek.cost.model.vo.TokenUsageSummaryVO;
import com.example.agentdeepseek.conversation.mapper.ConversationMapper;
import com.example.agentdeepseek.llm.support.TokenUsageParser;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * 成本统计服务单元测试（批次 2 补齐，对应 7.4 DoD 的「单元测试」层）。
 *
 * <p>只覆盖「不依赖真实计价配置就能确定的行为」：</p>
 * <ul>
 *   <li>查询失败不能把异常抛给调用方 —— 成本看板是观测旁路，DB 抖动不该让页面 500；</li>
 *   <li>缓存命中率的口径（无数据时必须是 -1，而不是 0）；</li>
 *   <li>费用结构不可用时的显式标记（避免前端画出全 0 的假结构）；</li>
 *   <li>门面方法的空值防护与转发。</li>
 * </ul>
 *
 * <p>不在这里测的：三段费用拆分的具体金额（依赖 ProviderRegistry 静态档案与单价表，
 * 属于配置密集型场景，用集成测试或看板对账更合适；硬 mock 出来的断言容易变成
 * 「实现怎么写我就怎么断」，反而失去护栏价值）。</p>
 */
@ExtendWith(MockitoExtension.class)
class TokenUsageServiceImplTest {

    @Mock
    private LlmTokenUsageMapper usageMapper;

    @Mock
    private ConversationMapper conversationMapper;

    @Mock
    private TokenPricingConfig pricingConfig;

    @Mock
    private TokenUsageParser tokenUsageParser;

    @Mock
    private PeakPeriodPolicy peakPeriodPolicy;

    @InjectMocks
    private TokenUsageServiceImpl service;

    @Test
    @DisplayName("summarizeByConversation 抛异常时：降级返回空 VO，不把异常抛给调用方")
    void summaryFallsBackToEmptyVoWhenQueryFails() {
        when(usageMapper.summarizeByConversation(9L)).thenThrow(new RuntimeException("db down"));
        when(usageMapper.selectByConversationId(9L)).thenReturn(List.of());
        when(usageMapper.summarizeBreakdownByConversation(9L)).thenReturn(List.of());

        TokenUsageSummaryVO vo = service.summary("today", 9L);

        assertNotNull(vo, "查询失败也必须返回非空 VO，否则成本看板会 500");
        assertEquals(0L, vo.getRequestCount());
        assertEquals(-1d, vo.getCacheHitRate(), 0.000001d,
                "没有缓存数据时命中率必须是 -1（无数据），不能是 0（0 会显示成 0% 命中）");
        assertFalse(vo.isBreakdownAvailable(), "无单价配置时必须显式标记费用结构不可用");
    }

    @Test
    @DisplayName("缓存命中率口径：hit / (hit + miss)")
    void summaryComputesCacheHitRate() {
        TokenUsageSummaryVO raw = new TokenUsageSummaryVO();
        raw.setRequestCount(2L);
        raw.setCacheHitTokens(30L);
        raw.setCacheMissTokens(70L);
        raw.setTotalTokens(200L);
        when(usageMapper.summarizeByConversation(7L)).thenReturn(raw);
        when(usageMapper.selectByConversationId(7L)).thenReturn(List.of());
        when(usageMapper.summarizeBreakdownByConversation(7L)).thenReturn(List.of());

        TokenUsageSummaryVO vo = service.summary("today", 7L);

        assertEquals(0.3d, vo.getCacheHitRate(), 0.000001d);
        assertEquals(30L, vo.getCacheHitTokens(), "原始 token 数应原样保留");
        assertFalse(vo.isBreakdownAvailable());
    }

    @Test
    @DisplayName("门面方法：空参数直接返回，不触碰数据访问层")
    void facadeGuardsNullArguments() {
        assertNull(service.latestUsage(null));
        assertEquals(0, service.deleteByConversationId(null));

        verifyNoInteractions(usageMapper);
    }

    @Test
    @DisplayName("recordUsage：转发到 insert，不做额外加工")
    void recordUsageDelegatesToInsert() {
        LlmTokenUsage usage = new LlmTokenUsage();
        usage.setConversationId(1L);
        usage.setTotalTokens(100);

        service.recordUsage(usage);

        verify(usageMapper).insert(usage);
    }

    @Test
    @DisplayName("recordUsageWithoutTurn：走降级通道")
    void recordUsageWithoutTurnDelegatesToFallback() {
        LlmTokenUsage usage = new LlmTokenUsage();
        usage.setConversationId(1L);

        service.recordUsageWithoutTurn(usage);

        verify(usageMapper).insertWithoutTurn(usage);
    }
}