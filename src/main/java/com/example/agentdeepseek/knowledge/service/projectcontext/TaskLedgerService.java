package com.example.agentdeepseek.knowledge.service.projectcontext;

import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardOpenOption;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.Stream;

/**
 * 任务台账：把「这件事做到哪了」落成磁盘文件，供长任务跨会话恢复。
 *
 * <h3>为什么是这个东西</h3>
 * <p>它替代了原先的「代码地图」（按目录索引符号）。两者的根本区别：</p>
 * <ul>
 *   <li><b>代码地图</b>记录「有哪些文件」——模型用 {@code glob}/{@code grep}/{@code tree} 自己能查到，
 *       每轮注入 1100 token 属于净亏损；</li>
 *   <li><b>任务台账</b>记录「这件事做到哪一步了」——<b>模型查不到</b>，只能靠文件承载。</li>
 * </ul>
 *
 * <h3>三个文件的分工</h3>
 * <table>
 *   <tr><th>文件</th><th>写什么</th><th>更新方式</th></tr>
 *   <tr><td>{@code task_plan.md}</td><td>阶段清单 + 关键决策</td><td>改写（勾选、追加阶段）</td></tr>
 *   <tr><td>{@code progress.md}</td><td>每轮做了什么、改了什么</td><td><b>只追加</b></td></tr>
 *   <tr><td>{@code findings.md}</td><td>查到的结论、踩的错</td><td><b>只追加</b></td></tr>
 * </table>
 *
 * <p>progress / findings 坚持「只追加不重写」：重写必然丢信息（模型总结时总会漏），
 * 而追加是幂等安全的——多写一条的代价远小于写丢一条。</p>
 *
 * <h3>域（domain）是什么</h3>
 * <p>一个「抽屉」，装围绕同一件事的所有工作。因为「所有任务挤一份文件」正是原技能
 * （planning-with-files）膨胀的根因，所以这里按域拆目录：</p>
 * <pre>
 * .codecraft/tasks/&lt;domain&gt;/{task_plan,progress,findings}.md
 * </pre>
 *
 * <p>域的来源是<b>混合</b>的：调用方显式指定优先；没指定时用会话 ID 派生
 * （{@code conv-1234}），保证不碎片化——让模型每次自拟域名，最后必然出现
 * 「写导入」「技能导入」「import-export」三个描述同一件事的目录。</p>
 *
 * <h3>容错原则</h3>
 * <p><b>所有写操作失败只记日志，绝不抛异常</b>：任务台账是「记忆增强」，
 * 不是关键路径。它写失败了，对话仍要正常进行——这和原先「地图写不出来就报错」的定位完全不同。</p>
 */
@Slf4j
@Service
public class TaskLedgerService {

    /** 工作目录下的根目录名（沿用既有命名，避免用户多记一个概念） */
    public static final String DIR_NAME = ".codecraft";

    /** 任务台账子目录 */
    public static final String TASKS_DIR = "tasks";

    public static final String PLAN_FILE = "task_plan.md";
    public static final String PROGRESS_FILE = "progress.md";
    public static final String FINDINGS_FILE = "findings.md";

    /** 归档子目录：已完成的域移到这里，不再参与注入 */
    public static final String ARCHIVE_DIR = "_archive";

    /**
     * 域目录里的会话标记文件名（内容就是 conversationId）。
     *
     * <p>作用：{@code create} 时传了自定义 domain、后续 {@code complete} 没再传时，
     * 靠这个标记把两次操作对到同一个域。用文件而不是内存映射，是因为
     * 「关掉应用、第二天打开同一会话」是真实场景，内存早就没了。</p>
     */
    private static final String SESSION_MARKER = ".session";

    /** 阶段清单里未完成项的标记 */
    private static final String TODO_MARK = "- [ ]";
    /** 阶段清单里已完成项的标记 */
    private static final String DONE_MARK = "- [x]";
    /**
     * 阶段清单里「进行中」的标记（搭车式更新引入的三态）。
     *
     * <p>长度与 {@link #TODO_MARK} 完全相同（6 字符），因此凡是按前缀长度截取的逻辑
     * 对两者都成立——这也是选这个标记的原因。</p>
     */
    public static final String IN_PROGRESS_MARK = "- [-]";

    /** progress 保留条数：超出部分不删，只是不再注入（避免无限膨胀进上下文） */
    private static final int PROGRESS_INJECT_LINES = 1;

    /** 单条追加内容的长度上限，防止一次工具输出把文件写爆 */
    private static final int MAX_APPEND_LEN = 600;

    private static final DateTimeFormatter TIME_FMT = DateTimeFormatter.ofPattern("MM-dd HH:mm");

    /** 决策条目的日期：只精确到天——同一天多次决策不必区分到分钟，注入时也更省字 */
    private static final DateTimeFormatter DATE_FMT = DateTimeFormatter.ofPattern("yyyy-MM-dd");

    /** 决策区标题：plan 骨架里预留的段落（见 {@code buildPlanSkeleton}），决策条目统一写在这一段末尾 */
    public static final String DECISION_SECTION = "## 决策";

    /** 决策条目前缀：{@code - [decision]} / {@code - [constraint]}，与待办 {@code - [ ]} 不冲突 */
    private static final String DECISION_PREFIX = "- [";

    /** 决策区为空时的占位行，首次写入决策时移除 */
    private static final String DECISION_PLACEHOLDER = "（暂无）";

    /** 归档检查的最小间隔：注入摘要每轮都会构建，不能每次都扫一遍目录 */
    private static final long ARCHIVE_CHECK_INTERVAL_MS = 10 * 60 * 1000L;

    /** 上次归档检查时间（节流用） */
    private final java.util.concurrent.atomic.AtomicLong lastArchiveCheck =
            new java.util.concurrent.atomic.AtomicLong(0L);

    private final ProjectContextConfig config;

    /**
     * 无参构造：<b>仅供单元测试</b>。
     *
     * <p>此时 {@code config} 为 null，归档功能自动关闭（{@link #maybeArchive} 首行即判空），
     * 其余读写行为不受影响。生产环境恒走下面的有参构造。</p>
     */
    public TaskLedgerService() {
        this.config = null;
    }

