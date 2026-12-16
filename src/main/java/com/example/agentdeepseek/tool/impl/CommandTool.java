package com.example.agentdeepseek.tool.impl;

import com.example.agentdeepseek.tool.Tool;
import com.example.agentdeepseek.tool.permission.OperationCategory;
import com.example.agentdeepseek.tool.permission.ToolPermission;
import com.example.agentdeepseek.tool.support.CommandEnvironmentService;
import com.example.agentdeepseek.util.CommandUtils;
import com.example.agentdeepseek.util.ProjectRootContext;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.io.*;
import java.net.HttpURLConnection;
import java.net.URI;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * 命令执行工具 — 合并 run_command / run_server / service_control
 * 通过 action 参数区分操作：
 *   exec  — 阻塞执行一次性命令，返回完整输出
 *   start — 后台启动持续运行的服务，返回服务ID
 *   list  — 列出所有后台服务
 *   logs  — 查看服务日志
 *   stop  — 停止服务
 */
@Slf4j
@Component
@ToolPermission(category = OperationCategory.EXECUTE, affectsData = true, isPathSensitive = true, highRisk = true,
        description = "命令执行与服务管理")
public class CommandTool implements Tool {

    // ============ exec 常量 ============
    /**
     * exec 输出的内存保护上限（字符）。
     *
     * <p>只是防 OOM 的最后一道闸门（读取满后继续读并丢弃，防止子进程写管道阻塞），
     * <b>不再作为给模型看的结果截断</b>：结果怎么裁统一由 ToolResultBudget 决定
     * （去尾保留头部 + 原文存档 + read_tool_result 分页）——这里原本的 1MB 截断已移除。</p>
     */
    private static final int MAX_OUTPUT_SIZE = 16 * 1024 * 1024;
    private static final int DEFAULT_TIMEOUT = 120;
    private static final int MAX_TIMEOUT = 600;
    private static final int ABSOLUTE_MAX_TIMEOUT = 900;

    // ============ start 常量 ============
    private static final int MAX_CONCURRENT = 5;
    private static final int MAX_OUTPUT_LINES = 10000;
    private static final int MAX_OUTPUT_BYTES = 5 * 1024 * 1024;
    private static final ConcurrentHashMap<Integer, ServiceInfo> SERVICES = new ConcurrentHashMap<>();
    private static final AtomicInteger SERVICE_ID_SEQ = new AtomicInteger(1);

    // ============ 长耗时命令后台化（exec 新执行模型） ============
    /**
     * 一次性长任务池上限（与服务池分开计数）。
     * <p>为什么要分开：一个 20 分钟的 mvn 不该占掉「长期服务」的槽位，
     * 否则用户想再起一个 npm run dev 会被拒。</p>
     */
    private static final int MAX_TASKS = 10;

    /** 已结束任务在池中的保留时长：结束后仍可用 logs/wait 回看结果，超时才真正移除 */
    private static final long TASK_RETAIN_MS = 30 * 60 * 1000L;

    /**
     * wait 的等待窗口（秒）：窗口到点时若任务仍在运行，会自动再延长一个窗口。
     *
     * <p>窗口从 120 提到 300：窗口太短的直接后果不是「更早发现问题」，而是模型被迫多次 wait
     * （每次返回都只是一句「还在跑」），轮次成本远高于多等两分钟。一次常规构建 / 装依赖
     * 通常落在 5 分钟内，300 秒能让绝大多数串行依赖场景一次等到位。</p>
     */
    private static final int DEFAULT_WAIT_SECONDS = 300;

    /** 模型通过 timeout 参数能要求的单次窗口上限 */
    private static final int MAX_WAIT_SECONDS = 600;

    /** 智能延长的绝对上限（秒）：输出持续增长时最多等这么久，防止无限挂起（30 分钟） */
    private static final int MAX_WAIT_ABSOLUTE_SECONDS = 1800;

    /**
     * 停滞判定阈值（秒）：超过这么久没有任何新输出，才判定「静默 / 可能卡住」并把控制权交还。
     *
     * <p><b>为什么一路从 45 提到 300</b>：实测一次 Maven 编译（441 个源文件）静默了 2 分 40 秒，
     * 45 秒和 120 秒都会把它误判成「卡住」。误判的代价不是「多等几十秒」，而是模型被迫反复
     * wait / logs、甚至用 sleep 命令去「推进时间」——一次编译验证因此烧掉十几次工具调用，
     * 比单纯多等两分钟昂贵得多。只有 5 分钟以上毫无动静才值得把控制权交还。</p>
     */
    private static final int STALL_THRESHOLD_SECONDS = 300;

    /**
     * 静默型命令（输出重定向 / 后台执行 / 远端执行）的停滞阈值。
     *
     * <p>{@code 0} = <b>不做停滞判定</b>：这类命令的本地 stdout 天然为空，
     * 用任何「静默多久算卡住」的阈值都只会误伤。它们只受等待窗口与绝对上限约束。</p>
     */
    private static final int STALL_THRESHOLD_SILENT_SECONDS = 0;

    /**
     * 转后台提示里展示的输出行数。
     *
     * <p>15 → 50：转后台的返回是模型判断「继续等还是先干别的」的唯一依据，只给 15 行常常不够
     * （编译错误摘要 + 上下文就超了），模型会立刻再 logs 一次——多一轮约 0.1 元，
     * 而多给 35 行不到 0.001 元。</p>
     */
    private static final int BACKGROUND_TAIL_LINES = 50;
    /**
     * logs 默认展示的尾部行数。
     *
     * <p>50 → 200：编译失败时的错误链（Caused by + 堆栈）经常超过 50 行，模型看不到关键行
     * 就只能反复 logs tail=N，而每次 logs 都是一整轮工具调用。</p>
     */
    private static final int LOGS_DEFAULT_TAIL = 200;

    /**
     * 编译 / 依赖下载 / 构建类命令识别。
     * <p>命中后前台等待窗口缩短（默认 10s）：这类命令本来就要几十秒到几分钟，
     * 没必要让用户干等满 20 秒才转后台。</p>
     */
    private static final Pattern SLOW_COMMAND_PATTERN = Pattern.compile(
            "^\\s*(mvn|mvnw|gradle|gradlew|npm|pnpm|yarn|pip|pip3|poetry|pipenv|cargo|go|dotnet|docker|"
                    + "make|cmake|msbuild|composer|bundle|nuget|vcpkg|conda|brew)\\b",
            Pattern.CASE_INSENSITIVE);

    /** 失败输出特征行（失败时优先回传这些行，而不是让模型在几万行里翻） */
    private static final Pattern ERROR_LINE_PATTERN = Pattern.compile(
            "(?i)(\\berror\\b|\\bfail(ed|ure)?\\b|\\bexception\\b|caused by|\\bcannot\\b|could not|"
                    + "not found|no such file|BUILD FAILURE|npm ERR|permission denied|connection refused|"
                    + "\\bat [\\w.$]+\\([\\w.]+\\.java:\\d+\\)|\\[ERROR\\])");

    /** 任务类型：长期运行的服务（start） */
    private static final String KIND_SERVICE = "service";
    /** 任务类型：一次性长任务（exec 转后台） */
    private static final String KIND_TASK = "task";

    /**
     * 前台最大等待窗口（秒）。超时后命令**不会被杀**，而是转后台任务继续跑。
     * <p>设为 0 或负数 = 关闭新执行模型，完全回退到旧的「同步阻塞直到超时被杀」行为（应急开关）。</p>
     */
    @org.springframework.beans.factory.annotation.Value("${command.exec.background-after-seconds:20}")
    private int backgroundAfterSeconds = 20;

    /** 编译 / 依赖类命令的前台等待窗口（秒），比普通命令更短 */
    @org.springframework.beans.factory.annotation.Value("${command.exec.background-after-build-seconds:10}")
    private int backgroundAfterBuildSeconds = 10;
    private static final Pattern PORT_PATTERN = Pattern.compile(
            "(?:https?://|bind\\s+|port\\s+)(?:localhost|0\\.0\\.0\\.0|127\\.0\\.0\\.1)[:/]?(\\d{2,5})", Pattern.CASE_INSENSITIVE);
    private static final Pattern SHELL_NEEDED_PATTERN = Pattern.compile("[|&;<>$`'\"()]|\\b(cd|export|set\\s+\\w+=|source)\\b");

    /**
     * 「不会自行结束」的命令识别。
     *
     * <p><b>为什么必须拦</b>：这类命令设计上就不会退出，exec 它们必然转后台，
     * 之后 wait 永远等不到结束、logs 永远有新内容，模型很容易陷入
     * 「等满窗口 → 还在跑 → 再等一轮」的死循环，把工具循环预算烧光。</p>
     *
     * <p>识别范围（够用即可，宁可漏判也别误伤正常命令）：</p>
     * <ul>
     *   <li>跟随类：{@code tail -f} / {@code --follow}、{@code -20f} 等带 f 的简写</li>
     *   <li>日志跟随：journalctl / docker logs / docker compose logs / kubectl logs 带 {@code -f}</li>
     *   <li>周期执行：{@code watch ...}</li>
     *   <li>交互式全屏：{@code top} / {@code htop}（带 {@code -b -n 1} 快照参数时放行）</li>
     *   <li>无限 ping（未指定 {@code -c} / {@code -w} 次数时）</li>
     *   <li>常驻连接：{@code ssh -N}</li>
     *   <li>抓包：{@code tcpdump}（带 {@code -c} 次数时放行）</li>
     * </ul>
     */
    private static final Pattern NEVER_ENDING_PATTERN = Pattern.compile(
            "(?i)(?:"
                    + "\\btail\\s+(?:-\\d*f\\b|-[-a-zA-Z]*f[a-zA-Z]*\\b|--follow)"
                    + "|\\bjournalctl\\b[^|;]*\\s-f\\b"
                    + "|\\bdocker\\s+logs\\b[^|;]*\\s-f\\b"
                    + "|\\bdocker\\s+compose\\s+logs\\b[^|;]*\\s-f\\b"
                    + "|\\bkubectl\\s+logs\\b[^|;]*\\s-f\\b"
                    + "|\\bwatch\\s+"
                    + "|\\b(?:top|htop)\\b(?!\\s+[^|;]*-[bn]\\s*\\d)"
                    + "|\\bping\\b(?!\\s+[^|;]*-[cw]\\s*\\d)"
                    + "|\\bssh\\b[^|;]*\\s-N\\b"
                    + "|\\btcpdump\\b(?!\\s+[^|;]*-c\\s*\\d)"
                    + ")");

