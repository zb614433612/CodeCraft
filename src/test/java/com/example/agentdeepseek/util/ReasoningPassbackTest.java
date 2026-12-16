package com.example.agentdeepseek.util;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * {@link ReasoningPassback} 回归测试（main 方法式，非 JUnit）
 *
 * <p>背景：v3.0.9 把「不回传 reasoning」实现成了「不下发字段」，
 * 导致 DeepSeek thinking + tools 场景下第一轮工具调用后必然 400：</p>
 * <pre>
 * The `reasoning_content` in the thinking mode must be passed back to the API.
 * </pre>
 * <p>本测试锁死修复后的契约：<b>字段必须在，值取真实思考内容（上下文固定全量）</b>。</p>
 *
 * <p>运行：{@code mvn exec:java '-Dexec.mainClass=com.example.agentdeepseek.util.ReasoningPassbackTest' '-Dexec.classpathScope=test'}</p>
 */
public class ReasoningPassbackTest {

    private static int passed = 0;
    private static int failed = 0;

    public static void main(String[] args) {
        System.out.println("===== ReasoningPassback 回归测试 =====\n");

        testCurrentTurnAlwaysCarriesField();
        testHistoryKeepsRealValue();
        testNeedsPadding();
        testFullMessageListNeverMissesField();
        testNoReasoningAssistantStillGetsField();

        System.out.println("\n===== 结果：" + passed + " 通过, " + failed + " 失败 =====");
        if (failed > 0) {
            System.exit(1);
        }
    }

    // ==================== 用例 ====================

    /** 本轮工具循环：有值传真实值，无值也必须写空串（字段不能缺） */
    private static void testCurrentTurnAlwaysCarriesField() {
        Map<String, Object> msg1 = assistantWithToolCalls();
        ReasoningPassback.putCurrentTurn(msg1, "我想先看看目录结构");
        check("当前轮-有值→真实值", "我想先看看目录结构".equals(msg1.get(ReasoningPassback.FIELD)));

        Map<String, Object> msg2 = assistantWithToolCalls();
        ReasoningPassback.putCurrentTurn(msg2, null);
        check("当前轮-null→空串占位", "".equals(msg2.get(ReasoningPassback.FIELD)));
        check("当前轮-null→字段存在", msg2.containsKey(ReasoningPassback.FIELD));

        Map<String, Object> msg3 = assistantWithToolCalls();
        ReasoningPassback.putCurrentTurn(msg3, "");
        check("当前轮-空串→空串占位", "".equals(msg3.get(ReasoningPassback.FIELD)));
        check("当前轮-不破坏 tool_calls", msg3.containsKey("tool_calls"));

        // 同一条消息在「当前轮」与「历史」两条路径下必须得到相同的值（前缀缓存一致性）
        Map<String, Object> asCurrent = assistantWithToolCalls();
        Map<String, Object> asHistory = assistantWithToolCalls();
        ReasoningPassback.putCurrentTurn(asCurrent, "思考X");
        ReasoningPassback.putHistory(asHistory, "思考X");
        check("同一消息-当前轮与历史取值一致（缓存命中前提）",
                asCurrent.get(ReasoningPassback.FIELD).equals(asHistory.get(ReasoningPassback.FIELD)));
    }

    /** 历史回传真实值（上下文固定全量） */
    private static void testHistoryKeepsRealValue() {
        Map<String, Object> msg = assistantWithToolCalls();
        ReasoningPassback.putHistory(msg, "上一轮的分析");
        check("历史→真实值", "上一轮的分析".equals(msg.get(ReasoningPassback.FIELD)));

        Map<String, Object> msgNull = assistantWithToolCalls();
        ReasoningPassback.putHistory(msgNull, null);
        check("null→空串（字段仍存在）", "".equals(msgNull.get(ReasoningPassback.FIELD)));
        check("null→字段存在（400 防线）", msgNull.containsKey(ReasoningPassback.FIELD));
    }

