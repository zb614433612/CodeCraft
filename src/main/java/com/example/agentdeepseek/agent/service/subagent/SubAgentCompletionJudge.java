package com.example.agentdeepseek.agent.service.subagent;

/**
 * 子 Agent 的「这一轮是否算完成」判定（批次 10d-2 从 {@code AgentForkManager.executeSubAgentCycle} 抽出）。
 *
 * <h3>为什么单独成类</h3>
 * <p>这段规则在历史上被反复调整：最初「无工具调用 = 完成」，后来发现模型会中途打滑/被截断，
 * 于是加了「打回一次」「截断绝不判完成」「两轮无标记则打疑似前缀」。规则复杂且易错，
 * 却混在 460 行的循环里，改一次要通读全文才能确认不会误伤别的分支。</p>
 *
 * <p>抽成纯函数后，四条分支各自可测（见 {@code SubAgentCompletionJudgeTest}）：
 * 截断继续 / 无标记打回 / 打回后仍无标记放行但打疑似 / 有标记正常完成。</p>
 *
 * <h3>不变式（改动前必读）</h3>
 * <ol>
 *   <li><b>截断（finish_reason=length）永远不算完成</b>，即使带了完成标记 ——
 *       截断意味着正文被切断，完成标记可能只是前半句里的字。</li>
 *   <li><b>只打回一次</b>：第二次仍无标记就放行（打 ⚠️ 前缀 + suspicious 标记），
 *       无限打回会把迭代次数耗光在「催模型」上。</li>
 *   <li><b>summary 优先取 content，为空时回落 reasoning</b>：thinking 模式下 content 可能为空，
 *       此时 reasoning 是唯一的产出文本。</li>
 *   <li><b>放行时必须给出 suspicious 标记</b>：工作不静默丢弃 —— 主 Agent 要能看到「需核验」。</li>
 * </ol>
 */
public final class SubAgentCompletionJudge {

    /** 主 Agent 约定的完成标记：最终报告第一行必须是它 */
    public static final String COMPLETION_SIGNAL = "【任务完成】";

    /** 截断时注入的继续提示 */
    static final String NUDGE_TRUNCATED =
            "你上一条回复因长度限制被截断。请从断点继续：若有未完成的步骤，直接调用工具继续执行；不要重复已完成的内容。";

    /** 无工具调用时注入的继续提示 */
    static final String NUDGE_NO_TOOL =
            "你本轮没有调用任何工具。若任务尚未全部完成，请立即继续调用工具执行剩余步骤（后续每一轮都必须包含工具调用，直到任务全部完成）；"
                    + "若已全部完成，请重新输出最终报告，且报告第一行必须以【任务完成】开头。";

    /** 放行但未带标记时给 summary 打的警告前缀（主 Agent 据此核验） */
    static final String SUSPICIOUS_PREFIX = "⚠️[未检测到完成标记，疑似未完成，请核验目标物] ";

    private SubAgentCompletionJudge() {
    }

    /**
     * 判定结果。
     *
     * @param action   本轮的走向
     * @param summary  最终摘要（action=COMPLETED 时非空）
     * @param nudge    打回时要注入的消息（action=NUDGE 时非空）
     */
    public record Verdict(Action action, String summary, String nudge) {

        public enum Action {
            /** 打回：注入提示后继续下一轮（不计入完成） */
            NUDGE,
            /** 完成：退出循环并按 summary 组装结果 */
            COMPLETED
        }

        public boolean shouldNudge() {
            return action == Action.NUDGE;
        }

        public boolean isCompleted() {
            return action == Action.COMPLETED;
        }

        /** summary 是否被打了「疑似未完成」前缀（调用方据此置 completionSuspicious） */
        public boolean suspicious() {
            return summary != null && summary.startsWith(SUSPICIOUS_PREFIX);
        }
    }

    /**
     * 判定本轮是否完成。
     *
     * @param assistantContent 本轮正文（可能为空）
     * @param reasoningContent 本轮思考内容（正文为空时作为 summary 兜底）
     * @param finishReason     停止原因：stop / length / tool_calls / null
     * @param alreadyNudged    本轮之前是否已经打回过一次（整个循环只打回一次）
     * @return 判定结果，永不为 null
     */
    public static Verdict judge(String assistantContent, String reasoningContent,
                                String finishReason, boolean alreadyNudged) {
        // summary 兜底：content 为空时用 reasoning（thinking 模式下正文可能真的是空的）
        String summaryText = assistantContent;
        if (summaryText == null || summaryText.isBlank()) {
            summaryText = reasoningContent;
        }

        boolean truncated = "length".equals(finishReason);
        boolean signalled = assistantContent != null && assistantContent.contains(COMPLETION_SIGNAL);

        // ① 截断，或未携带完成标记 → 先打回一次（不退出循环）
        if ((truncated || !signalled) && !alreadyNudged) {
            return new Verdict(Verdict.Action.NUDGE, null,
                    truncated ? NUDGE_TRUNCATED : NUDGE_NO_TOOL);
        }

        // ② 打回后仍未携带完成标记 → 放行但打疑似前缀（工作不静默丢弃）
        if (!signalled) {
            return new Verdict(Verdict.Action.COMPLETED,
                    SUSPICIOUS_PREFIX + (summaryText == null ? "" : summaryText), null);
        }

        // ③ 携带完成标记且未被截断 → 正常完成
        return new Verdict(Verdict.Action.COMPLETED, summaryText, null);
    }
}