    @org.springframework.beans.factory.annotation.Autowired
    public TaskLedgerService(ProjectContextConfig config) {
        this.config = config;
    }

    /**
     * 每个任务域一把锁。
     *
     * <p><b>为什么必须有</b>：子 Agent 在 {@code AgentForkManager} 里被设成<b>父会话 ID</b>
     * （{@code ToolContext.set(mode, parentConversationId, ...)}），于是主 Agent 与最多 20 个子 Agent
     * 会落到同一个 {@code conv-<id>} 域上：</p>
     * <ul>
     *   <li>追加型写入（progress / findings）并发时，Windows 上会抛
     *       {@code IOException: 另一个程序正在使用此文件}，被 catch 吞掉 → <b>静默丢记录</b>；</li>
     *   <li>读改写型写入（勾选阶段、追加待办）并发时会互相覆盖 → <b>丢更新</b>
     *       （两个 Agent 同时读到旧内容，后写的把先写的冲掉）。</li>
     * </ul>
     *
     * <p>锁按「域目录绝对路径」分片，同 JVM 内有效——本项目就是单 JVM，不需要跨进程文件锁。</p>
     */
    private final ConcurrentHashMap<String, Object> domainLocks = new ConcurrentHashMap<>();

    /** 取某个域目录对应的锁对象（同一目录恒返回同一个实例） */
    private Object lockFor(Path dir) {
        return domainLocks.computeIfAbsent(dir.toAbsolutePath().normalize().toString(), k -> new Object());
    }

    /** 域内的任务统计 */
    public record PlanStats(int total, int done, String nextTodo) {
        public boolean allDone() {
            return total > 0 && done >= total;
        }
    }

    /** 域摘要（供注入与列表使用） */
    public record DomainInfo(String domain, PlanStats stats, String lastProgress, long lastModified) {
    }

    // ==================== 域解析 ====================

    /**
     * 解析域标识：显式指定优先，否则用会话 ID 派生。
     *
     * <p>这两种来源覆盖了两种真实用法：</p>
     * <ul>
     *   <li>用户开一个新会话做一件事 → 默认按会话分域，零负担；</li>
     *   <li>一个会话里做两件不相关的事 → 模型显式传 domain 分开。</li>
     * </ul>
     */
    /**
     * 解析域标识：显式指定 &gt; 该会话已建过的域 &gt; 按会话派生。
     *
     * <p>中间那条「已建过的域」是必须的：模型很可能在 {@code create} 时传了
     * {@code domain: skill-io}，后续 {@code complete} 却没再传——此时若直接退回
     * {@code conv-123}，进度就会写进另一个目录，用户看到的是「分成了两半的任务记录」。</p>
     */
    public String resolveDomain(Path root, String explicit, Long conversationId) {
        String normalized = normalizeDomainName(explicit);
        if (normalized != null) {
            return normalized;
        }
        if (conversationId == null) {
            return "default";
        }
        String existing = findDomainBySession(root, conversationId);
        return existing != null ? existing : ("conv-" + conversationId);
    }

    /**
     * 找出这个会话此前建过的域（靠域目录里的 {@code .session} 标记）。
     *
     * <p>用文件而不是内存映射：用户关掉应用、第二天打开同一会话时，
     * 内存映射早就没了，而文件还在。</p>
     */
    public String findDomainBySession(Path root, Long conversationId) {
        Path tasksRoot = tasksRoot(root);
        if (tasksRoot == null || conversationId == null || !Files.isDirectory(tasksRoot)) {
            return null;
        }
        try (Stream<Path> dirs = Files.list(tasksRoot)) {
            for (Path dir : dirs.filter(Files::isDirectory).toList()) {
                String name = dir.getFileName().toString();
                if (ARCHIVE_DIR.equals(name) || name.startsWith(".")) {
                    continue;
                }
                Path marker = dir.resolve(SESSION_MARKER);
                if (Files.isRegularFile(marker)) {
                    String content = Files.readString(marker, StandardCharsets.UTF_8).strip();
                    if (String.valueOf(conversationId).equals(content)) {
                        return name;
                    }
                }
            }
        } catch (IOException | RuntimeException e) {
            log.debug("按会话查找任务域失败: {}", e.getMessage());
        }
        return null;
    }

    /**
     * 规范化域名：拒绝路径穿越，限制长度。
     *
     * <p>域名会直接变成目录名，所以 {@code ..}、斜杠必须挡掉——
     * 一个 {@code ../../etc} 就能把文件写到工作目录之外。</p>
     */
    private String normalizeDomainName(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        String name = raw.trim();
        if (name.contains("..") || name.contains("/") || name.contains("\\")) {
            log.warn("任务域名不合法（不允许包含路径），已忽略: {}", raw);
            return null;
        }
        if (name.startsWith(".")) {
            return null;
        }
        if (name.length() > 64) {
            name = name.substring(0, 64);
        }
        return name;
    }

    // ==================== 创建 ====================

