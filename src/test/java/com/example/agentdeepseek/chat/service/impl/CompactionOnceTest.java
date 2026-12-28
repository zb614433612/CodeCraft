package com.example.agentdeepseek.chat.service.impl;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 一次性压缩（复用主对话请求前缀）的纯逻辑单测。
 *
 * <p>覆盖两块最容易悄悄坏掉、且坏掉后不报错只表现为「缓存不命中 / 请求 400」的判断：</p>
 * <ol>
 *   <li><b>压缩指令往哪儿挂</b>（{@link CompactionService#appendCompactionInstruction}）：
 *       能追加 user 就追加（前缀 100% 不变），不能追加（tool 结尾 / 带 tool_calls 的 assistant /
 *       Anthropic 这种强制交替协议）就尾注 —— 无论哪种都不能改变消息数量与角色序列；</li>
 *   <li><b>失败分类与总尝试次数</b>：认证/余额不可重试，其余可重试；
 *       总尝试次数 = 首次 1 次 + 重试 3 次 = 4（禁止再拆批兜底）。</li>
 * </ol>
 */
class CompactionOnceTest {

    private static final String INSTRUCTION = "请把上面的全部对话整理成一份【客观的事实记录】";

    private static Map<String, Object> msg(String role, Object content) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("role", role);
        if (content != null) {
            m.put("content", content);
        }
        return m;
    }

    // ==================== 指令挂载 ====================

    @Test
    void appendsNewUserMessageWhenTailIsUser() {
        List<Map<String, Object>> in = List.of(msg("user", "你好"));
        List<Map<String, Object>> out = CompactionService.appendCompactionInstruction(in, INSTRUCTION, false);

        assertEquals(2, out.size());
        assertEquals("你好", out.get(0).get("content"), "原消息内容不能被改");
        assertEquals("user", out.get(1).get("role"));
        assertEquals(INSTRUCTION, out.get(1).get("content"));
    }

    @Test
    void appendsNewUserMessageWhenTailIsAssistantText() {
        List<Map<String, Object>> in = List.of(msg("user", "hi"), msg("assistant", "hello"));
        List<Map<String, Object>> out = CompactionService.appendCompactionInstruction(in, INSTRUCTION, false);

        assertEquals(3, out.size());
        assertEquals("assistant", out.get(1).get("role"));
        assertEquals("user", out.get(2).get("role"));
        assertEquals(INSTRUCTION, out.get(2).get("content"));
    }

    @Test
    void doesNotMutateInputList() {
        List<Map<String, Object>> in = new ArrayList<>();
        in.add(msg("user", "你好"));
        CompactionService.appendCompactionInstruction(in, INSTRUCTION, false);
        assertEquals(1, in.size(), "入参列表不能被改写（主对话还要继续用它）");
    }

    @Test
    void annotatesTailContentWhenStrictAlternation() {
        // Anthropic 强制 user/assistant 交替：不能追加第二条 user → 尾注
        List<Map<String, Object>> in = List.of(msg("user", "你好"));
        List<Map<String, Object>> out = CompactionService.appendCompactionInstruction(in, INSTRUCTION, true);

        assertEquals(1, out.size(), "严格交替协议下不能改变消息条数");
        assertEquals("user", out.get(0).get("role"));
        assertEquals("你好\n\n" + INSTRUCTION, out.get(0).get("content"));
    }

    @Test
    void annotatesTailContentWhenTailIsTool() {
        List<Map<String, Object>> in = new ArrayList<>();
        in.add(msg("user", "跑个命令"));
        Map<String, Object> tool = msg("tool", "命令输出");
        tool.put("tool_call_id", "call_1");
        in.add(tool);

        List<Map<String, Object>> out = CompactionService.appendCompactionInstruction(in, INSTRUCTION, false);

        assertEquals(2, out.size(), "tool 后不能插 user（会破坏 tool_call 配对）");
        assertEquals("tool", out.get(1).get("role"));
        assertEquals("call_1", out.get(1).get("tool_call_id"), "尾注不能丢 tool_call_id");
        assertEquals("命令输出\n\n" + INSTRUCTION, out.get(1).get("content"));
    }

    @Test
    void annotatesTailContentWhenAssistantHasToolCalls() {
        List<Map<String, Object>> in = new ArrayList<>();
        in.add(msg("user", "跑个命令"));
        Map<String, Object> assistant = msg("assistant", null);
        assistant.put("tool_calls", List.of(Map.of("id", "call_1")));
        in.add(assistant);

        List<Map<String, Object>> out = CompactionService.appendCompactionInstruction(in, INSTRUCTION, false);

        assertEquals(2, out.size());
        assertEquals("assistant", out.get(1).get("role"));
        assertEquals(INSTRUCTION, out.get(1).get("content"));
        assertTrue(out.get(1).containsKey("tool_calls"), "tool_calls 必须保留");
        assertNull(in.get(1).get("content"), "原位消息不能被改写（复制后才改）");
    }

    @Test
    void createsUserMessageWhenMessagesEmpty() {
        List<Map<String, Object>> out = CompactionService.appendCompactionInstruction(List.of(), INSTRUCTION, false);
        assertEquals(1, out.size());
        assertEquals("user", out.get(0).get("role"));
        assertEquals(INSTRUCTION, out.get(0).get("content"));
    }

    // ==================== 失败分类 / 重试策略 ====================

    @Test
    void classifiesFailureReasons() {
        assertEquals("超时", CompactionService.classifyFailure(new RuntimeException("Read timed out after 180000ms")));
        assertEquals("认证失败", CompactionService.classifyFailure(new RuntimeException("401 Unauthorized")));
        assertEquals("余额不足", CompactionService.classifyFailure(new RuntimeException("402 Insufficient Balance")));
        assertEquals("请求限流", CompactionService.classifyFailure(new RuntimeException("429 Too Many Requests")));
        assertEquals("服务端错误", CompactionService.classifyFailure(new RuntimeException("503 Service Unavailable")));
        assertEquals("网络或协议异常", CompactionService.classifyFailure(new RuntimeException("Connection reset")));
        assertEquals("网络或协议异常", CompactionService.classifyFailure(new RuntimeException((String) null)));
    }

    @Test
    void authAndBalanceFailuresAreNotRetryable() {
        assertFalse(CompactionService.isRetryableFailure(new RuntimeException("401 Unauthorized")));
        assertFalse(CompactionService.isRetryableFailure(new RuntimeException("402 Insufficient Balance")));
        assertTrue(CompactionService.isRetryableFailure(new RuntimeException("429 Too Many Requests")));
        assertTrue(CompactionService.isRetryableFailure(new RuntimeException("503 Service Unavailable")));
        assertTrue(CompactionService.isRetryableFailure(new RuntimeException("Read timed out")));
    }

    @Test
    void totalAttemptsIsOnePlusThreeRetries() {
        // 一次性压缩失败后：自动重试 3 次（总尝试 4 次），不降级、不拆批
        assertEquals(4, CompactionService.compactAttempts());
    }

    // ==================== 压缩输入截断（只压到上界之前） ====================

    @Test
    void trimsCompactionInputToBoundary() {
        Map<String, Object> template = new LinkedHashMap<>();
        template.put("model", "m");
        template.put("messages", new ArrayList<>(List.of(
                msg("system", "sys"),
                msg("user", "q1"), msg("assistant", "a1"),
                msg("user", "q2"), msg("assistant", "a2"),
                msg("user", "q3"))));

        Map<String, Object> trimmed = CompactionService.trimTemplateToBoundary(template, 2);

        @SuppressWarnings("unchecked")
        List<Map<String, Object>> msgs = (List<Map<String, Object>>) trimmed.get("messages");
        assertEquals(3, msgs.size(), "只保留到倒数第 2 条提问之前（system + q1 + a1）");
        assertEquals("sys", msgs.get(0).get("content"));
        assertEquals("a1", msgs.get(2).get("content"));
        assertEquals("m", trimmed.get("model"), "其他字段原样保留");
        assertEquals(6, ((List<?>) template.get("messages")).size(), "入参不能被改写");
    }

    @Test
    void trimKeepsTemplateWhenTooFewTurns() {
        Map<String, Object> template = new LinkedHashMap<>();
        template.put("messages", new ArrayList<>(List.of(msg("user", "q1"))));
        Map<String, Object> trimmed = CompactionService.trimTemplateToBoundary(template, 2);
        assertEquals(1, ((List<?>) trimmed.get("messages")).size());
    }
}
