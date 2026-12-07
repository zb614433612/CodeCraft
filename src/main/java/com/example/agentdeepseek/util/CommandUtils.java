package com.example.agentdeepseek.util;

import lombok.extern.slf4j.Slf4j;

import java.io.BufferedReader;
import java.io.File;
import java.io.InputStreamReader;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * 命令行工具公用方法
 * <p>
 * 核心改进：通过系统 Shell 执行命令，支持管道、重定向、环境变量等 Shell 特性。
 * 提供预检、编码检测等辅助功能。
 * <p>
 * <b>兼容性说明：</b>
 * <ul>
 *   <li>PowerShell 7 (pwsh.exe)：完整支持 &&/|| 命令链</li>
 *   <li>PowerShell 5.1 (powershell.exe)：不支持 &&/||，检测到命令链自动降级为 cmd</li>
 *   <li>Bash/Zsh 不使用 -l (login shell)，避免加载 .bashrc 带来的 1~3s 启动延迟</li>
 *   <li>所有路径参数做安全转义（单引号/双引号/反斜杠）防止注入和解析异常</li>
 * </ul>
 */
@Slf4j
public class CommandUtils {

    /**
     * 构建 Shell 包装命令，自动发现最佳可用 Shell
     * <p>
     * Windows: pwsh (PS 7) &rarr; powershell (PS 5.1) &rarr; Git Bash &rarr; cmd
     * Unix:    $SHELL &rarr; zsh &rarr; bash &rarr; sh
     *
     * @param command 原始命令字符串（如 "mvn compile | grep error"）
     * @return 适合 ProcessBuilder 的命令列表
     */
    public static List<String> buildShellCommand(String command) {
        return buildShellCommand(command, null);
    }

    /**
     * 构建 Shell 包装命令（含工作目录切换），自动发现最佳可用 Shell
     *
     * @param command          原始命令字符串
     * @param workingDirectory 工作目录（可为 null）
     * @return 适合 ProcessBuilder 的命令列表
     */
    public static List<String> buildShellCommand(String command, String workingDirectory) {
        if (isWindows()) {
            /*
              显式 cmd /c 直通（2026-12-07 修）：
              以前 cmd /c "..." 会被再包一层 PowerShell，PowerShell 5.1 会二次解析引号
              （\" 被吞、& 被当运算符），SSH / kubectl 这类多层引号命令直接失败。
              既然作者已显式指定 cmd，就直接交给 cmd.exe，保持原始字符串不做任何改写。
             */
            String cmdPayload = explicitCmdPayload(command);
            if (cmdPayload != null) {
                log.debug("显式 cmd /c，直通 cmd.exe: {}", command);
                return buildCmdCommand(cmdPayload, workingDirectory);
            }
            // 1) pwsh.exe — PowerShell 7+（支持 && / ||，但单独 & 仍是调用运算符）
            if (requiresCmdForBatchArgs(command, workingDirectory)) {
                log.debug("批处理脚本含 -Dk=v 参数，直通 cmd 执行: {}", command);
                return buildCmdCommand(command, workingDirectory);
            }
            String pwsh = findShellInPath("pwsh.exe");
            if (pwsh != null) {
                if (containsSingleAmpersandChain(command)) {
                    log.debug("PowerShell 不支持单独 & 作为命令链，降级 cmd 执行: {}", command);
                    return buildCmdCommand(command, workingDirectory);
                }
                return psWrap(pwsh, command, workingDirectory);
            }
            // 2) powershell.exe — Windows PowerShell 5.1（不支持 && / || / 单独 &）
            String powershell = findShellInPath("powershell.exe");
            if (powershell != null) {
                if (containsShellChain(command)) {
                    log.debug("PowerShell 5.1 不支持命令链，降级 cmd 执行: {}", command);
                    return buildCmdCommand(command, workingDirectory);
                }
                return psWrap(powershell, command, workingDirectory);
            }
            // 3) Git Bash
            String bash = findGitBashPath();
            if (bash != null) {
                return bashWrap(bash, command, workingDirectory);
            }
            // 4) 兜底 cmd
            return buildCmdCommand(command, workingDirectory);
        } else {
            // Unix: $SHELL → zsh → bash → sh
            String shellEnv = System.getenv("SHELL");
            if (shellEnv != null && !shellEnv.isEmpty()) {
                Path p = Paths.get(shellEnv);
                if (Files.exists(p) && Files.isExecutable(p)) {
                    String name = p.getFileName().toString();
                    if ("zsh".equals(name) || "bash".equals(name)) {
                        return bashWrap(shellEnv, command, workingDirectory);
                    }
                    return shWrap(shellEnv, command, workingDirectory);
                }
            }
            for (String candidate : List.of("/bin/zsh", "/bin/bash")) {
                Path p = Paths.get(candidate);
                if (Files.exists(p) && Files.isExecutable(p)) {
                    return bashWrap(candidate, command, workingDirectory);
                }
            }
            return shWrap("/bin/sh", command, workingDirectory);
        }
    }

