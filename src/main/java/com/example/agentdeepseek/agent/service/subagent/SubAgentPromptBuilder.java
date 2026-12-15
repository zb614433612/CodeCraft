package com.example.agentdeepseek.agent.service.subagent;

import com.example.agentdeepseek.knowledge.model.entity.Skill;
import com.example.agentdeepseek.knowledge.service.skill.SkillService;
import com.example.agentdeepseek.agent.model.dto.ForkAgentRequest;
import com.example.agentdeepseek.knowledge.service.projectcontext.ProjectContextProvider;
import com.example.agentdeepseek.tool.Tool;
import com.example.agentdeepseek.tool.ToolRegistry;
import com.example.agentdeepseek.util.ProjectRootContext;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * 子 Agent 的提示词与初始消息构建（批次 10d 从 {@code AgentForkManager} 抽出）。
 *
 * <p><b>为什么单独成类</b>：这段逻辑是「把系统提示词拼出来」——纯输入输出，
 * 不碰运行态（迭代计数、futures、流订阅）。留在 1800 行的调度器里时，
 * 想验证「技能段有没有被拼进去」「AGENTS.md 有没有继承」只能起整个调度器。</p>
 *
 * <p><b>不变式</b>（抽类时逐条保留，改动需同步更新本注释）：</p>
 * <ol>
 *   <li>必须注入工作目录 —— 否则子 Agent 不知道项目根，相对路径全错；</li>
 *   <li>必须继承 AGENTS.md / CLAUDE.md —— 不继承会出现「主 Agent 用 pnpm、子 Agent 用 npm」，
 *       两个 Agent 报告都对、产物互相打架；</li>
 *   <li>末尾必须要求「最终报告写在 content 字段」并带【任务完成】首行 ——
 *       写在 reasoning 里主 Agent 看不到，缺完成标记会被当成没做完。</li>
 * </ol>
 */
@Slf4j
@Component
public class SubAgentPromptBuilder {

    private final ProjectContextProvider projectContextProvider;
    private final ToolRegistry toolRegistry;
    private final SkillService skillService;

    public SubAgentPromptBuilder(ProjectContextProvider projectContextProvider,
                                 ToolRegistry toolRegistry,
                                 SkillService skillService) {
        this.projectContextProvider = projectContextProvider;
        this.toolRegistry = toolRegistry;
        this.skillService = skillService;
    }

