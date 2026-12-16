package com.example.agentdeepseek.tool.impl;

import com.example.agentdeepseek.agent.model.entity.AgentConfig;
import com.example.agentdeepseek.agent.service.AgentConfigService;
import com.example.agentdeepseek.config.DeepSeekConfig;
import com.example.agentdeepseek.tool.Tool;
import com.example.agentdeepseek.tool.ToolRegistry;
import com.example.agentdeepseek.tool.ToolSetMerge;
import com.example.agentdeepseek.tool.permission.OperationCategory;
import com.example.agentdeepseek.tool.permission.ToolPermission;
import com.example.agentdeepseek.util.ToolContext;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;

/**
 * 智能体配置管理工具（模型自管理智能体）。
 *
 * <p><b>为什么需要它</b>：智能体的「用哪些工具 / 什么提示词」原本只有人能在界面上改。
 * 模型自己刚注册的 MCP 工具、刚创建的能力，如果不被勾进当前智能体的工具清单，
 * 模型在下一轮根本看不到它（工具清单来自智能体配置，配置为空才回退默认工具组）。
 * 本工具把这一步交给模型：既能把新工具勾进来，也能改提示词。</p>
 *
 * <p><b>边界（只做两件事）</b>：</p>
 * <ul>
 *   <li>改工具清单（{@code update_tools}）—— 传完整清单，覆盖式写入；传空数组 = 恢复「全部工具」；</li>
 *   <li>改系统提示词（{@code update_prompt}）。</li>
 * </ul>
 * <p>名称、描述、头像、模型、温度、工作目录等字段<b>不</b>由本工具改——那些属于调度参数，
 * 弄错会让会话跑偏（比如把模型改成不可用的）。需要时让用户在界面上改。</p>
 *
 * <p><b>生效范围与时机</b>：写入的是 agent_config 表，按「智能体」生效（该智能体的所有会话）。
 * 工具清单的变化会在本轮工具循环的下一步就被重新计算并下发（见对话中枢的工具集刷新），
 * 无需等用户再发一条消息；提示词的变化只能作用于下一轮请求（历史 system 消息已落库、不重写）。</p>
 *
 * <p><b>归属校验</b>：只能改「当前用户自己的」或「系统级」的配置；别人的配置直接拒绝。</p>
 */
@Slf4j
@Component
@ToolPermission(category = OperationCategory.ADMIN, affectsData = true,
        description = "智能体配置管理（查看配置 / 修改工具清单 / 修改系统提示词）")
public class AgentConfigManagerTool implements Tool {

    /** 默认提示词文件名（与对话中枢保持一致：配置里提示词为空时回退它） */
    private static final String DEFAULT_PROMPT_FILE = "code_agent_prompt.txt";

    private final ObjectMapper objectMapper;
    private final AgentConfigService agentConfigService;
    private final ToolRegistry toolRegistry;
    private final DeepSeekConfig deepSeekConfig;

    public AgentConfigManagerTool(ObjectMapper objectMapper, AgentConfigService agentConfigService,
                                  ToolRegistry toolRegistry, DeepSeekConfig deepSeekConfig) {
        this.objectMapper = objectMapper;
        this.agentConfigService = agentConfigService;
        this.toolRegistry = toolRegistry;
        this.deepSeekConfig = deepSeekConfig;
    }

    @Override
    public String getName() {
        return "agent_config_manager";
    }

