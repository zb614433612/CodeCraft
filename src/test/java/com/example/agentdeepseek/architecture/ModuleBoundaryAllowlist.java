package com.example.agentdeepseek.architecture;

import java.util.List;

/**
 * 模块边界守卫的豁免清单（批次 0 建立，随各批重构递减）。
 *
 * <p><b>为什么是 Java 常量而不是 txt</b>：早先版本把清单放在
 * {@code src/test/resources/module-boundary-allowlist.txt}，靠手工解析「规则码|路径|原因|批次」。
 * 那样有三个问题：格式错一位就静默失效、改动无法被编译器检查、文件与守卫代码分离后
 * 容易忘了同步规则码。改成常量后，每条豁免都是结构化数据，IDE 能跳转、改名能被重构覆盖。</p>
 *
 * <p><b>规矩（硬性）</b>：</p>
 * <ol>
 *   <li><b>只减不增</b> —— 新增代码不允许再进这张表；</li>
 *   <li>每批重构完成后，必须删掉该域条目，不允许长期豁免；</li>
 *   <li>{@code rule} 必须与 {@link ModuleBoundaryTest} 里的规则常量完全一致，否则豁免不生效。</li>
 * </ol>
 */
final class ModuleBoundaryAllowlist {

    private ModuleBoundaryAllowlist() {
    }

    /**
     * 一条豁免记录。
     *
     * @param rule         规则码（必须与守卫常量一致）
     * @param path         源文件相对路径（相对 {@code src/main/java}）
     * @param reason       为什么现在还不能改
     * @param plannedBatch 计划在哪一批移除
     */
    record Entry(String rule, String path, String reason, String plannedBatch) {

        /** 与守卫的 {@code Violation.key()} 同构：规则码|路径 */
        String key() {
            return rule + "|" + path;
        }
    }

    // ============ R1 控制器直连数据访问层：批次 1 已全部收口，无豁免 ============
    //  收口方式：ConversationController / SnapshotController 走会话域门面；
    //           LLMProviderController / ProviderModelListController 走 ProviderConfigService；
    //           P2pController 走 P2pPeerService。

    // ============ R4 数据访问接口把 SQL 写在注解里（随各域外置 XML 递减）============
    //  批次 2 已外置：cost 域 LlmTokenUsageMapper（15 条 → resources/mapper/cost/）
    //  批次 3 已外置：datasource 域 DbConnectionMapper（6 条 → resources/mapper/datasource/）
    //  批次 4 已外置：asset 域 FileAssetMapper + FileReferenceMapper（20 条 → resources/mapper/asset/）

