package com.example.agentdeepseek.tool.support;

import com.example.agentdeepseek.tool.support.ShellDiscoveryService.ShellInfo;
import com.example.agentdeepseek.tool.support.ShellDiscoveryService.ShellType;
import jakarta.annotation.PostConstruct;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * 命令执行环境卡 —— 把当前机器的 shell 语义压缩成一段固定文本，
 * 由命令工具拼接到描述末尾，让模型在写命令前就知道当前环境与限制。
 *
 * <p><b>为什么必须缓存：</b>工具描述随每轮请求发送，是 prompt 的稳定前缀。
 * 内容一旦变化（时间戳、随机顺序、动态数值），整个 tools 前缀的 prompt cache 就会失效，
 * 每轮都要全价重算。因此只在启动时探测一次，之后永远返回同一个字符串。</p>
 *
 * <p><b>为什么放在工具描述而不是系统提示：</b>环境信息只在「写命令」这个决策点有用，
 * 放在命令工具自己的描述里最贴近决策点，也不会给其他工具的对话增加无关 token。</p>
 */
@Slf4j
@Service
public class CommandEnvironmentService {

    private final ShellDiscoveryService shellDiscovery;

    /** 启动时生成一次，之后只读；volatile 保证多线程可见性 */
    private volatile String environmentCard = "";

    public CommandEnvironmentService(ShellDiscoveryService shellDiscovery) {
        this.shellDiscovery = shellDiscovery;
    }

    @PostConstruct
    public void init() {
        // 非 Spring 场景（手动 new）时 Shell 服务可能尚未初始化，这里兜底
        if (shellDiscovery.getShell() == null) {
            shellDiscovery.init();
        }
        this.environmentCard = buildCard();
        log.info("命令环境卡生成完成：{} 字符", environmentCard.length());
    }

    /**
     * 返回固定不变的环境卡文本（会话内不会变化，保证 prompt 前缀稳定）。
     */
    public String getCard() {
        return environmentCard;
    }

    /**
     * 非 Spring 场景（main 自检测试）的构造入口。
     */
    public static CommandEnvironmentService createStandalone() {
        ShellDiscoveryService shell = new ShellDiscoveryService();
        shell.init();
        CommandEnvironmentService service = new CommandEnvironmentService(shell);
        service.init();
        return service;
    }

    private String buildCard() {
        ShellInfo shell = shellDiscovery.getShell();
        boolean windows = isWindows();

        StringBuilder sb = new StringBuilder(512);
        sb.append("【当前执行环境（自动探测，会话内固定）】\n");
        sb.append("- 系统：").append(osName())
                .append(" / 命令解释器：").append(shellLabel(shell)).append('\n');
        sb.append("- 命令链：").append(chainRule(shell.type)).append('\n');
        sb.append("- 变量语法：").append(variableRule(shell.type)).append('\n');

        if (windows) {
            sb.append("- 本地命令：").append(availableCommands(true)).append('\n');
            sb.append("- 路径：含空格或中文必须单独加引号\n");
            sb.append("- 多段命令：用单独的 & 串联会被识别并降级到 cmd 顺序执行（命令需 cmd 兼容）；含 ; 或引号嵌套复杂时，先写成 .ps1/.bat 脚本文件再执行，不要内联\n");
        } else {
            sb.append("- 本地命令：").append(availableCommands(false)).append('\n');
            sb.append("- 路径：含空格或中文必须单独加引号\n");
        }
        sb.append("- 远程执行：本地写脚本 → 上传 → 远端执行，命令行不留管道和重定向");
        return sb.toString();
    }

    private static String osName() {
        String name = System.getProperty("os.name", "未知");
        String version = System.getProperty("os.version", "");
        return version.isEmpty() ? name : name + " " + version;
    }

    private static String shellLabel(ShellInfo shell) {
        return switch (shell.type) {
            case PWSH -> "PowerShell 7+（pwsh.exe）";
            case POWERSHELL_LEGACY -> "PowerShell 5.1（powershell.exe）";
            case BASH -> isWindows() ? "Git Bash（bash.exe）" : "bash";
            case ZSH -> "zsh";
            case CMD -> "cmd.exe";
            case SH -> "sh";
        };
    }

    private static String chainRule(ShellType type) {
        return switch (type) {
            case PWSH -> "支持 && 和 ||；单独 & 是调用运算符，会作为命令链降级到 cmd 执行；管道按 PowerShell 语义";
            case POWERSHELL_LEGACY -> "不支持 &&、||（单独 & 是调用运算符）；这三种会自动降级到 cmd 执行（cmd 语义，可以依赖，但命令里别混用 PowerShell 专有语法）；管道按 PowerShell 语义";
            case CMD -> "支持 && 和 ||；管道按 cmd 语义";
            case BASH, ZSH, SH -> "支持 &&、||、管道";
        };
    }

    private static String variableRule(ShellType type) {
        return switch (type) {
            case PWSH, POWERSHELL_LEGACY -> "$env:NAME（不是 %NAME%）";
            case CMD -> "%NAME%（不是 $env:NAME）";
            case BASH, ZSH, SH -> "$NAME";
        };
    }

    /**
     * 探测常用 Unix 命令是否存在（Windows 上可能通过 Git Bash / win32 版本提供）。
     * 只报告探测结果，不做假设；精简容器里缺 awk/sed 时不会误报。
     */
    private static String availableCommands(boolean windows) {
        List<String> present = new ArrayList<>();
        List<String> missing = new ArrayList<>();
        for (String cmd : List.of("grep", "head", "awk", "sed")) {
            String executable = windows ? cmd + ".exe" : cmd;
            if (ShellDiscoveryService.findInPath(executable) != null) {
                present.add(cmd);
            } else {
                missing.add(cmd);
            }
        }
        StringBuilder sb = new StringBuilder();
        if (windows) {
            sb.append("cmd、powershell 可用");
        }
        if (!present.isEmpty()) {
            if (sb.length() > 0) {
                sb.append("；");
            }
            sb.append(String.join("、", present)).append(" 可用");
        }
        if (!missing.isEmpty()) {
            if (sb.length() > 0) {
                sb.append("；");
            }
            sb.append(String.join("、", missing)).append(" 不可用");
        }
        if (sb.length() == 0) {
            sb.append("常用 Unix 命令探测失败，按最小可用集处理");
        }
        return sb.toString();
    }

    private static boolean isWindows() {
        // 用 startsWith 而非 contains：避免 "Darwin"（macOS 的 JVM 实现可能上报）被误判为 Windows
        return System.getProperty("os.name", "").toLowerCase(Locale.ROOT).startsWith("windows");
    }
}