    @Override
    public String getDescription() {
        return "管理智能体配置：让模型把刚获得的能力（如新建的 MCP 工具）勾进自己的工具清单，或修改自己的系统提示词。\n"
                + "【适用场景】用户说「把刚创建的 xxx 工具加到你自己」、"
                + "「给当前智能体加上 xxx 能力」、「以后默认用这套工具」、「改一下你的角色设定/提示词」等\n"
                + "【使用方式】通过 action 参数选择操作：\n"
                + "  - list=查看当前用户可见的智能体清单（含 id、名称、工具数、是否默认、是否当前）\n"
                + "  - get=查看某个智能体的详细配置（工具清单、提示词预览）\n"
                + "  - update_tools=修改工具清单（传完整清单数组，覆盖式写入；传空数组 = 恢复「全部工具」）\n"
                + "  - update_prompt=修改系统提示词\n"
                + "【常用参数】agent_config_id=智能体 ID（get/update_* 时必填；不传默认当前会话的智能体）；\n"
                + "  tools=工具名数组（update_tools 必填，必须传完整清单，不是增量）；\n"
                + "  system_prompt=提示词全文（update_prompt 必填）\n"
                + "【重要】\n"
                + "  1) update_tools 是「覆盖」，不是追加：必须先用 get 或 list 拿到现有清单，"
                + "在它基础上加/删后再传完整清单，否则会把其他工具全部删掉；\n"
                + "  2) 工具名必须真实注册，写错会被拒绝并列出未注册的名字；\n"
                + "  3) 改动按「智能体」生效（该智能体的所有会话）；当前会话的**下一步**工具循环就会用上新工具清单；\n"
                + "  4) 提示词改动不重写已经落库的历史 system 消息，只影响之后的请求；\n"
                + "  5) 只能改自己的或系统级智能体，别人的配置会被拒绝。";
    }

    @Override
    public JsonNode getParameters() {
        ObjectNode parameters = objectMapper.createObjectNode();
        parameters.put("type", "object");

        ObjectNode properties = objectMapper.createObjectNode();

        ObjectNode action = objectMapper.createObjectNode();
        action.put("type", "string");
        action.put("description", "【必填】操作类型。list=查看智能体清单；get=查看某个智能体配置；"
                + "update_tools=修改工具清单；update_prompt=修改系统提示词");
        ArrayNode actionEnum = objectMapper.createArrayNode();
        actionEnum.add("list");
        actionEnum.add("get");
        actionEnum.add("update_tools");
        actionEnum.add("update_prompt");
        action.set("enum", actionEnum);
        properties.set("action", action);

        ObjectNode agentConfigId = objectMapper.createObjectNode();
        agentConfigId.put("type", "number");
        agentConfigId.put("description", "【get/update_tools/update_prompt 时必填】智能体配置 ID。"
                + "从 action=list 的结果获取；不传则默认当前会话使用的智能体");
        properties.set("agent_config_id", agentConfigId);

        ObjectNode tools = objectMapper.createObjectNode();
        tools.put("type", "array");
        tools.put("description", "【update_tools 必填】工具名数组（**完整清单**，覆盖式写入，不是增量）。"
                + "示例：[\"file_explorer\",\"file_writer\",\"github_create_issue\"]。"
                + "传空数组表示恢复「使用全部工具」。改之前先 get 拿现有清单，避免把别的工具删掉");
        ObjectNode items = objectMapper.createObjectNode();
        items.put("type", "string");
        tools.set("items", items);
        properties.set("tools", tools);

        ObjectNode systemPrompt = objectMapper.createObjectNode();
        systemPrompt.put("type", "string");
        systemPrompt.put("description", "【update_prompt 必填】系统提示词全文（覆盖式写入）。"
                + "传空字符串表示使用内置默认提示词（" + DEFAULT_PROMPT_FILE + "）");
        properties.set("system_prompt", systemPrompt);

        parameters.set("properties", properties);
        ArrayNode required = objectMapper.createArrayNode();
        required.add("action");
        parameters.set("required", required);

        return parameters;
    }

    @Override
    public String execute(JsonNode arguments) {
        String action = arguments.path("action").asText("");
        if (action.isEmpty()) {
            return "【参数缺失】必需参数 action 未提供。可选值：list、get、update_tools、update_prompt。";
        }
        Long userId = ToolContext.getUserId();
        if (userId == null) {
            return "【会话上下文丢失】无法获取当前用户信息。请重试，若持续失败请联系管理员。";
        }

        return switch (action) {
            case "list" -> handleList(userId);
            case "get" -> handleGet(arguments, userId);
            case "update_tools" -> handleUpdateTools(arguments, userId);
            case "update_prompt" -> handleUpdatePrompt(arguments, userId);
            default -> "【无效操作】action=\"" + action + "\" 不是有效操作。"
                    + "可选值：list、get、update_tools、update_prompt。";
        };
    }

    // ==================== list ====================

