package com.example.agentdeepseek.tool.impl;

import com.example.agentdeepseek.knowledge.model.entity.Skill;
import com.example.agentdeepseek.knowledge.service.projectcontext.ProjectContextProvider;
import com.example.agentdeepseek.knowledge.service.skill.SkillAssetService;
import com.example.agentdeepseek.knowledge.service.skill.SkillService;
import com.example.agentdeepseek.tool.Tool;
import com.example.agentdeepseek.tool.ToolRegistry;
import com.example.agentdeepseek.tool.permission.OperationCategory;
import com.example.agentdeepseek.tool.permission.ToolPermission;
import com.example.agentdeepseek.util.ProjectRootContext;
import com.example.agentdeepseek.util.ToolContext;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import lombok.extern.slf4j.Slf4j;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/**
 * 技能管理工具 — 合并 manage_skill + report_skill_result
 * 通过 action 参数区分操作，覆盖技能 CRUD 和结果反馈五大能力。
 */
@Slf4j
@Component
@ToolPermission(category = OperationCategory.SKILL, affectsData = true, description = "技能管理（创建/编辑/删除/查看/反馈）")
public class SkillTool implements Tool {

    private static final double MERGE_THRESHOLD = 0.85;

    private final ObjectMapper objectMapper;
    private final SkillService skillService;
    private final ToolRegistry toolRegistry;
    private final JdbcTemplate jdbcTemplate;
    /** 技能附件仓库：把 scripts/references/assets 的清单告诉模型（渐进式披露 L3） */
    private final SkillAssetService skillAssetService;

    public SkillTool(ObjectMapper objectMapper, SkillService skillService, ToolRegistry toolRegistry,
                     JdbcTemplate jdbcTemplate, SkillAssetService skillAssetService) {
        this.objectMapper = objectMapper;
        this.skillService = skillService;
        this.toolRegistry = toolRegistry;
        this.jdbcTemplate = jdbcTemplate;
        this.skillAssetService = skillAssetService;
    }

    @Override
    public String getName() { return "skill"; }

    @Override
    public String getDescription() {
        return "【适用场景】技能管理一站式工具，通过 action 参数选择操作模式。\n"
                + "【action 说明】\n"
                + "  create — 创建新技能\n"
                + "  update — 编辑已有技能\n"
                + "  delete — 删除技能\n"
                + "  list   — 查看技能列表\n"
                + "  load   — 加载指定技能的完整使用说明（目录只给简介，判断相关后必须先 load 再按说明执行）\n"
                + "  assets — 查看某技能的附件资源（脚本/参考文档/素材所在的目录，技能不只有文字说明）\n"
                + "  report — 反馈技能执行结果（成功/失败），系统据此自动调整置信度\n"
                + "【典型工作流】\n"
                + "  1) list 查看已有技能\n"
                + "  2) create 创建新技能（提供 name/description/tool_names/instructions/trigger_words）\n"
                + "  3) 技能使用完毕后调用 report 反馈结果\n"
                + "【注意事项】\n"
                + "  1) create 时强烈建议提供 trigger_words（触发词）数组，系统据此自动匹配\n"
                + "  2) 每次技能使用后必须调用 action=report，漏报会导致置信度无法更新\n"
                + "  3) 置信度低于 0.1 的技能自动淘汰不再参与匹配";
    }