    private final ObjectMapper objectMapper;

    /** 环境卡提供者：把当前 shell 语义拼进工具描述，让模型写命令前就知道环境限制 */
    private final CommandEnvironmentService environmentService;

    public CommandTool(ObjectMapper objectMapper, CommandEnvironmentService environmentService) {
        this.objectMapper = objectMapper;
        this.environmentService = environmentService;
    }

    // ==================== Tool 接口 ====================

    @Override
    public String getName() { return "command"; }

    @Override
    public String getDescription() {
        return "【适用场景】命令执行与服务管理一站式工具，通过 action 参数选择操作模式。\n"
                + "⚠️ 调用示例：{\"action\":\"exec\",\"command\":\"mvn clean compile\"} | "
                + "{\"action\":\"wait\",\"service_id\":7} | {\"action\":\"start\",\"command\":\"npm run dev\"}\n"
                + "【action 说明】\n"
                + "  exec  — 执行命令。**长耗时命令不会失败、也不会被杀**：前台"
                + getBackgroundWindowHint() + "，超时自动转为后台任务继续跑，并返回「任务 ID + 当前输出尾部」。\n"
                + "  wait  — 等待任务结束。**窗口到点但任务仍在产出时会自动延长**（单次最长约 30 分钟），"
                + "结束后返回完整输出与退出码。\n"
                + "  start — 后台启动**持续运行**的服务（npm run dev、mvn spring-boot:run 等），返回服务 ID。\n"
                + "  list  — 列出所有任务 / 服务及其状态（运行中 / 已结束）。\n"
                + "  logs  — 查看任务或服务的输出（默认尾部 200 行，可用 tail 调整，tail=0 取全量）。\n"
                + "  stop  — 停止任务或服务（默认强制终止整棵进程树）。\n"
                + "【串行依赖场景：直接等到底，不要反复轮询】\n"
                + "  如果后续步骤必须等当前命令完成才能继续（拉镜像、装依赖、构建、部署），"
                + "**直接 wait 一次等到结束**——工具会按输出进展自动延长等待窗口，"
                + "不需要自己分多次 wait 试探。\n"
                + "  · 任务结束 → 返回完整输出与退出码，直接继续下一步；\n"
                + "  · 连续 300 秒没有新输出 → 才会提前返回（进程仍在运行，先 logs 确认再决定继续 wait 还是 stop）；\n"
                + "    静默型命令（输出重定向 / nohup / ssh 远端）不做静默判定，一次 wait 会等满窗口。\n"
                + "  · **一次验证只调一次命令**：同类检查（编译 + 多组测试 + 断言）合并成一条命令用 & 串联；\n"
                + "    等待期间不要用 sleep 之类的命令「推进时间」，也不要反复 wait 试探——工具自己会等。\n"
                + "  · 确实有别的事可做时，也可以先干别的，稍后用 logs 看进度（不必干等）。\n"
                + "【wait 只适用于一次性任务，不适用于长期服务】\n"
                + "  start 启动的服务不会自行结束，对它 wait 只会白等——工具会直接提示「无需等待」，"
                + "请改用 logs 查看输出、stop 停止服务。\n"
                + "【永不结束的命令会被拒绝】\n"
                + "  tail -f / journalctl -f / docker logs -f / watch / top / ping（不带次数）等不会自行结束，"
                + "执行会被拒绝并给出一次性替代写法（如 tail -n 200）。\n"
                + "【远端 / 后台任务的监测边界（重要）】\n"
                + "  本工具只能看到本地进程的 stdout。以下情况看不到真实进度，退出码 0 只代表「命令已返回」：\n"
                + "  · ssh 到服务器执行脚本：脚本内部若用 nohup / & 放到后台，本地会立刻返回；\n"
                + "  · 命令自带输出重定向（> log.txt / 2>&1）：进度写进文件，工具与 wait 都看不到；\n"
                + "  · 脚本内部再起后台进程：本地进程结束 ≠ 远端任务结束。\n"
                + "  正确做法：远程长任务用「脚本写日志 + 轮询 tail -n 200 <日志>」确认，不要对已返回的命令 wait；"
                + "本地长任务必须重定向时，用 tee 保留一份输出或改用 start + logs。\n"
                + "【长耗时命令的正确用法】编译 / 装依赖 / 下载 / 构建 这类命令：\n"
                + "  ① 正常调 exec 即可；超过等待窗口会自动转后台，返回里带「任务 ID」，这不是失败；\n"
                + "  ② 收到「已转后台」后**不要重复执行同一命令**（系统会拦截并提示已在运行，白等一轮）；\n"
                + "  ③ 想等结果：command(action=wait, service_id=<任务ID>, timeout=300)；\n"
                + "  ④ 想先干别的：直接继续其它工具调用，稍后用 command(action=logs, service_id=<任务ID>) 看进度。\n"
                + "【典型工作流】\n"
                + "  一次性命令：exec → （若转后台）wait / logs → stop（需要中止时）\n"
                + "  长期服务：start → list 确认运行 → logs 查看日志 → stop 停止服务\n"
                + "【注意事项】action 必填；同一工作目录 + 同一命令重复调用会被去重拦截；"
                + "长任务最多同时 " + MAX_TASKS + " 个、长期服务最多 " + MAX_CONCURRENT + " 个；"
                + "任务结束后输出保留 30 分钟供 logs 回看。\n"
                + environmentService.getCard();
    }

    /** 描述里的前台等待窗口提示（编译类命令更短，分档说明） */
    private String getBackgroundWindowHint() {
        if (backgroundAfterSeconds <= 0) {
            return "（当前已关闭后台化，按超时终止）";
        }
        int buildSeconds = backgroundAfterBuildSeconds > 0 ? backgroundAfterBuildSeconds : backgroundAfterSeconds;
        if (buildSeconds == backgroundAfterSeconds) {
            return "最多等 " + backgroundAfterSeconds + " 秒";
        }
        return "最多等 " + backgroundAfterSeconds + " 秒（编译/依赖类命令 " + buildSeconds + " 秒）";
    }

    @Override
    public JsonNode getParameters() {
        ObjectNode root = objectMapper.createObjectNode();
        root.put("type", "object");
        ObjectNode props = root.putObject("properties");

        // === action ===
        ObjectNode action = props.putObject("action");
        action.put("type", "string");
        action.put("description", "【必填】操作类型。exec=执行命令（耗时超过阈值自动转后台，进程不会中断）；"
                + "wait=阻塞等待任务结束；start=后台启动长期服务；list=列出任务/服务；logs=查看输出；stop=停止任务/服务。");
        ArrayNode actionEnum = action.putArray("enum");
        actionEnum.add("exec").add("wait").add("start").add("list").add("logs").add("stop");

        // === exec/start 共用 ===
        ObjectNode cmd = props.putObject("command");
        cmd.put("type", "string");
        cmd.put("description", "【exec/start 时必填】要执行的命令字符串。按工具描述末尾【当前执行环境】的 shell 语义编写。"
                + "示例：\"mvn clean compile -DskipTests\"、\"npm run dev\"、\"node server.js\"");

        ObjectNode cwd = props.putObject("cwd");
        cwd.put("type", "string");
        cwd.put("description", "【exec/start 可选】工作目录，默认项目根。示例：\"frontend\"（前端子目录）、"
                + "\"D:/other-repo\"（项目外目录直接用绝对路径即可，不受限制）。");

        // === exec/wait 专属 ===
        ObjectNode execTimeout = props.putObject("timeout");
        execTimeout.put("type", "integer");
        execTimeout.put("description", "【wait 可选】本次等待窗口（秒），默认 300，最大 600。"
                + "窗口到点但任务仍在运行时会自动延长（单次最长约 30 分钟），因此通常不需要手动调大。"
                + "此参数仅用于 wait；exec 走自己的后台化窗口。");

        // === start 专属 ===
        ObjectNode waitFor = props.putObject("wait_for");
        waitFor.put("type", "string");
        waitFor.put("description", "【start 可选】就绪检测方式。数字：等待固定秒数（如\"5\"）；URL：轮询HTTP 200（如\"http://localhost:8080\"）；关键字：等待输出中出现指定文本（如\"Started\"）。不设则立即返回。");

        // === logs/wait/stop 共用 ===
        ObjectNode serviceId = props.putObject("service_id");
        serviceId.put("type", "integer");
        serviceId.put("description", "【logs/wait/stop 时必填】任务或服务 ID：exec 转后台时返回的「任务 ID」，或 start 返回的服务 ID。");

        // === logs 专属 ===
        ObjectNode tail = props.putObject("tail");
        tail.put("type", "integer");
        tail.put("description", "【logs 可选】只显示最后 N 行日志。不传默认 200 行；传 0 取全量。示例：20（最后 20 行）。");

        // === stop 专属 ===
        ObjectNode force = props.putObject("force");
        force.put("type", "boolean");
        force.put("description", "【stop 可选，默认true】停止方式。true=强制终止（默认）；false=优雅终止（SIGTERM，等5秒）。");

        ArrayNode required = root.putArray("required");
        required.add("action");
        return root;
    }