    /**
     * 确保域存在：建目录 + 三个文件骨架（已存在则不动）。
     *
     * <p>骨架是有内容的（不是空文件）：空文件会让模型不知道该怎么写，
     * 而一个带标题和示例结构的骨架本身就是「格式说明书」。</p>
     *
     * @param root      工作目录
     * @param domain    已解析的域名
     * @param taskTitle 首个任务名（写入 task_plan 的待办清单）
     * @param conversationId 归属会话（写进 {@code .session} 标记，供后续操作找回同一个域）
     * @return 域目录；创建失败返回 null（不抛异常）
     */
    public Path ensureDomain(Path root, String domain, String taskTitle, Long conversationId) {
        if (root == null || domain == null || domain.isBlank()) {
            return null;
        }
        try {
            Path dir = domainDir(root, domain);
            // 「检查-创建」是复合操作：两个 Agent 同时进入会各写一份骨架，
            // 或出现「A 判空 -> B 建好 -> A 覆盖」的错乱。整段加锁。
            synchronized (lockFor(dir)) {
                Files.createDirectories(dir);

                // 记下归属会话：后续 complete / ledger 没传 domain 时靠它找回同一个域
                if (conversationId != null) {
                    Path marker = dir.resolve(SESSION_MARKER);
                    if (!Files.isRegularFile(marker)) {
                        Files.writeString(marker, String.valueOf(conversationId), StandardCharsets.UTF_8);
                    }
                }

                Path plan = dir.resolve(PLAN_FILE);
                if (!Files.isRegularFile(plan)) {
                    // 只建骨架，待办由调用方逐条 addPlanItem 写入——
                    // 一个任务清单通常有 4~8 项，若在这里只写第一项，后面的勾选全会失败
                    writeText(plan, buildPlanSkeleton(domain, taskTitle));
                } else if (taskTitle != null && !taskTitle.isBlank()) {
                    // 域已存在：把新任务追加到阶段清单，不覆盖既有进度
                    appendTodo(plan, taskTitle);
                }

                Path progress = dir.resolve(PROGRESS_FILE);
                if (!Files.isRegularFile(progress)) {
                    writeText(progress, "# 进度日志\n\n> 只追加，不重写。\n\n");
                }

                Path findings = dir.resolve(FINDINGS_FILE);
                if (!Files.isRegularFile(findings)) {
                    writeText(findings, "# 发现与错误\n\n## 发现\n\n## 错误\n\n| 错误 | 尝试 | 解决 |\n|---|---|---|\n");
                }
                return dir;
            }
        } catch (IOException | RuntimeException e) {
            log.warn("创建任务域失败（不影响主流程）: root={}, domain={} - {}", root, domain, e.getMessage());
            return null;
        }
    }

    private String buildPlanSkeleton(String domain, String firstTask) {
        StringBuilder sb = new StringBuilder();
        sb.append("# ").append(domain).append("\n\n");
        sb.append("> 由 CodeCraft 维护：任务状态变化时自动更新，会话恢复时读取。\n\n");
        sb.append("## 阶段\n\n");
        if (firstTask == null || firstTask.isBlank()) {
            // 没有待办时不要编一条出来：note 建域只是想要个放发现的地方，
            // 凭空写 `- [ ] conv-123` 会让该域永远「进行中」，每轮白占预算
            sb.append("（暂无待办）\n");
        } else {
            sb.append(TODO_MARK).append(' ').append(firstTask.strip()).append('\n');
        }
        sb.append("\n## 决策\n\n（暂无）\n");
        return sb.toString();
    }

    private void appendTodo(Path plan, String taskTitle) {
        try {
            // 读改写临界区：两个 Agent 同时追加，后写的会把先写的那条冲掉
            synchronized (lockFor(plan.getParent())) {
                String content = Files.readString(plan, StandardCharsets.UTF_8);
                String text = taskTitle.strip();
                // 按整行精确比较，不能用 contains：
                // contains("- [ ] 写 Service") 会把「- [ ] 写 Service 测试」判成已存在，
                // 于是真任务不落盘、后续勾选全部落空。
                for (String line : content.split("\n")) {
                    String trimmed = line.strip();
                    // 三态都要认：漏掉「进行中」会把同一任务追加成两行，
                    // 而 readPlanStats 是按行数算总数的——进度会从此失真（1/2 而不是 1/1）
                    if (trimmed.equals(TODO_MARK + " " + text)
                            || trimmed.equals(IN_PROGRESS_MARK + " " + text)
                            || trimmed.equals(DONE_MARK + " " + text)) {
                        return;     // 已在清单里（未完成 / 进行中 / 已完成），不重复追加
                    }
                }
                int idx = content.indexOf("## 决策");
                String addition = TODO_MARK + " " + text + "\n";
                String updated = (idx >= 0)
                        ? content.substring(0, idx) + addition + "\n" + content.substring(idx)
                        : content + "\n" + addition;
                writeText(plan, updated);
            }
        } catch (IOException e) {
            log.debug("追加任务待办失败: {}", e.getMessage());
        }
    }

    /**
     * 往阶段清单追加一条待办（公开入口，供创建任务清单时逐条写入）。
     *
     * @return 是否写入（域不存在或 IO 失败时返回 false，不抛异常）
     */
    public boolean addPlanItem(Path root, String domain, String text) {
        if (root == null || domain == null || text == null || text.isBlank()) {
            return false;
        }
        try {
            Path plan = domainDir(root, domain).resolve(PLAN_FILE);
            if (!Files.isRegularFile(plan)) {
                return false;
            }
            appendTodo(plan, text);
            return true;
        } catch (RuntimeException e) {
            log.debug("追加任务阶段失败: {}", e.getMessage());
            return false;
        }
    }

    /**
     * 直接追加一条「已完成」项（勾选失败时的兜底）。
     *
     * <p>场景：清单里的描述被改过、或台账建得比清单晚，导致 {@link #completePlanItem}
     * 找不到目标行。此时不能就这么算了——否则该任务永远挂在未完成，
     * 整个域永远「进行中」，既不会归档，又会一直占每轮的注入预算。</p>
     */
    public boolean addCompletedItem(Path root, String domain, String text) {
        if (root == null || domain == null || text == null || text.isBlank()) {
            return false;
        }
        try {
            Path dir = domainDir(root, domain);
            Path plan = dir.resolve(PLAN_FILE);
            if (!Files.isRegularFile(plan)) {
                return false;
            }
            synchronized (lockFor(dir)) {
                String content = Files.readString(plan, StandardCharsets.UTF_8);
                String needle = text.strip();
                String item = DONE_MARK + " " + needle;
                String[] lines = content.split("\n", -1);
                // 已有同名「待办 / 进行中」行 → 原地改成已完成。
                // 直接追加会让同一任务出现两行（一行进行中 + 一行完成），
                // readPlanStats 会把总数算成 2、完成算成 1，进度从此失真。
                for (int i = 0; i < lines.length; i++) {
                    String trimmed = lines[i].strip();
                    if (trimmed.equals(TODO_MARK + " " + needle)
                            || trimmed.equals(IN_PROGRESS_MARK + " " + needle)) {
                        lines[i] = item;
                        writeText(plan, String.join("\n", lines));
                        return true;
                    }
                }
                if (content.contains(item)) {
                    return true;
                }
                int idx = content.indexOf("## 决策");
                String addition = item + "\n";
                String updated = (idx >= 0)
                        ? content.substring(0, idx) + addition + "\n" + content.substring(idx)
                        : content + "\n" + addition;
                writeText(plan, updated);
                return true;
            }
        } catch (IOException | RuntimeException e) {
            log.debug("追加已完成项失败: {}", e.getMessage());
            return false;
        }
    }