    @Override
    public JsonNode getParameters() {
        ObjectNode parameters = objectMapper.createObjectNode();
        parameters.put("type", "object");

        ObjectNode properties = objectMapper.createObjectNode();

        // === action（必填） ===
        ObjectNode action = objectMapper.createObjectNode();
        action.put("type", "string");
        action.put("description", "【必填】操作类型。create=创建技能；update=编辑技能；delete=删除技能；list=查看技能列表；"
                + "load=加载指定技能的完整使用说明（配合 system prompt 中的技能目录使用）；"
                + "assets=查看该技能的附件资源目录（scripts/references/assets）；report=反馈执行结果。"
                + "各操作所需参数不同，详见各参数字段说明。");
        ArrayNode enumValues = objectMapper.createArrayNode();
        enumValues.add("create").add("update").add("delete").add("list").add("load").add("assets").add("report");
        action.set("enum", enumValues);
        properties.set("action", action);

        // === skill_id（update/delete/report 时必填） ===
        ObjectNode skillId = objectMapper.createObjectNode();
        skillId.put("type", "number");
        skillId.put("description", "【update/delete/load/assets/report 时必填，create/list 时忽略】技能 ID（数字）。"
                + "从 create 返回结果中获取，或先 action=list 查看已有技能列表从中找到目标技能的 ID。");
        properties.set("skill_id", skillId);

        // === name ===
        ObjectNode name = objectMapper.createObjectNode();
        name.put("type", "string");
        name.put("description", "【create 时必填，update 时可选】技能名称，用简洁的中文短语概括。"
                + "例如：「天气查询技能」「Git代码提交」「数据库问题排查」。");
        properties.set("name", name);

        // === description ===
        ObjectNode description = objectMapper.createObjectNode();
        description.put("type", "string");
        description.put("description", "【create 时必填，update 时可选】技能描述，写清【何时触发】和【解决什么问题】。"
                + "例如：「当用户询问天气、温度等气象信息时触发，自动搜索目标城市的实时天气和预报数据」。");
        properties.set("description", description);

        // === tool_names ===
        ObjectNode toolNames = objectMapper.createObjectNode();
        toolNames.put("type", "array");
        ObjectNode items = objectMapper.createObjectNode();
        items.put("type", "string");
        toolNames.set("items", items);
        toolNames.put("description", "【create 时必填，update 时可选】该技能需要用到的工具名称列表。"
                + "例如 [\"web_search\", \"web_fetch\"]。必须是当前已注册的工具名。");
        properties.set("tool_names", toolNames);

        // === instructions ===
        ObjectNode instructions = objectMapper.createObjectNode();
        instructions.put("type", "string");
        instructions.put("description", "【create 时必填，update 时可选】详细执行步骤与决策逻辑。"
                + "用「第 N 步：」组织层次，写清：何时触发、调用哪个工具、传什么参数、如何判断成功/失败。"
                + "越详细的指令，技能执行成功率越高，置信度积累越快。");
        properties.set("instructions", instructions);

        // === trigger_words ===
        ObjectNode triggerWords = objectMapper.createObjectNode();
        triggerWords.put("type", "array");
        ObjectNode twItems = objectMapper.createObjectNode();
        twItems.put("type", "string");
        triggerWords.set("items", twItems);
        triggerWords.put("description", "【create 时强烈建议提供】触发词/同义词列表。"
                + "用户消息中包含这些词时，系统自动匹配并注入此技能。"
                + "示例：[\"天气\",\"气温\",\"温度\",\"预报\",\"下雨\"]。"
                + "不提供触发词时，技能仅依赖名称和描述匹配，召回率会显著降低。");
        properties.set("trigger_words", triggerWords);

        // === license / compatibility / metadata（Agent Skills 开放标准字段） ===
        // 三者都是元信息：只影响「技能导出成标准 SKILL.md 时带什么」，不影响本机怎么执行。
        // 描述里逐条标「可选」并写清用途，否则模型会以为必填，硬凑出无意义的许可证/环境要求。
        ObjectNode license = objectMapper.createObjectNode();
        license.put("type", "string");
        license.put("description", "【可选】许可证名称或 LICENSE 文件名（如 Apache-2.0、Proprietary）。"
                + "Agent Skills 标准字段，导出 SKILL.md 时写入 frontmatter。");
        properties.set("license", license);

        ObjectNode compatibility = objectMapper.createObjectNode();
        compatibility.put("type", "string");
        compatibility.put("description", "【可选】环境要求，≤500 字符。例如「需要 git、docker、jq 与网络访问」。"
                + "只在技能对环境有明确要求时才填，大多数技能不需要。");
        properties.set("compatibility", compatibility);

        ObjectNode metadata = objectMapper.createObjectNode();
        metadata.put("type", "string");
        metadata.put("description", "【可选】附加元数据，JSON 对象字符串。例如 {\"author\":\"me\",\"version\":\"1.0\"}。"
                + "用于存放标准未定义的自定义属性，导出时原样写入 frontmatter 的 metadata 段。");
        properties.set("metadata", metadata);

        // === success（仅 report 时有效） ===
        ObjectNode success = objectMapper.createObjectNode();
        success.put("type", "boolean");
        success.put("description", "【report 时必填】技能执行是否成功（布尔值 true/false）。"
                + "true=目标达成/用户满意（置信度上升），false=未达预期/出错（置信度下降）。"
                + "系统使用贝叶斯平滑公式：confidence = (successCount + 1) / (usageCount + 3)。");
        properties.set("success", success);

        parameters.set("properties", properties);
        ArrayNode required = objectMapper.createArrayNode();
        required.add("action");
        parameters.set("required", required);

        return parameters;
    }