    // ==================== 执行入口 ====================

    @Override
    public String execute(JsonNode arguments) {
        String action = arguments.path("action").asText("");
        if (action.isEmpty()) {
            return "【参数缺失】'action' 参数缺失或为空。command 的 action 必须设为 'exec' / 'start' / 'list' / 'logs' / 'stop' 之一。\n"
                    + "正确示例：{ \"action\": \"exec\", \"command\": \"npm run build\" }\n"
                    + "错误示例：{ \"command\": \"npm run build\" } ← 缺少 action！";
        }
        return switch (action) {
            case "exec"  -> doExec(arguments);
            case "wait"  -> doWait(arguments);
            case "start" -> doStart(arguments);
            case "list"  -> doList();
            case "logs"  -> doLogs(arguments);
            case "stop"  -> doStop(arguments);
            default -> "❌ 错误：未知的 action '" + action + "'，仅支持 exec / wait / start / list / logs / stop 六种取值，请改为其中之一。";
        };
    }

    // ================================================================
    //                      action=exec（原 run_command）
    // ================================================================

    private String doExec(JsonNode args) {
        String commandStr = args.path("command").asText();
        String cwdStr = args.path("cwd").asText();
        int timeout = args.path("timeout").asInt(DEFAULT_TIMEOUT);
        if (timeout <= 0) timeout = DEFAULT_TIMEOUT;
        if (timeout > MAX_TIMEOUT) timeout = MAX_TIMEOUT;

        Path workDir = resolveWorkDir(cwdStr);
        if (workDir == null) {
            return "【参数错误】工作目录 \"" + cwdStr + "\" 无法解析为合法路径。\n"
                    + "【建议】cwd 留空则使用项目根目录；也可以传绝对路径（如 D:/other-project）。";
        }

        if (commandStr.isEmpty()) {
            return "【参数缺失】action=exec 需要 command 参数。\n"
                    + "示例：command=\"mvn clean compile -DskipTests\"";
        }

        // 预检①：不会自行结束的命令直接拒绝（放行只会让模型陷入无效等待）
        String neverEndingHint = checkNeverEnding(commandStr);
        if (neverEndingHint != null) return neverEndingHint;

        // 预检②：命令是否存在（相对路径按命令 cwd 解析，不能用 JVM 当前目录）
        String checkResult = CommandUtils.checkExecutableExists(commandStr, workDir);
        if (checkResult != null) return checkResult;

        /*
          Windows 输出编码：不在运行时切换代码页（2026-12-06 修复）。

          <p>原实现在「当前代码页不是 UTF-8」时给命令加 {@code chcp 65001 > nul &&} 前缀，
          让子进程按 UTF-8 输出；但读取端 {@link CommandUtils#getProcessOutputCharset()} 查的是
          <b>Java 进程自己</b>的代码页（中文 Windows 默认 936 → GBK），两者方向相反：
          输出 UTF-8、按 GBK 解码 → cmd 内建命令（dir/type/echo）的中文全部乱码。</p>

          <p>根因不是「该用哪个编码」，而是「输出方与解码方用了不同的代码页」。
          正确做法是让两者同源：<b>不碰代码页，子进程按系统代码页输出，读取端按同一个代码页解码</b>。
          这样 cmd 内建、mvn（JDK 17 的 file.encoding 跟随系统 locale）都能正确解码。</p>

          <p><b>不要把这个前缀加回来</b>：只要读取端用的是系统代码页，加 chcp 就必然制造新的乱码，
          而不是修复乱码。真的需要统一到 UTF-8 时，必须连读取端一起改（两条路径同时生效），
          否则只是把一个场景的乱码换成另一个场景的乱码。</p>
         */
        List<String> cmdLine = CommandUtils.buildShellCommand(commandStr);
        // 裸批处理脚本（bare.bat / mvnw）直通 cmd：PowerShell 不搜 cwd，
        // 预检通过后仍会报 CommandNotFoundException；cmd 会按 cwd + PATHEXT 查找
        if (CommandUtils.isBareLocalBatchScript(commandStr, workDir.toString())) {
            cmdLine = CommandUtils.buildCmdCommand(commandStr, workDir.toString());
        }

        // ① 去重：相同工作目录 + 相同命令已在运行 → 不重复启动。
        //    否则模型不知道后台在跑，很可能再发一次，导致两个 mvn 抢 .m2 锁 / 爆内存 / 产物互相踩。
        ServiceInfo running = findRunningTask(workDir, commandStr);
        if (running != null) {
            return formatAlreadyRunning(running);
        }

        // ② 应急开关：background-after-seconds <= 0 时完整回退到旧的「同步阻塞直到超时被杀」行为
        if (backgroundAfterSeconds <= 0) {
            return runProcess(cmdLine, workDir, timeout, commandStr);
        }

        // ③ 新执行模型：启动 → 注册长任务 → 有限前台等待 → 超时转后台（进程不会被杀）
        return execWithBackground(cmdLine, workDir, commandStr);
    }

    private String runProcess(List<String> cmdLine, Path workDir, int timeout, String displayName) {
        StringBuilder sb = new StringBuilder();
        sb.append("执行命令：").append(displayName).append("\n");
        sb.append("工作目录：").append(workDir.toAbsolutePath()).append("\n");
        sb.append("────────────────────────────────────────\n");

        Charset charset = CommandUtils.getProcessOutputCharset();
        ProcessBuilder pb = new ProcessBuilder(cmdLine);
        pb.directory(workDir.toFile());
        pb.redirectErrorStream(true);

        long startTime = System.currentTimeMillis();
        int effectiveTimeout = timeout;

        try {
            Process process = pb.start();
            StringBuilder output = new StringBuilder();
            Thread readerThread = startOutputReader(process, output, charset);

            boolean completed = false;
            long outputLenAtCheck = 0;
            int idleExtensions = 0;

            while (!completed) {
                completed = process.waitFor(effectiveTimeout, TimeUnit.SECONDS);
                if (completed) break;
                long currentLen = output.length();
                if (currentLen > outputLenAtCheck) {
                    outputLenAtCheck = currentLen;
                    idleExtensions = 0;
                    int extended = Math.min(timeout, ABSOLUTE_MAX_TIMEOUT - (int)(System.currentTimeMillis() - startTime) / 1000);
                    if (extended > 10) { effectiveTimeout = Math.min(extended, 60); continue; }
                } else { idleExtensions++; }
                if (idleExtensions >= 2) {
                    /*
                      终止整棵进程树，而不是只杀外壳（2026-12-06 修复）。

                      <p>命令实际是「cmd.exe → mvn.cmd → java.exe」三层，我们只直接持有第一层。
                      只杀它的话，真正的编译进程会变成孤儿：界面上显示「已终止」，它却还在写产物、
                      占端口、锁 .m2 —— 用户下次构建会撞上「端口占用 / 文件被锁定」。</p>
                     */
                    terminateTree(process);
                    long elapsed = System.currentTimeMillis() - startTime;
                    sb.append("！命令超时（").append(elapsed / 1000).append(" 秒），已强制终止\n");
                    break;
                }
            }

            readerThread.join(2000);
            long elapsed = System.currentTimeMillis() - startTime;

            if (completed) {
                try { sb.append("退出码：").append(process.exitValue()).append("\n"); }
                catch (IllegalThreadStateException e) { sb.append("退出码：未知\n"); }
            }
            sb.append("耗时：").append(elapsed / 1000.0).append(" 秒\n");

            if (output.length() > 0) sb.append("\n").append(output);
            else sb.append("\n（无输出）");
            return sb.toString();

        } catch (IOException e) {
            String msg = e.getMessage();
            if (msg != null && (msg.contains("Cannot run program") || msg.contains("error=2"))) {
                return displayName + "\n工作目录：" + workDir.toAbsolutePath() + "\n"
                        + "────────────────────────────────────────\n【命令未找到】" + msg + "\n"
                        + "【建议】1. 确认命令已安装  2. 检查命令名拼写  3. 尝试使用完整路径";
            }
            log.error("执行命令失败", e);
            return "【执行异常】" + e.getMessage();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return "【执行中断】命令执行被中断。";
        }
    }

    // ================================================================
    //        长耗时命令：后台化执行（exec 新执行模型）
    // ================================================================

    /** 是否为编译 / 依赖 / 构建类慢命令（命中后前台等待窗口更短） */
    private boolean isSlowCommand(String command) {
        return command != null && SLOW_COMMAND_PATTERN.matcher(command).find();
    }

