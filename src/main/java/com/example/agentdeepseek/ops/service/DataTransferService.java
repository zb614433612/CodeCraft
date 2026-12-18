package com.example.agentdeepseek.ops.service;

import java.util.List;
import java.util.Map;

/**
 * 数据导出 / 导入服务。
 *
 * <p>按「类别」导出可迁移的数据（LLM 配置、智能体、技能、聊天记录、经验、MCP、数据库连接），
 * 导入时按父表优先的顺序回写，并重置自增序列避免主键冲突。</p>
 *
 * <p>批次 11c：从原本的无接口类拆为接口 + 实现，实现在 {@code impl} 子包；
 * {@code CategoryDef} 与 {@code CATEGORIES} 随接口上移，调用方写法不变。</p>
 */
public interface DataTransferService {

    /**
     * 类别定义：顺序 = 导出顺序 = 导入顺序（父表先于子表，满足外键依赖）。
     *
     * @param key    接口与备份 JSON 中的键
     * @param label  界面展示名
     * @param tables 涉及的表，父表在前
     */
    record CategoryDef(String key, String label, List<String> tables) {
    }

    /** 全部可导出类别 */
    List<CategoryDef> CATEGORIES = List.of(
            new CategoryDef("llmProvider", "LLM 配置", List.of("llm_provider")),
            new CategoryDef("agent", "智能体", List.of("agent_config")),
            new CategoryDef("skill", "技能", List.of("skill")),
            new CategoryDef("chat", "聊天记录", List.of("conversation", "conversation_message", "conversation_compaction")),
            new CategoryDef("lesson", "踩坑经验", List.of("lesson", "lesson_rule")),
            new CategoryDef("mcp", "MCP 服务器", List.of("mcp_server")),
            new CategoryDef("dbConnection", "数据库连接", List.of("db_connection")),
            // 2026-12-17：ACP 双向接入。二期起「acp」类别包含外部 ACP Agent 配置（父表在前）+
            // 方向 A 会话记录。导入后**不自动连接**（外部子进程不会随导入被拉起）。
            new CategoryDef("acp", "ACP 接入", List.of("acp_agent_config", "acp_session_record"))
    );

    /**
     * 导出数据。
     *
     * @param categoryKeys 要导出的类别 key；为空或 null 表示全部
     * @return 备份包：含导出时间、版本与各表数据
     */
    Map<String, Object> exportData(List<String> categoryKeys);

    /**
     * 各类别的数据量统计（界面展示用）。
     */
    Map<String, Object> stats();

    /**
     * 导入备份包。
     *
     * <p>按类别顺序回写（父表先于子表），行级 upsert 避免主键冲突，最后重置自增序列。</p>
     *
     * @param bundle 备份包内容
     * @return 各类别的导入行数统计
     */
    Map<String, Object> importData(Map<String, Object> bundle);
}