    // ===== Shell 包装方法 =====

    /**
     * PowerShell 7+ / Windows PowerShell 5.1 包装（无命令链时使用）。
     * 单引号 `'` 转义为 `''`（PowerShell 语法），防止路径注入。
     */
    private static List<String> psWrap(String shell, String cmd, String dir) {
        if (dir != null && !dir.isEmpty()) {
            String d = dir.replace("'", "''");
            return List.of(shell, "-NoLogo", "-NoProfile", "-NonInteractive",
                    "-Command", "Set-Location -LiteralPath '" + d + "'; " + cmd);
        }
        return List.of(shell, "-NoLogo", "-NoProfile", "-NonInteractive", "-Command", cmd);
    }

    /**
     * Bash / Zsh 包装。
     * 不使用 -l (login shell)，避免加载 .bashrc/.profile 带来的性能开销。
     * 路径中的双引号 `"`、反斜杠 `\`、`$`、`` ` `` 均做转义防止注入。
     */
    private static List<String> bashWrap(String shell, String cmd, String dir) {
        if (dir != null && !dir.isEmpty()) {
            String d = escapeBashDq(dir);
            return List.of(shell, "-c", "cd \"" + d + "\" && " + cmd);
        }
        return List.of(shell, "-c", cmd);
    }

    /**
     * 通用 POSIX sh 包装。
     */
    private static List<String> shWrap(String shell, String cmd, String dir) {
        if (dir != null && !dir.isEmpty()) {
            String d = escapeBashDq(dir);
            return List.of(shell, "-c", "cd \"" + d + "\" && " + cmd);
        }
        return List.of(shell, "-c", cmd);
    }

    /**
     * Windows CMD 包装。
     * <ul>
     *   <li>普通路径使用 cd /d 切换驱动器+目录</li>
     *   <li>UNC 路径（\\server\share）cd /d 不支持，改用 pushd</li>
     *   <li>路径中的双引号 `"` 转义为 `""`（CMD 语法）</li>
     * </ul>
     */
    public static List<String> buildCmdCommand(String cmd, String dir) {
        String normalized = normalizeFirstBatchPath(cmd);
        if (dir != null && !dir.isEmpty()) {
            String d = dir.replace("\"", "\"\"");
            if (d.startsWith("\\\\")) {
                return List.of("cmd.exe", "/c", "pushd \"" + d + "\" && " + normalized);
            }
            return List.of("cmd.exe", "/c", "cd /d \"" + d + "\" && " + normalized);
        }
        return List.of("cmd.exe", "/c", normalized);
    }

    /**
     * 首个 token 是批处理路径时，把正斜杠统一成反斜杠。
     *
     * <p>cmd 对 {@code sub/foo.bat} 这种正斜杠相对路径解析不可靠（实测会被当成
     * {@code sub} 命令 + {@code /foo.bat} 开关），但 PowerShell / Git Bash 用户
     * 习惯写正斜杠。这里只改首 token、只改以 .bat/.cmd 结尾的路径，不动参数与引号。</p>
     */
    private static String normalizeFirstBatchPath(String command) {
        if (command == null || command.isEmpty()) return command;
        int start = 0;
        while (start < command.length() && Character.isWhitespace(command.charAt(start))) start++;
        if (start >= command.length()) return command;

        boolean quoted = command.charAt(start) == '"';
        int tokenStart = quoted ? start + 1 : start;
        int tokenEnd;
        if (quoted) {
            tokenEnd = command.indexOf('"', tokenStart);
            if (tokenEnd < 0) return command;
        } else {
            tokenEnd = tokenStart;
            while (tokenEnd < command.length() && !Character.isWhitespace(command.charAt(tokenEnd))) tokenEnd++;
        }

        String token = command.substring(tokenStart, tokenEnd);
        String lower = token.toLowerCase(Locale.ROOT);
        if (!lower.endsWith(".bat") && !lower.endsWith(".cmd")) return command;
        if (!token.contains("/")) return command;

        return command.substring(0, tokenStart) + token.replace('/', '\\') + command.substring(tokenEnd);
    }

    // ===== Shell 发现辅助 =====