    /**
     * 建新清单前归档旧清单（只保留最近一份，文件名 {@code task_plan.prev.md}）。
     *
     * <p><b>为什么需要</b>：内存里的任务清单只活在本会话。用户关掉应用、第二天开同一会话时，
     * 内存是空的，而磁盘上还压着上次没做完的清单。此时模型调 {@code create} 会走
     * 「域已存在 → 追加」分支，于是 <b>昨天的 5 项 + 今天的 8 项混进同一份 plan</b>，
     * 摘要里的进度从此彻底失真。</p>
     *
     * <p>已经全部完成的清单不归档——它不影响进度统计，留着还能回看。</p>
     *
     * @return 是否真的归档了
     */
    public boolean archiveExistingPlan(Path root, String domain) {
        if (root == null || domain == null) {
            return false;
        }
        try {
            Path dir = domainDir(root, domain);
            Path plan = dir.resolve(PLAN_FILE);
            if (!Files.isRegularFile(plan)) {
                return false;
            }
            PlanStats stats = readPlanStats(plan);
            if (stats.total() == 0 || stats.allDone()) {
                return false;
            }
            synchronized (lockFor(dir)) {
                Files.move(plan, dir.resolve("task_plan.prev.md"),
                        java.nio.file.StandardCopyOption.REPLACE_EXISTING);
            }
            log.info("任务台账：旧清单尚有未完成项，已归档为 task_plan.prev.md（域={}）", domain);
            return true;
        } catch (IOException | RuntimeException e) {
            log.debug("归档旧任务清单失败: {}", e.getMessage());
            return false;
        }
    }

    // ==================== 写入 ====================

    /**
     * 追加一条进度（只追加，不重写）。
     *
     * @param text 这一轮做了什么（调用方负责组织成一句人话）
     */
    public void appendProgress(Path root, String domain, String text) {
        appendProgress(root, domain, text, null);
    }

    /**
     * 追加一条进度（可带原因）。
     *
     * <p><b>为什么必须支持 why</b>：只写「完成：改了注入逻辑」等于没写——下次会话只看到一句流水账，
     * 不知道当时为什么这么改。涉及核心逻辑的步骤，调用方（工具层）应把原因一并传进来。</p>
     */
    public void appendProgress(Path root, String domain, String text, String why) {
        appendTo(root, domain, PROGRESS_FILE, formatProgressLine(text, why));
    }

    /**
     * 追加一条发现（只追加，不重写）。
     */
    public void appendFinding(Path root, String domain, String text) {
        appendTo(root, domain, FINDINGS_FILE, "- " + clamp(text) + "\n");
    }

    /**
     * 追加一条决策 / 约束（写入 {@code task_plan.md} 的「## 决策」段）。
     *
     * <p><b>两条硬约束（对应产品原则"自动记录必须完整"）</b>：</p>
     * <ol>
     *   <li>{@code text} 必须是<b>结论</b>而不是动作——「注入内容必须与落库一致」而不是「改了注入」；</li>
     *   <li>{@code reason} <b>必填</b>——没有原因的决策等于流水账，宁可写不进去，
     *       也不落一条半截记录（否则下次会话看到它，仍然不知道为什么）。</li>
     * </ol>
     *
     * <p>不满足时返回 {@code false}，由调用方（工具层）把缺失项明确回给模型，让它补全后重试。</p>
     *
     * @param kind   {@code decision}（选型/改法）或 {@code constraint}（以后不能破坏什么）
     * @param text   结论（一句话）
     * @param reason 为什么（渲染成 {@code ← 因为 ...}）
     * @param files  涉及文件（可选，写在第二行，便于事后核对证据）
     * @return 是否写入（参数不完整、目录不存在或 IO 失败时返回 false）
     */
    public boolean appendDecision(Path root, String domain, String kind, String text, String reason, String files) {
        if (root == null || domain == null
                || text == null || text.isBlank()
                || reason == null || reason.isBlank()) {
            return false;
        }
        try {
            Path dir = domainDir(root, domain);
            if (dir == null || !Files.isDirectory(dir)) {
                return false;
            }
            String normalizedKind = "constraint".equalsIgnoreCase(kind) ? "constraint" : "decision";
            StringBuilder line = new StringBuilder();
            line.append(DECISION_PREFIX).append(normalizedKind).append("] ")
                    .append(LocalDate.now().format(DATE_FMT)).append(' ')
                    .append(clamp(text, 300));
            line.append(" ← 因为 ").append(clamp(reason, 300)).append('\n');
            if (files != null && !files.isBlank()) {
                line.append("  文件：").append(clamp(files, 200)).append('\n');
            }
            Path plan = dir.resolve(PLAN_FILE);
            synchronized (lockFor(dir)) {
                String content = Files.isRegularFile(plan)
                        ? Files.readString(plan, StandardCharsets.UTF_8)
                        : buildPlanSkeleton(domain, null);
                if (!content.contains(DECISION_SECTION)) {
                    // 旧文件没有决策区：补一段，保持与新骨架一致
                    content = content.stripTrailing() + "\n\n" + DECISION_SECTION + "\n\n" + DECISION_PLACEHOLDER + "\n";
                }
                // 首次写入时移除空占位，避免「（暂无）」永久挂在决策区第一行。
                // 同时兼容 CRLF 与 LF：Windows 下手改过的文件是 CRLF，只匹配 LF 会让占位永久残留。
                content = content.replace(DECISION_SECTION + "\r\n\r\n" + DECISION_PLACEHOLDER + "\r\n",
                        DECISION_SECTION + "\r\n\r\n");
                content = content.replace(DECISION_SECTION + "\n\n" + DECISION_PLACEHOLDER + "\n",
                        DECISION_SECTION + "\n\n");
                // 决策区恒在文件末尾（appendTodo 会把新待办插到它前面），追加到文件尾即落在决策区
                writeText(plan, content.stripTrailing() + "\n" + line);
            }
            return true;
        } catch (IOException | RuntimeException e) {
            log.debug("写入决策失败（不影响主流程）: {} - {}", domain, e.getMessage());
            return false;
        }
    }