    /** 兜底判定：只有 assistant 缺字段才需要补齐 */
    private static void testNeedsPadding() {
        Map<String, Object> needPad = assistantWithToolCalls();
        check("needsPadding-assistant 缺字段 → true", ReasoningPassback.needsPadding(needPad));

        Map<String, Object> padded = assistantWithToolCalls();
        padded.put(ReasoningPassback.FIELD, "");
        check("needsPadding-assistant 有空串 → false", !ReasoningPassback.needsPadding(padded));

        Map<String, Object> userMsg = new HashMap<>();
        userMsg.put("role", "user");
        userMsg.put("content", "你好");
        check("needsPadding-user 缺字段 → false", !ReasoningPassback.needsPadding(userMsg));

        Map<String, Object> systemMsg = new HashMap<>();
        systemMsg.put("role", "system");
        check("needsPadding-system 缺字段 → false", !ReasoningPassback.needsPadding(systemMsg));

        check("needsPadding-null → false", !ReasoningPassback.needsPadding(null));
    }

    /**
     * 端到端模拟：模拟 ContextBuilder 的兜底补齐环节。
     * <p>覆盖「模型只返回裸 tool_call、完全没思考」这类真实场景 —— 它同样必须带字段。</p>
     */
    private static void testFullMessageListNeverMissesField() {
        List<Map<String, Object>> messages = new ArrayList<>();

        Map<String, Object> sys = new HashMap<>();
        sys.put("role", "system");
        sys.put("content", "你是助手");
        messages.add(sys);

        Map<String, Object> user = new HashMap<>();
        user.put("role", "user");
        user.put("content", "帮我看看项目结构");
        messages.add(user);

        // 第一轮：有思考内容的 tool_call
        Map<String, Object> a1 = assistantWithToolCalls();
        ReasoningPassback.putHistory(a1, "先列目录");
        messages.add(a1);

        Map<String, Object> tool = new HashMap<>();
        tool.put("role", "tool");
        tool.put("tool_call_id", "call_1");
        tool.put("content", "src/ main/ ...");
        messages.add(tool);

        // 第二轮：模型没给思考内容（长工具链后段常见）
        Map<String, Object> a2 = assistantWithToolCalls();
        a2.put("_no_reasoning_at_all", true);   // 故意不写 reasoning_content，交给兜底
        messages.add(a2);

        // 模拟 ContextBuilder 最后的兜底补齐
        int padded = 0;
        for (Map<String, Object> message : messages) {
            if (ReasoningPassback.needsPadding(message)) {
                ReasoningPassback.putHistory(message, null);
                padded++;
            }
        }

        check("兜底-补齐 1 条（第二轮的裸 tool_call）", padded == 1);

        long missing = messages.stream()
                .filter(m -> "assistant".equals(m.get("role")))
                .filter(m -> !m.containsKey(ReasoningPassback.FIELD))
                .count();
        check("兜底-所有 assistant 均含 reasoning_content 字段", missing == 0);

        // 有思考内容的那条仍然是真实值（上下文固定全量，不被置空）
        check("兜底-已有真实思考内容保留", "先列目录".equals(a1.get(ReasoningPassback.FIELD)));
    }

    /** 空 reasoning 的 assistant（模型未思考）也必须带字段 */
    private static void testNoReasoningAssistantStillGetsField() {
        Map<String, Object> msg = new HashMap<>();
        msg.put("role", "assistant");
        msg.put("content", "");
        msg.put("tool_calls", "[]");

        ReasoningPassback.putHistory(msg, "");
        check("空思考-assistant → 字段存在", msg.containsKey(ReasoningPassback.FIELD));
        check("空思考-assistant → 值为空串", "".equals(msg.get(ReasoningPassback.FIELD)));
    }

    // ==================== 工具方法 ====================

    private static Map<String, Object> assistantWithToolCalls() {
        Map<String, Object> msg = new HashMap<>();
        msg.put("role", "assistant");
        msg.put("tool_calls", "[]");
        return msg;
    }

    private static void check(String name, boolean ok) {
        if (ok) {
            passed++;
            System.out.println("  [PASS] " + name);
        } else {
            failed++;
            System.out.println("  [FAIL] " + name);
        }
    }
}