    static final List<Entry> ENTRIES = List.of(
            // ---- 批次 6 已外置：knowledge 域 LessonMapper / LessonNormCacheMapper / LessonRuleMapper / SkillMapper（43 条语句）----

            // ---- 批次 7 已外置：llm 域 ProviderConfigMapper（6 条语句）----

            // ---- 批次 8 已外置：conversation 域三个 Mapper（共 38 条语句）----

            // ---- 批次 8a：conversation 域 Mapper 被外部直接引用 ----
            //  这是域化后暴露出来的既有耦合（此前所有 Mapper 平铺在同一个包里，不存在「跨域」概念）。
            //  调用方全是「读会话 / 消息历史」，正确收口是给 conversation 域加一个查询门面，
            //  与对话引擎（DeepSeekServiceImpl / ContextBuilder）的重构合并做，计划批次 8b。
            entry("R2-跨域禁引他域数据访问层", "cost/service/impl/TokenUsageServiceImpl.java", "用量按会话聚合，需读会话表", "批次8b"),
            entry("R2-跨域禁引他域数据访问层", "p2p/agent/P2pAgentService.java", "P2P 调用需桥接会话与消息写入", "批次8b"),
            entry("R2-跨域禁引他域数据访问层", "scheduler/ScheduleTaskScheduler.java", "定时任务需按会话归属执行", "批次8b"),
            entry("R2-跨域禁引他域数据访问层", "service/agentactivity/AgentActivityServiceImpl.java", "智能体活跃度按会话统计", "批次8b"),
            entry("R2-跨域禁引他域数据访问层", "service/agentinvoke/AgentInvokeServiceImpl.java", "跨智能体委托需关联会话", "批次8b"),
            entry("R2-跨域禁引他域数据访问层", "service/impl/CompactionService.java", "压缩链路读写消息与压缩记录", "批次8b"),
            entry("R2-跨域禁引他域数据访问层", "service/impl/ContextBuilder.java", "上下文组装需读会话历史", "批次8b"),
            entry("R2-跨域禁引他域数据访问层", "service/impl/DeepSeekServiceImpl.java", "对话引擎读写会话与消息", "批次12"),
            entry("R2-跨域禁引他域数据访问层", "service/impl/MessagePersister.java", "消息落库组件", "批次12"),
            entry("R2-跨域禁引他域数据访问层", "service/subagent/SubAgentQueryServiceImpl.java", "子Agent 结果按会话查询", "批次8b"),
            entry("R2-跨域禁引他域数据访问层", "tool/impl/AgentTool.java", "工具需读取本会话消息", "批次8b"),
            entry("R2-跨域禁引他域数据访问层", "tool/impl/QueryToolHistoryTool.java", "工具需查询历史工具调用", "批次8b"),

            // ---- 批次 9：会话与消息域（其余）----

            // ---- 批次 10：智能体域 ----
            entry("R4", "mapper/AgentConfigMapper.java", "注解 SQL 待外置 XML", "批次10"),
            entry("R4", "mapper/AgentInvokeLogMapper.java", "注解 SQL 待外置 XML", "批次10"),
            entry("R4", "mapper/SubAgentLogMapper.java", "注解 SQL 待外置 XML", "批次10"),

            // ---- 批次 11：运维与接入域 ----
            entry("R4", "mapper/McpServerMapper.java", "注解 SQL 待外置 XML", "批次11"),
            entry("R4", "mapper/MenuMapper.java", "注解 SQL 待外置 XML", "批次11"),
            entry("R4", "mapper/RoleMapper.java", "注解 SQL 待外置 XML", "批次11"),
            entry("R4", "mapper/RoleMenuMapper.java", "注解 SQL 待外置 XML", "批次11"),
            entry("R4", "mapper/ScheduleTaskMapper.java", "注解 SQL 待外置 XML", "批次11"),
            entry("R4", "mapper/SysConfigMapper.java", "注解 SQL 待外置 XML", "批次11"),
            entry("R4", "mapper/UserMapper.java", "注解 SQL 待外置 XML", "批次11"),

            // ---- 批次 12：对话引擎（永远最后）----

            // ---- 批次 13：P2P 协作域 ----
            entry("R4", "mapper/P2pAgentAuthorizationMapper.java", "注解 SQL 待外置 XML", "批次13"),
            entry("R4", "mapper/P2pAgentConversationMapper.java", "注解 SQL 待外置 XML", "批次13"),
            entry("R4", "mapper/P2pChatMessageMapper.java", "注解 SQL 待外置 XML", "批次13"),
            entry("R4", "mapper/P2pKnownPeerMapper.java", "注解 SQL 待外置 XML", "批次13"),

            // ============ R5 实现类不在 impl 子包（随 agent 域批次 10 收敛）============
            entry("R5", "service/agentactivity/AgentActivityServiceImpl.java",
                    "域包内接口与实现同包，待拆 impl", "批次10"),
            entry("R5", "service/agentinvoke/AgentInvokeServiceImpl.java",
                    "域包内接口与实现同包，待拆 impl", "批次10"),
            entry("R5", "service/subagent/SubAgentQueryServiceImpl.java",
                    "域包内接口与实现同包，待拆 impl", "批次10")
    );

    /** 规则码简写 → 守卫里的完整常量值 */
    private static Entry entry(String ruleCode, String path, String reason, String plannedBatch) {
        String rule = switch (ruleCode) {
            case "R1" -> "R1-控制器禁引数据访问层";
            case "R4" -> "R4-数据访问接口禁写SQL注解";
            case "R5" -> "R5-实现类必须在impl子包";
            default -> ruleCode;
        };
        return new Entry(rule, "com/example/agentdeepseek/" + path, reason, plannedBatch);
    }
}