    /**
     * 读某个模块的决策条目（plan 的「## 决策」段，按写入顺序）。
     *
     * <p>旧文件没有该段、或只有「（暂无）」占位时返回空列表——调用方按「没有决策」处理即可，
     * 不需要区分"没写过"和"写得早"。</p>
     */
    public List<String> readDecisionLines(Path root, String domain) {
        Path dir = domainDir(root, domain);
        Path plan = dir == null ? null : dir.resolve(PLAN_FILE);
        if (plan == null || !Files.isRegularFile(plan)) {
            return List.of();
        }
        try {
            String content = Files.readString(plan, StandardCharsets.UTF_8);
            int idx = content.indexOf(DECISION_SECTION);
            if (idx < 0) {
                return List.of();
            }
            List<String> result = new ArrayList<>();
            for (String line : content.substring(idx + DECISION_SECTION.length()).split("\n")) {
                String trimmed = line.strip();
                // 只收决策段内的条目：遇到下一个二级标题就停，
                // 防止将来在 plan 末尾追加别的段落时，那里的列表被误读成决策
                if (trimmed.startsWith("## ")) {
                    break;
                }
                if (trimmed.startsWith(DECISION_PREFIX) && trimmed.contains("]")) {
                    result.add(trimmed);
                }
            }
            return result;
        } catch (IOException e) {
            return List.of();
        }
    }

    /** 把一条决策压成注入用的一行：去掉 {@code - [kind] 日期 } 前缀，截断到 max 字符 */
    private String compactDecision(String line, int max) {
        String s = line == null ? "" : line.strip();
        if (s.startsWith(DECISION_PREFIX)) {
            int close = s.indexOf(']');
            if (close > 0) {
                s = s.substring(close + 1).strip();
            }
        }
        s = s.replaceAll("^\\d{4}-\\d{2}-\\d{2}\\s+", "");
        return clamp(s, max);
    }

    /**
     * 追加一条错误记录（错误 / 尝试 / 解决三列）。
     *
     * @param error    错误现象（截断后的报错摘要）
     * @param attempt  尝试过的解法
     * @param solved   是否已解决（true / false）
     */
    public void appendError(Path root, String domain, String error, String attempt, boolean solved) {
        String row = "| " + clamp(error) + " | " + clamp(attempt) + " | " + (solved ? "✅" : "进行中") + " |\n";
        appendTo(root, domain, FINDINGS_FILE, row);
    }

    /**
     * 把阶段清单里的某一项标记为完成。
     *
     * <p>匹配策略：只要清单行里包含 {@code taskText} 的子串就命中——
     * 模型传的文本与当初写入的可能有细微差异（多了引号、少了标点），
     * 精确匹配会大量漏改。</p>
     */
    public boolean completePlanItem(Path root, String domain, String taskText) {
        if (root == null || domain == null || taskText == null || taskText.isBlank()) {
            return false;
        }
        try {
            Path dir = domainDir(root, domain);
            Path plan = dir.resolve(PLAN_FILE);
            if (!Files.isRegularFile(plan)) {
                return false;
            }
            // 读改写临界区必须整体加锁：两个 Agent 同时读到旧内容 -> 各自写回 -> 后写的覆盖先写的
            synchronized (lockFor(dir)) {
                String content = Files.readString(plan, StandardCharsets.UTF_8);
                String needle = taskText.strip();
                String[] lines = content.split("\n", -1);

                // 两轮匹配：先找「一字不差」的，找不到才退回子串匹配。
                // 单轮子串会把「写 Service」误勾成「写 Service 测试」——前缀相同的任务名很常见。
                int exact = -1;
                int partial = -1;
                for (int i = 0; i < lines.length; i++) {
                    String line = lines[i];
                    // 「进行中」也视为可勾选：搭车更新会先把某项标为进行中，完成时仍走这个方法
                    if (!line.startsWith(TODO_MARK) && !line.startsWith(IN_PROGRESS_MARK)) {
                        continue;
                    }
                    String text = line.substring(TODO_MARK.length()).strip();
                    if (text.equals(needle)) {
                        exact = i;
                        break;
                    }
                    if (partial < 0 && text.contains(needle)) {
                        partial = i;
                    }
                }
                int target = exact >= 0 ? exact : partial;
                if (target < 0) {
                    return false;
                }
                lines[target] = DONE_MARK + lines[target].substring(TODO_MARK.length());
                writeText(plan, String.join("\n", lines));
                return true;
            }
        } catch (IOException e) {
            log.debug("勾选任务阶段失败: {}", e.getMessage());
            return false;
        }
    }