    private String handleList(Long userId) {
        try {
            List<AgentConfig> configs = agentConfigService.listByUser(userId);
            if (configs == null || configs.isEmpty()) {
                return "当前没有可管理的智能体配置。";
            }
            Long currentId = ToolContext.getAgentConfigId();
            StringBuilder sb = new StringBuilder("智能体清单（共 ").append(configs.size()).append(" 个）：\n");
            for (AgentConfig c : configs) {
                sb.append("- [").append(c.getId()).append("] ").append(safe(c.getName()));
                if (c.getId() != null && c.getId().equals(currentId)) {
                    sb.append(" ← 当前会话使用");
                }
                if (Integer.valueOf(1).equals(c.getIsDefault())) {
                    sb.append("（默认）");
                }
                if (Integer.valueOf(1).equals(c.getIsBuiltin())) {
                    sb.append("（内置）");
                }
                boolean enabled = c.getEnabled() == null || c.getEnabled() != 0;
                sb.append(enabled ? "" : "（已停用）");
                sb.append("\n    工具：").append(describeToolCount(c.getToolNames()));
                sb.append("；提示词：").append(describePrompt(c.getSystemPrompt()));
                sb.append("\n");
            }
            sb.append("\n💡 用 action=get（带 agent_config_id）看完整清单；用 action=update_tools 改工具清单。");
            return sb.toString();
        } catch (RuntimeException e) {
            log.error("查询智能体清单失败", e);
            return "【查询失败】" + e.getMessage();
        }
    }

    // ==================== get ====================

    private String handleGet(JsonNode args, Long userId) {
        Long configId = resolveConfigId(args);
        if (configId == null) {
            return "【缺少参数】get 需要 agent_config_id。请先用 action=list 查看智能体清单，拿到 ID 后重试。";
        }
        AgentConfig config = agentConfigService.getById(configId);
        String denied = checkAccess(config, userId);
        if (denied != null) {
            return denied;
        }

        StringBuilder sb = new StringBuilder();
        sb.append("智能体配置 [").append(config.getId()).append("] ").append(safe(config.getName())).append("\n");
        sb.append("描述：").append(blankToDash(config.getDescription())).append("\n");
        sb.append("启用：").append(config.getEnabled() == null || config.getEnabled() != 0 ? "是" : "否");
        sb.append("  默认：").append(Integer.valueOf(1).equals(config.getIsDefault()) ? "是" : "否");
        sb.append("  内置：").append(Integer.valueOf(1).equals(config.getIsBuiltin()) ? "是" : "否").append("\n");

        List<String> toolNames = parseToolNames(config.getToolNames());
        sb.append("\n--- 工具清单 ---\n");
        if (toolNames == null) {
            sb.append("（未限定 = 使用默认工具组，等同「全部工具」）\n");
        } else {
            sb.append("共 ").append(toolNames.size()).append(" 个：")
                    .append(String.join(", ", toolNames)).append("\n");
            List<String> unregistered = new ArrayList<>();
            for (String name : toolNames) {
                if (!toolRegistry.containsTool(name)) {
                    unregistered.add(name);
                }
            }
            if (!unregistered.isEmpty()) {
                sb.append("⚠️ 以下名字当前未注册（可能是 MCP 未连接或名字写错，不会下发给模型）：")
                        .append(String.join(", ", unregistered)).append("\n");
            }
        }
        sb.append("（当前已注册工具共 ").append(toolRegistry.size()).append(" 个，可用 skill action=list 之外的途径查看，"
                + "或直接按已知工具名填写）\n");

        String prompt = config.getSystemPrompt();
        sb.append("\n--- 系统提示词 ---\n");
        if (prompt == null || prompt.trim().isEmpty()) {
            sb.append("（未自定义 = 使用内置默认提示词 ").append(DEFAULT_PROMPT_FILE).append("）\n");
        } else {
            sb.append("共 ").append(prompt.length()).append(" 字符，开头预览：\n");
            sb.append(prompt.length() > 600 ? prompt.substring(0, 600) + "…" : prompt).append("\n");
        }
        return sb.toString();
    }

    // ==================== update_tools ====================

