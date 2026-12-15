package com.example.agentdeepseek.tool.support;

import com.example.agentdeepseek.util.CommandUtils;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import jakarta.annotation.PostConstruct;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.List;
import java.util.Locale;

/**
 * Shell 自动发现服务 —— 替代固定 cmd /c / sh -c
 * <p>
 * 检测当前系统上可用的最佳 Shell，并为给定命令生成合适的参数。
 * <p>
 * 发现优先级：
 *   Windows: pwsh (PS 7) → powershell (PS 5.1) → bash (Git) → cmd
 *   Unix:    $SHELL → zsh → bash → sh
 * <p>
 * <b>兼容性说明：</b>
 * <ul>
 *   <li>PowerShell 7 (pwsh.exe) 支持 && / ||，但单独 & 是调用运算符，需降级 cmd</li>
 *   <li>PowerShell 5.1 (powershell.exe) 不支持命令链（&& / || / 单独 &），自动降级为 cmd</li>
 *   <li>Bash/Zsh 不使用 -l (login shell)，避免加载用户配置文件带来的性能开销</li>
 * </ul>
 */
@Slf4j
@Service
public class ShellDiscoveryService {

    private ShellInfo detectedShell;

    @PostConstruct
    public void init() {
        detectedShell = discover();
        log.info("Shell 自动发现: {} ({})", detectedShell.name, detectedShell.path);
    }

    /**
     * 返回当前检测到的 Shell 信息
     */
    public ShellInfo getShell() {
        return detectedShell;
    }

    /**
     * 为给定的命令生成 Shell 包装参数列表（含工作目录切换）
     *
     * @param command          要执行的命令字符串
     * @param workingDirectory 工作目录（可为 null）
     * @return 适合 ProcessBuilder 的命令列表
     */
    public List<String> wrap(String command, String workingDirectory) {
        return detectedShell.buildCommand(command, workingDirectory);
    }

    // ===== 发现逻辑 =====

    private ShellInfo discover() {
        if (isWindows()) {
            // 1) pwsh.exe — PowerShell 7+（完整支持 && ||）
            String pwshPath = findInPath("pwsh.exe");
            if (pwshPath != null) {
                return new ShellInfo("pwsh", pwshPath, ShellType.PWSH);
            }
            // 2) powershell.exe — Windows PowerShell 5.1（不支持 && ||）
            String psPath = findInPath("powershell.exe");
            if (psPath != null) {
                return new ShellInfo("powershell", psPath, ShellType.POWERSHELL_LEGACY);
            }
            // 3) Git Bash
            String gitBash = findGitBash();
            if (gitBash != null) {
                return new ShellInfo("bash", gitBash, ShellType.BASH);
            }
            // 4) 兜底 cmd
            return new ShellInfo("cmd", "cmd.exe", ShellType.CMD);
        } else {
            // Unix：优先 $SHELL 环境变量
            String shellEnv = System.getenv("SHELL");
            if (shellEnv != null && !shellEnv.isEmpty()) {
                Path p = Paths.get(shellEnv);
                if (Files.exists(p) && Files.isExecutable(p)) {
                    String name = p.getFileName().toString();
                    return new ShellInfo(name, shellEnv, classifyUnix(name));
                }
            }
            // 按优先级检测常见 Shell
            for (String candidate : List.of("/bin/zsh", "/bin/bash", "/bin/sh")) {
                Path p = Paths.get(candidate);
                if (Files.exists(p) && Files.isExecutable(p)) {
                    String name = p.getFileName().toString();
                    return new ShellInfo(name, candidate, classifyUnix(name));
                }
            }
            // 绝对兜底
            return new ShellInfo("sh", "/bin/sh", ShellType.SH);
        }
    }

    // ===== 辅助 =====

    private static boolean isWindows() {
        // 用 startsWith 而非 contains：避免 "Darwin"（macOS 的 JVM 实现可能上报）被误判为 Windows
        return System.getProperty("os.name", "").toLowerCase(Locale.ROOT).startsWith("windows");
    }

    /**
     * 在 PATH 中搜索可执行文件。
     * Windows 上 {@link Files#isExecutable(Path)} 行为不可靠（几乎总是返回 true），
     * 因此 Windows 下仅检查文件是否存在。
     *
     * <p>公开为静态工具方法：命令环境卡需要复用同一套 PATH 探测逻辑，
     * 避免在别处再写一份不一致的实现。</p>
     */
    public static String findInPath(String executable) {
        String pathEnv = System.getenv("PATH");
        if (pathEnv == null) return null;
        String[] dirs = pathEnv.split(isWindows() ? ";" : ":");
        for (String dir : dirs) {
            Path full = Paths.get(dir, executable);
            if (isWindows()) {
                if (Files.exists(full)) return full.toString();
            } else {
                if (Files.exists(full) && Files.isExecutable(full)) return full.toString();
            }
        }
        return null;
    }

    private static String findGitBash() {
        String[] candidates = {
                "C:\\Program Files\\Git\\bin\\bash.exe",
                "C:\\Program Files (x86)\\Git\\bin\\bash.exe",
                System.getenv("LOCALAPPDATA") + "\\Programs\\Git\\bin\\bash.exe",
        };
        for (String c : candidates) {
            if (c != null && Files.exists(Paths.get(c))) return c;
        }
        return findInPath("bash.exe");
    }

