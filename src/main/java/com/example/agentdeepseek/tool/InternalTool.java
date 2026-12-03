package com.example.agentdeepseek.tool;

import com.fasterxml.jackson.databind.JsonNode;

/**
 * 内部工具接口（不是 {@link Tool}）。
 *
 * <p><b>用途</b>：给「统一工具」的内部执行单元一个共同契约。它们只被父工具
 * （{@code git} / {@code desktop}）通过纯委托调用，不对外暴露。</p>
 *
 * <p><b>为什么不直接实现 {@link Tool}</b>：{@code ToolInitializer} 与
 * {@code ToolPermissionRegistry} 都通过 {@code List<Tool>} 自动收集 Bean，
 * 一旦实现 {@link Tool} 就会被注册进 {@link ToolRegistry}、出现在
 * {@code /api/tools/registry} 与智能体的工具勾选列表里——而这些旧工具
 * （{@code git_query} / {@code git_submit} / {@code git_branch} / {@code git_stash} /
 * {@code git_tag} / {@code git_remote} / {@code screen_capture} / {@code desktop_control}）
 * 已在 v3.0.9 合并进 {@code git} / {@code desktop}，不应再作为独立工具出现。</p>
 *
 * <p>方法签名与 {@link Tool} 完全一致，因此子工具可以直接保留原有的
 * {@code @Override} 实现，行为零变化。</p>
 */
public interface InternalTool {

    /** 获取工具名称（仅用于内部日志与描述拼装，不再对外暴露） */
    String getName();

    /** 获取工具描述（父工具拼装统一描述时可能引用） */
    String getDescription();

    /** 获取参数模式（JSON Schema），父工具拼装统一 schema 时可能引用 */
    JsonNode getParameters();

    /** 执行工具，返回结果字符串 */
    String execute(JsonNode arguments);
}
