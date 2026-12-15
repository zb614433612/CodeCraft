package com.example.agentdeepseek.architecture;

import java.util.ArrayList;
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
 *
 * <p><b>批次 19 基线</b>：守卫新增 R6 矩阵校验 + R2 跨域 support 检查后，把存量跨域引用
 * 如实登记为基线（共 40 条：29 条跨域 support + 11 条矩阵未登记的互引），
 * 目的是把「现状债」显性化、锁住不再新增，再逐批收敛。后续改动不允许向本表追加条目。</p>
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

    static final List<Entry> ENTRIES = build();

    private static List<Entry> build() {
        List<Entry> entries = new ArrayList<>();
        // ============ R1 / R4 / R5：批次 1~13 已全部收口，无豁免 ============

        // ============ 批次 19 基线：R2-跨域禁引他域支持类（只减不增） ============
        // 证据：守卫报告 target/module-boundary-report.txt；按域收敛（优先把 llm.support 收口为门面/共享内核）

        // ---- agent ----
        entries.add(entry("R2_SUPPORT", "agent/service/subagent/AgentForkManager.java",
                "跨域复用 llm 客户端（LLMClientManager/LLMClient）", "待 llm 共享内核收口"));
        entries.add(entry("R2_SUPPORT", "agent/service/subagent/SubAgentStreamAggregator.java",
                "跨域复用 llm 客户端（LLMClient）", "待 llm 共享内核收口"));

        // ---- asset ----
        entries.add(entry("R2_SUPPORT", "asset/service/impl/FileAssetServiceImpl.java",
                "跨域复用 llm 客户端管理器", "待 llm 共享内核收口"));
        entries.add(entry("R2_SUPPORT", "asset/support/FilesApiClientManager.java",
                "跨域复用 llm 客户端/WebClient 管理器", "待 llm 共享内核收口"));
        entries.add(entry("R2_SUPPORT", "asset/support/FileVisionService.java",
                "跨域复用 llm 模型能力规则（ModelCapabilityRules）", "待 llm 共享内核收口"));

        // ---- chat ----
        entries.add(entry("R2_SUPPORT", "chat/service/impl/CompactionService.java",
                "压缩摘要调用 llm 客户端（LLMClient/LLMClientManager）", "待 llm 共享内核收口"));
        entries.add(entry("R2_SUPPORT", "chat/service/impl/ContextBuilder.java",
                "上下文拼装用 asset.FileVisionService + llm 客户端/清洗器", "待 llm/asset 门面收口"));
        entries.add(entry("R2_SUPPORT", "chat/service/impl/DeepSeekServiceImpl.java",
                "对话中枢直接使用 llm.support 客户端/解析器 + asset/knowledge support", "待 llm/asset/knowledge 门面收口"));
        entries.add(entry("R2_SUPPORT", "chat/service/PromptOptimizeService.java",
                "提示词优化调用 llm 客户端", "待 llm 共享内核收口"));
        entries.add(entry("R2_SUPPORT", "chat/support/ChatRequestFields.java",
                "参数归一化复用 llm 域 LLMClient 的模型名归一工具", "待 llm 共享内核收口"));

        // ---- cost ----
        entries.add(entry("R2_SUPPORT", "cost/service/impl/TokenUsageServiceImpl.java",
                "成本统计复用 llm 定价配置/峰谷策略/用量解析器", "待 llm 定价门面收口"));

        // ---- knowledge ----
        entries.add(entry("R2_SUPPORT", "knowledge/service/lesson/LessonDetourService.java",
                "经验小结调用 llm 客户端", "待 llm 共享内核收口"));
        entries.add(entry("R2_SUPPORT", "knowledge/service/lesson/LessonNormalizerService.java",
                "经验归一化调用 llm 客户端", "待 llm 共享内核收口"));
        entries.add(entry("R2_SUPPORT", "knowledge/service/lesson/LessonReviewService.java",
                "经验复核调用 llm 客户端", "待 llm 共享内核收口"));

        // ---- llm ----
        entries.add(entry("R2_SUPPORT", "llm/service/impl/ProviderCapabilityServiceImpl.java",
                "能力查询复用 asset.FileVisionService", "待 asset 门面收口"));

        // ---- ops ----
        entries.add(entry("R2_SUPPORT", "ops/controller/SystemController.java",
                "重置数据/刷新客户端时调用 llm.support.LLMClientManager", "待 llm 门面收口"));

        // ---- tool ----
        entries.add(entry("R2_SUPPORT", "tool/impl/DeepSeekAnalyzer.java",
                "工具分析调用 llm 客户端", "待 llm 共享内核收口"));
        entries.add(entry("R2_SUPPORT", "tool/impl/ExecuteSqlTool.java",
                "SQL 工具复用 datasource.support（连接管理/执行器）", "待 datasource 门面收口"));
        entries.add(entry("R2_SUPPORT", "tool/impl/FileWriterTool.java",
                "写文件工具复用 workspace.support.TrashService", "待 workspace 门面收口"));
        entries.add(entry("R2_SUPPORT", "tool/impl/GitBranchTool.java",
                "Git 工具复用 git.support.GitCommandExecutor", "待 git 门面收口"));
        entries.add(entry("R2_SUPPORT", "tool/impl/GitQueryTool.java",
                "Git 工具复用 git.support.GitCommandExecutor", "待 git 门面收口"));
        entries.add(entry("R2_SUPPORT", "tool/impl/GitRemoteTool.java",
                "Git 工具复用 git.support.GitCommandExecutor", "待 git 门面收口"));
        entries.add(entry("R2_SUPPORT", "tool/impl/GitStashTool.java",
                "Git 工具复用 git.support.GitCommandExecutor", "待 git 门面收口"));
        entries.add(entry("R2_SUPPORT", "tool/impl/GitSubmitTool.java",
                "Git 工具复用 git.support.GitCommandExecutor", "待 git 门面收口"));
        entries.add(entry("R2_SUPPORT", "tool/impl/GitTagTool.java",
                "Git 工具复用 git.support.GitCommandExecutor", "待 git 门面收口"));
        entries.add(entry("R2_SUPPORT", "tool/impl/SearchTool.java",
                "联网搜索复用 llm 域搜索 API 客户端", "待 llm 共享内核收口"));
        entries.add(entry("R2_SUPPORT", "tool/impl/WebFetchTool.java",
                "网页抓取复用 llm 域搜索 API 客户端", "待 llm 共享内核收口"));
        entries.add(entry("R2_SUPPORT", "tool/impl/webfetch/OfficialApiChannel.java",
                "官方抓取通道复用 llm 域搜索 API 客户端", "待 llm 共享内核收口"));

        // ---- workspace ----
        entries.add(entry("R2_SUPPORT", "workspace/service/impl/ProjectBuildServiceImpl.java",
                "构建命令查找复用 tool.support.ShellDiscoveryService", "待 tool 门面收口"));

        // ============ 批次 19 基线：R6-跨域依赖不在矩阵内（只减不增） ============
        // 均为评审确认的存量债务（未在矩阵登记），待抽门面或下沉后删除；新代码不得新增

        // ---- datasource → p2p ----
        entries.add(entry("R6", "datasource/support/CredentialCipher.java",
                "复用 p2p.security.P2pCrypto（AES-GCM）加密数据库密码", "待加密工具下沉后移除"));

        // ---- llm → asset / cost ----
        entries.add(entry("R6", "llm/service/impl/ProviderCapabilityServiceImpl.java",
                "能力探测复用 asset.support.FileVisionService", "待能力判定收口后移除"));
        entries.add(entry("R6", "llm/support/TokenUsageParser.java",
                "用量解析产出 cost.model.entity.LlmTokenUsage", "待解析结果下沉 llm 域 DTO 后移除"));

        // ---- tool → chat / conversation / llm ----
        entries.add(entry("R6", "tool/PermissionContext.java",
                "权限上下文引用 chat.service.PendingQuestionStore（审批问题）", "待工具权限审批门面收口"));
        entries.add(entry("R6", "tool/impl/ChatAttachmentTool.java",
                "附件工具复用 chat.service.AttachmentStore", "待附件读取能力下沉/门面收口"));
        entries.add(entry("R6", "tool/impl/AgentTool.java",
                "Agent 工具读取 conversation 会话消息", "待会话查询门面收口"));
        entries.add(entry("R6", "tool/impl/QueryToolHistoryTool.java",
                "工具历史工具读取 conversation 会话消息", "待会话查询门面收口"));
        entries.add(entry("R6", "tool/impl/DeepSeekAnalyzer.java",
                "工具分析调用 llm 客户端", "待 llm 共享内核收口"));
        entries.add(entry("R6", "tool/impl/SearchTool.java",
                "联网搜索复用 llm 域搜索 API 客户端", "待搜索客户端下沉后移除"));
        entries.add(entry("R6", "tool/impl/WebFetchTool.java",
                "网页抓取复用 llm 域搜索 API 客户端", "待搜索客户端下沉后移除"));
        entries.add(entry("R6", "tool/impl/webfetch/OfficialApiChannel.java",
                "官方抓取通道复用 llm 域搜索 API 客户端", "待搜索客户端下沉后移除"));

        return List.copyOf(entries);
    }

    /** 按规则码补全为守卫里的完整常量值（与 ModuleBoundaryTest 保持一致） */
    private static Entry entry(String ruleCode, String path, String reason, String plannedBatch) {
        String rule = switch (ruleCode) {
            case "R1" -> "R1-控制器禁引数据访问层";
            case "R2_SUPPORT" -> "R2-跨域禁引他域支持类";
            case "R2_MAPPER" -> "R2-跨域禁引他域数据访问层";
            case "R2_IMPL" -> "R2-跨域禁引他域实现类";
            case "R2_CONTROLLER" -> "R2-跨域禁引他域控制器";
            case "R4" -> "R4-数据访问接口禁写SQL注解";
            case "R5" -> "R5-实现类必须在impl子包";
            case "R6" -> "R6-跨域依赖不在矩阵内";
            default -> ruleCode;
        };
        return new Entry(rule, "com/example/agentdeepseek/" + path, reason, plannedBatch);
    }
}