    /**
     * 构建子 Agent 的 system prompt。
     *
     * @param request       创建请求（名称、任务、工具、技能）
     * @param parentContext 父 Agent 上下文摘要（可为空）
     * @param userId        技能归属用户（按名称匹配技能时用）
     */
    public String buildSystemPrompt(ForkAgentRequest request, String parentContext, Long userId) {
        StringBuilder sb = new StringBuilder();
        sb.append("你是主Agent创建的子Agent「").append(request.getName()).append("」。\n\n");
        sb.append("## 你的任务\n").append(request.getInstructions()).append("\n\n");

        // 注入工作目录信息（让子Agent知道项目根路径）
        String workDir = ProjectRootContext.get();
        sb.append("## 工作目录\n");
        sb.append("当前项目根目录：").append(workDir).append("\n");
        sb.append("所有文件操作（file_explorer/file_writer 等）和命令执行（command）都基于此目录。\n");
        sb.append("使用相对路径时以此目录为基准，例如 \"src/main/java/App.java\" 表示 \"").append(workDir).append("/src/main/java/App.java\"。\n\n");

        // 注入项目说明书（AGENTS.md / CLAUDE.md）：子 Agent 与主 Agent 在同一个项目里干活，
        // 规矩当然一样。不继承会出现「主 Agent 用 pnpm、子 Agent 用 npm」这种自相矛盾的行为，
        // 而这类冲突恰恰是最难排查的——两个 Agent 各说各话，报告都对，产物却互相打架。
        String agentsSection = projectContextProvider.buildAgentsSection(workDir);
        if (agentsSection != null && !agentsSection.isBlank()) {
            sb.append(agentsSection).append("\n");
        }

        // 注入技能（如果指定了skills）
        if (request.getSkills() != null && !request.getSkills().isEmpty()) {
            sb.append("## 可用技能\n");
            sb.append("以下技能可用于指导你的工作流程，根据任务情况自动匹配使用：\n\n");
            try {
                List<Skill> skills = loadSkillsByNameOrId(request.getSkills(), userId);
                for (Skill skill : skills) {
                    sb.append("### ").append(skill.getName()).append("\n");
                    sb.append(skill.getDescription()).append("\n");
                    if (skill.getInstructions() != null && !skill.getInstructions().isBlank()) {
                        sb.append("使用说明：\n").append(skill.getInstructions()).append("\n");
                    }
                    sb.append("\n");
                }
            } catch (Exception e) {
                log.warn("加载技能失败: {}", e.getMessage());
            }
        }

        // 上下文摘要
        if (parentContext != null && !parentContext.isEmpty()) {
            sb.append("## 父Agent上下文摘要\n").append(parentContext).append("\n\n");
        }

        sb.append("## 可用工具\n");
        if (request.getTools() != null) {
            for (String toolName : request.getTools()) {
                Tool tool = toolRegistry.getTool(toolName);
                if (tool != null) {
                    sb.append("- **").append(tool.getName()).append("**：").append(tool.getDescription()).append("\n");
                }
            }
        }

        sb.append("\n## 执行要求\n");
        sb.append("1. 独立完成分配给你的子任务，完成后输出详细的结果报告\n");
        sb.append("2. 报告应包含：完成了什么、修改了哪些文件、关键决策及理由\n");
        sb.append("3. 如果发现现有代码的问题，请在报告中记录\n");
        sb.append("4. 如果尝试了多种方案，请记录试错过程\n");
        sb.append("5. 请使用中文思考和回复\n");
        sb.append("6. **【重要】最终输出的汇总报告必须写在 content 字段中**（而不是只写在 reasoning/思考过程中），\n");
        sb.append("   以确保主Agent能清晰看到你的执行结果。最终报告格式如下：\n");
        sb.append("   【任务完成】（必须作为最终报告的第一行）\n");
        sb.append("   【已完成】简述完成了什么\n");
        sb.append("   【文件变更】列出创建/修改/删除的文件路径\n");
        sb.append("   【关键决策】记录重要方案选择的理由\n");
        sb.append("   【其他说明】试错记录、意外发现等\n");
        sb.append("7. **【完成标记（强制）】任务未全部完成之前，每一轮回复都必须继续调用工具推进任务，禁止只输出计划/小结文字，也不得输出【任务完成】标记；确认全部完成后，最终报告的第一行必须以【任务完成】开头。**\n");

        return sb.toString();
    }

    /** 构建子 Agent 初始消息列表（system + 首条 user） */
    public List<Map<String, Object>> buildMessages(String systemPrompt, String instructions) {
        List<Map<String, Object>> messages = new ArrayList<>();

        Map<String, Object> systemMsg = new HashMap<>();
        systemMsg.put("role", "system");
        systemMsg.put("content", systemPrompt);
        messages.add(systemMsg);

        Map<String, Object> userMsg = new HashMap<>();
        userMsg.put("role", "user");
        userMsg.put("content", "请开始执行你的任务：\n" + instructions);
        messages.add(userMsg);

        return messages;
    }

    /**
     * 通过名称或 ID 加载技能。
     *
     * <p>允许两种写法是因为 fork 的调用方既可能给 ID（稳定）也可能给名称（好写）；
     * 按名称匹配时才加载用户的全部技能（延迟加载，避免每次 fork 都拉一遍清单）。</p>
     */
    private List<Skill> loadSkillsByNameOrId(List<String> skillRefs, Long userId) {
        if (skillRefs == null || skillRefs.isEmpty()) return List.of();
        List<Skill> result = new ArrayList<>();
        List<Skill> allSkills = null;  // 延迟加载，只在需要按名称匹配时加载

        for (String ref : skillRefs) {
            try {
                Long id = Long.parseLong(ref);
                Skill skill = skillService.getSkillById(id);
                if (skill != null) {
                    result.add(skill);
                }
            } catch (NumberFormatException e) {
                // 按名称匹配
                if (allSkills == null) {
                    // 延迟加载当前用户的技能
                    allSkills = skillService.listSkills(userId);
                }
                boolean found = false;
                for (Skill skill : allSkills) {
                    if (ref.equals(skill.getName())) {
                        result.add(skill);
                        found = true;
                        break;
                    }
                }
                if (!found) {
                    log.warn("技能引用未找到: {}", ref);
                }
            }
        }
        return result;
    }
}