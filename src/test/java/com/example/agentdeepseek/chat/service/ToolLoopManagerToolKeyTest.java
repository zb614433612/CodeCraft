package com.example.agentdeepseek.chat.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * ToolLoopManager 重复调用签名（extractToolKey）的 agent_config_manager 分支测试。
 *
 * <p><b>为什么必须锁住</b>：签名只取 agent_config_id 时，create 会塌成
 * {@code agent_config_manager:create}——连续建两个不同名智能体会被判原地打转并终止循环；
 * delete 的「预览 → 真删」又是同 id 的两次调用，模型多预览一轮就会命中阈值 3。</p>
 *
 * <p>构造方式与 {@code agent/SubAgentRepeatDetectTest:26} 一致：{@code objectMapper} 是
 * {@code ToolLoopManager} 的字段内联 new，两个被测方法都是 public，纯逻辑不依赖构造参数。</p>
 */
class ToolLoopManagerToolKeyTest {

    private final ObjectMapper mapper = new ObjectMapper();

    private final ToolLoopManager manager = new ToolLoopManager(null, null, null);

    @Test
    @DisplayName("L1 create 签名带 name 维度：不同名不相等")
    void createKeyCarriesNameDimension() {
        String a = manager.extractToolKey("agent_config_manager", "{\"action\":\"create\",\"name\":\"A\"}");
        String b = manager.extractToolKey("agent_config_manager", "{\"action\":\"create\",\"name\":\"B\"}");

        assertEquals("agent_config_manager:create:A", a);
        assertNotEquals(a, b, "连续建两个不同名智能体不得被判原地打转");
    }

    @Test
    @DisplayName("L2 delete 签名带 id 与 confirm 维度（只认布尔 true）")
    void deleteKeyCarriesConfigIdAndConfirmDimension() {
        String preview = manager.extractToolKey("agent_config_manager",
                "{\"action\":\"delete\",\"agent_config_id\":57}");
        String real = manager.extractToolKey("agent_config_manager",
                "{\"action\":\"delete\",\"agent_config_id\":57,\"confirm\":true}");
        String strTrue = manager.extractToolKey("agent_config_manager",
                "{\"action\":\"delete\",\"agent_config_id\":57,\"confirm\":\"true\"}");

        assertEquals("agent_config_manager:delete:57", preview);
        assertEquals("agent_config_manager:delete:57:confirm", real);
        assertNotEquals(preview, real, "两段式「预览 → 真删」不得同签名");
        assertEquals("agent_config_manager:delete:57", strTrue, "非布尔 true 视同未确认");
    }

    @Test
    @DisplayName("L3 update_tools 签名保持现状（目标 + 清单长度）")
    void updateToolsKeyUnchanged() {
        String key = manager.extractToolKey("agent_config_manager",
                "{\"action\":\"update_tools\",\"agent_config_id\":1,\"tools\":[\"a\",\"b\"]}");

        assertEquals("agent_config_manager:update_tools:1:2", key);
    }

    @Test
    @DisplayName("L4 list / get 签名保持现状（detail 为空时不加尾冒号）")
    void listAndGetKeysUnchanged() {
        assertEquals("agent_config_manager:list:1", manager.extractToolKey("agent_config_manager",
                "{\"action\":\"list\",\"agent_config_id\":1}"));
        assertEquals("agent_config_manager:list", manager.extractToolKey("agent_config_manager",
                "{\"action\":\"list\"}"));
    }

    @Test
    @DisplayName("L5 连续建 3 个不同名智能体 → 不判打转")
    void threeDifferentCreateNamesAreNotALoop() {
        List<Map<String, Object>> messages = new ArrayList<>();
        messages.add(assistantMsg("agent_config_manager|{\"action\":\"create\",\"name\":\"A\"}"));
        messages.add(assistantMsg("agent_config_manager|{\"action\":\"create\",\"name\":\"B\"}"));
        messages.add(assistantMsg("agent_config_manager|{\"action\":\"create\",\"name\":\"C\"}"));

        assertFalse(manager.hasRepeatedCalls(messages, 3), "3 条签名互不相同 → 不是死循环");
    }

    @Test
    @DisplayName("L6 同 name 连续 create、同 id 连续预览仍判打转（属预期行为）")
    void sameNameCreateAndSameIdPreviewStillCountAsLoop() {
        List<Map<String, Object>> sameName = new ArrayList<>();
        for (int i = 0; i < 3; i++) {
            sameName.add(assistantMsg("agent_config_manager|{\"action\":\"create\",\"name\":\"A\"}"));
        }
        assertTrue(manager.hasRepeatedCalls(sameName, 3), "同一 name 连续 create 仍算原地打转");

        List<Map<String, Object>> samePreview = new ArrayList<>();
        for (int i = 0; i < 3; i++) {
            samePreview.add(assistantMsg(
                    "agent_config_manager|{\"action\":\"delete\",\"agent_config_id\":57}"));
        }
        assertTrue(manager.hasRepeatedCalls(samePreview, 3), "同一 id 连续预览仍算原地打转");
    }

    // ==================== 辅助 ====================

    /**
     * 造一条 assistant 工具调用消息。
     *
     * <p>不能跨包调用 {@code agent/SubAgentRepeatDetectTest.assistantMsg}（那是包私有 static），
     * 故在此自建。三个坑：{@code role} 必须严格是 "assistant"、必须含 {@code tool_calls} 键
     * （否则 hasRepeatedCalls 静默 continue，会造成 L5 假绿 / L6 假红）、值必须是 ArrayNode
     * （源码里会 (JsonNode) 强转），元素形如 {@code {"function":{"name":…,"arguments":"…"}}}，
     * 且 {@code arguments} 是字符串不是对象。</p>
     */
    private Map<String, Object> assistantMsg(String... toolCallSpecs) {
        Map<String, Object> msg = new HashMap<>();
        msg.put("role", "assistant");
        msg.put("content", "");
        ArrayNode calls = mapper.createArrayNode();
        int i = 0;
        for (String spec : toolCallSpecs) {
            int sep = spec.indexOf('|');
            String name = sep >= 0 ? spec.substring(0, sep) : spec;
            String arguments = sep >= 0 ? spec.substring(sep + 1) : "{}";
            ObjectNode call = mapper.createObjectNode();
            call.put("id", "call_" + (i++));
            ObjectNode fn = call.putObject("function");
            fn.put("name", name);
            fn.put("arguments", arguments);
            calls.add(call);
        }
        msg.put("tool_calls", calls);
        return msg;
    }
}
