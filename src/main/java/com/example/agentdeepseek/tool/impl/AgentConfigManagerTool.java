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
import java.util.Set;
import java.util.regex.Pattern;

/**
 * 智能体配置管理工具（模型自管理智能体）。
 *
 * <p><b>为什么需要它</b>：智能体的「用哪些工具 / 什么提示词」原本只有人能在界面上改。
 * 模型自己刚注册的 MCP 工具、刚创建的能力，如果不被勾进当前智能体的工具清单，
 * 模型在下一轮根本看不到它（工具清单来自智能体配置，配置为空才回退默认工具组）。
 * 本工具把这一步交给模型：既能把新工具勾进来，也能改提示词。</p>
 *
 * <p><b>边界（六个动作）</b>：</p>
 * <ul>
 *   <li>看：{@code list} 看清单、{@code get} 看详情；</li>
 *   <li>建：{@code create} 新建归属于当前用户、非默认、非内置的智能体（<b>不</b>切换当前会话）；</li>
 *   <li>改：{@code update_tools} 工具清单（传完整清单，覆盖式写入；传空数组 = 恢复「全部工具」）、
 *       {@code update_prompt} 系统提示词；</li>
 *   <li>删：{@code delete} 删除自己创建的智能体（两段式确认：先不带 confirm 拿预览 →
 *       用户明确同意 → 带 confirm=true 才真删）。</li>
 * </ul>
 * <p>名称、描述、头像只在 {@code create} 时可选传入；模型、温度、执行模式、工作目录等调度参数
 * <b>不</b>由本工具设置——弄错会让会话跑偏（比如把模型改成不可用的）。需要时让用户在界面上改。</p>
 *
 * <p><b>生效范围与时机</b>：写入的是 agent_config 表，按「智能体」生效（该智能体的所有会话）。
 * 工具清单的变化会在本轮工具循环的下一步就被重新计算并下发（见对话中枢的工具集刷新），
 * 无需等用户再发一条消息；提示词的变化只能作用于下一轮请求（历史 system 消息已落库、不重写）。</p>
 *
 * <p><b>归属校验</b>：{@code get} / {@code update_tools} / {@code update_prompt} 可访问「当前用户自己的」或
 * 「系统级」的配置；{@code delete} 只能删「当前用户自己的」，内置 / 系统级 / 别人 / 当前会话正在用的一律拒绝
 * （见 {@code checkDeletable}）。</p>
 */
@Slf4j
@Component
@ToolPermission(category = OperationCategory.ADMIN, affectsData = true,
        description = "智能体配置管理（查看 / 创建 / 删除 / 改工具清单 / 改提示词）")
public class AgentConfigManagerTool implements Tool {

    /** 默认提示词文件名（与对话中枢保持一致：配置里提示词为空时回退它） */
    private static final String DEFAULT_PROMPT_FILE = "code_agent_prompt.txt";

    /** name 长度上限（对齐 agent_config.name VARCHAR(100)） */
    private static final int NAME_MAX_LEN = 100;

    /** description 长度上限（对齐 agent_config.description VARCHAR(500)） */
    private static final int DESCRIPTION_MAX_LEN = 500;

    /** avatar 长度上限（UTF-16 计数，容得下 🧑‍💻＝5 个 char） */
    private static final int AVATAR_MAX_LEN = 8;

    /** create 允许出现的参数名；白名单外的键一律忽略并在成功文案里点名（不报错，避免模型重试打转） */
    private static final Set<String> CREATE_KNOWN_ARGS =
            Set.of("action", "name", "description", "avatar", "tools", "system_prompt");

