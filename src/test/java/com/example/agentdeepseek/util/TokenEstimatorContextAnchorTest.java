package com.example.agentdeepseek.util;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

/**
 * 「锚点 + 有符号增量」上下文计量护栏（2026-12-17，对齐 deepseek-harness token-meter）。
 *
 * <p><b>与旧口径的区别</b>：旧实现用「raw × 全局校准比率」做绝对值判断 —— 比率要同时
 * 拟合中文/代码/base64 等多种内容形态，还依赖「发送前估算按当前比率算」这个在
 * 延迟回放场景不成立的前提，最终被推到上限 3.0 锁死，表现为「真实 445K 却估成 1.44M
 * → 55% 触发压缩，压缩后显示 841K」。</p>
 *
 * <p><b>新口径</b>：绝对值只信最近一次真实 usage（锚点 prompt_tokens），启发式 raw 只用来
 * 算「相对锚点的有符号变化」——同一口径下尺度误差相消；压缩后 raw 变小，增量变负，
 * 估算立即回落。没有锚点或换平台时回退 raw × 比率（兜底，下一次真实请求就重建锚点）。</p>
 */
class TokenEstimatorContextAnchorTest {

    @AfterEach
    void cleanup() {
        // 静态状态：别把锚点留给其它用例
        TokenEstimator.resetCalibration();
    }

    @DisplayName("有锚点时：估算 = 锚点真实值 + 同口径 raw 增量（增长/压缩都对）")
    @Test
    void anchorPlusSignedDelta() {
        TokenEstimator.resetCalibration();
        // 事故现场锚点：raw=480,377，真实=445,513（同一次请求成对记下）
        TokenEstimator.rememberContextAnchor(930L, "ali", 480_377, 445_513);

        // 上下文没变：估算 == 锚点真实值
        assertEquals(445_513, TokenEstimator.measureContextTokens(930L, 480_377, "ali"));

        // 又涨了 1000 raw：估算同步 +1000
        assertEquals(446_513, TokenEstimator.measureContextTokens(930L, 481_377, "ali"));

        // 压缩后 raw 掉到 221,425：估算立刻回落到 186,561（而不是变大）
        assertEquals(186_561, TokenEstimator.measureContextTokens(930L, 221_425, "ali"));
    }

    @DisplayName("无锚点 / 换 Provider：回退 raw × 比率（不误用旧平台的锚点）")
    @Test
    void fallbackWithoutMatchingAnchor() {
        TokenEstimator.resetCalibration();
        // 无锚点：回退 applyRatio（默认比率 1.0）
        assertEquals(1_000, TokenEstimator.measureContextTokens(1L, 1_000, "ali"));

        TokenEstimator.rememberContextAnchor(2L, "ali", 480_377, 445_513);
        // 换平台：旧锚点不适用 → 回退
        int fromOtherProvider = TokenEstimator.measureContextTokens(2L, 480_377, "huoshan");
        assertEquals(480_377, fromOtherProvider);

        // 会话为 null 也不炸
        assertEquals(1_000, TokenEstimator.measureContextTokens(null, 1_000, "ali"));
        assertEquals(0, TokenEstimator.measureContextTokens(2L, 0, "ali"));
    }

    @DisplayName("锚点自检：真实÷raw 明显不合理的样本直接不记（防错位配对毒化）")
    @Test
    void abnormalAnchorRejected() {
        TokenEstimator.resetCalibration();
        TokenEstimator.rememberContextAnchor(3L, "ali", 1_000, 99_999); // 真值比率 99.999
        assertNull(TokenEstimator.contextAnchorOf(3L));

        TokenEstimator.rememberContextAnchor(3L, "ali", 0, 100);      // raw 非法
        assertNull(TokenEstimator.contextAnchorOf(3L));

        TokenEstimator.rememberContextAnchor(3L, "ali", 480_377, 445_513);
        assertEquals(445_513, TokenEstimator.contextAnchorOf(3L).promptTokens());
    }

    @DisplayName("展示口径：用锥点里的 base 快照做增量，与请求侧完整 raw 的瞬态部分解耦")
    @Test
    void displayUsesBaseSnapshot() {
        TokenEstimator.resetCalibration();
        // 完整 raw 480,377（含 latest_reminder 行 + 图片块），可持久化表面 base = 476,000
        TokenEstimator.rememberContextAnchor(940L, "ali", 480_377, 445_513, 476_000);

        // 展示端从 DB 重建出的 base 与快照一致 → 等于锚点真实值
        assertEquals(445_513, TokenEstimator.measureDisplayContextTokens(940L, 476_000, "ali"));
        // 压缩后 base 掉到 220,000 → 估算 = 445,513 - (476,000 - 220,000)
        assertEquals(189_513, TokenEstimator.measureDisplayContextTokens(940L, 220_000, "ali"));

        // 旧锥点没有 base 快照（老数据）→ 退回用完整 raw 当基准（不炸，偏差可接受）
        TokenEstimator.rememberContextAnchor(941L, "ali", 480_377, 445_513);
        assertEquals(445_513, TokenEstimator.measureDisplayContextTokens(941L, 480_377, "ali"));

        // 非法输入与无锥点兜底
        assertEquals(0, TokenEstimator.measureDisplayContextTokens(940L, 0, "ali"));
        assertEquals(1_000, TokenEstimator.measureDisplayContextTokens(1L, 1_000, "ali"));
    }

    @DisplayName("兜底分支对齐 harness：无锥点/请求头变更 → 固定启发式绝对值（不乘学得比率、不带增量）")
    @Test
    void fallbackIsFixedHeuristicNotLearnedRatio() {
        TokenEstimator.resetCalibration();
        // 学一个明显偏离 1 的比率（模拟中文密集会话学到 0.3）
        TokenEstimator.calibrateByRaw("ali", 100_000, 30_000);
        // 无锥点：兜底 = raw 本身，不被学得比率带偏（旧实现会返回 raw × 0.3）
        assertEquals(100_000, TokenEstimator.measureContextTokens(950L, 100_000, "ali"));
        assertEquals(90_000, TokenEstimator.measureDisplayContextTokens(950L, 90_000, "ali"));

        // 有锥点 + 同指纹：锥点 + 有符号增量
        String digest = TokenEstimator.envelopeDigest("ali", "model-a", java.util.List.of(java.util.Map.of("name", "tool")));
        TokenEstimator.rememberContextAnchor(951L, "ali", 100_000, 95_000, -1, digest);
        assertEquals(95_000, TokenEstimator.measureContextTokens(951L, 100_000, "ali", digest));
        assertEquals(96_000, TokenEstimator.measureContextTokens(951L, 101_000, "ali", digest));

        // 请求头变了（换模型 / 换工具集）→ 锥点作废，退回固定启发式绝对值（增量归零）
        String otherModel = TokenEstimator.envelopeDigest("ali", "model-b", java.util.List.of(java.util.Map.of("name", "tool")));
        assertEquals(100_000, TokenEstimator.measureContextTokens(951L, 100_000, "ali", otherModel));
        assertEquals(101_000, TokenEstimator.measureContextTokens(951L, 101_000, "ali", otherModel));
        String otherTools = TokenEstimator.envelopeDigest("ali", "model-a", java.util.List.of(java.util.Map.of("name", "tool2")));
        assertEquals(100_000, TokenEstimator.measureContextTokens(951L, 100_000, "ali", otherTools));

        // 指纹不传（null）时不做校验，仍可用锥点
        assertEquals(95_000, TokenEstimator.measureContextTokens(951L, 100_000, "ali"));
    }
}
