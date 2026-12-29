package com.example.agentdeepseek.llm.support;

import com.example.agentdeepseek.asset.support.FileVisionService;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 百炼 {@code auto} 加入视觉白名单的护栏（2026-12-21）。
 *
 * <p><b>为什么必须走型号名单（includeModels）而不是加关键词</b>：auto 这个名字里没有
 * vl / omni / plus，靠关键词放不进去；而把 auto 塞进关键词也没意义，它就是它自己。
 * includeModels 的优先级在 exclude 之后、关键词之前（见 {@link ModelCapabilityRules}）。</p>
 *
 * <p><b>依据</b>：Token Plan 实测 —— 把 64×64 纯色图发给 auto，模型答「红色」，用量里出现
 * {@code image_tokens: 66}。官方模型页只写「推理模型、文本生成」没写视觉，按实测放行
 * （否则保守拦截会把图挡在本地，用户永远发不出去）。</p>
 *
 * <p>⚠️ 前端 {@code provider-capability.ts} 持有同一份名单（离线兜底），改这里必须同步那里。</p>
 */
class BailianAutoVisionTest {

    @Test
    @DisplayName("auto：百炼系模板与历史别名都判定支持图片")
    void autoIsVisionCapableForBailianAliases() {
        assertTrue(FileVisionService.supportsVisionModel("bailian", "auto"));
        assertTrue(FileVisionService.supportsVisionModel("qwen", "auto"));
        assertTrue(FileVisionService.supportsVisionModel("dashscope", "auto"));
        assertTrue(FileVisionService.supportsVisionModel("tongyi", "auto"));
    }

    @Test
    @DisplayName("auto 的大小写与首尾空白不影响判定（模型名先归一小写）")
    void autoMatchIsCaseInsensitive() {
        assertTrue(FileVisionService.supportsVisionModel("bailian", " AUTO "));
    }

    @Test
    @DisplayName("回归：放行 auto 不得连带放宽同系列纯文本模型")
    void autoWhitelistDoesNotWidenTextOnlyModels() {
        assertFalse(FileVisionService.supportsVisionModel("bailian", "qwen3.7-max"));
        assertFalse(FileVisionService.supportsVisionModel("bailian", "qwen-max"));
        assertFalse(FileVisionService.supportsVisionModel("bailian", "deepseek-v4-pro"));
    }
}