    /**
     * 把阶段清单里某一项改成指定状态（三态通用）。
     *
     * <p>用于「搭车式进度更新」：一次工具调用可能带来整张清单的状态变化，
     * 逐项调到本方法做「文本匹配 → 改前缀」。匹配策略与勾选完成一致：
     * 先一字不差，找不到再退回子串（模型重写清单时措辞常有细微差异）。</p>
     *
     * <p>不删除任何行——台账是历史资产，宁可多留。</p>
     *
     * @param taskText 任务描述
     * @param mark     目标标记：{@code "[ ]"} / {@code "[-]"} / {@code "[x]"}
     * @return 是否找到并改写；找不到返回 false（调用方可能追加新行）
     */
    public boolean updatePlanStatus(Path root, String domain, String taskText, String mark) {
        if (root == null || domain == null || taskText == null || taskText.isBlank() || mark == null) {
            return false;
        }
        String normalizedMark = switch (mark.strip()) {
            case "[ ]", "[]" -> "[ ]";
            case "[-]" -> "[-]";
            case "[x]", "[X]" -> "[x]";
            default -> null;
        };
        if (normalizedMark == null) {
            return false;
        }
        Path dir = domainDir(root, domain);
        Path plan = dir == null ? null : dir.resolve(PLAN_FILE);
        if (plan == null || !Files.isRegularFile(plan)) {
            return false;
        }
        try {
            synchronized (lockFor(dir)) {
                String content = Files.readString(plan, StandardCharsets.UTF_8);
                String needle = taskText.strip();
                String[] lines = content.split("\n", -1);
                int exact = -1;
                int partial = -1;
                for (int i = 0; i < lines.length; i++) {
                    String line = lines[i];
                    boolean isItem = line.startsWith(TODO_MARK)
                            || line.startsWith(IN_PROGRESS_MARK)
                            || line.startsWith(DONE_MARK);
                    if (!isItem) {
                        continue;
                    }
                    String text = line.substring(TODO_MARK.length()).strip();
                    if (text.equals(needle)) {
                        exact = i;
                        break;
                    }
                    if (partial < 0 && (text.contains(needle) || needle.contains(text))) {
                        partial = i;
                    }
                }
                int target = exact >= 0 ? exact : partial;
                if (target < 0) {
                    return false;
                }
                String text = lines[target].substring(TODO_MARK.length()).strip();
                lines[target] = "- " + normalizedMark + " " + text;
                writeText(plan, String.join("\n", lines));
                return true;
            }
        } catch (IOException e) {
            log.debug("更新任务状态失败: {}", e.getMessage());
            return false;
        }
    }

    private void appendTo(Path root, String domain, String fileName, String content) {
        if (root == null || domain == null || content == null || content.isBlank()) {
            return;
        }
        try {
            Path dir = domainDir(root, domain);
            if (!Files.isDirectory(dir)) {
                return;     // 域不存在就不写：绝不因为「顺手记录」而凭空建域
            }
            // 主 Agent 与子 Agent 共用父会话 ID，会并发写同一文件：
            // 单条追加本身是原子的，但 Windows 上并发写仍会抛 IOException 导致静默丢记录
            synchronized (lockFor(dir)) {
                Files.write(dir.resolve(fileName), content.getBytes(StandardCharsets.UTF_8),
                        StandardOpenOption.CREATE, StandardOpenOption.APPEND);
            }
        } catch (IOException | RuntimeException e) {
            log.debug("写入任务台账失败（不影响主流程）: {} - {}", fileName, e.getMessage());
        }
    }

    private String formatProgressLine(String text, String why) {
        StringBuilder sb = new StringBuilder();
        sb.append("\n### ").append(LocalDateTime.now().format(TIME_FMT)).append("\n- ").append(clamp(text));
        if (why != null && !why.isBlank()) {
            sb.append(" ← 因为 ").append(clamp(why, 200));
        }
        return sb.append('\n').toString();
    }

    // ==================== 读取 ====================

    /**
     * 列出所有任务域（不含归档）。
     *
     * <p>按最近修改时间倒序——正在进行的任务通常就是刚动过的那个。</p>
     */
    public List<DomainInfo> listDomains(Path root) {
        List<DomainInfo> result = new ArrayList<>();
        Path tasksRoot = tasksRoot(root);
        if (tasksRoot == null || !Files.isDirectory(tasksRoot)) {
            return result;
        }
        try (Stream<Path> dirs = Files.list(tasksRoot)) {
            for (Path dir : dirs.filter(Files::isDirectory).toList()) {
                String domain = dir.getFileName().toString();
                if (ARCHIVE_DIR.equals(domain) || domain.startsWith(".")) {
                    continue;
                }
                PlanStats stats = readPlanStats(dir.resolve(PLAN_FILE));
                String lastProgress = readLastProgress(dir.resolve(PROGRESS_FILE));
                long mtime = lastModified(dir);
                result.add(new DomainInfo(domain, stats, lastProgress, mtime));
            }
        } catch (IOException e) {
            log.debug("列出任务域失败: {}", e.getMessage());
        }
        result.sort(Comparator.comparingLong(DomainInfo::lastModified).reversed());
        return result;
    }

