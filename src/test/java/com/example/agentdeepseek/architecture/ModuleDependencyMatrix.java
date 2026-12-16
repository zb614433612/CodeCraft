package com.example.agentdeepseek.architecture;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 域间依赖矩阵（模块边界守卫的**唯一数据源**，写在代码里）。
 *
 * <p>行 = 调用方域，列 = 被调用方域；集合内列出的目标域即「允许依赖」（仅经对域 {@code service/} 门面接口）。
 * {@link #PLATFORM} 是平台基础行（{@code common} / {@code config} / {@code util} / {@code filter} 统一映射）。
 * 这是依赖矩阵的<strong>唯一定义</strong>，不再有第二份文档矩阵需要同步。</p>
 *
 * <p><b>为什么放代码里</b>：矩阵是守卫的<em>规则数据</em>，与规则代码放在一起才能被编译器检查拼写与类型、
 * 被 IDE 跳转、被重构覆盖；放在 Markdown 文档里靠字符串解析，改一个字符、少一列都不会在编译期暴露。</p>
 */
final class ModuleDependencyMatrix {

    private ModuleDependencyMatrix() {
    }

    /** 平台基础行标识（对应 common / config / util / filter 四个包） */
    static final String PLATFORM = "platform";

    /** 13 个业务域（顺序与文档矩阵列顺序一致） */
    static final List<String> DOMAINS = List.of(
            "chat", "conversation", "agent", "llm", "cost", "tool",
            "workspace", "git", "asset", "datasource", "knowledge", "ops", "p2p");

    /** 行 → 允许的被调域集合（含 {@link #PLATFORM} 行） */
    private static final Map<String, Set<String>> MATRIX = buildMatrix();

    /** 全量矩阵（只读）。key 顺序 = 上面 DOMAINS 的声明顺序 + platform。 */
    static Map<String, Set<String>> matrix() {
        return MATRIX;
    }

    /** 某一行（调用方）允许依赖的目标域集合；未知行返回空集合（即不允许依赖任何域）。 */
    static Set<String> allowedTargets(String from) {
        Set<String> targets = MATRIX.get(from);
        return targets == null ? Set.of() : targets;
    }

    static boolean allows(String from, String to) {
        return allowedTargets(from).contains(to);
    }

    private static Map<String, Set<String>> buildMatrix() {
        Map<String, Set<String>> m = new LinkedHashMap<>();

        // chat：唯一允许「广泛依赖」的编排者域（不依赖 p2p）
        m.put("chat", Set.of(
                "conversation", "agent", "llm", "cost", "tool", "workspace", "git",
                "asset", "datasource", "knowledge", "ops", PLATFORM));

        // conversation：仅清理级联相关的三个域（agent / cost / asset），均经各自门面
        m.put("conversation", Set.of("agent", "cost", "asset", PLATFORM));

        // agent：协作委托走 chat 门面，工具 / 工作区 / 资产 / 知识 / 运维
        m.put("agent", Set.of(
                "chat", "conversation", "llm", "tool", "workspace",
                "asset", "knowledge", "ops", PLATFORM));

        // llm：只读运维侧门面
        m.put("llm", Set.of("ops", PLATFORM));

        // cost：读会话与 llm 域的用量/定价能力
        m.put("cost", Set.of("conversation", "llm", PLATFORM));

        // tool：不依赖 chat，避免引擎与工具互相咬死
        m.put("tool", Set.of(
                "conversation", "agent", "workspace", "git", "asset",
                "datasource", "knowledge", "ops", PLATFORM));

        // workspace：项目/文件/快照/构建等能力面广，但都走门面
        m.put("workspace", Set.of(
                "conversation", "llm", "tool", "git", "datasource",
                "knowledge", "ops", PLATFORM));

        // git：只依赖工作区与运维
        m.put("git", Set.of("workspace", "ops", PLATFORM));

        // asset：视觉能力依赖 llm，存储落在 workspace
        m.put("asset", Set.of("llm", "workspace", "ops", PLATFORM));

        // datasource：仅运维侧配置
        m.put("datasource", Set.of("ops", PLATFORM));

        // knowledge：经验总结用 llm，技能校验用 tool 元数据
        m.put("knowledge", Set.of("llm", "tool", "workspace", "ops", PLATFORM));

        // ops：运维与接入，唯一允许依赖 p2p 的域（定时任务 / MCP / 系统管理）
        m.put("ops", Set.of(
                "chat", "conversation", "agent", "llm", "cost", "tool",
                "workspace", "datasource", "knowledge", "p2p", PLATFORM));

        // p2p：远端调用走 chat 门面，其余为会话/智能体/运维
        m.put("p2p", Set.of("chat", "conversation", "agent", "ops", PLATFORM));

        // platform：平台基础不依赖任何业务域（只被依赖）
        m.put(PLATFORM, Set.of());

        Map<String, Set<String>> frozen = new LinkedHashMap<>();
        m.forEach((k, v) -> frozen.put(k, Set.copyOf(v)));
        return Collections.unmodifiableMap(frozen);
    }
}