    /**
     * 在 PATH 中搜索 Shell 可执行文件。
     * Windows 上 {@link Files#isExecutable(Path)} 行为不可靠，
     * 因此仅检查文件是否存在。
     */
    private static String findShellInPath(String name) {
        String pathEnv = System.getenv("PATH");
        if (pathEnv == null) return null;
        for (String dir : pathEnv.split(isWindows() ? ";" : ":")) {
            if (dir.isEmpty()) continue;
            Path full = Paths.get(dir, name);
            if (isWindows()) {
                if (Files.exists(full)) return full.toString();
            } else {
                if (Files.exists(full) && Files.isExecutable(full)) return full.toString();
            }
        }
        return null;
    }

    private static String findGitBashPath() {
        for (String c : List.of(
                "C:\\Program Files\\Git\\bin\\bash.exe",
                "C:\\Program Files (x86)\\Git\\bin\\bash.exe")) {
            if (Files.exists(Paths.get(c))) return c;
        }
        String localAppData = System.getenv("LOCALAPPDATA");
        if (localAppData != null) {
            Path p = Paths.get(localAppData, "Programs", "Git", "bin", "bash.exe");
            if (Files.exists(p)) return p.toString();
        }
        return findShellInPath("bash.exe");
    }

    // ===== 转义辅助 =====

    /** 显式 cmd /c 前缀：cmd 或 cmd.exe + /c + 命令体 */
    private static final Pattern EXPLICIT_CMD_PATTERN =
            Pattern.compile("^\\s*cmd(?:\\.exe)?\\s+/[cC](?:\\s+([\\s\\S]+))?\\s*$",
                    Pattern.CASE_INSENSITIVE);

    /**
     * 提取显式 {@code cmd /c} 命令体；不是显式 cmd 调用时返回 null。
     *
     * <p>命中后不要再包 PowerShell：PowerShell 5.1 会对命令体里的 {@code \"} 与 {@code &}
     * 做二次解析，多层引号的 SSH / kubectl 命令会被拆坏。</p>
     */
    public static String explicitCmdPayload(String command) {
        if (command == null) return null;
        Matcher matcher = EXPLICIT_CMD_PATTERN.matcher(command);
        if (!matcher.matches()) return null;
        String payload = matcher.group(1);
        if (payload == null) return null;
        payload = payload.trim();
        return payload.isEmpty() ? null : payload;
    }

    /**
     * 检测命令是否包含 cmd 的命令链（&&、|| 或单独的 &）。
     * PowerShell 5.1 不支持这些操作符，命中时必须降级为 cmd 执行。
     *
     * <p>与旧实现「全文 contains」不同：这里跳过引号内的内容，
     * 并且只把<b>前后都有空白的单独 &</b>当作命令链 —— 避免把
     * {@code curl "https://x?a=1&b=2"}、{@code echo "a && b"} 误判成命令链。</p>
     */
    public static boolean containsShellChain(String command) {
        if (command == null || command.isEmpty()) return false;
        return scanUnquoted(command, (text, i) -> {
            char c = text.charAt(i);
            if (c == '|') return i + 1 < text.length() && text.charAt(i + 1) == '|';
            if (c == '&') {
                if (i + 1 < text.length() && text.charAt(i + 1) == '&') return true;
                return isStandaloneAmpersand(text, i);
            }
            return false;
        });
    }

    /**
     * 只检测「单独的 &」命令链（不含 && / ||）。
     * PowerShell 7 虽支持 && / ||，但单独 & 是调用运算符，同样需要降级 cmd。
     */
    public static boolean containsSingleAmpersandChain(String command) {
        if (command == null || command.isEmpty()) return false;
        return scanUnquoted(command, (text, i) ->
                text.charAt(i) == '&'
                        && !(i + 1 < text.length() && text.charAt(i + 1) == '&')
                        && isStandaloneAmpersand(text, i));
    }