    private String handleUpdateTools(JsonNode args, Long userId) {
        Long configId = resolveConfigId(args);
        if (configId == null) {
            return "【缺少参数】update_tools 需要 agent_config_id。请先用 action=list 查看智能体清单，拿到 ID 后重试。";
        }
        JsonNode toolsNode = args.path("tools");
        if (!toolsNode.isArray()) {
            return "【缺少参数】update_tools 需要 tools 数组（完整清单，不是增量）。"
                    + "示例：{\"action\":\"update_tools\",\"agent_config_id\":1,\"tools\":[\"file_explorer\",\"command\"]}。"
                    + "改之前先 action=get 拿现有清单。";
        }
        AgentConfig config = agentConfigService.getById(configId);
        String denied = checkAccess(config, userId);
        if (denied != null) {
            return denied;
        }

        // 去重保序 + 校验工具名真实存在（写错名字会静默不下发，必须在这里拦住）
        List<String> next = new ArrayList<>();
        List<String> invalid = new ArrayList<>();
        for (JsonNode node : toolsNode) {
            String name = node.asText("").trim();
            if (name.isEmpty()) {
                continue;
            }
            if (!next.contains(name)) {
                next.add(name);
            }
            if (!toolRegistry.containsTool(name)) {
                invalid.add(name);
            }
        }
        if (!invalid.isEmpty()) {
            return "【工具不存在】以下工具名未注册：" + String.join(", ", invalid)
                    + "。请先确认工具名拼写（如 MCP 工具名形如 前缀_原始名），修正后重新调用。";
        }

        /*
          ★ 顺序归一（2026-12-15 补）：很关键，决定缓存前缀会不会被多打断一次。

          工具定义在请求体的头部（messages 之前），缓存按前缀完全匹配命中。
          若直接把模型给的顺序写入库，本次工具循环虽然按「旧序 + 新工具追加」发了一轮（不打新），
          但下一条用户消息时 prepare 阶段会按「库里这个新顺序」重建工具清单——
          于是同一次改动会把缓存前缀打断两次，第二次还更贵（从 tools 段第一个字节起全断）。

          做法：与现有清单（= 正在下发的顺序）做稳定合并再落库。
          合并后「库里的顺序 = 在飞顺序」，两处只有一套规则。
          集合完全相同（只是顺序不同）时直接不写：无意义改动不该动库与缓存。
         */
        List<String> current = parseToolNames(config.getToolNames());
        /*
          「全部工具」状态的合并基准 = 默认工具组（就是当前真正在下发的那个顺序）。
          少了这一句，从「全部工具」改成一个子集时合并基准会变空，
          结果按模型给的顺序排——下一轮重建就与上一轮下发的不一致了。
         */
        if (current == null) {
            current = deepSeekConfig == null ? null
                    : deepSeekConfig.getToolGroups().get(DEFAULT_PROMPT_FILE);
        }
        List<String> merged = ToolSetMerge.stableMerge(current, next);
        if (current != null && current.equals(merged)) {
            return "✅ 工具清单无变化（仍是 " + current.size() + " 个工具）。未写入数据库，也未动缓存前缀。";
        }

        try {
            AgentConfig patch = new AgentConfig();
            // 空数组 → 空串 → 服务层归一为 NULL（= 使用全部工具），与前端「全部工具」的语义一致
            patch.setToolNames(merged.isEmpty() ? "" : objectMapper.writeValueAsString(merged));
            AgentConfig updated = agentConfigService.update(configId, patch);
            List<String> effective = parseToolNames(updated.getToolNames());

            StringBuilder sb = new StringBuilder();
            sb.append("✅ 智能体 [").append(configId).append("] 「").append(safe(updated.getName()))
                    .append("」的工具清单已更新\n");
            if (effective == null) {
                sb.append("当前生效：使用全部工具（未限定清单）\n");
            } else {
                sb.append("当前生效：共 ").append(effective.size()).append(" 个 → ")
                        .append(String.join(", ", effective)).append("\n");
            }
            sb.append("生效范围：该智能体的所有会话；当前会话的下一步工具循环即按新清单下发。\n");
            sb.append("⚠️ 工具清单变化会让本会话的提示词缓存前缀失效一次（未命中单价约为命中的 120 倍），"
                    + "请一次性把要改的工具改完，不要反复小改。");
            return sb.toString();
        } catch (IllegalArgumentException e) {
            log.warn("更新智能体工具清单失败: configId={}, {}", configId, e.getMessage());
            return "【更新失败】" + e.getMessage();
        } catch (RuntimeException e) {
            log.error("更新智能体工具清单异常: configId={}", configId, e);
            return "【更新失败】" + e.getMessage();
        } catch (Exception e) {
            log.error("序列化工具清单失败", e);
            return "【更新失败】" + e.getMessage();
        }
    }