    /**
     * 生成注入摘要（≤ budget 字符）：<b>模块名全量 + 每个模块一句最新决策</b>。
     *
     * <p><b>为什么不再"只列进行中"</b>：项目记录都在当前工作目录里，本来就属于这个项目——
     * 一个模块上周做完、上个月做完，对「这次要改它」来说同样是前提条件。按时间淘汰，
     * 等于让模型反复重新推理已经定过的事；而这里淘汰的恰恰是最贵的那部分信息。</p>
     *
     * <p><b>成本怎么控制</b>：第一层只列模块名（每个 5~8 字），第二层每模块一行结论摘要，
     * 详情永远按需读取（{@code ledger}）。排序<b>按模块名字典序</b>，不按时间——
     * 时间排序会让名单每轮漂移，注入内容一变，前缀缓存从该点起全废。</p>
     *
     * <p><b>不再自动归档</b>：归档会把"已完成"的模块移出索引，与「全量保留」的产品决策冲突。
     * {@code maybeArchive} 与 {@code archiveCompleted} 保留但不再由本方法触发。</p>
     *
     * @return 摘要文本；目录下没有任何模块时返回 null（不注入）
     */
    public String buildSnippet(Path root, int budget) {
        List<DomainInfo> domains = listDomains(root);
        if (domains.isEmpty()) {
            return null;
        }
        List<DomainInfo> sorted = new ArrayList<>(domains);
        sorted.sort(Comparator.comparing(DomainInfo::domain, String.CASE_INSENSITIVE_ORDER));

        // 第一层：全部模块名。这里也必须按预算截断——每个名字虽短，但模块上百个时
        // 这一行本身就足以吃光预算（此前只有决策行做了预算保护，名单行没有，是个漏口子）
        StringBuilder names = new StringBuilder();
        int nameBudget = Math.max(80, budget / 2);
        boolean namesTruncated = false;
        for (DomainInfo d : sorted) {
            String name = d.domain();
            int extra = (names.length() > 0 ? 1 : 0) + name.length();
            if (names.length() + extra > nameBudget) {
                namesTruncated = true;
                break;
            }
            if (names.length() > 0) {
                names.append('、');
            }
            names.append(name);
        }

        // 第二层：每个有决策的模块给一句最新结论 + 记录条数；没有决策的模块只出现在名字列表里。
        // 带条数是刻意的：摘要只给 1 条，模型容易误以为「已经全部知道了」而不去翻完整记录。
        List<String> decisionLines = new ArrayList<>();
        for (DomainInfo d : sorted) {
            List<String> decisions = readDecisionLines(root, d.domain());
            if (decisions.isEmpty()) {
                continue;
            }
            String suffix = "";
            PlanStats s = d.stats();
            if (s.total() > 0 && !s.allDone()) {
                suffix = "（进行中 " + s.done() + "/" + s.total() + "）";
            }
            decisionLines.add("- " + d.domain() + "（共 " + decisions.size() + " 条）："
                    + compactDecision(decisions.get(decisions.size() - 1), 90) + suffix);
        }

        String nav = "\n⚠️ 改动上表任一模块前，必须先 task_manager action=ledger domain=<模块名> 读一遍："
                + "这里只给最新一条结论，完整记录里还有被否掉的方案与「不能破坏什么」的约束，"
                + "只凭摘要上手容易推翻以前的取舍。不传 domain 则返回模块总览。\n";
        // 按导航行的实际长度预留，而不是写死一个数字——否则导航行略长时会超预算几字
        int reserve = nav.length() + 20;

        StringBuilder sb = new StringBuilder();
        sb.append("【项目记录】本工作目录已沉淀 ").append(sorted.size()).append(" 个模块");
        if (namesTruncated) {
            // 名单被截断时明确说明，并给出去处——不能让模型以为模块就这几个
            sb.append("（名单较长，仅列前若干，完整清单用 ledger 查看）：").append(names).append("…\n");
        } else {
            sb.append("：").append(names).append('\n');
        }
        if (!decisionLines.isEmpty()) {
            sb.append("\n模块决策：\n");
            for (String line : decisionLines) {
                if (sb.length() + line.length() > budget - reserve) {
                    sb.append("- …（其余模块的决策见模块总览）\n");
                    break;
                }
                sb.append(line).append('\n');
            }
        }
        sb.append(nav);
        return sb.toString();
    }

    /** 读某个域的完整台账（三个文件拼一起），供工具按需查看 */
    public String readDomain(Path root, String domain) {
        Path dir = domainDir(root, domain);
        if (!Files.isDirectory(dir)) {
            return null;
        }
        StringBuilder sb = new StringBuilder();
        for (String file : List.of(PLAN_FILE, PROGRESS_FILE, FINDINGS_FILE)) {
            Path p = dir.resolve(file);
            if (!Files.isRegularFile(p)) {
                continue;
            }
            try {
                String content = Files.readString(p, StandardCharsets.UTF_8).strip();
                if (!content.isEmpty()) {
                    sb.append("\n## ").append(file).append("\n\n").append(content).append('\n');
                }
            } catch (IOException e) {
                log.debug("读取台账文件失败: {} - {}", file, e.getMessage());
            }
        }
        return sb.isEmpty() ? null : sb.toString();
    }

    /**
     * 模块总览：列出所有模块的状态、决策条数与最新决策，供 {@code ledger} 不带模块名时使用。
     *
     * <p><b>为什么必须有这一层</b>：索引里只有模块名和每模块一句结论，模型光知道「有 sandbox-delivery
     * 这个模块」还不够——它需要先看到"这个模块定过几件事、最新一件是什么"，再决定要不要读详情。
     * 没有总览，模型只能"已知模块名才能查"，等于没有入口，用户提一句"改下沙箱模块"它还是得靠猜。</p>
     *
     * <p>按最近修改时间倒序（最近动过的在前），与注入摘要的字典序不同——这里是给人和模型
     * "浏览"用的，一次调用即收敛，不必为缓存稳定性牺牲可读性。</p>
     *
     * @return 总览文本；没有任何模块时返回 null
     */
    public String buildDomainOverview(Path root) {
        List<DomainInfo> domains = listDomains(root);
        if (domains.isEmpty()) {
            return null;
        }
        StringBuilder sb = new StringBuilder();
        sb.append("📒 本工作目录共 ").append(domains.size()).append(" 个模块（.codecraft/tasks/）：\n");
        for (DomainInfo d : domains) {
            List<String> decisions = readDecisionLines(root, d.domain());
            sb.append("- ").append(d.domain());
            if (d.stats().total() > 0) {
                sb.append("｜阶段 ").append(d.stats().done()).append('/').append(d.stats().total())
                        .append(d.stats().allDone() ? "（已完成）" : "（进行中）");
            }
            sb.append("｜决策 ").append(decisions.size()).append(" 条\n");
            if (!decisions.isEmpty()) {
                sb.append("  最新：").append(compactDecision(decisions.get(decisions.size() - 1), 120)).append('\n');
            }
        }
        sb.append("\n用 domain=<模块名> 读完整台账（阶段 / 进度 / 发现）。\n");
        return sb.toString();
    }

