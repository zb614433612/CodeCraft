package com.example.agentdeepseek.knowledge.service.projectcontext;

import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.nio.file.Path;
import java.nio.file.Paths;

/**
 * 项目上下文注入层：把「项目里写下来的东西」压成紧凑段落，交给 {@code DeepSeekServiceImpl}
 * 按轮落库。
 *
 * <h3>只管两件事</h3>
 * <ol>
 *   <li><b>项目说明书</b>（{@code AGENTS.md} / {@code CLAUDE.md}）：人写的通用约定；</li>
 *   <li><b>任务台账摘要</b>（{@code .codecraft/tasks/}）：进行中任务做到哪一步了。</li>
 * </ol>
 *
 * <p>原先的「代码地图注入」已经移除。理由不是它做得不好，而是<b>它提供的信息模型自己查得到</b>：
 * 33 个模块的索引每轮要花约 1100 token，而模型用一次 {@code tree}（约 800 token、
 * 且永远是最新的）就能拿到同样的东西。任务台账相反——「这件事做到第几步」它在任何工具里都查不到。</p>
 *
 * <h3>铁律：本类是纯文本生成器</h3>
 * <p>不碰消息列表、不调用落库，只产出字符串。注入位置由调用方
 * （{@code DeepSeekServiceImpl.persistTurnInjection}）按数据库 id 顺序固定。</p>
 *
 * <p>这条约束的由来：注入内容若每轮落点不同，断裂点会直接落到上一轮中段
 * （本项目实测过一次：其后约 14 万字符全部作废，TTFB 从 1~2 秒涨到 14~25 秒）。
 * 所以<b>同一内容跨轮重建后必须落在同一个相对位置</b>——位置由落库顺序保证，不是由本类保证。</p>
 */
@Slf4j
@Component
public class ProjectContextProvider {

    /** 注入指纹（HTML 注释，前端不渲染但会进入模型上下文） */
    private static final String FINGERPRINT_MARK = "<!--pc v=1";

    private final ProjectContextConfig config;
    private final AgentsDocService agentsDocService;
    private final TaskLedgerService taskLedgerService;

    public ProjectContextProvider(ProjectContextConfig config,
                                  AgentsDocService agentsDocService,
                                  TaskLedgerService taskLedgerService) {
        this.config = config;
        this.agentsDocService = agentsDocService;
        this.taskLedgerService = taskLedgerService;
    }

    // ==================== 项目说明书（AGENTS.md / CLAUDE.md） ====================

    /**
     * 若本次写入的目标是「项目说明书」，返回一句留痕提醒；否则返回 {@code null}。
     *
     * <p><b>为什么是提醒而不是拦截</b>：产品决策是「允许按用户指令修改、禁止擅自修改」。
     * 技术上无法区分这两者（都是同一个 {@code file_writer} 调用），所以选择「不阻止、但让它可见」——
     * 一旦 AI 擅自改动，用户能在工具结果里立刻看到。这是成本最低、又没有误伤的审计手段。</p>
     *
     * @param filePath 目标文件路径（相对或绝对均可）
     */
    public String agentsDocWriteNotice(String filePath) {
        if (!config.isEnabled() || !config.isInjectAgentsDoc()
                || filePath == null || filePath.isBlank()) {
            return null;
        }
        try {
            Path path = Paths.get(filePath);
            Path fileName = path.getFileName();
            if (fileName == null || !agentsDocService.isAgentsDocFileName(fileName.toString())) {
                return null;
            }
            return "\nⓘ 这是项目说明书（团队共享的项目约定，改动需进代码评审）。"
                    + "请确认本次修改是用户明确要求的；若不是，应主动撤销该修改。\n";
        } catch (RuntimeException e) {
            // 只是个提醒，路径解析失败就当没有
            return null;
        }
    }

