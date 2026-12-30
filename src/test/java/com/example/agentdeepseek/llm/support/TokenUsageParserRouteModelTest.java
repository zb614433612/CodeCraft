package com.example.agentdeepseek.llm.support;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;

/**
 * 响应实际模型与图片 token 的解析回归（2026-12-30 auto 换池可观测）。
 *
 * <p>背景：百炼 Token Plan 的 {@code auto} 由平台按任务复杂度在 经济/均衡/性能 之间自动选档，
 * 而官方文档明确「缓存数据存在模型间隔离，不会共享」——换档那一发整段前缀按未命中重新 prefill
 * （实测 54 万 token / TTFB 33 秒）。此前日志只印请求下发的 {@code 模型=auto}，
 * 使「换池」与「上下文被改写」两类断裂在日志里长得一模一样，只能靠猜。</p>
 *
 * <p>本测试锁定：① usage 帧里的 {@code model} 与 {@code prompt_tokens_details.image_tokens}
 * 能被解析出来；② 只有正文帧带 model 时也能跨帧补齐（usage 帧不保证回 model）。</p>
 */
class TokenUsageParserRouteModelTest {

    private TokenUsageParser parser() {
        // 第三参数传 null：resolvePricingMode 会安全降级为 TOKEN，不影响本测试的解析断言
        return new TokenUsageParser(new ObjectMapper(), new TokenPricingConfig(), null);
    }

    @Test
    @DisplayName("usage 帧带 model 与 image_tokens：两者都应解析进快照")
    void parsesResponseModelAndImageTokens() {
        TokenUsageParser.UsageSnapshot snap = parser().parseFrame(null,
                "{\"model\":\"qwen3.8-flash\",\"usage\":{\"prompt_tokens\":542404,"
                        + "\"completion_tokens\":556,\"total_tokens\":542960,"
                        + "\"prompt_tokens_details\":{\"cached_tokens\":0,"
                        + "\"image_tokens\":1440,\"text_tokens\":540964}}}",
                TokenUsageParser.PROTOCOL_OPENAI);

        assertNotNull(snap, "带 usage 的帧必须解析出快照");
        assertEquals("qwen3.8-flash", snap.getResponseModel(), "响应实际模型必须被记录（判断是否换档）");
        assertEquals(1440, snap.getImageTokens(), "图片 token 应与文本 token 分开统计");
        assertEquals(0, snap.getCacheHitTokens(), "cached_tokens=0 即整段未命中");
    }

    @Test
    @DisplayName("usage 帧不带 model：从更早的正文帧跨帧继承，不能被冲成 null")
    void inheritsResponseModelFromEarlierFrame() {
        TokenUsageParser p = parser();

        // 第一帧：只有 model、没有 usage（流式正文帧的典型形态）
        TokenUsageParser.UsageSnapshot afterText = p.parseFrame(null,
                "{\"model\":\"qwen4-max\",\"choices\":[{\"delta\":{\"content\":\"好\"}}]}",
                TokenUsageParser.PROTOCOL_OPENAI);
        assertNull(afterText, "没有 usage 的帧不应凭空造出快照");

        // 第二帧：带 usage 但不带 model → 必须从上一帧补进来
        TokenUsageParser.UsageSnapshot finalSnap = p.parseFrame(withModel("qwen4-max"),
                "{\"usage\":{\"prompt_tokens\":1000,\"completion_tokens\":20,\"total_tokens\":1020,"
                        + "\"prompt_tokens_details\":{\"cached_tokens\":800}}}",
                TokenUsageParser.PROTOCOL_OPENAI);

        assertNotNull(finalSnap);
        assertEquals("qwen4-max", finalSnap.getResponseModel(),
                "usage 帧缺 model 时应继承已累积快照里的值");
        assertEquals(800, finalSnap.getCacheHitTokens());
    }

    @Test
    @DisplayName("两帧都没有 model：留空而不是报错（Provider 未回该字段时不影响记账）")
    void toleratesProviderWithoutModelField() {
        TokenUsageParser.UsageSnapshot snap = parser().parseFrame(null,
                "{\"usage\":{\"prompt_tokens\":100,\"completion_tokens\":5,\"total_tokens\":105}}",
                TokenUsageParser.PROTOCOL_OPENAI);

        assertNotNull(snap, "缺 model 不应影响用量解析本身");
        assertNull(snap.getResponseModel(), "拿不到就留空，不能编一个");
        assertEquals(0, snap.getImageTokens(), "非多模态响应没有 image_tokens，应为 0");
    }

    /** 造一个只带 model 的已累积快照，模拟「正文帧先到、usage 帧后到」 */
    private static TokenUsageParser.UsageSnapshot withModel(String model) {
        TokenUsageParser.UsageSnapshot previous = new TokenUsageParser.UsageSnapshot();
        previous.setResponseModel(model);
        previous.setPromptTokens(900);
        return previous;
    }
}