    private static ShellType classifyUnix(String name) {
        if (name == null) return ShellType.SH;
        return switch (name) {
            case "zsh" -> ShellType.ZSH;
            case "bash" -> ShellType.BASH;
            default -> ShellType.SH;
        };
    }

    /**
     * 转义字符串使其安全嵌入 Bash/Zsh 双引号字符串。
     * 在双引号内需要转义的字符：\、"、$、`
     */
    static String escapeBashDq(String s) {
        if (s == null || s.isEmpty()) return s;
        return s.replace("\\", "\\\\")
                .replace("\"", "\\\"")
                .replace("$", "\\$")
                .replace("`", "\\`");
    }

    // ===== 内部类型 =====

    public enum ShellType {
        /** PowerShell 7+ (pwsh.exe) — 完整支持 && || */
        PWSH,
        /** Windows PowerShell 5.1 (powershell.exe) — 不支持 && || */
        POWERSHELL_LEGACY,
        /** Git Bash / Linux bash */
        BASH,
        /** Zsh (macOS/Linux) */
        ZSH,
        /** Windows 命令提示符 */
        CMD,
        /** 通用 POSIX sh */
        SH
    }

    public static class ShellInfo {
        public final String name;
        public final String path;
        public final ShellType type;

        ShellInfo(String name, String path, ShellType type) {
            this.name = name;
            this.path = path;
            this.type = type;
        }

        /**
         * 按 Shell 类型生成命令列表。
         * <ul>
         *   <li>PWSH / POWERSHELL_LEGACY: -NoLogo -NoProfile -NonInteractive -Command "..."</li>
         *   <li>POWERSHELL_LEGACY + 命令链（&& / || / 单独 &）: 自动降级为 cmd /c</li>
         *   <li>BASH / ZSH: -c "cd DIR && cmd"</li>
         *   <li>CMD: /c "cd /d DIR && cmd"（UNC 路径自动用 pushd）</li>
         * </ul>
         * 所有路径参数均做安全转义，防止注入。
         */
        List<String> buildCommand(String cmd, String workDir) {
            String dir = (workDir != null && !workDir.isEmpty()) ? workDir : "";

            // 显式 cmd /c：直接交 cmd.exe，避免 PowerShell 二次解析引号
            if (CommandUtils.isWindows()) {
                String cmdPayload = CommandUtils.explicitCmdPayload(cmd);
                if (cmdPayload != null) {
                    return CommandUtils.buildCmdCommand(cmdPayload, dir);
                }
                // 裸批处理脚本（bare.bat / mvnw）：PowerShell 不搜 cwd，直接走 cmd
                if (CommandUtils.isBareLocalBatchScript(cmd, dir)) {
                    return CommandUtils.buildCmdCommand(cmd, dir);
                }
                // 批处理脚本 + -Dk=v：PowerShell 会拆参数，直接走 cmd
                if (CommandUtils.requiresCmdForBatchArgs(cmd, dir)) {
                    return CommandUtils.buildCmdCommand(cmd, dir);
                }
            }

            return switch (type) {
                case PWSH -> {
                    // PowerShell 的 & 是调用运算符；单独 & 作为命令链时降级 cmd
                    if (CommandUtils.containsSingleAmpersandChain(cmd)) {
                        yield CommandUtils.buildCmdCommand(cmd, dir);
                    }
                    if (!dir.isEmpty()) {
                        // 转义单引号（PowerShell 中 ' → ''）
                        String safeDir = dir.replace("'", "''");
                        yield List.of(path, "-NoLogo", "-NoProfile", "-NonInteractive",
                                "-Command", "Set-Location -LiteralPath '" + safeDir + "'; " + cmd);
                    }
                    yield List.of(path, "-NoLogo", "-NoProfile", "-NonInteractive", "-Command", cmd);
                }
                case POWERSHELL_LEGACY -> {
                    // PowerShell 5.1 不支持命令链（&& / || / 单独 &），命中则降级为 cmd
                    if (CommandUtils.containsShellChain(cmd)) {
                        log.debug("PowerShell 5.1 不支持命令链，降级为 cmd 执行: {}", cmd);
                        yield CommandUtils.buildCmdCommand(cmd, dir);
                    }
                    // 无命令链，正常用 PowerShell 执行
                    if (!dir.isEmpty()) {
                        String safeDir = dir.replace("'", "''");
                        yield List.of(path, "-NoLogo", "-NoProfile", "-NonInteractive",
                                "-Command", "Set-Location -LiteralPath '" + safeDir + "'; " + cmd);
                    }
                    yield List.of(path, "-NoLogo", "-NoProfile", "-NonInteractive", "-Command", cmd);
                }
                case BASH, ZSH -> {
                    // 不用 -l (login shell)，避免加载 .bashrc/.profile 带来的 1~3s 启动延迟
                    if (!dir.isEmpty()) {
                        String safeDir = escapeBashDq(dir);
                        yield List.of(path, "-c", "cd \"" + safeDir + "\" && " + cmd);
                    }
                    yield List.of(path, "-c", cmd);
                }
                case CMD -> {
                    yield CommandUtils.buildCmdCommand(cmd, dir);
                }
                case SH -> {
                    if (!dir.isEmpty()) {
                        String safeDir = escapeBashDq(dir);
                        yield List.of(path, "-c", "cd \"" + safeDir + "\" && " + cmd);
                    }
                    yield List.of(path, "-c", cmd);
                }
            };
        }

        @Override
        public String toString() {
            return path + " (" + type + ")";
        }
    }
}