    /**
     * 检查命令是否属于「不会自行结束」的类型。
     *
     * <p>命中时直接拒绝执行并给出一行式替代写法——这类命令在 agent 场景下没有正确的
     * 「等待」方式，放行只会让模型反复 wait 直到耗尽循环预算。</p>
     *
     * @return 拒绝提示；不是这类命令时返回 null
     */
    String checkNeverEnding(String command) {
        if (command == null || command.isBlank()) {
            return null;
        }
        Matcher matcher = NEVER_ENDING_PATTERN.matcher(command);
        if (!matcher.find()) {
            return null;
        }
        String hit = matcher.group().trim();
        return "【拒绝执行】命令里的「" + hit + "」不会自行结束——执行后会一直占用后台槽位，"
                + "wait 永远等不到它退出。\n"
                + "【换成一次性写法】\n"
                + " · tail -f app.log        → tail -n 200 app.log\n"
                + " · journalctl -f          → journalctl -n 200 --no-pager\n"
                + " · docker logs -f xxx     → docker logs --tail 200 xxx\n"
                + " · watch ...              → 改为手动执行一次，或先确认命令本身是否正确\n"
                + " · top / htop             → top -b -n 1（取一次快照）\n"
                + " · ping 不带次数          → ping -c 4 <host>\n"
                + "如果确实需要持续观察，请用 command(action=start) 启动它，再用 logs 查看、stop 停止。";
    }

    /**
     * 查找「同工作目录 + 同命令」且仍在运行的任务
     * <p>命中的意义：模型不知道后台在跑时会重复下发同一命令，导致两个 mvn 抢 .m2 锁、
     * 两个 npm 同时写 node_modules、内存暴涨。这里直接拦掉。</p>
     */
    private ServiceInfo findRunningTask(Path workDir, String command) {
        if (command == null || command.isBlank() || workDir == null) return null;
        String normalizedCmd = command.trim();
        String normalizedDir = workDir.toAbsolutePath().normalize().toString();
        for (ServiceInfo info : SERVICES.values()) {
            if (!info.isAlive()) continue;
            if (info.command == null) continue;
            if (!normalizedCmd.equals(info.command.trim())) continue;
            if (info.workDir == null) continue;
            if (normalizedDir.equals(info.workDir.toAbsolutePath().normalize().toString())) return info;
        }
        return null;
    }

    /** 重复执行拦截提示 */
    private String formatAlreadyRunning(ServiceInfo info) {
        long elapsed = (System.currentTimeMillis() - info.startTime) / 1000;
        return "【已在运行】相同命令正在执行中，本次未重复启动\n"
                + "任务 ID：" + info.id + "\n"
                + "命令：" + info.command + "\n"
                + "已运行：" + elapsed + "s\n\n"
                + "【下一步】任选其一：\n"
                + " · 看进度：command(action=logs, service_id=" + info.id + ", tail=50)\n"
                + " · 等它跑完：command(action=wait, service_id=" + info.id + ")\n"
                + " · 想停掉：command(action=stop, service_id=" + info.id + ")\n\n"
                + "⚠️ 不要重复执行同一命令（会造成锁竞争 / 内存暴涨 / 产物互相覆盖）。";
    }

    /**
     * 新执行模型核心：启动进程 → 注册长任务 → 有限前台等待
     * <p>与旧 {@link #runProcess} 的本质区别：超时**不杀进程**，而是转后台继续跑，
     * 立刻把控制权还给模型（模型可以继续读文件/分析代码，稍后再 logs 或 wait）。</p>
     */
    private String execWithBackground(List<String> cmdLine, Path workDir, String displayName) {
        cleanupExpiredTasks();

        long runningTasks = SERVICES.values().stream().filter(i -> i.isTask() && i.isAlive()).count();
        if (runningTasks >= MAX_TASKS) {
            return "【并发限制】后台长任务已达上限（" + MAX_TASKS + " 个）。\n"
                    + "先用 command(action=list) 查看现状，stop 掉不需要的任务后重试。";
        }

        ProcessBuilder pb = new ProcessBuilder(cmdLine);
        pb.directory(workDir.toFile());
        pb.redirectErrorStream(true);

        try {
            Process process = pb.start();
            int sid = SERVICE_ID_SEQ.getAndIncrement();
            ServiceInfo info = new ServiceInfo(sid, displayName, workDir, process,
                    System.currentTimeMillis(), true, KIND_TASK);
            SERVICES.put(sid, info);
            // 复用后台服务的输出读取线程：持续读进环形缓冲，供 logs / wait / 失败抽取使用
            startServiceOutputReader(sid, process);

            int waitSeconds = isSlowCommand(displayName) ? backgroundAfterBuildSeconds : backgroundAfterSeconds;
            if (waitSeconds <= 0) waitSeconds = backgroundAfterSeconds;

            boolean done = waitForTask(info, waitSeconds);
            if (done) return formatCompletedResult(info);
            return formatBackgroundedResult(info, waitSeconds);

        } catch (IOException e) {
            String msg = e.getMessage();
            if (msg != null && (msg.contains("Cannot run program") || msg.contains("error=2"))) {
                return displayName + "\n工作目录：" + workDir.toAbsolutePath() + "\n"
                        + "────────────────────────────────────────\n【命令未找到】" + msg + "\n"
                        + "【建议】1. 确认命令已安装  2. 检查命令名拼写  3. 尝试使用完整路径";
            }
            log.error("执行命令失败", e);
            return "【执行异常】" + e.getMessage();
        }
    }

    /**
     * 有限等待任务结束
     *
     * @return true = 已结束；false = 等待窗口内仍在运行
     */
    private boolean waitForTask(ServiceInfo info, int seconds) {
        long deadline = System.currentTimeMillis() + Math.max(1, seconds) * 1000L;
        while (System.currentTimeMillis() < deadline) {
            if (!info.isAlive()) {
                awaitReaderDrain(info);
                return true;
            }
            try {
                Thread.sleep(200);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                awaitReaderDrain(info);
                return !info.isAlive();
            }
        }
        if (!info.isAlive()) {
            awaitReaderDrain(info);
            return true;
        }
        return false;
    }

    /**
     * 进程退出后等输出读取线程收尾（最多 1 秒），避免「秒退命令首次返回无输出」。
     *
     * <p>竞态复现（2026-12-07）：{@code echo a & echo b} 这类命令进程先退出，
     * {@link ServiceInfo#isAlive()} 立刻变 false，但读取线程可能还没从管道里读完剩余两行；
     * 此时 {@link #formatCompletedResult} 读到的行数是 0，模型看到「（无输出）」，
     * 而稍后 logs 却能拿到完整输出——模型会据此误判命令没产出，甚至白重跑一遍。</p>
     *
     * <p>判定依据用 {@link ServiceInfo#finished}（读取线程结束才置位），并设 1 秒上限：
     * 读线程万一卡住也不能把工具调用永久挂住。</p>
     */
    private void awaitReaderDrain(ServiceInfo info) {
        long deadline = System.currentTimeMillis() + 1000;
        while (!info.finished && System.currentTimeMillis() < deadline) {
            try {
                Thread.sleep(20);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return;
            }
        }
    }

    /** 任务已完成：返回完整输出（失败时优先关键错误行） */
    /**
     * 命令是否「设计上就不产出本地输出」：输出重定向到文件 / 交给后台 / 走远端执行。
     *
     * <p>这类命令的本地 stdout 天然为空，用普通停滞阈值判定必然误伤——典型场景是
     * 「ssh 到服务器跑脚本」，脚本内部把拉镜像的进度写进日志文件，本地几十秒收不到一行输出，
     * 但任务其实跑得好好的。命中本方法时停滞阈值放宽到 {@link #STALL_THRESHOLD_SILENT_SECONDS}。</p>
     */
    private boolean isSilentByDesign(String command) {
        if (command == null || command.isBlank()) {
            return false;
        }
        String c = command.toLowerCase();
        // ① 输出重定向（> / >> / 2>&1 / >nul）
        if (c.contains("2>&1") || c.contains(">>") || c.contains(">nul") || c.contains("> nul")) {
            return true;
        }
        if (c.matches("(?s).*[^>|]>\\s*\\S+.*")) {
            return true;
        }
        // ② 后台 / 分离执行
        if (c.contains("nohup") || c.contains("start /b") || c.matches("(?s).*&\\s*$")) {
            return true;
        }
        // ③ 远端执行
        return c.startsWith("ssh ") || c.contains("&& ssh ") || c.contains("& ssh ") || c.contains(" scp ");
    }

    /**
     * 生成「监测边界」提示：当命令把实际工作交给远端 / 后台 / 日志文件时，
     * 本工具只能看到本地 stdout，退出码 0 只代表「命令已返回」，不代表任务完成。
     *
     * <p>不写这一段，模型就会把 ssh 立即返回当成部署成功，而远端其实还在拉镜像。</p>
     *
     * @return 需要追加到结果末尾的提示；命令不涉及监测盲区时返回 null
     */
    private String monitorBoundaryNotice(String command) {
        if (command == null || command.isBlank()) {
            return null;
        }
        String c = command.toLowerCase();
        boolean remote = c.startsWith("ssh ") || c.contains("&& ssh ") || c.contains("& ssh ") || c.contains(" scp ");
        boolean background = c.contains("nohup") || c.contains("start /b") || c.matches("(?s).*&\\s*$");
        boolean redirected = c.contains("2>&1") || c.contains(">>") || c.matches("(?s).*[^>|]>\\s*\\S+.*");
        if (!remote && !background && !redirected) {
            return null;
        }
        StringBuilder sb = new StringBuilder("\n\n⚠️ 监测边界：");
        if (remote) {
            sb.append("这是远端命令（ssh/scp），本工具只看得到远端 stdout；");
        }
        if (background) {
            sb.append("命令把任务交给了后台（nohup / &），本地进程返回不代表任务结束；");
        }
        if (redirected) {
            sb.append("输出被重定向，本地不会显示进度；");
        }
        sb.append("\n   若实际工作（拉镜像 / 部署 / 长脚本）仍在远端或后台继续，退出码 0 只表示「命令已返回」。")
                .append("\n   确认方式：tail -n 200 <日志文件>（远端同样用 ssh 执行）；不要 wait 一个已经返回的任务。");
        return sb.toString();
    }