    /** name 归一：连续空白（含换行 / 制表）折叠为单个空格 */
    private static final Pattern WHITESPACE = Pattern.compile("\\s+");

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
        return "管理智能体配置：让模型查看、创建、删除智能体，并把刚获得的能力（如新建的 MCP 工具）勾进某个智能体的"
                + "工具清单，或改它的系统提示词。\n"
                + "【适用场景】用户说「把刚创建的 xxx 工具加到你自己」、「给当前智能体加上 xxx 能力」、"
                + "「以后默认用这套工具」、「改一下你的角色设定/提示词」、「帮我建一个专门做 XX 的智能体」、"
                + "「把那个 XX 智能体删了」等\n"
                + "【使用方式】通过 action 参数选择操作：\n"
                + "  - list=查看当前用户可见的智能体清单（含 id、名称、工具数、是否默认、是否当前）\n"
                + "  - get=查看某个智能体的详细配置（工具清单、提示词预览）\n"
                + "  - update_tools=修改工具清单（传完整清单数组，覆盖式写入；传空数组 = 恢复「全部工具」）\n"
                + "  - update_prompt=修改系统提示词\n"
                + "  - create=新建一个归属于当前用户、非默认、非内置的智能体（必填 name；推荐把 tools 与 "
                + "system_prompt 一次带全，省掉「先建空壳再 update」那一轮）；不会切换当前会话\n"
                + "  - delete=删除自己创建的智能体。**必须两段式**：先不带 confirm 调用一次拿到「将删除什么」的预览 → "
                + "向用户复述并取得明确同意 → 再带 confirm=true 重新调用；"
                + "内置 / 系统级 / 别人的 / 当前会话在用的都删不了\n"
                + "【常用参数】name=智能体名称（create 必填，1~100 字符，允许重名）；"
                + "description / avatar=描述与 emoji 头像（仅 create，可选）；\n"
                + "  agent_config_id=智能体 ID（get/update_tools/update_prompt 必填，不传默认当前会话的智能体；"
                + "**delete 必填且必须显式传**，不会默认删当前会话的智能体）；\n"
                + "  tools=工具名数组（update_tools 必填，必须传完整清单，不是增量；create 时可选用，"
                + "不传或空数组 = 不限定，即使用全部工具）；\n"
                + "  system_prompt=提示词全文（update_prompt 必填；create 时可选用，不传或空串 = 使用内置默认提示词）；\n"
                + "  confirm=布尔值（仅 delete；不带或 false 只返回预览，不会真删；只有用户已明确同意时才填 true）\n"
                + "【重要】\n"
                + "  1) update_tools 是「覆盖」，不是追加：必须先用 get 或 list 拿到现有清单，"
                + "在它基础上加/删后再传完整清单，否则会把其他工具全部删掉；\n"
                + "  2) 工具名必须真实注册，写错会被拒绝并列出未注册的名字；\n"
                + "  3) 改动按「智能体」生效（该智能体的所有会话）；当前会话的**下一步**工具循环就会用上新工具清单；\n"
                + "  4) 提示词改动不重写已经落库的历史 system 消息，只影响之后的请求；\n"
                + "  5) 归属边界：get / update_tools / update_prompt 可访问「自己的」或「系统级」智能体，别人的会被拒绝；"
                + "delete 只能删「自己创建的」，内置 / 系统级 / 别人 / 当前会话正在用的一律拒绝；\n"
                + "  6) delete 不可逆：未经用户明确同意不得带 confirm=true；带 confirm=true 之前必须先把预览复述给用户——"
                + "① 智能体名称与 ID、② 会一并删掉的关联数据种类、③ 不可恢复、④ 目标是默认智能体时的额外提醒，"
                + "四样都要说到；用户含糊（如「嗯」「看看」）不算同意；\n"
                + "  7) delete 会连带删除该智能体的全部会话、这些会话的全部消息、子智能体日志、关联技能、关联定时任务，"
                + "删了无法恢复；\n"
                + "  8) 被闸门拒绝时不许硬闯：不要换个 id 猜、不要改写参数反复重试、也不要用 update_* 绕过；"
                + "把拒绝原因告诉用户并给出替代路径（换一个自己创建的智能体，或让用户在界面上处理）；\n"
                + "  9) 一次只确认一个删除目标：不要把多个候选智能体打包问用户「要不要一起删」，让用户逐个确认；\n"
                + "  10) 模型 / 温度 / 执行模式 / 工作目录等调度参数不能通过本工具设置（create 时传了会被忽略），"
                + "建完请在界面上调整；新建的智能体也不会自动切换本会话使用，要用它请在界面选择该智能体并新建会话。";
    }

    @Override
    public JsonNode getParameters() {
        ObjectNode parameters = objectMapper.createObjectNode();
        parameters.put("type", "object");

        ObjectNode properties = objectMapper.createObjectNode();

        ObjectNode action = objectMapper.createObjectNode();
        action.put("type", "string");
        action.put("description", "【必填】操作类型。list=查看智能体清单；get=查看某个智能体配置；"
                + "update_tools=修改工具清单；update_prompt=修改系统提示词；create=新建智能体（需要 name）；"
                + "delete=删除智能体（需要显式传 agent_config_id，且必须两次确认：先不带 confirm 拿预览，"
                + "用户明确同意后再带 confirm=true）");
        ArrayNode actionEnum = objectMapper.createArrayNode();
        actionEnum.add("list");
        actionEnum.add("get");
        actionEnum.add("update_tools");
        actionEnum.add("update_prompt");
        actionEnum.add("create");
        actionEnum.add("delete");
        action.set("enum", actionEnum);
        properties.set("action", action);

        ObjectNode agentConfigId = objectMapper.createObjectNode();
        agentConfigId.put("type", "number");
        agentConfigId.put("description", "【get/update_tools/update_prompt 必填】智能体配置 ID。"
                + "从 action=list 的结果获取；不传则默认当前会话使用的智能体。【delete 必填、不能省略】："
                + "删除不会默认删当前会话的智能体，必须显式给出 id");
        properties.set("agent_config_id", agentConfigId);

        ObjectNode tools = objectMapper.createObjectNode();
        tools.put("type", "array");
        tools.put("description", "【update_tools 必填；create 可选】工具名数组（**完整清单**，覆盖式写入，不是增量）。"
                + "示例：[\"file_explorer\",\"file_writer\",\"github_create_issue\"]。"
                + "update_tools 传空数组表示恢复「使用全部工具」。create 时不传或传空数组，两者都表示"
                + "「不限定 = 使用全部工具」，不是「一个工具都没有」。改之前先 get 拿现有清单，避免把别的工具删掉");
        ObjectNode items = objectMapper.createObjectNode();
        items.put("type", "string");
        tools.set("items", items);
        properties.set("tools", tools);

        ObjectNode systemPrompt = objectMapper.createObjectNode();
        systemPrompt.put("type", "string");
        systemPrompt.put("description", "【update_prompt 必填；create 可选】系统提示词全文（覆盖式写入）。"
                + "update_prompt 传空字符串表示使用内置默认提示词（" + DEFAULT_PROMPT_FILE + "）；"
                + "create 时不传或传空串同样是使用内置默认提示词");
        properties.set("system_prompt", systemPrompt);

        ObjectNode name = objectMapper.createObjectNode();
        name.put("type", "string");
        name.put("description", "【create 必填】智能体名称。先去掉首尾空白、把内部连续空白折叠为单个空格，"
                + "再校验长度 1~100 字符；超出上限会被拒绝（不会自动截断）。允许重名："
                + "已有同名智能体时会提醒但仍会创建");
        properties.set("name", name);

        ObjectNode description = objectMapper.createObjectNode();
        description.put("type", "string");
        description.put("description", "【create 可选】智能体的一句话描述，最长 500 字符（超出会被拒绝）");
        properties.set("description", description);

        ObjectNode avatar = objectMapper.createObjectNode();
        avatar.put("type", "string");
        avatar.put("description", "【create 可选】智能体头像，只能填 1~8 个字符的 emoji（例如 🧑‍💻），默认 🤖。"
                + "不接受图片 URL 或本地路径；传了 URL / 路径 / 超长内容不会报错，会被忽略并使用默认 🤖");
        properties.set("avatar", avatar);

        ObjectNode confirm = objectMapper.createObjectNode();
        confirm.put("type", "boolean");
        confirm.put("description", "【仅 delete 使用】是否确认执行删除。不传或 false（默认）只返回「将删除什么」的预览，"
                + "不会真删；只有用户已明确同意删除时才能填 true。只认布尔 true，"
                + "字符串 \"true\" 或数字 1 一律按未确认处理");
        properties.set("confirm", confirm);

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
            return "【参数缺失】必需参数 action 未提供。可选值：list、get、update_tools、update_prompt、create、delete。";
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
            case "create" -> handleCreate(arguments, userId);
            case "delete" -> handleDelete(arguments, userId);
            default -> "【无效操作】action=\"" + action + "\" 不是有效操作。"
                    + "可选值：list、get、update_tools、update_prompt、create、delete。";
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
        List<String> invalid = new ArrayList<>();
        List<String> next = collectToolNames(toolsNode, invalid);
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

    // ==================== create ====================

    private String handleCreate(JsonNode args, Long userId) {
        // ① name：缺参 → 超长（绝不截断）
        JsonNode nameNode = args.path("name");
        if (!nameNode.isTextual()) {
            return "【缺少参数】create 需要 name（字符串，1~100 字符）。"
                    + "示例：{\"action\":\"create\",\"name\":\"代码评审助手\"}。";
        }
        String name = normalizeName(nameNode.asText(""));
        if (name == null) {
            return "【缺少参数】create 需要 name（不能全是空白，1~100 字符）。"
                    + "示例：{\"action\":\"create\",\"name\":\"代码评审助手\"}。";
        }
        if (name.length() > NAME_MAX_LEN) {
            return "【参数非法】name 超过 " + NAME_MAX_LEN + " 字符上限（当前 " + name.length()
                    + " 字符）。请精简后重试，未创建任何智能体。";
        }

        // ② description（可选；非字符串当没传，trim 后超限拒绝）
        String description = null;
        JsonNode descNode = args.path("description");
        if (descNode.isTextual()) {
            String raw = descNode.asText("").trim();
            if (raw.length() > DESCRIPTION_MAX_LEN) {
                return "【参数非法】description 超过 " + DESCRIPTION_MAX_LEN + " 字符上限（当前 "
                        + raw.length() + " 字符）。请精简后重试，未创建任何智能体。";
            }
            description = raw.isEmpty() ? null : raw;
        }

        // ③ tools（可选；必须数组；空数组 / 未传 → null，绝不 setToolNames）
        List<String> toolNames = null;
        if (args.has("tools") && !args.path("tools").isNull()) {
            JsonNode toolsNode = args.path("tools");
            if (!toolsNode.isArray()) {
                return "【参数非法】tools 必须是字符串数组（完整清单）。"
                        + "示例：[\"file_explorer\",\"file_writer\"]；不限定工具请直接省略该参数（或传空数组）。";
            }
            List<String> invalid = new ArrayList<>();
            List<String> collected = collectToolNames(toolsNode, invalid);
            if (!invalid.isEmpty()) {
                return "【工具不存在】以下工具名未注册：" + String.join(", ", invalid)
                        + "。请先确认工具名拼写（如 MCP 工具名形如 前缀_原始名），修正后重新调用。";
            }
            toolNames = collected.isEmpty() ? null : collected;
        }

        // ④ system_prompt（可选；空白视为未传，保持 NULL = 内置默认提示词）
        String systemPrompt = null;
        if (args.path("system_prompt").isTextual()) {
            String raw = args.path("system_prompt").asText("");
            systemPrompt = raw.trim().isEmpty() ? null : raw;
        }

        // ⑤ avatar（可选；非法只降级，不失败）
        String avatar = null;
        boolean avatarRejected = false;
        if (args.has("avatar") && !args.path("avatar").isNull()) {
            String rawAvatar = args.path("avatar").asText("");
            if (avatarAccepted(rawAvatar)) {
                avatar = rawAvatar.trim();
            } else {
                avatarRejected = true;
            }
        }

        // ⑥ 白名单外的参数一律忽略（不报错，避免模型在「改一次再传一次」上打转）
        List<String> ignored = new ArrayList<>();
        args.fieldNames().forEachRemaining(field -> {
            if (!CREATE_KNOWN_ARGS.contains(field)) {
                ignored.add(field);
            }
        });

        // ⑦ 同名预查（失败只失去提醒，不影响创建；listByUser 含系统级，必须按 userId 过滤）
        Long sameNameId = null;
        try {
            List<AgentConfig> mine = agentConfigService.listByUser(userId);
            if (mine != null) {
                for (AgentConfig c : mine) {
                    if (c.getUserId() != null && c.getUserId().equals(userId)
                            && name.equals(normalizeName(c.getName()))) {
                        sameNameId = c.getId();
                        break;
                    }
                }
            }
        } catch (RuntimeException e) {
            log.warn("查询同名智能体失败，忽略同名提醒: userId={}, {}", userId, e.getMessage());
        }

        // ⑧ 组装 + 落库（校验全部在写库之前完成，绝不出现「写了一半再报错」）
        try {
            AgentConfig config = new AgentConfig();
            config.setName(name);
            config.setUserId(userId);       // 服务端强制，模型无法指定归属
            config.setIsBuiltin(0);
            config.setIsDefault(0);
            if (description != null) {
                config.setDescription(description);
            }
            if (avatar != null) {
                config.setAvatar(avatar);
            }
            /*
              tools 未传 / 空数组时**绝不**调用 setToolNames：服务层 create 不做 "[]" → NULL 归一
              （只有 update 路径做），写成 "[]" 会让该智能体变成「一个工具都没有」而不是「全部工具」。
             */
            if (toolNames != null) {
                config.setToolNames(objectMapper.writeValueAsString(toolNames));
            }
            if (systemPrompt != null) {
                config.setSystemPrompt(systemPrompt);
            }

            AgentConfig created = agentConfigService.create(config);
            // 服务层 insert 后回填 id（正常返回同一个对象；防御性兼容返回 null 的替身）
            AgentConfig saved = created == null ? config : created;
            List<String> effectiveTools = parseToolNames(saved.getToolNames());
            String storedPrompt = saved.getSystemPrompt();
            boolean useDefaultPrompt = storedPrompt == null || storedPrompt.trim().isEmpty();

            StringBuilder sb = new StringBuilder();
            sb.append("✅ 已创建智能体 [").append(saved.getId()).append("]「")
                    .append(safe(saved.getName())).append("」\n");
            sb.append("归属：当前用户 ｜ 状态：启用 · 非默认 ｜ 头像：")
                    .append(saved.getAvatar() == null ? "🤖" : saved.getAvatar()).append("\n");
            sb.append("工具清单：").append(effectiveTools == null
                    ? "不限定（使用全部工具）"
                    : "共 " + effectiveTools.size() + " 个（" + String.join(", ", effectiveTools) + "）")
                    .append("\n");
            sb.append("系统提示词：").append(useDefaultPrompt
                    ? "使用内置默认提示词（" + DEFAULT_PROMPT_FILE + "）"
                    : "自定义（" + storedPrompt.length() + " 字符）").append("\n");
            sb.append("下一步：action=update_tools / update_prompt（agent_config_id=").append(saved.getId())
                    .append("）可继续调整；action=get（agent_config_id=").append(saved.getId())
                    .append("）复核完整配置；action=list 看全部智能体。\n");
            sb.append("注意：新智能体不会自动切换本会话使用；要用它请在界面选择该智能体并新建会话。\n");
            if (sameNameId != null) {
                sb.append("⚠️ 已存在同名智能体 [").append(sameNameId).append("]「").append(name)
                        .append("」。若你本意是配置它，请改用 get / update_tools / update_prompt 带 agent_config_id=")
                        .append(sameNameId).append("；若不是，可忽略本条。\n");
            }
            if (avatarRejected) {
                sb.append("⚠️ avatar 未采用（只支持 1~8 个字符的 emoji，例如 🧑‍💻），已使用默认 🤖。\n");
            }
            if (!ignored.isEmpty()) {
                sb.append("⚠️ 已忽略不可用于 create 的参数：").append(String.join(", ", ignored))
                        .append("（本工具只支持 name / description / avatar / tools / system_prompt；"
                                + "模型 / 温度 / 工作目录等调度参数请在界面调整）。\n");
            }
            return sb.toString();
        } catch (IllegalArgumentException e) {
            log.warn("创建智能体失败: userId={}, {}", userId, e.getMessage());
            return "【创建失败】" + e.getMessage() + "。未创建任何智能体，可修正后重试。";
        } catch (RuntimeException e) {
            log.error("创建智能体异常: userId={}", userId, e);
            return "【创建失败】" + e.getMessage() + "。未创建任何智能体，可修正后重试。";
        } catch (Exception e) {
            log.error("序列化智能体工具清单失败: userId={}", userId, e);
            return "【创建失败】" + e.getMessage() + "。未创建任何智能体，可修正后重试。";
        }
    }

    // ==================== delete ====================

    private String handleDelete(JsonNode args, Long userId) {
        // 闸门 1：agent_config_id 必须显式传（绝不回退当前会话智能体）
        Long configId = readExplicitConfigId(args);
        if (configId == null) {
            return "【缺少参数】delete 需要 agent_config_id（必须显式指定，不会默认删除当前会话的智能体）。"
                    + "请先用 action=list 查看智能体清单拿到 ID。";
        }

        // 闸门 2~6：不存在 / 内置 / 系统级 / 非本人 / 当前会话在用（顺序不可换，内置必须早于系统级）
        AgentConfig config = agentConfigService.getById(configId);
        String denied = checkDeletable(configId, config, userId);
        if (denied != null) {
            return denied;
        }

        boolean isDefault = Integer.valueOf(1).equals(config.getIsDefault());

        // 闸门 7：未带 confirm=true → 只返回「将删除什么」的预览，不删
        if (!isConfirmTrue(args)) {
            List<String> tools = parseToolNames(config.getToolNames());
            StringBuilder sb = new StringBuilder();
            sb.append("【未确认，未执行删除】即将删除智能体 [").append(configId).append("]「")
                    .append(safe(config.getName())).append("」（")
                    .append(config.getEnabled() == null || config.getEnabled() != 0 ? "启用" : "已停用")
                    .append(" · ").append(isDefault ? "默认" : "非默认").append("）\n");
            sb.append("目标概况：工具清单 ").append(tools == null ? "不限定（全部工具）" : tools.size() + " 个")
                    .append(" ｜ 系统提示词 ").append(describePrompt(config.getSystemPrompt())).append("\n");
            sb.append("本次删除将一并删除：该智能体的全部会话、这些会话的全部消息、子智能体日志、"
                    + "关联技能、关联定时任务。\n");
            sb.append("⚠️ 删除不可恢复，无法撤销。\n");
            if (isDefault) {
                sb.append("⚠️ 这是你当前的默认智能体。删除后你名下不再有默认智能体，"
                        + "新建会话时请在界面重新指定。\n");
            }
            sb.append("下一步：先把以上内容复述给用户并取得明确同意（要说到：名称与 ID、会一并删除的关联数据、不可恢复")
                    .append(isDefault ? "、这是默认智能体" : "")
                    .append("），然后用 {\"action\":\"delete\",\"agent_config_id\":").append(configId)
                    .append(",\"confirm\":true} 重新调用；"
                            + "用户没有明确同意（例如只回「嗯」「看看」）就不要带 confirm=true。");
            return sb.toString();
        }

        // 真删（内置兜底与 5 类级联在服务层，@Transactional 保证原子性）
        try {
            agentConfigService.delete(configId);
        } catch (IllegalArgumentException e) {
            log.warn("删除智能体失败: configId={}, {}", configId, e.getMessage());
            return "【删除失败】" + e.getMessage() + "。未删除任何数据，请用 action=list 复核后重试。";
        } catch (RuntimeException e) {
            log.error("删除智能体异常: configId={}", configId, e);
            return "【删除失败】" + e.getMessage() + "。未删除任何数据，请用 action=list 复核后重试。";
        }

        StringBuilder sb = new StringBuilder();
        sb.append("✅ 已删除智能体 [").append(configId).append("]「")
                .append(safe(config.getName())).append("」\n");
        sb.append("一并删除：该智能体的全部会话、这些会话的全部消息、子智能体日志、关联技能、关联定时任务。\n");
        sb.append("⚠️ 以上数据已不可恢复。\n");
        if (isDefault) {
            sb.append("⚠️ 它原是你的默认智能体，现在你名下已无默认智能体，"
                    + "请在界面把某个智能体设为默认。\n");
        }

        // 剩余数量：listByUser 含系统级，只数「自己的」；查询失败则退回通用提示
        int remaining = -1;
        try {
            List<AgentConfig> rest = agentConfigService.listByUser(userId);
            if (rest != null) {
                int count = 0;
                for (AgentConfig c : rest) {
                    if (c.getUserId() != null && c.getUserId().equals(userId)) {
                        count++;
                    }
                }
                remaining = count;
            }
        } catch (RuntimeException e) {
            log.warn("查询剩余智能体数量失败，改用通用提示: userId={}, {}", userId, e.getMessage());
        }
        if (remaining == 0) {
            sb.append("下一步：当前你名下已无可用智能体，可在界面上新建或联系管理员。");
        } else if (remaining > 0) {
            sb.append("下一步：可用 action=list 查看剩余智能体（你名下还有 ").append(remaining).append(" 个）。");
        } else {
            sb.append("下一步：可用 action=list 查看剩余智能体。");
        }
        return sb.toString();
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
     * 归属校验（可读可改口径）：自己的或系统级均可访问。
     *
     * <p><b>不适用于 delete</b>：本方法放行「系统级」配置，而 delete 要求系统级拒绝，并叠加「内置」
     * 与「当前会话在用」两关，见 {@link #checkDeletable(Long, AgentConfig, Long)}。
     * 把这里改严会连带影响 get / update_tools / update_prompt 的既有行为，故保持原语义。</p>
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

    /**
     * 去重保序收集工具名，未注册的名字收进 invalid（create 与 update_tools 共用同一口径与同一文案）。
     *
     * @param invalid 出参：未注册的工具名
     * @return 去重后的工具名（保持传入顺序）
     */
    private List<String> collectToolNames(JsonNode toolsNode, List<String> invalid) {
        List<String> next = new ArrayList<>();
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
        return next;
    }

    /**
     * 可删性校验（delete 专用）：不存在 / 内置 / 系统级 / 非本人 / 当前会话在用。
     *
     * <p><b>顺序不得调整</b>：内置必须早于系统级——仓库种子的内置智能体（id=1）同时 is_builtin=1
     * 且 user_id 为 NULL，先判系统级会把「内置不允许删除」遮蔽成「系统级请联系管理员」。</p>
     *
     * @return 拒绝文案（已含固定前缀与下一步）；可删返回 null
     */
    private String checkDeletable(Long configId, AgentConfig config, Long userId) {
        if (config == null) {
            return "【配置不存在】未找到该智能体配置（ID=" + configId + "）。请用 action=list 查看可用 ID。";
        }
        if (Integer.valueOf(1).equals(config.getIsBuiltin())) {
            return "【拒绝删除】智能体 [" + configId + "]「" + safe(config.getName()) + "」是内置智能体，不允许删除。"
                    + "请换一个自己创建的智能体（action=list 结果里带「（内置）」标记的就是内置）。";
        }
        if (config.getUserId() == null) {
            return "【权限拒绝】智能体 [" + configId + "] 是系统级配置（不属于任何用户），不能通过本工具删除。"
                    + "需要请联系管理员在界面处理。";
        }
        if (!config.getUserId().equals(userId)) {
            return "【权限拒绝】智能体 [" + configId + "] 不属于当前用户，无法删除。只能删除自己创建的智能体。";
        }
        Long currentId = ToolContext.getAgentConfigId();
        if (currentId != null && currentId.equals(configId)) {
            return "【拒绝删除】智能体 [" + configId + "]「" + safe(config.getName()) + "」正是当前会话在用的智能体，"
                    + "删除会连带删掉本会话的全部消息。请改用其他智能体（或新建会话后）再删；"
                    + "也可以让用户在界面上处理。";
        }
        return null;
    }

    /**
     * 只认显式传入的正整数 id；缺失 / 非正数返回 null，<b>绝不回退当前会话智能体</b>（delete 专用）。
     *
     * <p>{@link #resolveConfigId} 会回退 {@code ToolContext.getAgentConfigId()}，对不可逆的 delete 是致命的
     * （隐式目标），两者语义互不混用。</p>
     */
    private Long readExplicitConfigId(JsonNode args) {
        if (!args.has("agent_config_id") || args.path("agent_config_id").isNull()) {
            return null;
        }
        long id = args.path("agent_config_id").asLong(-1);
        return id > 0 ? id : null;
    }

    /** name 归一：trim + 连续空白（含换行 / 制表）折叠为单个空格；空 / 全空白返回 null（调用方按缺参处理） */
    private String normalizeName(String raw) {
        if (raw == null) {
            return null;
        }
        String normalized = WHITESPACE.matcher(raw.trim()).replaceAll(" ");
        return normalized.isEmpty() ? null : normalized;
    }

    /** 只认布尔 true；字符串 "true"、数字 1 一律视为未确认 */
    private boolean isConfirmTrue(JsonNode args) {
        JsonNode node = args.path("confirm");
        return node.isBoolean() && node.booleanValue();
    }

    /** avatar 是否可采纳：非空、长度 ≤ 8（UTF-16 计数，容得下 🧑‍💻）、不含路径分隔符、不是 URL */
    private boolean avatarAccepted(String raw) {
        if (raw == null) {
            return false;
        }
        String value = raw.trim();
        if (value.isEmpty() || value.length() > AVATAR_MAX_LEN) {
            return false;
        }
        return !value.contains("/") && !value.contains("\\")
                && !value.toLowerCase().startsWith("http");
    }
}