    private PlanStats readPlanStats(Path plan) {
        if (!Files.isRegularFile(plan)) {
            return new PlanStats(0, 0, null);
        }
        try {
            String content = Files.readString(plan, StandardCharsets.UTF_8);
            int total = 0;
            int done = 0;
            String next = null;
            for (String line : content.split("\n")) {
                String trimmed = line.strip();
                boolean isTodo = trimmed.startsWith(TODO_MARK);
                // 「进行中」也算未完成：它同样占进度，且是最该出现在「下一步」里的那一项
                boolean isDoing = trimmed.startsWith(IN_PROGRESS_MARK);
                if (isTodo || isDoing) {
                    total++;
                    if (next == null) {
                        next = trimmed.substring(TODO_MARK.length()).strip();
                    }
                } else if (trimmed.startsWith(DONE_MARK)) {
                    total++;
                    done++;
                }
            }
            return new PlanStats(total, done, next);
        } catch (IOException e) {
            return new PlanStats(0, 0, null);
        }
    }

    private String readLastProgress(Path progress) {
        if (!Files.isRegularFile(progress)) {
            return null;
        }
        try {
            List<String> lines = Files.readAllLines(progress, StandardCharsets.UTF_8);
            // 从后往前找第一条 `- ` 开头的正文（跳过标题与时间戳行）
            int found = 0;
            for (int i = lines.size() - 1; i >= 0; i--) {
                String line = lines.get(i).strip();
                if (line.startsWith("- ")) {
                    found++;
                    if (found > PROGRESS_INJECT_LINES - 1) {
                        return line.substring(2).strip();
                    }
                }
            }
            return null;
        } catch (IOException e) {
            return null;
        }
    }

    /**
     * 按配置的保留天数归档已完成域（节流：10 分钟内最多检查一次）。
     *
     * <p><b>当前已停止自动触发</b>：产品决策是「模块记录全量保留」——归档会把已完成模块移出索引，
     * 与「几个月前的决策对今天的改动依然有效」直接冲突。方法保留，作为未来手动归档入口。</p>
     *
     * <p>若恢复自动调用，必须节流：不节流的话每轮都要扫一遍 {@code tasks/} 下所有域判断是否过期。</p>
     */
    private void maybeArchive(Path root) {
        if (config == null || config.getTaskArchiveDays() <= 0) {
            return;
        }
        long now = System.currentTimeMillis();
        long last = lastArchiveCheck.get();
        if (now - last < ARCHIVE_CHECK_INTERVAL_MS) {
            return;
        }
        // CAS 抢到的线程才真正执行，避免多会话并发时重复扫目录
        if (!lastArchiveCheck.compareAndSet(last, now)) {
            return;
        }
        try {
            int n = archiveCompleted(root, config.getTaskArchiveDays());
            if (n > 0) {
                log.info("任务台账归档 {} 个已完成域（保留 {} 天）", n, config.getTaskArchiveDays());
            }
        } catch (RuntimeException e) {
            log.debug("任务台账归档失败（已忽略）: {}", e.getMessage());
        }
    }

    /**
     * 归档已完成的域：整目录移到 {@code tasks/_archive/}，不再参与注入。
     *
     * @param keepDays 完成后超过多少天归档；&lt;=0 表示不按时间、只归档「全部阶段完成」的域
     * @return 归档的域数量
     */
    public int archiveCompleted(Path root, int keepDays) {
        Path tasksRoot = tasksRoot(root);
        if (tasksRoot == null || !Files.isDirectory(tasksRoot)) {
            return 0;
        }
        int archived = 0;
        long cutoff = keepDays > 0
                ? System.currentTimeMillis() - keepDays * 24L * 60 * 60 * 1000
                : Long.MAX_VALUE;
        try (Stream<Path> dirs = Files.list(tasksRoot)) {
            for (Path dir : dirs.filter(Files::isDirectory).toList()) {
                String domain = dir.getFileName().toString();
                if (ARCHIVE_DIR.equals(domain) || domain.startsWith(".")) {
                    continue;
                }
                PlanStats stats = readPlanStats(dir.resolve(PLAN_FILE));
                if (!stats.allDone()) {
                    continue;
                }
                if (lastModified(dir) > cutoff) {
                    continue;       // 刚完成，先留一段时间方便用户回看
                }
                Path target = tasksRoot.resolve(ARCHIVE_DIR).resolve(domain);
                Files.createDirectories(target.getParent());
                Files.move(dir, target);
                archived++;
            }
        } catch (IOException | RuntimeException e) {
            log.debug("归档任务域失败: {}", e.getMessage());
        }
        return archived;
    }

    // ==================== 路径与小工具 ====================

    /** 台账根目录（{@code <root>/.codecraft/tasks}） */
    public Path tasksRoot(Path root) {
        if (root == null) {
            return null;
        }
        return root.resolve(DIR_NAME).resolve(TASKS_DIR);
    }

    /** 某个域的目录 */
    public Path domainDir(Path root, String domain) {
        if (root == null || domain == null) {
            return null;
        }
        return tasksRoot(root).resolve(domain);
    }

    /** 从字符串路径解析根目录（工具侧拿到的是字符串） */
    public Path rootOf(String root) {
        if (root == null || root.isBlank()) {
            return null;
        }
        try {
            return Paths.get(root).toAbsolutePath().normalize();
        } catch (RuntimeException e) {
            return null;
        }
    }

    private long lastModified(Path dir) {
        long max = 0L;
        for (String file : List.of(PLAN_FILE, PROGRESS_FILE, FINDINGS_FILE)) {
            Path p = dir.resolve(file);
            try {
                if (Files.isRegularFile(p)) {
                    max = Math.max(max, Files.getLastModifiedTime(p).toMillis());
                }
            } catch (IOException ignore) {
                // 单个文件读不到不影响整体
            }
        }
        return max;
    }

    private void writeText(Path file, String content) throws IOException {
        Files.createDirectories(file.getParent());
        Files.write(file, content.getBytes(StandardCharsets.UTF_8));
    }

    private String clamp(String text) {
        return clamp(text, MAX_APPEND_LEN);
    }

    private String clamp(String text, int max) {
        if (text == null) {
            return "";
        }
        String oneLine = text.replaceAll("\\s*\\R\\s*", " ").strip();
        return oneLine.length() <= max ? oneLine : oneLine.substring(0, max) + "…";
    }
}