    @Override
    public String execute(JsonNode arguments) {
        String action = arguments.path("action").asText();
        if (action.isEmpty()) {
            return "【参数缺失】必填参数 action 未提供。可选值：create、update、delete、list、load、assets、report。";
        }

        Long userId = ToolContext.getUserId();
        Long agentConfigId = ToolContext.getAgentConfigId();

        return switch (action) {
            case "create" -> handleCreate(arguments, userId, agentConfigId);
            case "update" -> handleUpdate(arguments, userId);
            case "delete" -> handleDelete(arguments, userId);
            case "list"   -> handleList(userId, agentConfigId);
            case "load"   -> handleLoad(arguments, userId, agentConfigId);
            case "assets" -> handleAssets(arguments, userId);
            case "report" -> handleReport(arguments, userId);
            default -> "【无效操作】action=\"" + action + "\" 不是有效操作。"
                    + "可选值：create、update、delete、list、load、assets、report。";
        };
    }

    // ============================================================
    // create
    // ============================================================

    private String handleCreate(JsonNode args, Long userId, Long agentConfigId) {
        String name = args.path("name").asText();
        String description = args.path("description").asText();
        String instructions = args.path("instructions").asText();
        JsonNode toolNamesNode = args.path("tool_names");
        JsonNode triggerWordsNode = args.path("trigger_words");
        // Agent Skills 开放标准的三个可选字段（都是元信息，不影响技能在本机怎么执行，
        // 价值在于技能能无损导出成标准 SKILL.md 给别人用）
        String license = args.path("license").asText();
        String compatibility = args.path("compatibility").asText();
        String metadata = args.path("metadata").asText();

        if (name.isEmpty() || description.isEmpty() || instructions.isEmpty() || !toolNamesNode.isArray()) {
            return "【参数缺失】create 操作需要以下必填参数：name、description、tool_names、instructions。"
                    + "缺失项：" + (name.isEmpty() ? " name" : "")
                    + (description.isEmpty() ? " description" : "")
                    + (!toolNamesNode.isArray() ? " tool_names" : "")
                    + (instructions.isEmpty() ? " instructions" : "")
                    + "。请补充后重新调用。";
        }

        if (userId == null) {
            return "【会话上下文丢失】无法获取当前用户信息。请重试，若持续失败请联系管理员。";
        }

        // 校验工具名
        List<String> invalidTools = new ArrayList<>();
        for (JsonNode tn : toolNamesNode) {
            String toolName = tn.asText();
            if (!toolRegistry.containsTool(toolName)) {
                invalidTools.add(toolName);
            }
        }
        if (!invalidTools.isEmpty()) {
            return "【工具不存在】以下工具名未注册：" + String.join(", ", invalidTools)
                    + "。请先 action=list 查看可用工具，确认拼写无误后重新调用。";
        }

        String toolNamesStr;
        String triggerWordsStr = null;
        try {
            toolNamesStr = objectMapper.writeValueAsString(toolNamesNode);
            if (triggerWordsNode.isArray()) {
                triggerWordsStr = objectMapper.writeValueAsString(triggerWordsNode);
            }
        } catch (Exception e) {
            return "【格式错误】tool_names 或 trigger_words 不是合法的 JSON 数组。";
        }

        // 检查相似技能
        List<Skill> existingSkills = skillService.listSkills(userId);
        Skill similarSkill = null;
        double highestSimilarity = 0;
        Skill candidate = new Skill(name, description, toolNamesStr, instructions, triggerWordsStr, userId, "custom");
        candidate.setAgentConfigId(agentConfigId);
        for (Skill existing : existingSkills) {
            if (existing.getAgentConfigId() != null && !existing.getAgentConfigId().equals(agentConfigId)) continue;
            double sim = skillService.calculateSimilarity(candidate, existing);
            if (sim > highestSimilarity) {
                highestSimilarity = sim;
                similarSkill = existing;
            }
        }

        // 用「完整对象」入口创建：老入口已经 7 个参数，再加三个元信息字段就成 10 个，
        // 清一色 String 参数堆在一起，调用点一多必然出现「传错位置」的静默 bug
        Skill toCreate = new Skill(name, description, toolNamesStr, instructions, triggerWordsStr, userId, "custom");
        toCreate.setLicense(license.isBlank() ? null : license.trim());
        toCreate.setCompatibility(compatibility.isBlank() ? null : compatibility.trim());
        toCreate.setMetadata(metadata.isBlank() ? null : metadata.trim());
        Skill skill = skillService.createSkill(toCreate);
        if (agentConfigId != null) {
            skill.setAgentConfigId(agentConfigId);
            jdbcTemplate.update("UPDATE skill SET agent_config_id = ? WHERE id = ?", agentConfigId, skill.getId());
        }

        StringBuilder result = new StringBuilder();
        result.append("技能「").append(name).append("」创建成功 (ID: ").append(skill.getId()).append(")\n");
        result.append("初始置信度：50%。后续每次使用后请调用 skill action=report 反馈结果，系统自动调整。\n");
        result.append("关联工具：").append(toolNamesNode).append("\n");
        if (triggerWordsStr != null) {
            result.append("触发词：").append(triggerWordsNode).append("\n");
        }
        result.append("执行步骤：").append(instructions);

        if (highestSimilarity > MERGE_THRESHOLD && similarSkill != null) {
            result.append("\n\n⚠️ 检测到与已有技能「").append(similarSkill.getName())
                    .append("」(ID:").append(similarSkill.getId()).append(") 的相似度达 ")
                    .append(String.format("%.1f%%", highestSimilarity * 100))
                    .append("，建议考虑合并两者或删除冗余技能（action=delete）。");
        }

        return result.toString();
    }

