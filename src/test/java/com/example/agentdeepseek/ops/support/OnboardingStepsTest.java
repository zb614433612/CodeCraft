package com.example.agentdeepseek.ops.support;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 引导步骤集合快照的真值表测试（05 开发设计 §3.1.0，10 行逐行断言）。
 *
 * <p>为什么单独为这个纯函数写满 10 行：它是 {@code steps/firstStep} 的唯一实现点，而
 * {@code GET /api/onboarding/status} 位于 {@code main.ts} 的启动必经路径上 —— 这里错一行，
 * 表现是整站起不来或老用户被拉回引导页。</p>
 */
class OnboardingStepsTest {

    private static String join(List<String> steps) {
        return String.join(",", steps);
    }

    @Test
    @DisplayName("真值表第 1 行：completed + 就绪 + 有会话 → [S5,S6] / S5")
    void row1() {
        List<String> steps = OnboardingSteps.plan(true, true, true);
        assertEquals("S5,S6", join(steps));
        assertEquals("S5", OnboardingSteps.firstStep(steps));
    }

    @Test
    @DisplayName("真值表第 2 行：completed + 就绪 + 无会话 → [S4a,S5,S6] / S4a")
    void row2() {
        List<String> steps = OnboardingSteps.plan(true, true, false);
        assertEquals("S4a,S5,S6", join(steps));
        assertEquals("S4a", OnboardingSteps.firstStep(steps));
    }

    @Test
    @DisplayName("真值表第 3 行：completed + 缺模型 + 有会话 → [S4,S5,S6] / S4")
    void row3() {
        List<String> steps = OnboardingSteps.plan(true, false, true);
        assertEquals("S4,S5,S6", join(steps));
        assertEquals("S4", OnboardingSteps.firstStep(steps));
    }

    @Test
    @DisplayName("真值表第 4 行：completed + 缺模型 + 无会话 → [S4a,S4,S5,S6] / S4a")
    void row4() {
        List<String> steps = OnboardingSteps.plan(true, false, false);
        assertEquals("S4a,S4,S5,S6", join(steps));
        assertEquals("S4a", OnboardingSteps.firstStep(steps));
    }

    @Test
    @DisplayName("真值表第 5 行：notCompleted + 就绪 + 有会话（场景 4）→ [S5,S6] / S5")
    void row5() {
        List<String> steps = OnboardingSteps.plan(true, true, true);
        assertEquals("S5,S6", join(steps));
        assertEquals("S5", OnboardingSteps.firstStep(steps));
    }

    @Test
    @DisplayName("真值表第 6 行：notCompleted + 就绪 + 无会话（场景 2b）→ [S4a,S5,S6] / S4a")
    void row6() {
        List<String> steps = OnboardingSteps.plan(true, true, false);
        assertEquals("S4a,S5,S6", join(steps));
        assertEquals("S4a", OnboardingSteps.firstStep(steps));
    }

    @Test
    @DisplayName("真值表第 7 行：notCompleted + 缺模型 + 有会话 → [S4,S5,S6] / S4")
    void row7() {
        List<String> steps = OnboardingSteps.plan(true, false, true);
        assertEquals("S4,S5,S6", join(steps));
        assertEquals("S4", OnboardingSteps.firstStep(steps));
    }

    @Test
    @DisplayName("真值表第 8 行：notCompleted + 缺模型 + 无会话（建号成功但自动登录失败 / EX-66）→ [S4a,S4,S5,S6] / S4a / 分母 4")
    void row8() {
        List<String> steps = OnboardingSteps.plan(true, false, false);
        assertEquals("S4a,S4,S5,S6", join(steps));
        assertEquals("S4a", OnboardingSteps.firstStep(steps));
        // 进度线分母 = 快照步骤数（4，不是 3）
        assertEquals(4, steps.size());
    }

    @Test
    @DisplayName("真值表第 9 行：无可用管理员 + 无模型（场景 1 / 重置后）→ [S1,S2,S3,S4,S5,S6] / S1")
    void row9() {
        List<String> steps = OnboardingSteps.plan(false, false, false);
        assertEquals("S1,S2,S3,S4,S5,S6", join(steps));
        assertEquals("S1", OnboardingSteps.firstStep(steps));
    }

    @Test
    @DisplayName("真值表第 10 行：无可用管理员 + 有模型（场景 9）→ [S1,S2,S3,S5,S6] / S1")
    void row10() {
        List<String> steps = OnboardingSteps.plan(false, true, false);
        assertEquals("S1,S2,S3,S5,S6", join(steps));
        assertEquals("S1", OnboardingSteps.firstStep(steps));
    }

    @Test
    @DisplayName("accountReady=false 时不插 S4a（S3 建号成功就带会话，插 S4a 会自相矛盾）")
    void noS4aWhenNoAccount() {
        for (boolean modelReady : new boolean[]{true, false}) {
            for (boolean adminSession : new boolean[]{true, false}) {
                List<String> steps = OnboardingSteps.plan(false, modelReady, adminSession);
                assertFalse(steps.contains("S4a"), "accountReady=false 时不应出现 S4a: " + join(steps));
                assertTrue(steps.contains("S3"));
            }
        }
    }

    @Test
    @DisplayName("plan() 永不返回空列表（任意入参组合），firstStep 不为 null")
    void neverEmpty() {
        for (boolean accountReady : new boolean[]{true, false}) {
            for (boolean modelReady : new boolean[]{true, false}) {
                for (boolean adminSession : new boolean[]{true, false}) {
                    List<String> steps = OnboardingSteps.plan(accountReady, modelReady, adminSession);
                    assertNotNull(steps);
                    assertFalse(steps.isEmpty(), "plan 返回空列表: " + accountReady + "/" + modelReady + "/" + adminSession);
                    assertTrue(steps.contains("S5") && steps.contains("S6"), "S5/S6 恒在快照内: " + join(steps));
                    assertNotNull(OnboardingSteps.firstStep(steps));
                }
            }
        }
    }

    @Test
    @DisplayName("firstStep(null / 空列表) 返回 null，不抛 IndexOutOfBounds")
    void firstStepEmptySafe() {
        assertEquals(null, OnboardingSteps.firstStep(null));
        assertEquals(null, OnboardingSteps.firstStep(List.of()));
    }

    @Test
    @DisplayName("SESSION_STEPS 权威清单 = [S4,S5,S6]")
    void sessionSteps() {
        assertEquals(List.of("S4", "S5", "S6"), OnboardingSteps.SESSION_STEPS);
    }
}
