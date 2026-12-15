package com.example.agentdeepseek.agent.service.subagent;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 完成判定规则的护栏（批次 10d-2）。
 *
 * <p>这四条规则历史上都出过问题：把无工具调用当成完成（模型打滑被误放行）、
 * 截断时带了半句标记就判完成、打回无限循环耗光迭代次数、退出路径忘了打疑似标记。
 * 抽成纯函数后每个分支都能直接断言。</p>
 */
class SubAgentCompletionJudgeTest {

    private static final String SIGNAL = SubAgentCompletionJudge.COMPLETION_SIGNAL;

    @Test
    @DisplayName("截断（finish_reason=length）绝不判完成，即使带了完成标记")
    void truncatedNeverCompletes() {
        // 正文里恰好有完成标记，但这一轮是被截断的
        var verdict = SubAgentCompletionJudge.judge(
                SIGNAL + " 我完成了", "思考内容", "length", false);

        assertTrue(verdict.shouldNudge(), "截断必须继续，不能因为文本里有标记就放行");
        assertFalse(verdict.isCompleted());
        assertEquals(SubAgentCompletionJudge.NUDGE_TRUNCATED, verdict.nudge(),
                "截断注入的是「从断点继续」文案，不是「你没调工具」");
        assertNull(verdict.summary(), "打回时不该产出 summary");
    }

    @Test
    @DisplayName("无工具调用且未带完成标记 → 打回一次（注入继续提示）")
    void noToolCallWithoutSignalNudges() {
        var verdict = SubAgentCompletionJudge.judge(
                "我先梳理一下思路，接下来准备…", "思考", "stop", false);

        assertTrue(verdict.shouldNudge(), "模型中途打滑要先给一次补救机会");
        assertEquals(SubAgentCompletionJudge.NUDGE_NO_TOOL, verdict.nudge());
        assertNull(verdict.summary());
    }

    @Test
    @DisplayName("已打回一次后仍未带标记 → 放行但打疑似前缀（工作不静默丢弃）")
    void secondAttemptWithoutSignalPassesWithSuspiciousPrefix() {
        var verdict = SubAgentCompletionJudge.judge(
                "我做完了", "思考", "stop", true);   // alreadyNudged = true

        assertTrue(verdict.isCompleted(), "只打回一次，第二次必须放行，否则迭代次数会被催模型耗光");
        assertFalse(verdict.shouldNudge());
        assertTrue(verdict.summary().startsWith(SubAgentCompletionJudge.SUSPICIOUS_PREFIX),
                "放行时必须打疑似前缀，主 Agent 才看得到「需核验」");
        assertTrue(verdict.suspicious(), "结构化标记要能被调用方读到（用于 setCompletionSuspicious）");
        assertTrue(verdict.summary().contains("我做完了"), "原始内容不能丢");
    }

    @Test
    @DisplayName("携带完成标记且未截断 → 正常完成，summary 原样返回")
    void signalledCompletionPasses() {
        var verdict = SubAgentCompletionJudge.judge(
                SIGNAL + "\n【已完成】改好了", "思考", "stop", false);

        assertTrue(verdict.isCompleted());
        assertFalse(verdict.suspicious(), "正常完成不该被标疑似");
        assertTrue(verdict.summary().startsWith(SIGNAL), "summary 原样返回，不加任何前缀");
    }

    @Test
    @DisplayName("正文为空时：完成标记只认 content，reasoning 里的不算")
    void emptyContentDoesNotCountSignalButFallsBackForSummary() {
        /*
          重要契约：signalled 只看 assistantContent，不看 reasoning。
          子Agent 的 system prompt 第 6 条明确要求「最终报告必须写在 content 字段中
          （而不是只写在 reasoning/思考过程中）」，所以 reasoning 里的完成标记不算数。
          这里把这个行为钉死，避免以后有人把 fallback 逻辑顺手扩展到 signalled。
         */
        var first = SubAgentCompletionJudge.judge(
                null, SIGNAL + " 报告在思考里", "stop", false);

        assertTrue(first.shouldNudge(),
                "content 为空 = 没在 content 里看到标记，即使 reasoning 有也先打回一次");

        // 打回一次后放行：此时 summary 用 reasoning 兜底（保证不丢产出）
        var second = SubAgentCompletionJudge.judge(
                null, SIGNAL + " 报告在思考里", "stop", true);

        assertTrue(second.isCompleted());
        assertTrue(second.summary().contains("报告在思考里"),
                "content 为空时 summary 必须回落 reasoning，否则结果里什么都看不到");
    }

    @Test
    @DisplayName("正文与思考都为空 → summary 为空串而不是 NPE")
    void bothEmptyDoesNotThrow() {
        var verdict = SubAgentCompletionJudge.judge(null, null, "stop", true);

        assertNotNull(verdict);
        assertTrue(verdict.isCompleted());
        assertEquals(SubAgentCompletionJudge.SUSPICIOUS_PREFIX, verdict.summary(),
                "两个都空时至少要留下前缀，让主 Agent 知道这里没有产出");
    }

    @Test
    @DisplayName("已打回后再次截断 → 放行（第二次不再打回）")
    void truncatedAfterNudgePasses() {
        // 已知行为：打回只做一次，第二次即使是截断也放行（走「未带标记」分支）
        var verdict = SubAgentCompletionJudge.judge(
                "半截内容", "思考", "length", true);

        assertTrue(verdict.isCompleted(),
                "第二次不再打回；这是有意的——否则截断会形成无限打回");
        assertTrue(verdict.suspicious(), "但必须标疑似（内容是被截断的）");
    }

    @Test
    @DisplayName("finishReason 为 null 按「未截断」处理")
    void nullFinishReasonTreatedAsNotTruncated() {
        var verdict = SubAgentCompletionJudge.judge(
                SIGNAL + " 完成", "思考", null, false);

        assertTrue(verdict.isCompleted(), "null 停止原因不应被当成截断");
        assertFalse(verdict.suspicious());
    }

    @Test
    @DisplayName("完成标记出现在正文中间也算（contains 而非 startsWith）")
    void signalAnywhereInContentCounts() {
        var verdict = SubAgentCompletionJudge.judge(
                "前言\n" + SIGNAL + "\n正文", "思考", "stop", false);

        assertTrue(verdict.isCompleted(), "现有实现用 contains，不是首行校验");
        assertFalse(verdict.suspicious());
    }
}