    // ============================================================
    // update
    // ============================================================

    private String handleUpdate(JsonNode args, Long userId) {
        if (!args.has("skill_id") || args.path("skill_id").isNull()) {
            return "【参数缺失】update 操作需要 skill_id 参数（要编辑的技能 ID）。请先 action=list 查看技能列表获取目标技能 ID。";
        }
        long skillId = safeLong(args, "skill_id");

        if (userId == null) {
            return "【会话上下文丢失】无法获取当前用户信息。请重试，若持续失败请联系管理员。";
        }

        try {
            Skill existing = skillService.getSkillById(skillId);
            if (!existing.getUserId().equals(userId)) {
                return "【权限拒绝】技能 ID=" + skillId + " 不属于当前用户，无法编辑。请先 action=list 查看自己可操作的技能列表。";
            }
        } catch (IllegalArgumentException e) {
            return "错误：" + e.getMessage();
        }

        String name = args.path("name").asText();
        String description = args.path("description").asText();
        String instructions = args.path("instructions").asText();
        JsonNode toolNamesNode = args.path("tool_names");
        JsonNode triggerWordsNode = args.path("trigger_words");
        // Agent Skills 标准字段（空串表示「本次不改这个字段」，保持库里原值）
        String license = args.path("license").asText();
        String compatibility = args.path("compatibility").asText();
        String metadata = args.path("metadata").asText();

        // 校验工具名
        if (toolNamesNode.isArray()) {
            List<String> invalidTools = new ArrayList<>();
            for (JsonNode tn : toolNamesNode) {
                if (!toolRegistry.containsTool(tn.asText())) {
                    invalidTools.add(tn.asText());
                }
            }
            if (!invalidTools.isEmpty()) {
                return "【工具不存在】以下工具名未注册：" + String.join(", ", invalidTools)
                        + "。请确认工具名拼写后重新调用。";
            }
        }

        String toolNamesStr = null;
        String triggerWordsStr = null;
        try {
            if (toolNamesNode.isArray()) toolNamesStr = objectMapper.writeValueAsString(toolNamesNode);
            if (triggerWordsNode.isArray()) triggerWordsStr = objectMapper.writeValueAsString(triggerWordsNode);
        } catch (Exception e) {
            return "【格式错误】tool_names 或 trigger_words 不是合法的 JSON 数组。";
        }

        // 走「补丁对象」入口：null 表示保持原值，这样只改许可证不会把执行步骤冲掉
        Skill patch = new Skill();
        patch.setName(name.isEmpty() ? null : name);
        patch.setDescription(description.isEmpty() ? null : description);
        patch.setToolNames(toolNamesStr);
        patch.setInstructions(instructions.isEmpty() ? null : instructions);
        patch.setTriggerWords(triggerWordsStr);
        patch.setLicense(license.isEmpty() ? null : license.trim());
        patch.setCompatibility(compatibility.isEmpty() ? null : compatibility.trim());
        patch.setMetadata(metadata.isEmpty() ? null : metadata.trim());
        Skill updated = skillService.updateSkill(skillId, patch, userId);

        StringBuilder result = new StringBuilder();
        result.append("技能「").append(updated.getName()).append("」(ID:").append(skillId).append(") 更新成功。");
        if (name != null && !name.isEmpty()) result.append("\n名称 → ").append(name);
        if (description != null && !description.isEmpty()) result.append("\n描述 → ").append(description);
        if (toolNamesStr != null) result.append("\n工具 → ").append(toolNamesNode);
        if (instructions != null && !instructions.isEmpty()) result.append("\n步骤 → ").append(instructions);
        if (triggerWordsStr != null) result.append("\n触发词 → ").append(triggerWordsNode);
        return result.toString();
    }