    private String formatCompletedResult(ServiceInfo info) {
        long elapsed = info.finishTime > 0
                ? (info.finishTime - info.startTime) / 1000
                : (System.currentTimeMillis() - info.startTime) / 1000;
        int code = info.exitValue();

        StringBuilder sb = new StringBuilder();
        sb.append("执行命令：").append(info.command).append("\n");
        sb.append("工作目录：").append(info.workDir.toAbsolutePath()).append("\n");
        /*
          项目外执行必须标注（2026-12-06）。

          <p>工作目录可以指向项目外（产品定位：项目根只是参考目录），但命令能做的事比文件
          工具更多（删除、构建、安装）。file_writer / word_edit / excel_edit 都会在项目外
          操作时追加提示，这里此前没有 —— 同一个「在项目外干活」的事实，换个工具就看不出来了。</p>
         */
        String outsideNotice = outsideProjectNotice(info.workDir);
        if (!outsideNotice.isEmpty()) {
            sb.append(outsideNotice);
        }
        sb.append("────────────────────────────────────────\n");
        sb.append("退出码：").append(code).append("\n");
        sb.append("耗时：").append(elapsed).append(" 秒\n");
        /*
          任务 ID 恒输出（2026-12-06 修复）。

          <p>此前只有「转后台」和「输出超过 1MB」两种结果里带 ID。而工具结果裁剪（默认 2 万字符）
          比 1MB 早得多：模型看到的往往是「输出被裁剪 + 一句『用 logs(service_id=&lt;任务ID&gt;) 回看』」，
          手里却没有那个 ID —— 照着调只会拿到「参数缺失」，白烧一轮。</p>
         */
        sb.append("任务 ID：").append(info.id)
                .append("（可用 command(action=logs, service_id=").append(info.id).append(") 回看输出）\n\n");

        String notice = monitorBoundaryNotice(info.command);

        List<String> lines = info.getOutputLines();
        if (lines.isEmpty()) {
            sb.append("（无输出）");
            if (notice != null) {
                sb.append(notice);
            }
            return sb.toString();
        }

        if (code != 0) {
            sb.append(formatFailureOutput(lines));
        } else {
            // 不再在这里按 1MB 截客户端看到的内容：统一由 ToolResultBudget 去尾截断 + 原文存档
            sb.append(String.join("\n", lines));
        }
        if (notice != null) {
            sb.append(notice);
        }
        return sb.toString();
    }

    /**
     * 工作目录在项目根之外时返回一行提示；在项目内或取不到根时返回空串。
     *
     * <p>与 {@code OutsidePathNotice} 同属「只标注不拦截」的口径：命令本来就能 cd 到任意
     * 位置，拦截只会制造时灵时不灵的体验，而标注能让用户和模型都意识到这次改动发生在项目外。</p>
     */
    private static String outsideProjectNotice(Path workDir) {
        if (workDir == null) {
            return "";
        }
        try {
            String rootStr = ProjectRootContext.get();
            if (rootStr == null || rootStr.isBlank()) {
                return "";
            }
            Path root = Path.of(rootStr).toAbsolutePath().normalize();
            Path target = workDir.toAbsolutePath().normalize();
            if (target.startsWith(root)) {
                return "";
            }
            return "⚠️ 项目外执行：本命令的工作目录不在项目根目录内（" + target + "）\n";
        } catch (Exception e) {
            // 标注是附加信息，绝不影响命令结果本身
            return "";
        }
    }

    /**
     * 失败输出治理：先给命中的错误行，再给尾部
     * <p>为什么不能一把梭给全量：编译失败时输出常有几万行，关键 Caused by / [ERROR] 往往夹在中间，
     * 而 1MB 截断恰好会把它们切掉。这里主动抽取，让模型第一眼就看到原因。</p>
     */
    private String formatFailureOutput(List<String> lines) {
        List<String> errorLines = new ArrayList<>();
        for (String line : lines) {
            if (ERROR_LINE_PATTERN.matcher(line).find()) {
                errorLines.add(line);
                if (errorLines.size() >= 60) break;
            }
        }

        StringBuilder sb = new StringBuilder();
        int tailN = Math.min(BACKGROUND_TAIL_LINES * 2, lines.size());
        List<String> tail = lines.subList(lines.size() - tailN, lines.size());

        if (!errorLines.isEmpty()) {
            sb.append("【关键错误行】（共 ").append(lines.size()).append(" 行输出，以下为命中的错误/异常行）\n");
            sb.append("────────────────────────────────────────\n");
            sb.append(String.join("\n", errorLines)).append("\n");
            sb.append("────────────────────────────────────────\n\n");
        } else {
            sb.append("（未匹配到典型错误关键字，请参考下方输出尾部）\n\n");
        }

        sb.append("【输出尾部】（最后 ").append(tailN).append(" 行）\n");
        sb.append("────────────────────────────────────────\n");
        sb.append(String.join("\n", tail)).append("\n");
        sb.append("────────────────────────────────────────\n");
        // 任务编号与 logs 指引已在结果头部给过一次，这里只报行数，避免同一句话重复两遍
        sb.append("（完整输出共 ").append(lines.size()).append(" 行）");
        return sb.toString();
    }

    /** 转后台提示（关键：明确告诉模型「不是失败」「不要重复执行」） */
    private String formatBackgroundedResult(ServiceInfo info, int waitedSeconds) {
        long elapsed = (System.currentTimeMillis() - info.startTime) / 1000;
        List<String> tail = info.getOutputTail(BACKGROUND_TAIL_LINES);
        int total = info.getOutputLineCount();

        StringBuilder sb = new StringBuilder();
        sb.append("命令耗时超过 ").append(waitedSeconds).append(" 秒，已转后台继续执行（进程不会中断）\n\n");
        sb.append("任务 ID：").append(info.id).append("\n");
        sb.append("命令：").append(info.command).append("\n");
        sb.append("工作目录：").append(info.workDir.toAbsolutePath()).append("\n");
        sb.append("已运行：").append(elapsed).append("s　状态：运行中\n\n");

        if (!tail.isEmpty()) {
            sb.append("当前输出（最后 ").append(tail.size()).append(" 行）：\n");
            sb.append("────────────────────────────────────────\n");
            sb.append(String.join("\n", tail)).append("\n");
            sb.append("────────────────────────────────────────\n");
            sb.append("（共 ").append(total).append(" 行输出，此处只显示尾部）\n\n");
        } else {
            sb.append("（暂无输出）\n\n");
        }

        sb.append("【下一步】任选其一：\n");
        sb.append(" · 继续做别的事，稍后再看：command(action=logs, service_id=").append(info.id).append(", tail=50)\n");
        sb.append(" · 阻塞等它跑完：command(action=wait, service_id=").append(info.id).append(")\n");
        sb.append(" · 想停掉：command(action=stop, service_id=").append(info.id).append(")\n\n");
        sb.append("⚠️ 不要重复执行同一命令（会触发去重拦截，白等一轮）。");
        String notice = monitorBoundaryNotice(info.command);
        if (notice != null) {
            sb.append(notice);
        }
        return sb.toString();
    }

    /** 清理超过保留期的已结束任务（markFinished 里的定时线程是主路径，这里是兜底） */
    private void cleanupExpiredTasks() {
        long now = System.currentTimeMillis();
        SERVICES.entrySet().removeIf(e -> {
            ServiceInfo info = e.getValue();
            return info.finished && info.finishTime > 0 && (now - info.finishTime) > TASK_RETAIN_MS;
        });
    }

    private Thread startOutputReader(Process process, StringBuilder output, Charset charset) {
        Thread reader = new Thread(() -> {
            try (BufferedReader br = new BufferedReader(new InputStreamReader(process.getInputStream(), charset))) {
                char[] buf = new char[8192];
                int total = 0, n;
                boolean truncated = false;
                /*
                  超过上限后**继续读、只丢弃**，不能 break（2026-12-06 修复）。

                  <p>进程的 stdout 是一根有限缓冲的管道：读的一头一旦停止，缓冲写满后子进程的写
                  操作会阻塞、进程卡死，然后被上层判成「超时」并强杀。表现就是「输出多的命令莫名
                  超时」，而且真正的报错往往在 1MB 之后，模型永远看不到。</p>

                  <p>继续读并丢弃，管道保持流动，进程能正常跑完；内存占用仍然被 MAX_OUTPUT_SIZE 封顶。</p>
                 */
                while ((n = br.read(buf)) != -1) {
                    if (total >= MAX_OUTPUT_SIZE) {
                        continue;
                    }
                    int room = MAX_OUTPUT_SIZE - total;
                    int take = Math.min(n, room);
                    output.append(buf, 0, take);
                    total += take;
                    if (!truncated && take < n) {
                        output.append("\n...（输出超出内存保护上限 ")
                                .append(MAX_OUTPUT_SIZE / 1024 / 1024)
                                .append("MB，其余内容已读取并丢弃，以免阻塞进程与 OOM）");
                        truncated = true;
                    }
                }
            } catch (IOException e) { log.debug("命令输出流读取结束"); }
        }, "cmd-output-reader");
        reader.setDaemon(true);
        reader.start();
        return reader;
    }

    // ================================================================
    //                      action=start（原 run_server）
    // ================================================================

