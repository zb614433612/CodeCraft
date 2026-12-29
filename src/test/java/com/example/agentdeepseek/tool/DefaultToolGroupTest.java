package com.example.agentdeepseek.tool;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.yaml.snakeyaml.Yaml;

import java.io.InputStream;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 默认工具组的「工具是否真的下发」护栏测试。
 *
 * <p>为什么需要：工具类写了、{@code ToolRegistry} 也注册了，并不等于模型能看见它——
 * 默认智能体的工具清单来自 {@code application.yml → deepseek.tool-groups}，漏掉一个名字，
 * 模型既收不到声明，调用时还会被授权白名单拒绝，而且不会有任何报错提示。
 * 2026-12-17 就漏了 {@code read_tool_result}：所有截断提示都在指引它，却调不动。</p>
 */
class DefaultToolGroupTest {

    /** 默认提示词组名（与 DeepSeekServiceImpl.DEFAULT_PROMPT_FILE_NAME 一致） */
    private static final String DEFAULT_GROUP = "code_agent_prompt.txt";

    @Test
    @DisplayName("默认工具组必须包含 read_tool_result（统一截断的续读入口，漏掉则截断提示全是死路）")
    void defaultToolGroupContainsReadToolResult() {
        List<String> tools = loadDefaultToolGroup();
        assertTrue(tools.contains("read_tool_result"),
                "application.yml 的 " + DEFAULT_GROUP + " 工具组缺少 read_tool_result："
                        + "默认智能体既看不到该工具、调用也会被白名单拒绝");
    }

    @Test
    @DisplayName("默认工具组必须包含 agent_config_manager（模型自管理智能体工具清单的入口）")
    void defaultToolGroupContainsAgentConfigManager() {
        List<String> tools = loadDefaultToolGroup();
        assertTrue(tools.contains("agent_config_manager"),
                "application.yml 的 " + DEFAULT_GROUP + " 工具组缺少 agent_config_manager");
    }

    @Test
    @DisplayName("默认工具组必须包含 image_generate / video_generate（未限定工具的智能体靠它拿到声明；非百炼在请求级剔除）")
    void defaultToolGroupContainsMediaGenerationTools() {
        List<String> tools = loadDefaultToolGroup();
        assertTrue(tools.contains("image_generate"),
                "application.yml 的 " + DEFAULT_GROUP + " 工具组缺少 image_generate："
                        + "默认/未限定工具的智能体即使使用百炼也看不到生图工具");
        assertTrue(tools.contains("video_generate"),
                "application.yml 的 " + DEFAULT_GROUP + " 工具组缺少 video_generate："
                        + "默认/未限定工具的智能体即使使用百炼也看不到视频工具");
    }

    @SuppressWarnings("unchecked")
    private List<String> loadDefaultToolGroup() {
        try (InputStream in = getClass().getClassLoader().getResourceAsStream("application.yml")) {
            assertNotNull(in, "classpath 上找不到 application.yml");
            Map<String, Object> root = new Yaml().load(in);
            Map<String, Object> deepseek = (Map<String, Object>) root.get("deepseek");
            assertNotNull(deepseek, "application.yml 缺少 deepseek 段");
            Map<String, Object> groups = (Map<String, Object>) deepseek.get("tool-groups");
            assertNotNull(groups, "application.yml 缺少 deepseek.tool-groups 段");
            List<String> names = (List<String>) groups.get(DEFAULT_GROUP);
            assertNotNull(names, "tool-groups 里没有 " + DEFAULT_GROUP);
            return names;
        } catch (Exception e) {
            throw new AssertionError("读取 application.yml 失败: " + e.getMessage(), e);
        }
    }
}
