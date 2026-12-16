package com.example.agentdeepseek.util;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 「以 raw 为分母」的比率校准护栏（2026-12-17）。
 *
 * <p><b>为什么必须钉住（真实事故）</b>：旧口径 {@link TokenEstimator#calibrate(String, int, int)}
 * 把「发送前估算」（= raw × 当时比率）当分母，反推公式 {@code 旧比率 × 观测} 依赖
 * 「这个估算就是按当前比率算的」。但一轮工具循环 100+ 次迭代的 usage 往往在**一轮结束时
 * 才回放**，每条快照的估算都是请求发出时（旧比率）算的：
 * <ul>
 *   <li>首条把比率 0.22 → 0.906（正确）；</li>
 *   <li>第二条仍拿旧比率(0.22)的估算 → 观测 4.1 → 反推 0.906×4.1=3.7 → 夹到上限 3.0；</li>
 *   <li>到顶后观测恒 4.1（仍算异常）→ 反推 3.0×4.1=12.4 → 再夹回 3.0 → <b>永久锁死</b>；</li>
 *   <li>后果：真实 445.5K（44.5%）被判成 1.44M → 55% 就触发压缩；压缩后显示 841K。</li>
 * </ul>
 * 新口径 {@link TokenEstimator#calibrateByRaw(String, int, int)} 的分母是 raw（不乘比率，
 * 与当前 ratio 无关）：真值比率就是 actual/raw，样本过时/乱序都不再影响。</p>
 */
class TokenEstimatorRawCalibrationTest {

    @AfterEach
    void cleanup() {
        // 静态状态：别把校准结果留给其它用例
        TokenEstimator.resetCalibration();
    }

    @DisplayName("锁定在上限 3.0 的比率，用 raw 口径几轮就能自愈回真实值")
    @Test
    void healsFromMaxRatioWithRawDenominator() {
        TokenEstimator.resetCalibration();
        TokenEstimator.setRatio("ali", 3.0);

        // 事故现场数据：raw=480,377，真实 445,513 → 真值比率 0.927
        int raw = 480_377;
        int actual = 445_513;
        // 滑动平均 α=0.3：从 3.0 往 0.927 靠，6 个样本到 1.17、20 个样本基本落位
        for (int i = 0; i < 20; i++) {
            TokenEstimator.calibrateByRaw("ali", raw, actual);
        }
        double ratio = TokenEstimator.ratioOf("ali");
        assertEquals((double) actual / raw, ratio, 0.02,
                "20 个样本后应收敛到 0.927（旧口径会永远卡在 3.0）");
        assertTrue(ratio < 1.0, "比率必须回到 1.0 以下，实际 " + ratio);
    }

    @DisplayName("延迟回放/乱序的样本：raw 口径与当前比率无关，不会互相放大")
    @Test
    void replayOrderDoesNotCompound() {
        TokenEstimator.resetCalibration();

        // 同一批真实档案（真实 token 300,319~445,513；raw 331,928~480,377）——不论顺序都该收敛到 ~0.9
        int[][] samples = {
                {331_928, 300_319},
                {480_377, 445_513},
                {332_000, 300_500},
                {444_552, 400_913},
                {480_377, 445_513}
        };
        for (int[] s : samples) {
            TokenEstimator.calibrateByRaw("ali", s[0], s[1]);
        }
        double ratio = TokenEstimator.ratioOf("ali");
        assertTrue(ratio > 0.75 && ratio < 1.05,
                "混合样本后比率应稳定在 0.85~0.95 区间，实际 " + ratio);
    }

    @DisplayName("异常样本（actual/raw 超出合理区间）直接丢弃，比率不动")
    @Test
    void abnormalSamplesRejected() {
        TokenEstimator.resetCalibration();
        TokenEstimator.setRatio("ali", 0.9);

        TokenEstimator.calibrateByRaw("ali", 1000, 9999);   // 真值比率 9.999 > MAX_RATIO
        TokenEstimator.calibrateByRaw("ali", 1000, 1);      // 0.001 < MIN_RATIO
        TokenEstimator.calibrateByRaw("ali", 0, 100);       // raw 非法
        TokenEstimator.calibrateByRaw("ali", 1000, 0);      // 真实值非法

        assertEquals(0.9, TokenEstimator.ratioOf("ali"), 1e-9);
    }

    @DisplayName("provider 隔离：校准 ali 不影响其它平台")
    @Test
    void perProviderIsolation() {
        TokenEstimator.resetCalibration();
        TokenEstimator.calibrateByRaw("ali", 480_377, 445_513);
        assertTrue(TokenEstimator.ratioOf("ali") < 1.0);
        assertEquals(1.0, TokenEstimator.ratioOf("deepseek"), 1e-9);
    }
}
