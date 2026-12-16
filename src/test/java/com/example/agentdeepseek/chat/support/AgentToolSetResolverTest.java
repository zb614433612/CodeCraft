package com.example.agentdeepseek.chat.support;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;

/**
 * 智能体工具清单解析规则的护栏测试。
 *
 * <p>这条规则被「准备会话上下文」与「工具循环每轮刷新」两处共用，
 * 锁住「空 → 默认工具组」「能解析 → 原样」「坏数据 → 默认工具组」三种结局。</p>
 */
class AgentToolSetResolverTest {

    private final ObjectMapper mapper = new ObjectMapper();

    @Test
    @DisplayName("配置为空（null / 空串）时回退默认工具组")
    void emptyFallsBackToDefault() {
        List<String> defaults = List.of("file_explorer", "command");

        assertEquals(defaults, AgentToolSetResolver.resolve(null, defaults, mapper));
        assertEquals(defaults, AgentToolSetResolver.resolve("   ", defaults, mapper));
    }

    @Test
    @DisplayName("能解析时必须原样返回并保留顺序")
    void parsesAndKeepsOrder() {
        List<String> resolved = AgentToolSetResolver.resolve(
                "[\"command\",\"file_explorer\"]", List.of("default_a"), mapper);

        assertEquals(List.of("command", "file_explorer"), resolved);
    }

    @Test
    @DisplayName("空数组 / 非法 JSON 都回退默认工具组（绝不返回「一个工具都没有」）")
    void emptyArrayOrBrokenJsonFallsBack() {
        List<String> defaults = List.of("file_explorer");

        assertEquals(defaults, AgentToolSetResolver.resolve("[]", defaults, mapper));
        assertEquals(defaults, AgentToolSetResolver.resolve("{broken", defaults, mapper));
    }

    @Test
    @DisplayName("默认工具组为 null 时不抛异常，返回空列表")
    void nullDefaultsNeverThrows() {
        List<String> resolved = AgentToolSetResolver.resolve(null, null, mapper);
        assertNotNull(resolved);
        assertEquals(List.of(), resolved);
    }

    @Test
    @DisplayName("数组里的空串 / null 元素被剔除")
    void stripsBlankItems() {
        List<String> resolved = AgentToolSetResolver.resolve(
                "[\"a\",\"\",\"  \",null,\"b\"]", List.of("default_a"), mapper);

        assertEquals(List.of("a", "b"), resolved);
    }
}
