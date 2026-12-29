package com.example.agentdeepseek.llm.support;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 百炼 {@code auto} 模型（Token Plan 智能模式自动档位）的参数裁剪护栏。
 *
 * <p><b>为什么必须有这批用例</b>：{@code auto} 对部分参数是「下发即 400」的硬拒绝
 * （实测 2026-12-21，两个 Token Plan 端点一致）：
 * {@code auto does not support parameter(s): stop, top_p, temperature, presence_penalty;
 * please remove them from your request}。而项目给百炼的请求体<b>默认就带 temperature</b>
 * （构建期写入）、最高思考档还会带 {@code thinking_budget} —— 不裁就是每个请求都 400。</p>
 *
 * <p>同时守住反方向：{@code tool_choice} 官方文档说「不支持」但实测<b>可用且生效</b>，
 * 不能一并裁掉（裁了压缩请求的 {@code tool_choice=none} 就失效，模型可能在压缩时乱调工具）。</p>
 */
class BailianAutoModelTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private static final String TOKEN_PLAN_BASE =
            "https://token-plan.cn-beijing.maas.aliyuncs.com/compatible-mode/v1";

    private BailianClient client() {
        // thinkingBudget=4096：模拟「配置了思考预算」的场景（thinking_max 会据此下发 thinking_budget）
        return new BailianClient(null, MAPPER, "bailian", TOKEN_PLAN_BASE, false, 4096);
    }

    // ==================== 模型名识别 ====================

    @Test
    @DisplayName("isAutoModel：大小写、首尾空白都算 auto；其它模型名不算")
    void isAutoModelRecognizesOnlyAuto() {
        assertTrue(BailianClient.isAutoModel("auto"));
        assertTrue(BailianClient.isAutoModel("AUTO"));
        assertTrue(BailianClient.isAutoModel("  auto  "));
        assertFalse(BailianClient.isAutoModel("qwen4-max"));
        assertFalse(BailianClient.isAutoModel("auto-model-abcd1234"));
        assertFalse(BailianClient.isAutoModel(null));
        assertFalse(BailianClient.isAutoModel(""));
    }

    // ==================== 构建期（customizeRequest） ====================

    @Test
    @DisplayName("构建期：auto 剔除 temperature / thinking_budget，保留 enable_thinking")
    void buildStripsUnsupportedParamsForAuto() {
        Map<String, Object> body = client().buildRequestBody(
                simpleMessages(), "auto", 0.7, "thinking_max", true, null);

        assertFalse(body.containsKey("temperature"), "temperature 下发即 400，必须剔除");
        assertFalse(body.containsKey("thinking_budget"), "thinking_budget 下发即 400，必须剔除");
        assertEquals(Boolean.TRUE, body.get("enable_thinking"), "enable_thinking 实测可用，保留");
        assertEquals("auto", body.get("model"));
    }

    @Test
    @DisplayName("构建期：非 auto 模型不受影响（temperature 与 thinking_budget 照常下发）")
    void buildKeepsParamsForRegularModels() {
        Map<String, Object> body = client().buildRequestBody(
                simpleMessages(), "qwen3.8-max", 0.7, "thinking_max", true, null);

        assertEquals(0.7, body.get("temperature"));
        assertEquals(4096, body.get("thinking_budget"));
    }

    @Test
    @DisplayName("构建期：auto 带工具时 tools / tool_choice 必须保留（实测可用，不能误裁）")
    void buildKeepsToolsAndToolChoiceForAuto() {
        List<Map<String, Object>> tools = List.of(Map.of("type", "function"));
        Map<String, Object> body = client().buildRequestBody(
                simpleMessages(), "auto", 0.7, "thinking", true, tools);

        assertNotNull(body.get("tools"));
        assertEquals("auto", body.get("tool_choice"));
    }

    // ==================== 发送前兜底（ensureReasoningContent） ====================

    @Test
    @DisplayName("发送前：auto 的 5 个禁用参数全部剔除，tool_choice 保留，且不改入参（copy-on-write）")
    void sendTimeStripsUnsupportedParamsForAuto() {
        BailianClient client = client();
        Map<String, Object> request = new HashMap<>();
        request.put("model", "auto");
        request.put("messages", simpleMessages());
        request.put("temperature", 0.7);
        request.put("top_p", 0.9);
        request.put("stop", List.of("###"));
        request.put("presence_penalty", 0.5);
        request.put("thinking_budget", 2048);
        request.put("tool_choice", "none");
        request.put("tools", List.of(Map.of("type", "function")));

        Map<String, Object> sent = client.ensureReasoningContent(request);

        assertFalse(sent.containsKey("temperature"));
        assertFalse(sent.containsKey("top_p"));
        assertFalse(sent.containsKey("stop"));
        assertFalse(sent.containsKey("presence_penalty"));
        assertFalse(sent.containsKey("thinking_budget"));
        assertEquals("none", sent.get("tool_choice"), "tool_choice 实测可用，压缩请求靠它禁工具，不能裁");
        assertNotNull(sent.get("tools"));
        // 调用方持有的请求体不能被就地改写（工具循环共享同一份请求体）
        assertTrue(request.containsKey("temperature"), "入参应保持原样");
        assertTrue(request.containsKey("thinking_budget"), "入参应保持原样");
    }

    @Test
    @DisplayName("发送前：非 auto 模型原样返回（引用不变，不做多余拷贝）")
    void sendTimeLeavesOtherModelsUntouched() {
        BailianClient client = client();
        Map<String, Object> request = new HashMap<>();
        request.put("model", "deepseek-v4.1-flash");
        request.put("messages", simpleMessages());
        request.put("temperature", 0.7);
        request.put("thinking_budget", 2048);

        Map<String, Object> sent = client.ensureReasoningContent(request);

        assertSame(request, sent, "非 auto 模型不应触发拷贝");
        assertTrue(sent.containsKey("temperature"));
        assertTrue(sent.containsKey("thinking_budget"));
    }

    @Test
    @DisplayName("发送前：auto 但没有可裁参数时不拷贝；没有 model 字段或 messages 缺失也不炸")
    void sendTimeIsSafeOnEdgeInputs() {
        BailianClient client = client();

        Map<String, Object> clean = new HashMap<>();
        clean.put("model", "auto");
        clean.put("messages", simpleMessages());
        Map<String, Object> cleanSent = client.ensureReasoningContent(clean);
        assertFalse(cleanSent.containsKey("temperature"));
        assertEquals("auto", cleanSent.get("model"));

        Map<String, Object> noMessages = new HashMap<>();
        noMessages.put("model", "auto");
        noMessages.put("temperature", 0.7);
        Map<String, Object> noMessagesSent = client.ensureReasoningContent(noMessages);
        assertFalse(noMessagesSent.containsKey("temperature"), "没有 messages 也要裁掉禁用参数");

        assertNull(client.ensureReasoningContent(null), "null 入参原样返回 null，不抛异常");
    }

    // ==================== 构造辅助 ====================

    private static List<Map<String, Object>> simpleMessages() {
        List<Map<String, Object>> messages = new ArrayList<>();
        Map<String, Object> user = new HashMap<>();
        user.put("role", "user");
        user.put("content", "你好");
        messages.add(user);
        return messages;
    }
}