    private String doStart(JsonNode args) {
        String commandStr = args.path("command").asText();
        String cwdStr = args.path("cwd").asText();
        String waitFor = args.path("wait_for").asText();

        if (commandStr.isEmpty()) {
            return "【参数缺失】action=start 需要 command 参数。示例：command=\"npm run dev\"";
        }

        cleanupFinishedServices();
        long runningCount = getRunningCount();
        if (runningCount >= MAX_CONCURRENT) {
            return "【并发限制】后台服务已达上限（" + MAX_CONCURRENT + " 个）。\n"
                    + "建议：先用 command action=stop service_id=<ID> 停止不需要的服务，或用 command action=list 查看当前服务。\n"
                    + doListRaw();
        }

        Path workDir = resolveWorkDir(cwdStr);
        if (workDir == null) return "【参数错误】工作目录「" + cwdStr + "」无法解析为合法路径。";

        List<String> cmdLine;
        boolean useShell = needsShell(commandStr);
        if (useShell) {
            cmdLine = CommandUtils.buildShellCommand(commandStr);
        } else {
            cmdLine = CommandUtils.tokenize(commandStr);
            if (cmdLine.isEmpty()) return "【参数错误】命令解析后为空。";
            cmdLine = CommandUtils.resolveWindowsExecutable(cmdLine);
        }

        ProcessBuilder pb = new ProcessBuilder(cmdLine);
        pb.directory(workDir.toFile());
        pb.redirectErrorStream(true);

        try {
            long startedAt = System.currentTimeMillis();
            Process process = pb.start();
            int sid = SERVICE_ID_SEQ.getAndIncrement();
            ServiceInfo info = new ServiceInfo(sid, commandStr, workDir, process, System.currentTimeMillis(), useShell);
            SERVICES.put(sid, info);

            startServiceOutputReader(sid, process);
            String readyResult = waitForReady(sid, waitFor);
            long elapsedMs = System.currentTimeMillis() - startedAt;
            // 慢启动可观测（2026-12-08）：启动耗时长但工具没卡时，日志能区分是就绪等待还是进程本身慢
            if (elapsedMs > 90_000) {
                log.warn("start 耗时较长: {}ms, command={}, waitFor={}", elapsedMs, commandStr, waitFor);
            }

            log.info("启动后台服务 #{}: {} (Shell={})", sid, commandStr, useShell);

            StringBuilder sb = new StringBuilder();
            sb.append("后台服务已启动\n");
            sb.append("服务 ID：").append(sid).append("\n");
            sb.append("命令：").append(commandStr).append("\n");
            sb.append("工作目录：").append(workDir.toAbsolutePath()).append("\n");
            sb.append("当前后台服务数：").append(SERVICES.size()).append("（运行中: ").append(getRunningCount()).append("）\n");
            if (readyResult != null) sb.append("\n").append(readyResult);
            String ports = detectPorts(sid);
            if (ports != null) sb.append("\n").append(ports);
            sb.append("\n使用 command action=logs/stop 管理此服务（service_id=").append(sid).append("）\n");
            sb.append(doListRaw());
            return sb.toString();

        } catch (IOException e) {
            log.error("启动后台服务失败", e);
            return "【启动失败】" + e.getMessage() + "\n"
                    + "建议：1. 确认命令可执行  2. 检查端口占用  3. 检查工作目录";
        }
    }

    // ================================================================
    //                      action=list（原 service_control list）
    // ================================================================

    private String doList() { return doListRaw(); }

    private String doListRaw() {
        cleanupFinishedServices();
        if (SERVICES.isEmpty()) return "  （无后台服务）";
        StringBuilder sb = new StringBuilder("后台服务列表：\n");
        for (ServiceInfo info : SERVICES.values().stream()
                .sorted(Comparator.comparingInt(s -> s.id)).toList()) {
            boolean alive = info.isAlive();
            long elapsed = (System.currentTimeMillis() - info.startTime) / 1000;
            int lines = info.getOutputLineCount();
            // 区分「长期服务」与「一次性长任务」：前者常驻，后者跑完就该收尾
            String kindLabel = info.isTask() ? "任务" : "服务";
            sb.append(String.format("  [%s] #%d %s [%s] %ds (%d行输出)",
                    kindLabel, info.id, info.command, alive ? "运行中" : "已结束", elapsed, lines));
            if (!alive) sb.append(" exit=").append(info.exitValue());
            if (info.detectedPorts != null && !info.detectedPorts.isEmpty()) sb.append(" ports=").append(String.join(",", info.detectedPorts));
            sb.append("\n");
            List<String> recent = info.getOutputTail(3);
            if (!recent.isEmpty()) {
                for (String line : recent) {
                    sb.append("    | ").append(line.length() > 100 ? line.substring(0, 100) + "..." : line).append("\n");
                }
            }
        }
        return sb.toString();
    }

    // ================================================================
    //                      action=logs（原 service_control logs）
    // ================================================================

    private String doLogs(JsonNode args) {
        if (!args.has("service_id")) {
            return "【参数缺失】action=logs 需要 service_id 参数。\n先用 command action=list 查看所有服务的ID。";
        }
        int sid = args.get("service_id").asInt();
        if (sid <= 0) return "【参数错误】无效的服务ID：" + sid;

        // 默认只回传尾部 50 行：长编译 / 下载动辄几万行，全量回传会直接撑爆上下文
        // （显式传 tail=0 仍可取全量，供确有需要的场景）
        int tailN = args.has("tail") ? args.get("tail").asInt(0) : LOGS_DEFAULT_TAIL;
        if (tailN < 0) return "【参数错误】tail 不能为负数。";

        ServiceInfo info = SERVICES.get(sid);
        if (info == null) return "【服务不存在】找不到服务 #" + sid + "。先用 command action=list 查看当前服务。";

        List<String> allLines = info.getOutputLines();
        if (allLines.isEmpty()) {
            return info.isAlive() ? "（服务运行中，暂无输出）" : "（服务已结束，无输出）";
        }
        StringBuilder sb = new StringBuilder();
        int total = allLines.size();
        sb.append("服务 #").append(sid).append(" 输出（共 ").append(total).append(" 行）");
        if (tailN > 0 && tailN < total) sb.append("，显示最后 ").append(tailN).append(" 行");
        sb.append("：\n────────────────────────────────────────\n");
        int start = tailN > 0 ? Math.max(0, total - tailN) : 0;
        for (int i = start; i < total; i++) sb.append(allLines.get(i)).append("\n");
        if (info.isAlive()) sb.append("（服务仍在运行）");
        else sb.append("（服务已结束，退出码: ").append(info.exitValue()).append("）");
        return sb.toString();
    }

    // ================================================================
    //                      action=wait（阻塞等待任务结束）
    // ================================================================

    /**
     * 阻塞等待任务结束（最多 timeout 秒）
     * <p>与 exec 的分工：exec 只在前台等一小会儿就转后台返回，把控制权还给模型；
     * wait 是模型**主动**要求继续等 —— 长构建（10 分钟）可以分多次 wait，
     * 中间穿插读文件 / 分析代码这类别的活。</p>
     */
    private String doWait(JsonNode args) {
        int sid = args.path("service_id").asInt(0);
        if (sid <= 0) {
            return "【参数缺失】action=wait 需要 service_id 参数。\n"
                    + "先用 command(action=list) 查看当前任务 / 服务的 ID。";
        }
        ServiceInfo info = SERVICES.get(sid);
        if (info == null) {
            return "【任务不存在】找不到任务 #" + sid + "（任务结束后会保留 30 分钟，超时才会被清理）。\n"
                    + "用 command(action=list) 查看现有任务。";
        }

        /*
          长期服务（start 启动的 dev server / 应用进程）设计上就不会自行结束，
          对它 wait 只会白等满窗口再返回「仍在运行」。这类请求直接拒绝并给出正确用法，
          避免「等 5 分钟 → 还在跑 → 再等 5 分钟」的死循环。
        */
        if (!info.isTask()) {
            long runningSeconds = (System.currentTimeMillis() - info.startTime) / 1000;
            return "【无需等待】#" + sid + " 是长期运行的服务（已运行 " + runningSeconds + "s），"
                    + "它不会自行结束，wait 只会等到超时。\n"
                    + "【正确用法】\n"
                    + " · 看输出：command(action=logs, service_id=" + sid + ", tail=100)\n"
                    + " · 等服务就绪：用 start 启动时传 wait_for（URL 或关键字），而不是 wait\n"
                    + " · 要停下：command(action=stop, service_id=" + sid + ")";
        }

        // 已经结束：直接返回完整结果（先等读取线程收尾，否则刚结束时可能读到不完整输出）
        if (!info.isAlive()) {
            awaitReaderDrain(info);
            return formatCompletedResult(info);
        }

        int waitSeconds = args.path("timeout").asInt(DEFAULT_WAIT_SECONDS);
        if (waitSeconds <= 0) waitSeconds = DEFAULT_WAIT_SECONDS;
        if (waitSeconds > MAX_WAIT_SECONDS) waitSeconds = MAX_WAIT_SECONDS;

        // 静默型命令（输出重定向 / 后台执行 / 远端执行）天然不产出本地输出，给更宽的停滞阈值
        boolean silent = isSilentByDesign(info.command);
        int stallSeconds = silent ? STALL_THRESHOLD_SILENT_SECONDS : STALL_THRESHOLD_SECONDS;

        WaitOutcome outcome = waitForTaskSmart(info, waitSeconds, stallSeconds);
        if (outcome == WaitOutcome.COMPLETED) {
            return formatCompletedResult(info);
        }

        long elapsed = (System.currentTimeMillis() - info.startTime) / 1000;
        List<String> tail = info.getOutputTail(BACKGROUND_TAIL_LINES);

        StringBuilder sb = new StringBuilder();
        if (outcome == WaitOutcome.STALLED) {
            long idle = Math.max(0, (System.currentTimeMillis() - info.lastOutputTime) / 1000);
            /*
              措辞必须把「静默」和「失败」分开。这里进程仍在运行，只是没有新输出；
              写成「可能卡住」会让模型转而 stop 掉一个正在正常拉镜像的任务。
            */
            sb.append("任务 #").append(sid).append(" 已 ").append(idle)
                    .append(" 秒没有新输出（已运行 ").append(elapsed)
                    .append("s），进程仍在运行，本次未判定失败。\n")
                    .append("常见原因：等待输入、网络卡住、或确实死循环。\n")
                    .append("下一步：先 logs 看最后一行停在何处；确认只是慢就继续 wait，确认卡死再 stop。\n\n");
        } else {
            sb.append("任务 #").append(sid).append(" 仍在运行（已运行 ").append(elapsed)
                    .append("s，本次已连续等待至上限 ").append(MAX_WAIT_ABSOLUTE_SECONDS / 60)
                    .append(" 分钟）\n\n");
        }
        if (!tail.isEmpty()) {
            sb.append("当前输出（最后 ").append(tail.size()).append(" 行）：\n");
            sb.append("────────────────────────────────────────\n");
            sb.append(String.join("\n", tail)).append("\n");
            sb.append("────────────────────────────────────────\n\n");
        }
        sb.append("【下一步】任选其一：\n");
        sb.append(" · 看完整输出：command(action=logs, service_id=").append(sid).append(", tail=100)\n");
        sb.append(" · 继续等：command(action=wait, service_id=").append(sid).append(")\n");
        sb.append(" · 确认无响应：command(action=stop, service_id=").append(sid).append(")");
        return sb.toString();
    }