    /**
     * 构建「项目说明书」段落（{@code AGENTS.md} / {@code CLAUDE.md}）。
     *
     * @param root 当前会话的工作目录
     * @return 段落文本；开关关闭、项目里没有说明书、或读取异常时返回 {@code null}
     */
    public String buildAgentsSection(String root) {
        if (!config.isEnabled() || !config.isInjectAgentsDoc()) {
            return null;
        }
        if (root == null || root.isBlank()) {
            return null;
        }
        try {
            return agentsDocService.buildSection(root);
        } catch (RuntimeException e) {
            // 锦上添花的功能，任何异常都不能影响对话主流程
            log.warn("项目说明书构建失败（已跳过）: {}", e.getMessage());
            return null;
        }
    }

    /**
     * 构建本轮要注入的项目说明书段：内容未变时<b>返回 null（本轮完全不注入，也不落库）</b>。
     *
     * <p><b>为什么只能是「不注入」，不能是「注入但不落库」</b>——这是这个功能唯一会踩的致命坑：</p>
     *
     * <p>发给模型的 messages 序列，必须与将来「从数据库重建的序列」逐字节一致，否则前缀缓存
     * 从分叉点起全部失效。假如某一轮「注入了但不落库」：当轮发出去的列表里多出一条
     * {@code inject_agents}，而数据库里没有——下一轮重建时那个位置是别的块，两条序列从该点
     * 开始分叉，其后所有内容都要重新 prefill。更糟的是每轮都会新增一个分叉点，越走越贵。</p>
     *
     * <p>所以只有两种合法状态：<b>不注入 + 不落库</b>，或<b>注入 + 必须落库</b>。中间态不存在。</p>
     *
     * <p>本方法刻意做成无状态的：判断依据是调用方从数据库取来的「上一份注入内容 + 它是否仍在上下文里」，
     * 而不是内存指纹。这样服务重启、多会话并发都不会出问题。</p>
     *
     * @param root                     当前会话的工作目录
     * @param previousInjectionContent 当前上下文里仍可见的上一份注入内容；没有或已被压缩覆盖时传 {@code null}
     * @return 要注入的全文；与上一份完全一致、项目里没有说明书、或开关关闭时返回 {@code null}
     */
    public String buildAgentsSectionForTurn(String root, String previousInjectionContent) {
        String section = buildAgentsSection(root);
        if (section == null || section.isBlank()) {
            return null;
        }
        if (previousInjectionContent != null && section.equals(previousInjectionContent)) {
            // 内容一字不差，且上一份仍在模型可见的上下文里 → 本轮不注入（也不会落库）
            return null;
        }
        return section;
    }

    // ==================== 任务台账 ====================

    /**
     * 构建本轮要注入的任务台账段。
     *
     * <p>只列<b>进行中</b>的任务域：已完成的域对「我接下来该干什么」毫无帮助，
     * 只会吃掉预算。没有任何进行中的任务时返回 {@code null}——不注入、不落库，
     * 于是简单对话的请求体与没有这个功能时逐字节一致。</p>
     *
     * @param root 当前会话的工作目录
     * @return 段落文本；开关关闭、没有进行中任务、或读取失败时返回 {@code null}
     */
    public String buildTaskLedgerSection(String root) {
        if (!config.isEnabled() || !config.isInjectTaskLedger()) {
            return null;
        }
        Path rootPath = taskLedgerService.rootOf(root);
        if (rootPath == null) {
            return null;
        }
        try {
            String snippet = taskLedgerService.buildSnippet(rootPath, config.getBudgetTaskLedger());
            if (snippet == null || snippet.isBlank()) {
                return null;
            }
            return "【任务台账】本工作目录进行中的任务（自动维护，供跨会话恢复）：\n"
                    + snippet
                    + FINGERPRINT_MARK + " -->";
        } catch (RuntimeException e) {
            log.debug("任务台账摘要构建失败（已跳过）: root={} - {}", root, e.getMessage());
            return null;
        }
    }
}