    /** 跳过单/双引号内容扫描，命中 predicate 即返回 true */
    private static boolean scanUnquoted(String text, java.util.function.BiPredicate<String, Integer> predicate) {
        boolean inSingleQuote = false;
        boolean inDoubleQuote = false;
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c == '\'' && !inDoubleQuote) {
                inSingleQuote = !inSingleQuote;
                continue;
            }
            if (c == '"' && !inSingleQuote) {
                inDoubleQuote = !inDoubleQuote;
                continue;
            }
            if (inSingleQuote || inDoubleQuote) continue;
            if (predicate.test(text, i)) return true;
        }
        return false;
    }

    /**
     * 单独 & 是否是 cmd 的顺序链分隔符：
     * <ul>
     *   <li>{@code cmd1 & cmd2} → 是（前后空白，前一个非空白字符是普通 token 结尾）</li>
     *   <li>{@code & "C:/App/app.exe"} / {@code ; & "C:/App/app.exe"} → 否（PowerShell 调用运算符）</li>
     *   <li>{@code echo A&B} → 否（保守处理；没有空白包围，可能是 URL 参数）</li>
     * </ul>
     */
    private static boolean isStandaloneAmpersand(String text, int index) {
        if (index <= 0 || index >= text.length() - 1) return false;
        if (!Character.isWhitespace(text.charAt(index - 1)) || !Character.isWhitespace(text.charAt(index + 1))) {
            return false;
        }
        int prev = index - 1;
        while (prev >= 0 && Character.isWhitespace(text.charAt(prev))) prev--;
        if (prev < 0) return false;
        char p = text.charAt(prev);
        return p != ';' && p != '|' && p != '(' && p != '{' && p != '=';
    }

    /** 批处理脚本里的 -Dkey=value / -Pkey=value 参数（PowerShell 调 .cmd/.bat 会拆开） */
    private static final Pattern BATCH_PROPERTY_ARG =
            Pattern.compile("^-[A-Za-z][A-Za-z0-9_.-]*=.*$");

    /**
     * 批处理脚本 + {@code -Dkey=value} 参数必须走 cmd。
     *
     * <p>PowerShell 5.1 调用 {@code .cmd/.bat} 时会把 {@code -Dexec.mainClass=abc}
     * 拆成 {@code -Dexec} 和 {@code .mainClass=abc}（参数探针 {@code %*} 实测），
     * Maven 因此把后半截当成 lifecycle phase；原生 exe（如 {@code java -Dfoo=bar}）不受影响。
     * 这里只针对「首个 token 是批处理脚本且后续参数含 -Xk=v」的窄场景，避免把
     * npm 等批处理包装命令整体切到 cmd 而破坏 PowerShell 语法。</p>
     */
    public static boolean requiresCmdForBatchArgs(String command, String workingDirectory) {
        if (!isWindows() || command == null || command.isBlank()) return false;
        List<String> tokens = tokenize(command);
        if (tokens.isEmpty() || !isBatchScript(tokens.get(0), workingDirectory)) return false;
        for (int i = 1; i < tokens.size(); i++) {
            if (BATCH_PROPERTY_ARG.matcher(tokens.get(i)).matches()) return true;
        }
        return false;
    }

    /**
     * 首个 token 是否是「工作目录下的裸批处理脚本」（不含路径分隔符）。
     *
     * <p>PowerShell 不会从 cwd 直接执行裸脚本名（实测 {@code powershell -Command "bare.bat"}
     * 报 CommandNotFoundException，必须写 {@code .\bare.bat}），而 cmd 会按 cwd + PATHEXT 查找。
     * 这类裸命令直接走 cmd；显式路径（{@code sub/foo.bat}、{@code .\foo.bat}）PowerShell 能执行，
     * 保持原 Shell 不动。</p>
     */
    public static boolean isBareLocalBatchScript(String command, String workingDirectory) {
        if (!isWindows() || command == null || command.isBlank()) return false;
        List<String> tokens = tokenize(command);
        if (tokens.isEmpty()) return false;
        String first = tokens.get(0);
        if (first.contains("/") || first.contains("\\")) return false;
        Path resolved = resolveLocalBatchPath(first, workingDirectory);
        if (resolved == null) return false;
        String resolvedLower = resolved.getFileName().toString().toLowerCase(Locale.ROOT);
        return resolvedLower.endsWith(".bat") || resolvedLower.endsWith(".cmd");
    }

    /**
     * 在命令工作目录下解析裸脚本：先查同名文件，再按 Windows 的 PATHEXT 习惯补
     * .bat/.cmd（如 mvnw → mvnw.bat）。
     */
    private static Path resolveLocalBatchPath(String token, String workingDirectory) {
        if (workingDirectory == null || workingDirectory.isEmpty()) return null;
        try {
            Path dir = Paths.get(workingDirectory);
            for (String ext : List.of(".bat", ".cmd")) {
                Path p = dir.resolve(token + ext);
                if (Files.isRegularFile(p)) return p;
            }
            Path direct = dir.resolve(token);
            if (Files.isRegularFile(direct)) return direct;
            return null;
        } catch (RuntimeException e) {
            return null;
        }
    }

    /** 首个 token 是否指向 .bat/.cmd（含 PATH 中的 mvn.cmd、项目根下的 mvnw.cmd 等） */
    private static boolean isBatchScript(String token, String workingDirectory) {
        if (token == null || token.isEmpty()) return false;
        String lower = token.toLowerCase(Locale.ROOT);
        if (lower.endsWith(".bat") || lower.endsWith(".cmd")) return true;
        if (token.contains("/") || token.contains("\\")) return false;

        String resolved = findExecutableInPath(token);
        if (resolved != null) {
            String resolvedLower = resolved.toLowerCase(Locale.ROOT);
            if (resolvedLower.endsWith(".bat") || resolvedLower.endsWith(".cmd")) return true;
        }
        if (workingDirectory != null && !workingDirectory.isEmpty()) {
            try {
                Path dir = Paths.get(workingDirectory);
                for (String ext : List.of(".bat", ".cmd")) {
                    if (Files.exists(dir.resolve(token + ext))) return true;
                }
            } catch (RuntimeException ignored) {
                // 工作目录非法时交给后续执行阶段报错，这里只做能力判断
            }
        }
        return false;
    }

    /**
     * 转义字符串使其安全嵌入 Bash/Zsh 双引号字符串。
     * 在双引号内需转义：\、"、$、`（反引号用于命令替换）
     */
    static String escapeBashDq(String s) {
        if (s == null || s.isEmpty()) return s;
        return s.replace("\\", "\\\\")
                .replace("\"", "\\\"")
                .replace("$", "\\$")
                .replace("`", "\\`");
    }

    // ===== 可执行文件检查 =====

    /**
     * 检查命令是否可以执行的最外层（用于快速失败反馈）
     * <p>
     * 提取命令的第一个 token 作为可执行文件名，在 PATH 中搜索。
     * 仅在命令看起来不包含特殊字符（无管道、重定向等）时有效。
     * 有 Shell 包装时此检查作为辅助提示，不阻塞执行（Shell 自己也会报错）。
     *
     * @param command 命令字符串
     * @return 如果可执行文件未找到，返回友好的错误描述；找到则返回 null
     */
    public static String checkExecutableExists(String command) {
        return checkExecutableExists(command, null);
    }

    /**
     * 检查命令是否可以执行（相对路径按命令工作目录解析）。
     *
     * <p>2026-12-07 修：以前相对路径直接用 {@code Paths.get(...).toAbsolutePath()}，
     * 基准是 JVM 的工作目录（桌面端是 CodeCraft 的 runtime 目录），不是命令的 cwd。
     * 结果 {@code target/xxx.bat} 明明在项目根下，却报「文件不存在」。
     * 现在优先按 {@code workDir} 解析，未传 workDir 时才退回 JVM 当前目录。</p>
     *
     * @param command 命令字符串
     * @param workDir 命令的工作目录（可为 null）
     * @return 如果可执行文件未找到，返回友好的错误描述；找到则返回 null
     */
    public static String checkExecutableExists(String command, Path workDir) {
        if (command == null || command.isBlank()) return null;

        // 提取第一个 token（可执行文件名）
        String trimmed = command.trim();
        String firstToken = firstTokenForExecutableCheck(trimmed);
        if (firstToken == null) return null;

        // 路径形式（包含 / 或 \）→ 检查文件是否存在
        if (firstToken.contains("/") || firstToken.contains("\\")) {
            Path execPath = resolveExecutablePath(firstToken, workDir);
            if (!Files.exists(execPath)) {
                return "【文件不存在】指定的可执行文件未找到：" + execPath + "\n"
                        + "【建议】1. 确认文件路径拼写正确（区分大小写）。\n"
                        + "  2. 确认文件确实存在于该位置：ls -la " + execPath + "\n"
                        + "  3. 如果在子目录中，使用正确的相对路径，如 \"./subdir/tool\"。";
            }
            return null;
        }

        // 内置命令或别名 → 跳过检查（由 Shell 处理）
        if (isBuiltinCommand(firstToken)) return null;

        // 裸文件名：Windows 会先搜 cwd；workDir 下存在同名文件（含 PATHEXT 常见后缀）就直接放行
        if (isWindows() && workDir != null) {
            for (String candidate : List.of(firstToken, firstToken + ".bat", firstToken + ".cmd", firstToken + ".exe")) {
                if (Files.isRegularFile(workDir.resolve(candidate))) return null;
            }
        }

        // 在 PATH 中搜索
        String fullPath = findExecutableInPath(firstToken);
        if (fullPath == null) {
            return "【命令未找到】\"" + firstToken + "\" 不在系统 PATH 中，可能未安装或未配置环境变量。\n"
                    + "【建议】1. 确认已安装该工具：运行 \"" + firstToken + " --version\" 在终端中验证。\n"
                    + "  2. 如果使用项目本地脚本（如 mvnw），使用相对路径：\"./mvnw\" 代替 \"mvnw\"。\n"
                    + "  3. 如果刚安装，可能需要重启终端或刷新 PATH 环境变量。";
        }
        return null;
    }

    /**
     * 取首个 token 用于可执行文件检查：引号包裹的路径保留原始反斜杠。
     *
     * <p>{@link #tokenize} 在双引号内会按 shell 转义规则吞掉 {@code \}，
     * 导致 {@code "C:\Program Files\foo.bat"} 被解析成 {@code C:Program Filesfoo.bat}，
     * 预检误报文件不存在。这里直接取引号内的原文（Windows 路径不含需要转义的引号）。</p>
     */
    private static String firstTokenForExecutableCheck(String command) {
        if (command == null || command.isEmpty()) return null;
        char first = command.charAt(0);
        if (first == '"' || first == '\'') {
            int end = command.indexOf(first, 1);
            if (end > 1) return command.substring(1, end);
        }
        return tokenize(command).stream().findFirst().orElse(null);
    }

    /** 相对路径按命令工作目录解析；绝对路径原样归一化 */
    private static Path resolveExecutablePath(String token, Path workDir) {
        Path path = Paths.get(token);
        if (path.isAbsolute()) return path.normalize();
        if (workDir != null) return workDir.resolve(path).normalize();
        return path.toAbsolutePath().normalize();
    }
    /**
     * 在 PATH 中搜索可执行文件
     *
     * @param name 可执行文件名（如 "mvn", "node", "npm"）
     * @return 完整路径，未找到返回 null
     */
    public static String findExecutableInPath(String name) {
        if (name == null || name.isEmpty()) return null;
        if (name.contains("/") || name.contains("\\")) return null;

        String pathEnv = System.getenv("PATH");
        if (pathEnv == null || pathEnv.isEmpty()) return null;

        String[] pathDirs = pathEnv.split(isWindows() ? ";" : ":");
        List<String> extensions = isWindows() ? getWindowsExecutableExtensions() : List.of("");
        /*
         * 命令名已带扩展名（cmd.exe / python.exe / node.exe）时不再拼 PATHEXT。
         *
         * <p>2026-12-05 修（P1-13 回归发现）：此前无脑拼扩展名，会拼出 cmd.exe.exe、
         * python.exe.cmd 这类永不存在的名字 → 误报「命令未找到」。
         * 用户在 exec 里写 `cmd.exe /c dir` 这类带扩展名的命令会直接失败。
         * 对照 {@link #resolveWindowsExecutable} 第 414 行的同款判断（那里是对的）。</p>
         */
        boolean hasExtension = isWindows() && name.lastIndexOf('.') > 0;

        for (String dir : pathDirs) {
            if (dir.isEmpty()) continue;
            Path dirPath = Paths.get(dir);
            if (!Files.isDirectory(dirPath)) continue;
            if (hasExtension) {
                Path direct = dirPath.resolve(name);
                if (Files.exists(direct) && Files.isExecutable(direct)) {
                    return direct.toString();
                }
                continue;
            }
            for (String ext : extensions) {
                Path fullPath = dirPath.resolve(name + ext);
                if (Files.exists(fullPath) && Files.isExecutable(fullPath)) {
                    return fullPath.toString();
                }
            }
        }
        return null;
    }

    /** chcp 查询结果缓存（1分钟内不重复查询） */
    private static volatile Charset detectedOutputCharset = null;
    private static volatile long lastChcpCheckTime = 0;
    private static final long CHCP_CACHE_TTL_MS = 60_000;

    /**
     * 获取适合当前系统的进程输出编码
     * <p>
     * Windows 上通过 chcp.com 查询当前活动代码页，准确判断 CMD/PowerShell 输出编码。
     * 缓存检测结果 1 分钟，避免频繁调用 chcp。
     * Linux/Mac 上直接返回 UTF-8。
     * <p>
     * 相比 {@code Charset.defaultCharset()} 的优势：
     * 当 JVM 设置了 -Dfile.encoding=UTF-8 时，defaultCharset 返回 UTF-8，
     * 但 Windows cmd 输出仍是系统代码页编码，此前方案会导致乱码。
     */
    public static Charset getProcessOutputCharset() {
        if (isWindows()) {
            // 缓存命中且在有效期内
            if (detectedOutputCharset != null
                    && System.currentTimeMillis() - lastChcpCheckTime < CHCP_CACHE_TTL_MS) {
                return detectedOutputCharset;
            }
            // 通过 chcp.com 查询当前活动代码页
            return detectWindowsCodePage();
        }
        return StandardCharsets.UTF_8;
    }

    /**
     * 通过 chcp.com 查询 Windows 当前活动代码页。
     * 使用 {@link ProcessBuilder} 配合 buildCmdCommand 统一 Shell 包装逻辑，
     * 而非直接 Runtime.exec()，避免潜在的编码/环境不一致问题。
     */
    private static synchronized Charset detectWindowsCodePage() {
        // 双重检查锁定
        if (detectedOutputCharset != null
                && System.currentTimeMillis() - lastChcpCheckTime < CHCP_CACHE_TTL_MS) {
            return detectedOutputCharset;
        }
        try {
            // 使用 buildCmdCommand 包装，与其他命令执行走统一的 Shell 逻辑
            ProcessBuilder pb = new ProcessBuilder(buildCmdCommand("chcp.com", null));
            Process process = pb.start();
            try (BufferedReader reader = new BufferedReader(
                    new InputStreamReader(process.getInputStream(), StandardCharsets.UTF_8))) {
                String line = reader.readLine();
                if (line != null) {
                    // chcp 输出格式: "Active code page: 936"
                    Matcher matcher = Pattern.compile("(\\d+)").matcher(line);
                    if (matcher.find()) {
                        int codePage = Integer.parseInt(matcher.group());
                        detectedOutputCharset = codePageToCharset(codePage);
                        lastChcpCheckTime = System.currentTimeMillis();
                        log.debug("Windows 代码页检测: {} -> {}", codePage, detectedOutputCharset);
                        return detectedOutputCharset;
                    }
                }
            }
        } catch (Exception e) {
            log.debug("chcp 查询失败，回退 defaultCharset: {}", e.getMessage());
        }
        // 查询失败时回退到 Charset.defaultCharset()
        detectedOutputCharset = Charset.defaultCharset();
        lastChcpCheckTime = System.currentTimeMillis();
        return detectedOutputCharset;
    }

    /**
     * 将 Windows 代码页号映射为 Java Charset
     */
    private static Charset codePageToCharset(int codePage) {
        switch (codePage) {
            case 65001: return StandardCharsets.UTF_8;
            case 936:   return Charset.forName("GBK");
            case 950:   return Charset.forName("Big5");
            case 932:   return Charset.forName("Shift_JIS");
            case 949:   return Charset.forName("EUC-KR");
            case 1250:  return Charset.forName("windows-1250");
            case 1251:  return Charset.forName("windows-1251");
            case 1252:  return Charset.forName("windows-1252");
            case 1253:  return Charset.forName("windows-1253");
            case 1254:  return Charset.forName("windows-1254");
            case 1255:  return Charset.forName("windows-1255");
            case 1256:  return Charset.forName("windows-1256");
            case 1257:  return Charset.forName("windows-1257");
            case 1258:  return Charset.forName("windows-1258");
            default:
                log.debug("未知代码页 {}，使用 defaultCharset", codePage);
                return Charset.defaultCharset();
        }
    }

    /**
     * 判断 Windows 当前代码页是否为 UTF-8（65001）。
     *
     * <p><b>注意</b>：不要用它决定「是否给命令加 chcp 前缀」——2026-12-06 已移除该用法。
     * 读取端 {@link #getProcessOutputCharset()} 按系统代码页解码，运行时切换代码页只会让
     * 输出方与解码方走向不同编码，必然制造乱码。保留本方法仅供诊断 / 日志用途。</p>
     */
    public static boolean isUtf8CodePage() {
        if (!isWindows()) return true;
        return getProcessOutputCharset().equals(StandardCharsets.UTF_8);
    }

    /**
     * Windows 兼容：解析可执行文件的完整路径
     * ProcessBuilder 在 Windows 上不会自动查找 PATHEXT（.cmd、.bat 等），
     * 导致直接使用 "mvn"、"npm"、"node" 等命令时找不到文件。
     * 此方法在 PATH 中搜索带扩展名的可执行文件并返回完整路径。
     * <p>
     * 仅用于结构化模式（executable + args），Shell 模式不需要此处理。
     *
     * @param cmdAndArgs 命令及参数列表，第一个元素为可执行文件名
     * @return 解析后的命令列表（第一个元素替换为完整路径），非 Windows 或无变化时返回原列表
     */
    public static List<String> resolveWindowsExecutable(List<String> cmdAndArgs) {
        if (cmdAndArgs == null || cmdAndArgs.isEmpty()) return cmdAndArgs;
        if (!isWindows()) return cmdAndArgs;

        String exec = cmdAndArgs.get(0);
        if (exec.contains(".") || exec.contains(File.separator)) return cmdAndArgs;

        List<String> extensions = getWindowsExecutableExtensions();
        String pathEnv = System.getenv("PATH");
        if (pathEnv == null || pathEnv.isEmpty()) return cmdAndArgs;

        String[] pathDirs = pathEnv.split(";");
        for (String dir : pathDirs) {
            if (dir.isEmpty()) continue;
            Path dirPath = Paths.get(dir);
            if (!Files.isDirectory(dirPath)) continue;
            for (String ext : extensions) {
                Path fullPath = dirPath.resolve(exec + ext);
                if (Files.exists(fullPath)) {
                    List<String> result = new ArrayList<>(cmdAndArgs);
                    result.set(0, fullPath.toString());
                    log.debug("Windows 可执行文件解析: {} -> {}", exec, fullPath);
                    return result;
                }
            }
        }
        log.warn("Windows 可执行文件未找到: {} (已搜索 PATH)", exec);
        return cmdAndArgs;
    }

    /**
     * 判断当前是否为 Windows 系统
     */
    public static boolean isWindows() {
        return System.getProperty("os.name").toLowerCase(Locale.ROOT).contains("win");
    }

    /**
     * 将命令字符串解析为可执行文件 + 参数列表。
     * 支持单引号、双引号包裹的参数。
     * <p>
     * <b>注意：反斜杠转义仅限双引号内部。</b>
     * 在双引号外，反斜杠视为普通字符（如 Windows 路径 C:\Users\test），
     * 不会被错误转义。在双引号内，\"、\\ 等传统转义规则生效。
     *
     * @param command 原始命令字符串
     * @return 解析后的 token 列表
     */
    public static List<String> tokenize(String command) {
        List<String> tokens = new ArrayList<>();
        StringBuilder current = new StringBuilder();
        boolean inSingleQuote = false;
        boolean inDoubleQuote = false;

        for (int i = 0; i < command.length(); i++) {
            char c = command.charAt(i);

            // 反斜杠转义：仅在双引号内部生效（bash/cmd 风格）
            // 双引号外保持不变，避免 Windows 路径 C:\Users\test 被错误转义
            if (c == '\\' && !inSingleQuote && inDoubleQuote) {
                if (i + 1 < command.length()) {
                    i++;
                    current.append(command.charAt(i));
                } else {
                    current.append('\\');
                }
                continue;
            }

            if (c == '\'' && !inDoubleQuote) {
                inSingleQuote = !inSingleQuote;
            } else if (c == '"' && !inSingleQuote) {
                inDoubleQuote = !inDoubleQuote;
            } else if (Character.isWhitespace(c) && !inSingleQuote && !inDoubleQuote) {
                if (current.length() > 0) {
                    tokens.add(current.toString());
                    current.setLength(0);
                }
            } else {
                current.append(c);
            }
        }
        if (current.length() > 0) {
            tokens.add(current.toString());
        }
        return tokens;
    }

    /**
     * 检查是否为 Shell 内置命令（不需要在 PATH 中存在）
     */
    private static boolean isBuiltinCommand(String cmd) {
        String lower = cmd.toLowerCase(Locale.ROOT);
        if (isWindows()) {
            return List.of("cd", "dir", "echo", "set", "cls", "type", "copy", "del",
                            "mkdir", "rmdir", "move", "ren", "call", "exit", "path",
                            "pause", "prompt", "pushd", "popd", "title", "color")
                    .contains(lower);
        } else {
            return List.of("cd", "echo", "exit", "export", "pwd", "set", "unset",
                            "alias", "type", "source", "bg", "fg", "jobs", "kill",
                            "test", "[", "true", "false")
                    .contains(lower);
        }
    }

    /**
     * 获取 Windows 可执行文件扩展名列表（从 PATHEXT 环境变量读取）
     */
    private static List<String> getWindowsExecutableExtensions() {
        String pathext = System.getenv("PATHEXT");
        if (pathext == null || pathext.isEmpty()) {
            return List.of(".exe", ".cmd", ".bat", ".com");
        }
        return Arrays.stream(pathext.split(";"))
                .map(String::toLowerCase)
                .collect(Collectors.toList());
    }

    // ===== 进程树终止（全项目唯一实现） =====

    /**
     * 终止整棵进程树（先杀子孙再杀父进程）。
     *
     * <p><b>为什么必须共用一份实现</b>：命令实际是多层的
     * （{@code cmd.exe → mvn.cmd → java.exe}），我们只直接持有最外层。
     * 只杀外层会让真正干活的进程变成孤儿 —— 界面显示「已终止」，它却还在写产物、
     * 占端口、锁 {@code .m2}，用户下次构建撞上「端口占用 / 文件被锁定」却找不到原因。</p>
     *
     * <p>顺序不能反：父进程一死，{@code descendants()} 就查不到已经脱离的子进程
     * （它们会被重新挂到 init / 系统进程下）。</p>
     *
     * <p>调用方：命令工具的超时/停止/退出清理、项目编译与终端执行的超时收尾。
     * 新增需要强杀进程的地方必须调用本方法，不要各自写一份 destroyForcibly。</p>
     */
    public static void terminateProcessTree(Process process) {
        if (process == null) {
            return;
        }
        try {
            process.descendants().forEach(ProcessHandle::destroyForcibly);
        } catch (Exception e) {
            // 进程可能已退出 / 无权限查看子进程：不影响后续杀主进程
            log.debug("清理子进程失败（可能已退出）: {}", e.getMessage());
        }
        try {
            process.destroyForcibly();
        } catch (Exception e) {
            log.debug("终止主进程失败: {}", e.getMessage());
        }
    }
}