    // ============================================================
    // delete
    // ============================================================

    private String handleDelete(JsonNode args, Long userId) {
        if (!args.has("skill_id") || args.path("skill_id").isNull()) {
            return "【参数缺失】delete 操作需要 skill_id 参数。请先 action=list 查看技能列表，确认要删除目标的 ID 后重新调用。";
        }
        long skillId = safeLong(args, "skill_id");

        if (userId == null) {
            return "【会话上下文丢失】无法获取当前用户信息。请重试，若持续失败请联系管理员。";
        }

        try {
            skillService.deleteSkill(skillId, userId);
            // 附件目录一并清理。失败不影响删除结果：技能已经从库里删掉了，
            // 若因为某个附件文件被别的程序占用就报「删不掉」，用户看到的结果更糟；
            // 残留目录在下次同 ID 技能创建时会被直接复用，不会造成故障。
            boolean assetsCleared = skillAssetService.deleteSkillDir(skillId);
            StringBuilder sb = new StringBuilder();
            sb.append("技能 (ID:").append(skillId).append(") 已删除。若误删，可用 action=create 重新创建。");
            if (!assetsCleared) {
                sb.append("\n注：技能附件目录未能完全清理（可能被其他程序占用），不影响后续使用。");
            }
            return sb.toString();
        } catch (IllegalArgumentException | SecurityException e) {
            return "错误：" + e.getMessage();
        }
    }

    // ============================================================
    // list
    // ============================================================

