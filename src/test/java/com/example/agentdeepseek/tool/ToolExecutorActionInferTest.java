package com.example.agentdeepseek.tool;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Method;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

/**
 * ToolExecutor.inferAgentConfigManagerAction 的推断护栏测试。
 *
 * <p><b>为什么必须锁住</b>：推断猜错会让一个「不该执行的动作」真的执行——
 * 「想创建却忘传 action」若被推断成 update_tools，而 update_tools 缺 agent_config_id 会回退
 * 「当前会话智能体」，等于把当前会话的工具清单覆盖掉，代价远大于新建失败。
 * 同时 create / delete 必须永不参与推断。</p>
 *
 * <p>实现方式：用真实 ToolExecutor 实例反射调用私有方法；依赖全传 null——
 * 推断方法只用参数判断，不碰任何注入字段（同 ToolMetadataConsistencyCheck.inferSelfTest）。</p>
 */
class ToolExecutorActionInferTest {

    private final ObjectMapper mapper = new ObjectMapper();

    /** 12 参构造器（第 2 个是 ObjectMapper），其余依赖推断方法不用 → 全传 null */
    private final ToolExecutor executor = new ToolExecutor(null, mapper, null, null, null, null, null,
            null, null, null, null, null);

    @Test
    @DisplayName("G1 带 name 且无 agent_config_id → 绝不推断成 update_tools（护栏）")
    void nameWithoutConfigIdIsNeverInferredAsUpdateTools() throws Exception {
        assertNull(infer("{\"name\":\"代码评审助手\",\"tools\":[\"file_explorer\"]}"),
                "带 name 是想新建，推断成 update_tools 会覆盖当前会话的工具清单");
    }

    @Test
    @DisplayName("G2 护栏优先于 system_prompt 推断")
    void nameGuardBeatsSystemPromptInference() throws Exception {
        assertNull(infer("{\"name\":\"x\",\"system_prompt\":\"abc\"}"),
                "带 name 不带 agent_config_id 时，不得因 system_prompt 被推断成 update_prompt");
    }

    @Test
    @DisplayName("G3 带了 agent_config_id 时既有推断不变（护栏不生效）")
    void existingInferenceUnchangedWithConfigId() throws Exception {
        assertEquals("update_tools",
                infer("{\"name\":\"x\",\"agent_config_id\":1,\"tools\":[\"file_explorer\"]}"));
    }

    @Test
    @DisplayName("G4 只带 tools 数组 → update_tools（既有行为）")
    void toolsArrayStillInfersUpdateTools() throws Exception {
        assertEquals("update_tools", infer("{\"tools\":[\"file_explorer\"]}"));
    }

    @Test
    @DisplayName("G5 只带 system_prompt → update_prompt（既有行为）")
    void systemPromptStillInfersUpdatePrompt() throws Exception {
        assertEquals("update_prompt", infer("{\"system_prompt\":\"abc\"}"));
    }

    @Test
    @DisplayName("G6 空参数 → 不猜")
    void emptyArgsInfersNothing() throws Exception {
        assertNull(infer("{}"));
    }

    @Test
    @DisplayName("G7 delete 形状永不参与推断")
    void deleteShapeIsNeverInferred() throws Exception {
        assertNull(infer("{\"agent_config_id\":57,\"confirm\":true}"), "delete 不得被自动推断");
        assertNull(infer("{\"agent_config_id\":57}"), "只带 id 的 delete 形状也不得被自动推断");
    }

    // ==================== 辅助 ====================

    private String infer(String argsJson) throws Exception {
        Method m = ToolExecutor.class.getDeclaredMethod("inferAgentConfigManagerAction", JsonNode.class);
        m.setAccessible(true);
        return (String) m.invoke(executor, mapper.readTree(argsJson));
    }
}