    // ==================== update_prompt ====================

    private String handleUpdatePrompt(JsonNode args, Long userId) {
        Long configId = resolveConfigId(args);
        if (configId == null) {
            return "【缺少参数】update_prompt 需要 agent_config_id。请先用 action=list 查看智能体清单。";
        }
        if (!args.has("system_prompt") || args.path("system_prompt").isNull()) {
            return "【缺少参数】update_prompt 需要 system_prompt（提示词全文）。"
                    + "要恢复默认提示词请传 system_prompt=\"\"。";
        }
        AgentConfig config = agentConfigService.getById(configId);
        String denied = checkAccess(config, userId);
        if (denied != null) {
            return denied;
        }
        String prompt = args.path("system_prompt").asText("");

        try {
            AgentConfig patch = new AgentConfig();
            patch.setSystemPrompt(prompt);
            AgentConfig updated = agentConfigService.update(configId, patch);
            String stored = updated.getSystemPrompt();
            boolean useDefault = stored == null || stored.trim().isEmpty();
            StringBuilder sb = new StringBuilder();
            sb.append("✅ 智能体 [").append(configId).append("] 「").append(safe(updated.getName()))
                    .append("」的系统提示词已更新\n");
            sb.append("当前生效：").append(useDefault
                    ? "使用内置默认提示词（" + DEFAULT_PROMPT_FILE + "）"
                    : "自定义提示词，共 " + stored.length() + " 字符").append("\n");
            sb.append("生效时机：**不**重写本会话已落库的系统提示词（那样会破坏缓存前缀并丢弃本次会话的约定）；"
                    + "从下一次请求开始的新会话生效。\n");
            if (!useDefault && prompt.trim().isEmpty()) {
                sb.append("注：空串已写入，行为等同「使用默认提示词」。\n");
            }
            return sb.toString();
        } catch (IllegalArgumentException e) {
            log.warn("更新智能体提示词失败: configId={}, {}", configId, e.getMessage());
            return "【更新失败】" + e.getMessage();
        } catch (RuntimeException e) {
            log.error("更新智能体提示词异常: configId={}", configId, e);
            return "【更新失败】" + e.getMessage();
        }
    }

    // ==================== 辅助 ====================

    /** 取参数里的 agent_config_id；没传时用当前会话的智能体 */
    private Long resolveConfigId(JsonNode args) {
        if (args.has("agent_config_id") && !args.path("agent_config_id").isNull()) {
            long id = args.path("agent_config_id").asLong(-1);
            return id > 0 ? id : null;
        }
        return ToolContext.getAgentConfigId();
    }

    /**
     * 归属校验：只能改「自己的」或「系统级」的配置。
     *
     * @return 拒绝信息；可访问返回 null
     */
    private String checkAccess(AgentConfig config, Long userId) {
        if (config == null) {
            return "【配置不存在】未找到该智能体配置。请用 action=list 查看可用 ID。";
        }
        if (config.getUserId() != null && !config.getUserId().equals(userId)) {
            return "【权限拒绝】智能体 ID=" + config.getId() + " 不属于当前用户，无法查看或修改。";
        }
        return null;
    }

    /** 解析数据库里的工具清单 JSON；NULL/空 表示「使用全部工具」 */
    private List<String> parseToolNames(String toolNamesJson) {
        if (toolNamesJson == null || toolNamesJson.trim().isEmpty()) {
            return null;
        }
        try {
            List<String> parsed = objectMapper.readValue(toolNamesJson, List.class);
            return parsed == null ? null : parsed.stream().map(String::valueOf).toList();
        } catch (Exception e) {
            log.warn("解析智能体工具清单失败: {}", e.getMessage());
            return null;
        }
    }

    private String describeToolCount(String toolNamesJson) {
        List<String> names = parseToolNames(toolNamesJson);
        return names == null ? "全部工具" : names.size() + " 个";
    }

    private String describePrompt(String prompt) {
        return prompt == null || prompt.trim().isEmpty() ? "默认" : "自定义(" + prompt.length() + " 字符)";
    }

    private String safe(String s) {
        return s == null ? "" : s;
    }

    private String blankToDash(String s) {
        return s == null || s.trim().isEmpty() ? "（无）" : s;
    }
}
