package com.example.agentdeepseek.projectcontext;

import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardOpenOption;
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

    /** progress 保留条数：超出部分不删，只是不再注入（避免无限膨胀进上下文） */
    private static final int PROGRESS_INJECT_LINES = 1;

    /** 单条追加内容的长度上限，防止一次工具输出把文件写爆 */
    private static final int MAX_APPEND_LEN = 600;

    private static final DateTimeFormatter TIME_FMT = DateTimeFormatter.ofPattern("MM-dd HH:mm");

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
                    if (trimmed.equals(TODO_MARK + " " + text) || trimmed.equals(DONE_MARK + " " + text)) {
                        return;     // 已在清单里（未完成或已完成），不重复追加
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
                String item = DONE_MARK + " " + text.strip();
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
        appendTo(root, domain, PROGRESS_FILE, formatProgressLine(text));
    }

    /**
     * 追加一条发现（只追加，不重写）。
     */
    public void appendFinding(Path root, String domain, String text) {
        appendTo(root, domain, FINDINGS_FILE, "- " + clamp(text) + "\n");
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
                    if (!line.startsWith(TODO_MARK)) {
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

    private String formatProgressLine(String text) {
        return "\n### " + LocalDateTime.now().format(TIME_FMT) + "\n- " + clamp(text) + "\n";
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
     * 生成注入摘要（≤ budget 字符）。
     *
     * <p><b>只列有进行中任务的域</b>：已完成的不出现——它们对「我接下来该干什么」毫无帮助，
     * 只会占掉预算。</p>
     *
     * @return 摘要文本；没有任何进行中的域时返回 null（不注入）
     */
    public String buildSnippet(Path root, int budget) {
        // 顺手按保留期归档已完成的域：这里是每轮都会经过的稳定调用点
        maybeArchive(root);
        List<DomainInfo> domains = listDomains(root);
        List<DomainInfo> active = new ArrayList<>();
        for (DomainInfo d : domains) {
            PlanStats s = d.stats();
            if (s.total() > 0 && !s.allDone()) {
                active.add(d);
            }
        }
        if (active.isEmpty()) {
            return null;
        }

        StringBuilder sb = new StringBuilder();
        sb.append("进行中 ").append(active.size()).append(" 个任务域\n");
        int shown = 0;
        for (DomainInfo d : active) {
            StringBuilder line = new StringBuilder();
            PlanStats s = d.stats();
            line.append("- ").append(d.domain())
                    .append("（").append(s.done()).append("/").append(s.total()).append("）");
            if (s.nextTodo() != null) {
                line.append("：下一步「").append(clamp(s.nextTodo(), 30)).append("」");
            }
            line.append('\n');
            if (d.lastProgress() != null) {
                line.append("  最近：").append(clamp(d.lastProgress(), 60)).append('\n');
            }
            // 预留收尾提示的空间，超预算就说明还有几个没列
            if (sb.length() + line.length() > budget - 60) {
                sb.append("- …还有 ").append(active.size() - shown).append(" 个任务域\n");
                break;
            }
            sb.append(line);
            shown++;
        }
        sb.append("\n查看详情：task_manager action=ledger domain=<域名>；"
                + "补充发现：task_manager action=note domain=<域名> text=\"...\"\n");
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
                if (trimmed.startsWith(TODO_MARK)) {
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
     * <p>由 {@link #buildSnippet} 触发——它每轮对话都会跑，是最稳定的调用点。
     * 必须节流：不节流的话每轮都要扫一遍 {@code tasks/} 下所有域判断是否过期。</p>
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
