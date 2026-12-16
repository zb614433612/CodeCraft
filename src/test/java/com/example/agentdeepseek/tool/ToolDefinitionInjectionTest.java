package com.example.agentdeepseek.tool;

import com.example.agentdeepseek.tool.task.TaskProgressConfig;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;

/**
 * 工具定义注入测试：验证 {@code task_progress} 字段是否被正确下发。
 *
 * <p>为什么单独测这个：搭车式更新的入口就是「模型能看到这个字段」。
 * 字段没下发，后面所有逻辑都不会被触发——这是整条链路的第一环，必须守住。</p>
 */
public class ToolDefinitionInjectionTest {

    private static int passed = 0;
    private static int failed = 0;

    public static void main(String[] args) {
        System.out.println("=== ToolDefinitionInjectionTest 开始 ===");
        try {
            testInjectForNormalTool();
            testSkipSelfTool();
            testSkipAskClarification();
            testDisabledSwitch();
            testNonObjectSchema();
        } finally {
            System.out.println("=== 结束：passed=" + passed + ", failed=" + failed + " ===");
        }
        if (failed > 0) {
            System.exit(1);
        }
    }

    /** I1：普通工具要注入，且不能污染工具自己的 schema 对象 */
    private static void testInjectForNormalTool() {
        ObjectMapper mapper = new ObjectMapper();
        ToolExecutor executor = executor(mapper, config(true));

        ObjectNode schema = mapper.createObjectNode();
        schema.put("type", "object");
        schema.set("properties", mapper.createObjectNode());

        JsonNode injected = executor.withTaskProgress("file_writer", schema);

        check("I1 注入了 task_progress", injected.path("properties").has("task_progress"),
                injected.toString());
        check("I1 字段类型为字符串", "string".equals(injected.path("properties")
                .path("task_progress").path("type").asText()), injected.toString());
        check("I1 描述含格式说明", injected.path("properties").path("task_progress")
                .path("description").asText().contains("- [-]"), injected.toString());
        check("I1 原 schema 未被污染", !schema.path("properties").has("task_progress"),
                schema.toString());
    }

    /** I2：任务工具自身不注入（否则更新任务时还要再带一份进度） */
    private static void testSkipSelfTool() {
        ObjectMapper mapper = new ObjectMapper();
        ToolExecutor executor = executor(mapper, config(true));

        ObjectNode schema = mapper.createObjectNode();
        schema.set("properties", mapper.createObjectNode());

        JsonNode injected = executor.withTaskProgress("task_manager", schema);
        check("I2 任务工具不注入", !injected.path("properties").has("task_progress"),
                injected.toString());
    }

    /** I2b：提问工具也不注入（提问时不夹带进度） */
    private static void testSkipAskClarification() {
        ObjectMapper mapper = new ObjectMapper();
        ToolExecutor executor = executor(mapper, config(true));

        ObjectNode schema = mapper.createObjectNode();
        schema.set("properties", mapper.createObjectNode());

        JsonNode injected = executor.withTaskProgress("ask_clarification", schema);
        check("I2b 提问工具不注入", !injected.path("properties").has("task_progress"),
                injected.toString());
    }

    /** I3：关闭开关后不注入 */
    private static void testDisabledSwitch() {
        ObjectMapper mapper = new ObjectMapper();
        ToolExecutor executor = executor(mapper, config(false));

        ObjectNode schema = mapper.createObjectNode();
        schema.set("properties", mapper.createObjectNode());

        JsonNode injected = executor.withTaskProgress("file_explorer", schema);
        check("I3 关闭后不注入", !injected.path("properties").has("task_progress"),
                injected.toString());
    }

    /** I4：没有 properties 的 schema 要能补出来，而不是抛异常 */
    private static void testNonObjectSchema() {
        ObjectMapper mapper = new ObjectMapper();
        ToolExecutor executor = executor(mapper, config(true));

        ObjectNode schema = mapper.createObjectNode();
        JsonNode injected = executor.withTaskProgress("command", schema);
        check("I4 能补齐 properties", injected.path("properties").has("task_progress"),
                injected.toString());

        // 非对象 schema（极端防御）：原样返回，不崩
        JsonNode raw = mapper.getNodeFactory().textNode("not-an-object");
        JsonNode returned = executor.withTaskProgress("command", raw);
        check("I4 非对象 schema 原样返回", returned.isTextual(), String.valueOf(returned));
    }

    // ==================== 辅助 ====================

    /** 构造一个只用于测试注入逻辑的执行器（其余依赖传 null，构造器只赋值不调用） */
    private static ToolExecutor executor(ObjectMapper mapper, TaskProgressConfig config) {
        return new ToolExecutor(null, mapper, null, null, null, null, null, null, null, null, null, config);
    }

    private static TaskProgressConfig config(boolean enabled) {
        TaskProgressConfig cfg = new TaskProgressConfig();
        cfg.setEnabled(enabled);
        cfg.setMaxLines(20);
        cfg.setMaxLineLength(120);
        return cfg;
    }

    private static void check(String name, boolean ok, String detail) {
        if (ok) {
            passed++;
            System.out.println("  OK  " + name);
        } else {
            failed++;
            System.out.println("  NG  " + name + " —— " + detail);
        }
    }
}
