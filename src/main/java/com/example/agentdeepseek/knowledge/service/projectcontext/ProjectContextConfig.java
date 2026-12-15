package com.example.agentdeepseek.knowledge.service.projectcontext;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.context.annotation.Configuration;

import java.util.List;

/**
 * 项目上下文注入配置（{@code codecraft.project-context.*}）。
 *
 * <h3>v4 变更：任务台账取代代码地图</h3>
 * <p>原先这里配置的是「目录知识库」（按目录索引符号的代码地图）。实测下来它的收益
 * 无法覆盖成本：33 个模块的索引每轮注入约 1100 token，而模型用 {@code tree} 自己看
 * 一次只需约 800 token、且不会过期。更要紧的是——<b>代码地图能提供的信息，模型自己查得到</b>。</p>
 *
 * <p>现在注入的是<b>任务台账</b>：记录「这件事做到哪一步了」。这类信息模型查不到，只能靠文件承载，
 * 因此每轮注入是有回报的。详见 {@link TaskLedgerService}。</p>
 *
 * <h3>两个注入源</h3>
 * <ol>
 *   <li><b>项目说明书</b>（{@code AGENTS.md} / {@code CLAUDE.md}）：人写的通用约定；</li>
 *   <li><b>任务台账</b>（{@code .codecraft/tasks/}）：进行中任务的状态与最近进展。</li>
 * </ol>
 */
@Data
@Configuration
@ConfigurationProperties(prefix = "codecraft.project-context")
public class ProjectContextConfig {

    /** 总开关：false 时不做任何注入（请求体与未启用前逐字节一致） */
    private boolean enabled = true;

    // ==================== 项目说明书 ====================

    /**
     * 是否读取并注入「项目说明书」（{@code AGENTS.md} / {@code CLAUDE.md}）。
     *
     * <p>这是行业标准格式：AGENTS.md 由 Linux 基金会 AAIF 托管，Cursor / Codex / Copilot /
     * Gemini CLI / Claude Code 均已支持。读进来后，用户不必每次开新会话都重复交代
     * 「用 pnpm 不用 npm」「改完跑哪个测试」「别碰 migrations 目录」。</p>
     */
    private boolean injectAgentsDoc = true;

    /**
     * 项目说明书文件名清单，<b>按优先级排列，靠前的优先</b>。
     *
     * <p>默认 {@code AGENTS.md} 优先于 {@code CLAUDE.md}：前者是跨工具行业标准（6 万+ 仓库采用），
     * 后者是单一厂商格式；两个文件同时存在的用户通常正处在迁移中，跟着标准走。</p>
     */
    private List<String> agentsDocFiles = List.of("AGENTS.md", "CLAUDE.md");

    /**
     * 项目说明书<b>全文</b>注入上限（字符数，约 1300 token）。
     *
     * <p>超过此长度时不直接截断（截断会切在半句话上，规则读一半比不读更危险），
     * 而是降级为「章节标题清单」——模型先知道有哪些章节，需要细节再自己读文件。</p>
     */
    private int budgetAgentsDoc = 4000;

    /**
     * 超过 {@link #budgetAgentsDoc} 时的处理方式。
     *
     * <p>{@code true}（默认）= 降级为章节标题清单；{@code false} = 整份跳过并说明原因。
     * 默认降级的理由：标题清单仍能让模型知道「这个项目有构建/测试/禁区这些约定」。</p>
     */
    private boolean agentsDocOutlineFallback = true;

    /**
     * 项目说明书单文件大小上限（字节）。
     *
     * <p>512KB 以上的「说明书」通常不是写得细，而是误放了别的文件（整个 README、
     * 一份长文档重命名过来等）。读进来只会把预算撑爆，不如直接跳过并在提示里说明。</p>
     */
    private long maxFileSize = 512L * 1024;

    // ==================== 任务台账 ====================

    /**
     * 是否把任务台账摘要注入到每轮请求里。
     *
     * <p>与代码地图不同，这个开关默认开是有依据的：摘要只列<b>进行中</b>的任务域
     * （通常 1~3 个），预算 500 字符——远小于原先 1100 的模块表，
     * 而且给的是「模型查不到」的信息。</p>
     */
    private boolean injectTaskLedger = true;

    /**
     * 模块记录索引预算（字符数）。
     *
     * <p>v4.3 起索引是两层：全部模块名（每个 5~8 字）+ 每模块一句最新决策（约 60~90 字）。
     * 1200 大致覆盖 12~15 个模块；再多只会收口摘要，模块名列表与磁盘数据一条不删。
     * 详情永远按需读取，这个预算只影响「每轮自动塞进上下文的部分」。</p>
     */
    private int budgetTaskLedger = 1200;

    /**
     * 已完成任务域的保留天数；超过后整目录移到 {@code tasks/_archive/}。
     *
     * <p>30 天是「还能想起来回看」的窗口；再久的任务记录留着也没人会翻，
     * 反而让 {@code tasks/} 目录越来越长。</p>
     */
    private int taskArchiveDays = 30;
}
