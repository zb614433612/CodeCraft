package com.example.agentdeepseek.ops.support;

import java.util.ArrayList;
import java.util.List;

/**
 * 引导步骤集合快照的<b>唯一实现点</b>（ST-2 / ST-8）。
 *
 * <p>权威算式（04 架构设计 §2.2.2）：</p>
 * <pre>
 * steps = []
 * if (!accountReady) steps += [S1, S2, S3]
 * if (!modelReady)   steps += [S4]
 * steps += [S5]        // 恒在快照内（唯一可跳过步骤）
 * steps += [S6]
 * if (accountReady &amp;&amp; !adminSession &amp;&amp; steps ∩ SESSION_STEPS ≠ ∅)
 *      在「首个属于 SESSION_STEPS 的步骤」之前插入 S4a
 * firstStep = steps[0]
 * </pre>
 *
 * <p><b>永不返回空列表</b>：算式固定追加 S5/S6 → 最小长度 2；{@code firstStep} 另由调用方做
 * {@code isEmpty()} 兜底（见 {@link #firstStep(List)}）。</p>
 *
 * <p>真值表（10 行，05 开发设计 §3.1.0，单测逐行断言）：</p>
 * <pre>
 * #  status         accountReady modelReady adminSession   steps                    firstStep
 * 1  completed      true         true       true           [S5,S6]                  S5
 * 2  completed      true         true       false          [S4a,S5,S6]              S4a
 * 3  completed      true         false      true           [S4,S5,S6]               S4
 * 4  completed      true         false      false          [S4a,S4,S5,S6]           S4a
 * 5  notCompleted   true         true       true           [S5,S6]                  S5
 * 6  notCompleted   true         true       false          [S4a,S5,S6]              S4a
 * 7  notCompleted   true         false      true           [S4,S5,S6]               S4
 * 8  notCompleted   true         false      false          [S4a,S4,S5,S6]           S4a   ← 建号成功但自动登录失败（EX-66）
 * 9  notCompleted   false        false      false          [S1,S2,S3,S4,S5,S6]      S1
 * 10 notCompleted   false        true       false          [S1,S2,S3,S5,S6]         S1
 * </pre>
 * <p>组合 {@code accountReady=false ∧ adminSession=true} 不可达，不入表。</p>
 */
public final class OnboardingSteps {

    /** 需要会话的步骤权威清单（S5 仅背景图上传区块需要会话） */
    public static final List<String> SESSION_STEPS = List.of("S4", "S5", "S6");

    private static final String S1 = "S1";
    private static final String S2 = "S2";
    private static final String S3 = "S3";
    private static final String S4 = "S4";
    private static final String S4A = "S4a";
    private static final String S5 = "S5";
    private static final String S6 = "S6";

    private OnboardingSteps() {
    }

    /**
     * 计算步骤集合快照（真值表见类注释）。
     *
     * @param accountReady 是否存在可用管理员（role=admin &amp;&amp; status=1 &amp;&amp; 密码非空）
     * @param modelReady   是否已配置可用 Provider
     * @param adminSession 当前会话是否为管理员会话
     * @return 按显示顺序的步骤列表，<b>永不为空</b>
     */
    public static List<String> plan(boolean accountReady, boolean modelReady, boolean adminSession) {
        List<String> steps = new ArrayList<>(6);
        if (!accountReady) {
            steps.add(S1);
            steps.add(S2);
            steps.add(S3);
        }
        if (!modelReady) {
            steps.add(S4);
        }
        steps.add(S5);
        steps.add(S6);

        if (accountReady && !adminSession) {
            int idx = firstSessionStepIndex(steps);
            if (idx >= 0) {
                steps.add(idx, S4A);
            }
        }
        if (steps.isEmpty()) {
            // 正常不可达（上面固定加了 S5/S6）；防御未来改算式把启动必经的 status 打挂
            return List.of(S6);
        }
        return steps;
    }

    /**
     * 取落点（ST-3）：快照首个可见步骤；空列表返回 {@code null}（不抛 IndexOutOfBounds）。
     */
    public static String firstStep(List<String> steps) {
        return (steps == null || steps.isEmpty()) ? null : steps.get(0);
    }

    private static int firstSessionStepIndex(List<String> steps) {
        for (int i = 0; i < steps.size(); i++) {
            if (SESSION_STEPS.contains(steps.get(i))) {
                return i;
            }
        }
        return -1;
    }
}