    private String handleList(Long userId, Long agentConfigId) {
        if (userId == null) {
            return "【会话上下文丢失】无法获取当前用户信息。请重试，若持续失败请联系管理员。";
        }

        List<Skill> skills = skillService.listSkills(userId);
        if (agentConfigId != null) {
            skills = skills.stream()
                    .filter(s -> s.getAgentConfigId() == null || s.getAgentConfigId().equals(agentConfigId))
                    .toList();
        }
        if (skills.isEmpty()) {
            return "当前用户尚无已创建的技能。如果你发现某个多步骤操作被重复执行了 3 次以上，"
                    + "可用 action=create 创建技能以提升后续效率。提供 trigger_words（触发词）能让技能自动匹配用户问题。";
        }

        StringBuilder sb = new StringBuilder();
        sb.append("当前共有 ").append(skills.size()).append(" 个技能：\n\n");
        for (int i = 0; i < skills.size(); i++) {
            Skill s = skills.get(i);
            sb.append(i + 1).append(". ").append(s.getName()).append(" (ID:").append(s.getId()).append(")\n");
            sb.append("   描述：").append(s.getDescription()).append("\n");
            sb.append("   助手类型：").append(s.getAgentType()).append("\n");
            sb.append("   置信度：").append(String.format("%.0f%%", s.getConfidence() * 100));
            if (s.getConfidence() < 0.1) sb.append("（已停用）");
            sb.append("\n");
            sb.append("   使用：").append(s.getUsageCount()).append(" 次（成功 ").append(s.getSuccessCount())
                    .append(" / 失败 ").append(s.getFailCount()).append("）\n");
            if (s.getTriggerWords() != null && !s.getTriggerWords().isBlank() && !"[]".equals(s.getTriggerWords())) {
                sb.append("   触发词：").append(s.getTriggerWords()).append("\n");
            }
            sb.append("   创建时间：").append(s.getCreatedAt()).append("\n");
            if (i < skills.size() - 1) sb.append("\n");
        }
        return sb.toString();
    }

    // ============================================================
    // load（L2：按需加载技能完整说明）
    // ============================================================

    /**
     * 加载指定技能的完整「使用说明」（渐进式披露 L2 层）。
     * system prompt 中的技能目录只给简介，LLM 判断相关后调用本操作拉取详情再执行。
     */
    private String handleLoad(JsonNode args, Long userId, Long agentConfigId) {
        if (!args.has("skill_id") || args.path("skill_id").isNull()) {
            return "【参数缺失】action=load 需要 skill_id 参数。请传入 system prompt 技能目录中标注的技能 ID（数字）。";
        }
        if (userId == null) {
            return "【会话上下文丢失】无法获取当前用户信息。请重试，若持续失败请联系管理员。";
        }
        long skillId = safeLong(args, "skill_id");

        Skill skill;
        try {
            skill = skillService.getSkillById(skillId);
        } catch (IllegalArgumentException e) {
            return "【技能不存在】未找到 ID=" + skillId + " 的技能。请核对技能目录中的 ID，或用 action=list 查看全部技能。";
        }
        // 归属校验：技能必须属于当前用户
        if (skill.getUserId() != null && !skill.getUserId().equals(userId)) {
            return "【权限拒绝】技能 ID=" + skillId + " 不属于当前用户，无法加载。";
        }
        // 若当前会话绑定了 Agent 配置，则技能须为「该 Agent 专属」或「全局技能」
        if (agentConfigId != null && skill.getAgentConfigId() != null
                && !skill.getAgentConfigId().equals(agentConfigId)) {
            return "【不可用】技能 ID=" + skillId + " 未授权给当前 Agent 使用。";
        }

        StringBuilder sb = new StringBuilder();
        sb.append("【技能详情】").append(skill.getName()).append(" (ID:").append(skill.getId()).append(")\n");
        sb.append("描述：").append(skill.getDescription() == null ? "" : skill.getDescription()).append("\n");
        sb.append("置信度：").append(String.format("%.0f%%", skill.getConfidence() * 100))
                .append("（使用 ").append(skill.getUsageCount()).append(" 次 / 成功 ").append(skill.getSuccessCount())
                .append(" / 失败 ").append(skill.getFailCount()).append("）\n");
        String tools = formatToolNames(skill.getToolNames());
        if (!tools.isEmpty()) {
            sb.append("关联工具：").append(tools).append("\n");
        }
        sb.append("\n--- 使用说明（请严格按此执行） ---\n");
        sb.append(skill.getInstructions() == null || skill.getInstructions().isBlank()
                ? "（该技能未提供详细使用说明，请依据描述与常识执行）" : skill.getInstructions());
        // 附件资源（渐进式披露 L3）：有才输出，没有就一个字都不加——空清单不该占 token
        appendAssets(sb, skill);
        sb.append("\n\n【提示】按上述说明执行完毕后，请调用 skill action=report（skill_id=")
                .append(skill.getId()).append(", success=true/false）反馈结果，以更新技能置信度。");
        return sb.toString();
    }