    /** wait 的结果分类 */
    private enum WaitOutcome {
        /** 任务已结束 */
        COMPLETED,
        /** 撞到绝对上限仍未结束（期间持续有输出） */
        RUNNING,
        /** 长时间无新输出，疑似卡住 */
        STALLED
    }

    /**
     * 带智能延长的等待。
     *
     * <p><b>为什么不能只等固定时长</b>：拉镜像、装依赖这类命令耗时从几十秒到十几分钟不等。
     * 固定窗口要么不够（模型被迫反复 wait，每轮都要重发一遍上下文），要么浪费（任务早已卡死还在傻等）。</p>
     *
     * <p><b>判定依据是「最近有没有输出」</b>：有输出说明在推进，窗口到点就自动再延长一个窗口；
     * 连续 {@link #STALL_THRESHOLD_SECONDS} 秒无输出则判定停滞，立刻返回让模型判断，
     * 而不是陪着一起等。这是「串行依赖场景下等得高效」的核心。</p>
     *
     * <p>绝对上限 {@link #MAX_WAIT_ABSOLUTE_SECONDS} 防止输出刷个不停的命令把工具调用永久挂住。</p>
     */
    private WaitOutcome waitForTaskSmart(ServiceInfo info, int windowSeconds, int stallSeconds) {
        long start = System.currentTimeMillis();
        long windowMs = Math.max(1, windowSeconds) * 1000L;
        long absoluteDeadline = start + MAX_WAIT_ABSOLUTE_SECONDS * 1000L;
        long deadline = start + windowMs;
        long stallMs = Math.max(1, stallSeconds) * 1000L;

        while (true) {
            if (!info.isAlive()) {
                return WaitOutcome.COMPLETED;
            }
            long now = System.currentTimeMillis();
            if (now >= absoluteDeadline) {
                return WaitOutcome.RUNNING;
            }
            // 停滞：长时间没输出才交还控制权。stallSeconds <= 0 表示该类命令不判停滞
            // （静默型命令本地永远不会有输出，任何阈值都只会误伤）
            if (stallSeconds > 0 && now - info.lastOutputTime >= stallMs) {
                return WaitOutcome.STALLED;
            }
            if (now >= deadline) {
                // 窗口到点但任务仍在产出 → 再延长一个窗口（受绝对上限约束）
                deadline = Math.min(now + windowMs, absoluteDeadline);
                log.debug("wait 延长：任务 #{} 仍在输出，续等 {}s", info.id, windowSeconds);
            }
            try {
                Thread.sleep(500);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return info.isAlive() ? WaitOutcome.RUNNING : WaitOutcome.COMPLETED;
            }
        }
    }

    // ================================================================
    //                      action=stop（原 service_control stop）
    // ================================================================

    private String doStop(JsonNode args) {
        if (!args.has("service_id")) {
            return "【参数缺失】action=stop 需要 service_id 参数。\n先用 command action=list 查看所有服务的ID。";
        }
        int sid = args.get("service_id").asInt();
        boolean forceFlag = args.path("force").asBoolean(true);

        ServiceInfo info = SERVICES.get(sid);
        if (info == null) return "【服务不存在】找不到服务 #" + sid + "。";

        if (info.isAlive()) {
            if (!forceFlag) {
                info.process.destroy();
                try { if (info.process.waitFor(5, TimeUnit.SECONDS)) { SERVICES.remove(sid); return "服务 #" + sid + " 已优雅停止。"; } }
                catch (InterruptedException e) { Thread.currentThread().interrupt(); }
            }
            terminateTree(info.process);
        }
        SERVICES.remove(sid);
        return "服务 #" + sid + " 已停止" + (forceFlag ? "（强制终止）" : "（优雅终止）") + "\n" + doListRaw();
    }

    // ================================================================
    //                      服务管理内部方法
    // ================================================================

    /**
     * 终止整棵进程树（而非只杀我们直接持有的那个外壳进程）。
     *
     * <p>命令实际是多层的：{@code cmd.exe → mvn.cmd → java.exe}。我们只直接持有第一层，
     * 只杀它会让真正干活的进程变成孤儿 —— 界面显示「已终止」，它却还在写产物、占端口、
     * 锁 .m2，用户下次构建撞上「端口占用 / 文件被锁定」却找不到原因。</p>
     *
     * <p>顺序：先杀子孙再杀父进程。反过来父进程一死，{@code descendants()} 就查不到
     * 已经脱离的子进程（它们会被重新挂到 init / 系统进程下）。</p>
     */
    private static void terminateTree(Process process) {
        /*
          实现已收敛到 CommandUtils.terminateProcessTree（2026-12-07）：
          项目编译与终端执行也需要同一套「先杀子孙再杀父」的逻辑，
          不能每个入口各写一份 destroyForcibly。这里保留方法名，
          只是为了让三个调用点（超时 / 停止 / 应用退出）的语义保持清晰。
         */
        CommandUtils.terminateProcessTree(process);
    }

    /**
     * 应用关闭：终止所有仍存活的后台进程（2026-12-06 新增）。
     *
     * <p>不加这个钩子，{@code npm run dev} / {@code spring-boot:run} 这类后台服务会在应用退出后
     * 继续运行：端口一直占着、{@code .m2} / {@code node_modules} 上的文件锁还在，用户下次启动
     * 或构建会撞上「端口占用 / 另一个进程正在使用」，而界面上已经看不到它们了。</p>
     */
    @jakarta.annotation.PreDestroy
    public void shutdown() {
        int alive = 0;
        for (ServiceInfo info : SERVICES.values()) {
            if (info.isAlive()) {
                terminateTree(info.process);
                alive++;
            }
        }
        SERVICES.clear();
        if (alive > 0) {
            log.info("应用关闭：已终止 {} 个仍在运行的后台进程", alive);
        }
    }

    private void cleanupFinishedServices() {
        /*
          注意语义变化：不能再「把已结束的直接删掉」。
          长任务（编译 / 下载）跑完后，模型往往还要 logs 回看失败原因、或 wait 拿退出码；
          直接删会导致「刚跑完就查不到」。现在只清理超过 TASK_RETAIN_MS（30 分钟）的。
        */
        cleanupExpiredTasks();
    }

    /** 运行中的「长期服务」数量（不含一次性长任务，两者池子分开计数） */
    private long getRunningCount() {
        return SERVICES.values().stream().filter(i -> !i.isTask() && i.isAlive()).count();
    }

    private void startServiceOutputReader(int sid, Process process) {
        Charset charset = CommandUtils.getProcessOutputCharset();
        Thread reader = new Thread(() -> {
            try (BufferedReader br = new BufferedReader(new InputStreamReader(process.getInputStream(), charset))) {
                String line;
                while ((line = br.readLine()) != null) {
                    ServiceInfo info = SERVICES.get(sid);
                    if (info != null) info.addOutputLine(line);
                }
            } catch (IOException e) { log.debug("服务 #{} 输出流读取结束", sid); }
            finally {
                ServiceInfo info = SERVICES.get(sid);
                if (info != null) info.markFinished();
            }
        }, "svc-output-" + sid);
        reader.setDaemon(true);
        reader.start();
    }

    /** 就绪检测硬上限（秒）：wait_for 填超大数字也不能让工具卡死几十分钟 */
    private static final int WAIT_READY_MAX_SECONDS = 120;

