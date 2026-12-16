package com.example.agentdeepseek.util;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 「按 provider 学习的字符→token 系数」与会话请求画像的护栏（2026-12-16 口径统一）。
 *
 * <p><b>为什么必须钉住</b>：字符系数是「usage 帧丢失时兜底观测」与「显示端估算」的唯一换算依据。
 * 之前全校写死 0.425（从「火山+中文」样本量出来的），换到阿里百炼（英文/代码为主内容，
 * 实测 1,302,948 字符 → 308,405 tokens，系数 0.237）后：
 * <ul>
 *   <li>显示端把真实 308K 的上下文算成 412.5K；</li>
 *   <li>兜底校准拿 0.425 冒充「真实值」→ 观测比率恒 &gt; 1 → 校准比率被推到上限 3.0；</li>
 *   <li>异步预压缩据此算出 355,726 × 3.0 = 1,009,507，明明 60% 阈值（600K）却误触发压缩。</li>
 * </ul>
 * 这里锁住：默认值仍是 0.425、真实观测能把系数拉向正确值、且只影响该 provider。</p>
 */
class TokenEstimatorCharFactorTest {

    @AfterEach
    void cleanup() {
        // 静态状态：别把学到的系数留给其它用例
        TokenEstimator.resetCalibration();
    }

    @DisplayName("未学过的 provider 用默认 0.425；真实观测后按学到的系数换算，且不污染其它 provider")
    @Test
    void charFactorLearnedPerProvider() {
        TokenEstimator.resetCalibration();

        assertEquals(0.425, TokenEstimator.charFactorOf("ali"), 1e-9);
        assertEquals(425, TokenEstimator.estimateFromRequestChars(1000, "ali"));

        // 阿里百炼实测样本：1,302,948 字符 → 308,405 tokens（系数 0.2367）
        TokenEstimator.observeCharFactor("ali", 1_302_948, 308_405);
        double learned = TokenEstimator.charFactorOf("ali");
        // 滑动平均（α=0.3）：0.425×0.7 + 0.2367×0.3 ≈ 0.3685
        assertTrue(learned < 0.40 && learned > 0.30, "首次观测后系数应落在 [0.30,0.40]，实际 " + learned);

        int estimated = TokenEstimator.estimateFromRequestChars(1_302_948, "ali");
        assertTrue(estimated < 553_752, "兜底观测不应再拿 0.425 算成 553K，实际 " + estimated);

        // provider 隔离：别的平台不受影响
        assertEquals(0.425, TokenEstimator.charFactorOf("huoshan"), 1e-9);

        // 连续观测应收敛到真实系数 0.2367 附近
        for (int i = 0; i < 30; i++) {
            TokenEstimator.observeCharFactor("ali", 1_302_948, 308_405);
        }
        assertEquals(308_405d / 1_302_948d, TokenEstimator.charFactorOf("ali"), 0.01);
    }

    @DisplayName("异常样本丢弃：系数观测超出 [0.05, 1.0] 或入参非法时直接不学")
    @Test
    void abnormalCharFactorRejected() {
        TokenEstimator.resetCalibration();
        TokenEstimator.observeCharFactor("x", 1000, 1);     // 0.001 —— 太小
        TokenEstimator.observeCharFactor("x", 1000, 5000);  // 5.0  —— 太大
        TokenEstimator.observeCharFactor("x", 0, 100);      // requestChars 非法
        TokenEstimator.observeCharFactor("x", 1000, 0);     // 真实值非法
        assertEquals(0.425, TokenEstimator.charFactorOf("x"), 1e-9);
    }

    @DisplayName("会话画像：记住 tools raw；未知返回 0；reset 清空")
    @Test
    void requestProfile() {
        TokenEstimator.resetCalibration();
        assertEquals(0, TokenEstimator.toolsRawOf(99L));

        TokenEstimator.rememberRequestProfile(99L, 33760);
        assertEquals(33760, TokenEstimator.toolsRawOf(99L));

        // 空会话 id 忽略（不抛异常、不污染）
        TokenEstimator.rememberRequestProfile(null, 1);
        assertEquals(0, TokenEstimator.toolsRawOf(null));

        TokenEstimator.resetCalibration();
        assertEquals(0, TokenEstimator.toolsRawOf(99L));
    }
}