    // ============================================================
    // assets（L3：附件资源目录）
    // ============================================================

    /**
     * 查看某技能的附件资源目录。
     *
     * <p><b>与 {@code load} 的分工</b>：{@code load} 只在确实有附件时才附带清单（省 token），
     * 本操作则<b>总是</b>返回目录路径——哪怕一个附件都没有。两种真实需求都靠它：
     * 用户想知道「这个技能的脚本该放哪儿」，以及确认「我刚放进去的文件有没有被识别」。</p>
     */
    private String handleAssets(JsonNode args, Long userId) {
        if (!args.has("skill_id") || args.path("skill_id").isNull()) {
            return "【参数缺失】action=assets 需要 skill_id 参数。请先 action=list 查看技能列表，确认目标 ID。";
        }
        if (userId == null) {
            return "【会话上下文丢失】无法获取当前用户信息。请重试，若持续失败请联系管理员。";
        }
        long skillId = safeLong(args, "skill_id");

        Skill skill;
        try {
            skill = skillService.getSkillById(skillId);
        } catch (IllegalArgumentException e) {
            return "【技能不存在】未找到 ID=" + skillId + " 的技能。请用 action=list 查看全部技能。";
        }
        if (skill.getUserId() != null && !skill.getUserId().equals(userId)) {
            return "【权限拒绝】技能 ID=" + skillId + " 不属于当前用户，无法查看。";
        }

        SkillAssetService.AssetListing listing = skillAssetService.list(skillId);
        StringBuilder sb = new StringBuilder();
        sb.append("【技能附件】").append(skill.getName()).append(" (ID:").append(skillId).append(")\n");
        sb.append("技能目录：").append(displayPath(listing.dir())).append("\n");

        if (listing.isEmpty()) {
            sb.append("\n当前还没有附件。三个子目录各自装什么：\n");
            sb.append("- scripts/    可执行脚本（Python / Bash）。用 command 直接跑，代码本身不进上下文，最省 token\n");
            sb.append("- references/ 参考文档（API 说明、schema、长表格）。需要时用 file_explorer 读指定段落\n");
            sb.append("- assets/     输出用素材（模板、图片、样板代码）。只被引用，不被读取\n");
            sb.append("\n把文件放进对应目录即可生效，不需要额外注册或上传。");
            return sb.toString();
        }

        appendAssetLines(sb, listing);
        return sb.toString();
    }

    /**
     * 把附件清单追加到 {@code load} 的输出。
     *
     * <p>只在确实有附件时追加——空清单一个字都不加，不给每一轮加载平白增加 token。
     * 扫描失败也静默：附件是锦上添花，绝不能成为技能加载的新故障点。</p>
     */
    private void appendAssets(StringBuilder sb, Skill skill) {
        try {
            SkillAssetService.AssetListing listing = skillAssetService.list(skill.getId());
            if (listing.isEmpty()) {
                return;
            }
            sb.append("\n\n--- 附件资源（技能自带，按需取用）---\n");
            sb.append("技能目录：").append(displayPath(listing.dir())).append("\n");
            appendAssetLines(sb, listing);
        } catch (RuntimeException e) {
            log.debug("扫描技能附件失败（已跳过）: skillId={} - {}", skill.getId(), e.getMessage());
        }
    }