    private String waitForReady(int sid, String waitFor) {
        if (waitFor == null || waitFor.isBlank()) return null;
        ServiceInfo info = SERVICES.get(sid);
        if (info == null) return null;

        try {
            int s = Integer.parseInt(waitFor.trim());
            /*
              硬上限（2026-12-08 防卡死）：旧实现直接 Thread.sleep(s * 1000L)，
              wait_for 填 600 / 3000 这类数字时工具会真实睡满——用户侧表现为
              「工具执行中」长时间无响应，只能手动结束生成，不结束就卡一辈子。
              就绪等待只是辅助手段，超过 2 分钟应当直接把控制权交还。
             */
            int clamped = Math.min(Math.max(s, 0), WAIT_READY_MAX_SECONDS);
            Thread.sleep(clamped * 1000L);
            return clamped < s
                    ? "就绪等待：" + s + " 秒已按上限截断为 " + clamped + " 秒（固定延时）"
                    : "就绪等待：" + clamped + " 秒（固定延时）";
        }
        catch (NumberFormatException ignored) {}
        catch (InterruptedException e) { Thread.currentThread().interrupt(); return "就绪检测：等待被中断。"; }

        if (waitFor.startsWith("http://") || waitFor.startsWith("https://")) {
            long deadline = System.currentTimeMillis() + 60_000;
            while (System.currentTimeMillis() < deadline && info.isAlive()) {
                try { HttpURLConnection conn = (HttpURLConnection) URI.create(waitFor).toURL().openConnection();
                    conn.setConnectTimeout(2000); conn.setReadTimeout(2000); conn.setRequestMethod("GET");
                    if (conn.getResponseCode() == 200) return "就绪检测：HTTP 200（" + waitFor + "）"; }
                catch (Exception ignored) {}
                try { Thread.sleep(1000); } catch (InterruptedException e) { Thread.currentThread().interrupt(); break; }
            }
            return info.isAlive() ? "就绪检测：等待超时（" + waitFor + "）" : "就绪检测：服务已结束";
        }

        long deadline = System.currentTimeMillis() + 60_000;
        while (System.currentTimeMillis() < deadline && info.isAlive()) {
            if (info.getOutputLines().stream().anyMatch(l -> l.contains(waitFor))) return "就绪检测：输出中出现关键词「" + waitFor + "」";
            try { Thread.sleep(500); } catch (InterruptedException e) { Thread.currentThread().interrupt(); break; }
        }
        return info.isAlive() ? "就绪检测：等待关键词「" + waitFor + "」超时" : "就绪检测：服务已结束";
    }

    private String detectPorts(int sid) {
        ServiceInfo info = SERVICES.get(sid);
        if (info == null) return null;
        Set<String> ports = new LinkedHashSet<>();
        for (String line : info.getOutputLines()) {
            Matcher m = PORT_PATTERN.matcher(line);
            if (m.find()) ports.add(m.group(1));
        }
        return ports.isEmpty() ? null : "检测到端口：" + ports.stream().map(p -> "localhost:" + p).collect(Collectors.joining(", "));
    }

    private boolean needsShell(String cmd) { return SHELL_NEEDED_PATTERN.matcher(cmd).find(); }

    /**
     * 解析工作目录（相对路径按项目根展开）。
     *
     * <p><b>不限制必须在项目内</b>（2026-12-06 统一）：本产品是单机通用 Agent，工作目录只是
     * 默认值。用户说「去 D 盘那个仓库跑一下测试」时，此前这里会直接拒绝——但模型只要把切换目录
     * 写进命令串就能绕过去，于是限制只剩下摩擦：老老实实填 cwd 的模型被拦，会误以为环境不允许，
     * 白白多花一轮解释「我没有权限」，而它本来完全做得到。</p>
     *
     * <p>返回值语义：null 只表示「路径字面量无法解析成合法路径」，不再是「越界」。</p>
     */
    private Path resolveWorkDir(String cwdStr) {
        Path root = Paths.get(ProjectRootContext.get()).normalize();
        if (cwdStr == null || cwdStr.isEmpty()) return root;
        try {
            Path given = Paths.get(cwdStr);
            return given.isAbsolute() ? given.normalize() : root.resolve(cwdStr).normalize();
        } catch (RuntimeException e) {
            // 含非法字符、路径过长等：交给调用方给参数错误提示，而不是让整个工具抛异常
            return null;
        }
    }

    // ================================================================
    //                      服务信息类
    // ================================================================

    static class ServiceInfo {
        final int id; final String command; final Path workDir; final Process process;
        final long startTime; final boolean useShell;
        /** 任务类型：{@link #KIND_SERVICE}（长期服务）或 {@link #KIND_TASK}（一次性长任务） */
        final String kind;
        volatile boolean finished; volatile Integer exitCode; volatile Set<String> detectedPorts;
        /** 结束时间戳（毫秒）；未结束时为 0。用于「结束后保留 TTL 内仍可回看」的判断 */
        volatile long finishTime;
        /**
         * 最近一次产生输出的时间（毫秒）。
         * <p>wait 靠它区分「还在干活」与「卡住了」：有输出说明在推进，值得继续等；
         * 长时间无输出则不该让模型继续傻等，必须尽早把控制权交还。</p>
         */
        volatile long lastOutputTime = System.currentTimeMillis();

        private final List<String> outputLines = new LinkedList<>();
        private int totalBytes;

        ServiceInfo(int id, String command, Path workDir, Process process, long startTime, boolean useShell) {
            this(id, command, workDir, process, startTime, useShell, KIND_SERVICE);
        }

        ServiceInfo(int id, String command, Path workDir, Process process, long startTime,
                    boolean useShell, String kind) {
            this.id = id; this.command = command; this.workDir = workDir;
            this.process = process; this.startTime = startTime; this.useShell = useShell;
            this.kind = kind == null ? KIND_SERVICE : kind;
        }

        /** 是否是一次性长任务 */
        boolean isTask() { return KIND_TASK.equals(kind); }

        synchronized void addOutputLine(String line) {
            // 先打时间戳：即使下面因容量上限丢弃内容，也说明进程确实在产出
            lastOutputTime = System.currentTimeMillis();
            int lb = line.getBytes(StandardCharsets.UTF_8).length + 1;
            if (totalBytes + lb > MAX_OUTPUT_BYTES) return;
            outputLines.add(line); totalBytes += lb;
            if (outputLines.size() > MAX_OUTPUT_LINES) { String removed = outputLines.remove(0); totalBytes -= removed.getBytes(StandardCharsets.UTF_8).length + 1; if (totalBytes < 0) totalBytes = 0; }
            Matcher m = PORT_PATTERN.matcher(line);
            if (m.find()) { if (detectedPorts == null) detectedPorts = new LinkedHashSet<>(); detectedPorts.add(m.group(1)); }
        }

        synchronized List<String> getOutputLines() { return new ArrayList<>(outputLines); }
        synchronized List<String> getOutputTail(int n) {
            if (outputLines.isEmpty()) return List.of();
            return new ArrayList<>(outputLines.subList(Math.max(0, outputLines.size() - n), outputLines.size()));
        }
        synchronized int getOutputLineCount() { return outputLines.size(); }
        boolean isAlive() { return !finished && process.isAlive(); }
        void markFinished() {
            finished = true;
            finishTime = System.currentTimeMillis();
            /*
              退出码可能晚于输出流 EOF 就绪（macOS 上稳定复现，2026-12-07）。

              <p>读取线程读到 EOF 时调用本方法，但 macOS 上「管道关闭」会早于 JDK 采集到
              子进程退出码；此时 exitValue() 抛 IllegalThreadStateException。旧实现直接把它
              catch 成 -1 并永久缓存，于是 echo 这种秒退命令也会报「退出码：-1」
              （macOS arm64 CI 的 ToolTest T1.1 因此必然失败；Linux/Windows 时序不同不触发）。</p>

              <p>正确做法：取不到就限时等一次真实退出；仍取不到时留空（null），
              由 exitValue() 在读结果时再试，绝不把「还没取到」固化成 -1。</p>
             */
            exitCode = resolveExitCodeQuietly(process);
            /*
              延迟清理：结束后保留 TASK_RETAIN_MS（30 分钟）再移除。
              为什么从 5 分钟延长到 30 分钟：长任务（编译 / 下载依赖）跑完后，模型往往还要
              logs 回看失败原因；5 分钟内如果模型先去做了别的事，回来就查不到了。
            */
            Thread cleanupThread = new Thread(() -> {
                try { Thread.sleep(TASK_RETAIN_MS); } catch (InterruptedException e) { return; }
                SERVICES.remove(id);
                log.debug("自动清理已结束的任务 #{}（{}）", id, kind);
            }, "svc-cleanup-" + id);
            cleanupThread.setDaemon(true);
            cleanupThread.start();
        }
        int exitValue() {
            if (exitCode != null) return exitCode;
            Integer resolved = resolveExitCodeQuietly(process);
            return resolved == null ? -1 : resolved;
        }

        /**
         * 取子进程退出码：已退出立即取；未就绪时限时等一次（最多 2 秒），仍取不到返回 null。
         *
         * <p>返回 null 而不是 -1：-1 是合法退出码的语义空白，把「还没取到」与「真失败」
         * 混在一起会让上层误判（macOS 的 EOF 竞态就是这么把成功命令判成失败的）。</p>
         */
        private static Integer resolveExitCodeQuietly(Process target) {
            try {
                return target.exitValue();
            } catch (IllegalThreadStateException e) {
                try {
                    return target.waitFor(2, TimeUnit.SECONDS) ? target.exitValue() : null;
                } catch (InterruptedException ie) {
                    Thread.currentThread().interrupt();
                    return null;
                } catch (IllegalThreadStateException still) {
                    return null;
                }
            }
        }
    }
}
