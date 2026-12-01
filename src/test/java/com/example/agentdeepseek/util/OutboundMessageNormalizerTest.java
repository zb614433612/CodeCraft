package com.example.agentdeepseek.util;

import com.example.agentdeepseek.common.enums.ContextMode;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 「内存态 = 重建态」契约自检（无 JUnit 依赖，main 直接跑）。
 *
 * <p>验证 {@link OutboundMessageNormalizer} 的两条使用链路：</p>
 * <ol>
 *   <li><b>当轮内存态</b>：工具循环里由 5 条路径拼装出来的 Map（字段顺序随意、带 tool_name / _xxx）；</li>
 *   <li><b>跨轮重建态</b>：{@code assistantWithToolCalls} / {@code toolResult} 构造出来的 Map。</li>
 * </ol>
 * <p>两者经过出站 {@link OutboundMessageNormalizer#reorder} 后，必须<b>序列化逐字节相等</b>——
 * 这是 DeepSeek 前缀缓存跨轮命中的充要形态条件。</p>
 */
public class OutboundMessageNormalizerTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static int passed = 0;
    private static int failed = 0;

    public static void main(String[] args) throws Exception {
        testAssistantTwoChainsIdentical();
        testToolTwoChainsIdentical();
        testSystemUserFieldFiltering();
        testReorderIdempotent();
        testNullTolerance();

        System.out.printf("OutboundMessageNormalizerTest: passed=%d failed=%d%n", passed, failed);
        if (failed > 0) {
            System.exit(1);
        }
    }

    /** 当轮 assistant（乱序 + 原始 ObjectNode + 内部字段） vs 重建 assistant */
    private static void testAssistantTwoChainsIdentical() throws Exception {
        ObjectNode toolCalls = buildToolCalls();

        // 当轮内存态：模拟工具循环里的拼装（HashMap 顺序不可控、带 _messageType、tool_calls 为累积 ObjectNode）
        Map<String, Object> currentTurn = new LinkedHashMap<>();
        currentTurn.put("tool_calls", toolCalls);
        currentTurn.put("role", "assistant");
        currentTurn.put("_messageType", "tool_loop");
        ReasoningPassback.putCurrentTurn(currentTurn, "本轮思考", ContextMode.BALANCED);

        // 重建态：ContextBuilder 走统一构造入口
        Map<String, Object> rebuilt = OutboundMessageNormalizer.assistantWithToolCalls(
                null, "本轮思考", toolCalls, ContextMode.BALANCED);

        Map<String, Object> a = OutboundMessageNormalizer.reorder(currentTurn);
        Map<String, Object> b = OutboundMessageNormalizer.reorder(rebuilt);

        check("assistant 两条链路 reorder 后逐字节一致",
                MAPPER.writeValueAsString(a).equals(MAPPER.writeValueAsString(b)));
        check("assistant 字段顺序固定", "role,tool_calls,reasoning_content".equals(String.join(",", a.keySet())));
        check("assistant reasoning_content 字段存在", a.containsKey(ReasoningPassback.FIELD));
    }

    /** 当轮 tool（带 tool_name、content 为 null） vs 重建 tool */
    private static void testToolTwoChainsIdentical() throws Exception {
        Map<String, Object> currentTool = new LinkedHashMap<>();
        currentTool.put("role", "tool");
        currentTool.put("content", null);
        currentTool.put("tool_call_id", "call_1");
        currentTool.put("tool_name", "command");

        Map<String, Object> rebuiltTool = OutboundMessageNormalizer.toolResult("call_1", null);

        Map<String, Object> c = OutboundMessageNormalizer.reorder(currentTool);
        Map<String, Object> d = OutboundMessageNormalizer.reorder(rebuiltTool);

        check("tool 两条链路 reorder 后逐字节一致",
                MAPPER.writeValueAsString(c).equals(MAPPER.writeValueAsString(d)));
        check("tool 不含 tool_name", !c.containsKey("tool_name"));
        check("tool 字段顺序固定", "role,tool_call_id,content".equals(String.join(",", c.keySet())));
        check("tool content null 归一为空串", "".equals(c.get("content")));
    }

    /** system / user：只保留 role + content，内部/扩展字段不得进入请求体 */
    private static void testSystemUserFieldFiltering() throws Exception {
        Map<String, Object> user = new LinkedHashMap<>();
        user.put("_messageType", "inject_skill_catalog");
        user.put("content", "你好");
        user.put("role", "user");
        user.put("latest_reminder", "2026-12-01,星期二,中国,App,中文");
        user.put("name", "tester");

        Map<String, Object> out = OutboundMessageNormalizer.reorder(user);
        check("user 只保留 role+content", "role,content".equals(String.join(",", out.keySet())));
        check("user content 保留", "你好".equals(out.get("content")));

        Map<String, Object> system = new LinkedHashMap<>();
        system.put("role", "system");
        system.put("content", "系统提示");
        Map<String, Object> systemOut = OutboundMessageNormalizer.reorder(system);
        check("system 保留 role+content", "role,content".equals(String.join(",", systemOut.keySet())));
    }

    /** 幂等：reorder 的结果再 reorder 一次必须完全不变（请求前可能多次净化） */
    private static void testReorderIdempotent() throws Exception {
        Map<String, Object> assistant = OutboundMessageNormalizer.reorder(
                OutboundMessageNormalizer.assistantWithToolCalls(
                        "正文", "思考", buildToolCalls(), ContextMode.BALANCED));
        String once = MAPPER.writeValueAsString(assistant);
        String twice = MAPPER.writeValueAsString(OutboundMessageNormalizer.reorder(assistant));
        check("reorder 幂等", once.equals(twice));
    }

    /** null / NullNode 容忍：不得写入 "content": null 之类的非法形态 */
    private static void testNullTolerance() throws Exception {
        Map<String, Object> assistant = new LinkedHashMap<>();
        assistant.put("role", "assistant");
        assistant.put("content", MAPPER.nullNode());
        assistant.put("reasoning_content", MAPPER.nullNode());
        Map<String, Object> out = OutboundMessageNormalizer.reorder(assistant);
        check("assistant NullNode content 被省略", !out.containsKey("content"));
        check("assistant NullNode reasoning 归一空串", "".equals(out.get(ReasoningPassback.FIELD)));

        Map<String, Object> tool = new LinkedHashMap<>();
        tool.put("role", "tool");
        tool.put("tool_call_id", null);
        tool.put("content", MAPPER.nullNode());
        Map<String, Object> toolOut = OutboundMessageNormalizer.reorder(tool);
        check("tool null tool_call_id 归一空串", "".equals(toolOut.get("tool_call_id")));
        check("tool NullNode content 归一空串", "".equals(toolOut.get("content")));
    }

    private static ObjectNode buildToolCalls() {
        ObjectNode toolCalls = MAPPER.createObjectNode();
        toolCalls.put("id", "call_1");
        toolCalls.put("type", "function");
        ObjectNode fn = MAPPER.createObjectNode();
        fn.put("name", "command");
        fn.put("arguments", "{\"command\":\"dir\"}");
        toolCalls.set("function", fn);
        return toolCalls;
    }

    private static void check(String name, boolean ok) {
        if (ok) {
            passed++;
            System.out.println("[PASS] " + name);
        } else {
            failed++;
            System.out.println("[FAIL] " + name);
        }
    }
}