    /**
     * 附件逐行渲染（{@code load} 与 {@code assets} 共用一份文案，避免两处说法走样）。
     *
     * <p>每一行都刻意带上「怎么用」，而不是只列文件名——模型看到 {@code scripts/x.py}
     * 并不知道该执行还是该读，给它一句可执行的命令比让它猜要可靠得多。
     * 脚本路径用<b>绝对路径</b>：当前工作目录是项目根，而技能目录在用户数据区，
     * 相对路径在这里一定解析不到。</p>
     */
    private void appendAssetLines(StringBuilder sb, SkillAssetService.AssetListing listing) {
        sb.append("\n以下文件已随技能存放。**不要一次性全部读进上下文**，按需取用：\n");
        for (SkillAssetService.Asset asset : listing.assets()) {
            String absPath = displayPath(listing.dir().resolve(asset.relativePath()));
            sb.append("- ").append(asset.relativePath())
                    .append("（").append(SkillAssetService.humanSize(asset.sizeBytes())).append("）");
            if ("scripts".equals(asset.category())) {
                sb.append(" → 用 command 直接执行，例如：python \"").append(absPath).append("\"");
            } else if ("references".equals(asset.category())) {
                sb.append(" → 需要时用 file_explorer action=read 读取（").append(absPath).append("）");
            } else {
                sb.append(" → 输出用素材，按此路径引用：").append(absPath);
            }
            if (asset.oversized()) {
                sb.append("（文件较大，整份读取会占用大量上下文）");
            }
            sb.append("\n");
        }
        if (listing.truncated()) {
            sb.append("- …（每类最多列出 ").append(SkillAssetService.MAX_FILES_PER_CATEGORY)
                    .append(" 个，其余请直接查看技能目录）\n");
        }
    }

    /** 统一成正斜杠：提示词里给模型看的路径，Windows 反斜杠在 shell 命令里更容易出转义问题 */
    private String displayPath(Path path) {
        return path == null ? "" : path.toString().replace('\\', '/');
    }

    // ============================================================
    // report（原 report_skill_result）
    // ============================================================

    private String handleReport(JsonNode args, Long userId) {
        if (!args.has("skill_id") || args.path("skill_id").isNull()) {
            return "【参数缺失】action=report 需要 skill_id 参数。请传入 skill action=create 返回的 ID，或先 skill action=list 查询。";
        }
        if (!args.has("success") || args.path("success").isNull()) {
            return "【参数缺失】action=report 需要 success 参数。请传入布尔值 true（成功）或 false（失败）。";
        }

        long skillId = safeLong(args, "skill_id");
        boolean success = args.path("success").asBoolean();

        if (userId == null) {
            return "【会话上下文丢失】无法获取当前用户信息。请重试，若持续失败请联系管理员。";
        }
        try {
            Skill existingSkill = skillService.getSkillById(skillId);
            if (!existingSkill.getUserId().equals(userId)) {
                return "【权限拒绝】技能 ID=" + skillId + " 不属于当前用户，无法报告执行结果。"
                        + "请先用 skill action=list 查询自己可操作的技能列表，确认目标技能 ID 正确。";
            }
        } catch (IllegalArgumentException e) {
            return "错误：" + e.getMessage();
        }

        try {
            Skill skill = skillService.reportResult(skillId, success);
            String status = success ? "成功" : "失败";
            double confidence = skill.getConfidence();
            String warning = "";
            if (confidence < 0.1) {
                warning = "\n⚠️ 技能「" + skill.getName() + "」置信度已低于 0.1，已不再自动生效。";
            }
            return "技能「" + skill.getName() + "」(ID:" + skillId + ") 执行结果：" + status
                    + "\n当前置信度：" + String.format("%.0f%%", confidence * 100)
                    + "（共使用 " + skill.getUsageCount() + " 次，成功 " + skill.getSuccessCount()
                    + " / 失败 " + skill.getFailCount() + "）" + warning;
        } catch (IllegalArgumentException e) {
            return "错误：" + e.getMessage();
        }
    }

    // ==================== 工具方法 ====================

    /** 把技能的 tool_names（JSON 数组字符串）格式化为 "a, b" */
    private String formatToolNames(String toolNamesJson) {
        if (toolNamesJson == null || toolNamesJson.isBlank() || "[]".equals(toolNamesJson.trim())) {
            return "";
        }
        try {
            List<String> tools = objectMapper.readValue(toolNamesJson, List.class);
            return (tools == null || tools.isEmpty()) ? "" : String.join(", ", tools);
        } catch (Exception e) {
            return toolNamesJson;
        }
    }

    private long safeLong(JsonNode args, String key) {
        try {
            return args.get(key).asLong();
        } catch (Exception e) {
            log.warn("skill {}: 解析失败。原始值: {}", key, args.get(key));
            return 0;
        }
    }
}
