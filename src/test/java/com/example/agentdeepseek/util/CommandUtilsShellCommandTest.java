package com.example.agentdeepseek.util;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.Charset;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.List;
import java.util.concurrent.TimeUnit;

/**
 * CommandUtils 的 Windows 命令包装自检（main 方法，不依赖 JUnit）。
 *
 * <p>覆盖 2026-12-07 的修复：</p>
 * <ol>
 *   <li><b>显式 cmd /c 直通</b>：不再被 PowerShell 5.1 二次解析引号；</li>
 *   <li><b>单独 &amp; 命令链</b>：识别为 cmd 顺序链并降级执行，同时不误伤
 *       PowerShell 调用运算符 {@code & "path"}、引号内 {@code &&}、URL 的 {@code ?a=1&b=2}；</li>
 *   <li><b>相对路径预检</b>：按命令实际工作目录解析，不再跑到 JVM 当前目录；</li>
 *   <li><b>批处理 -Dk=v</b>：mvn.cmd 等批处理脚本带 {@code -Dkey=value} 时直通 cmd，
 *       避开 PowerShell 在 {@code =} 处拆参数的坑；</li>
 *   <li><b>裸批处理脚本</b>：bare.bat / mvnw 直通 cmd（PowerShell 不搜 cwd）；
 *       显式路径（sub/foo.bat）保持原 Shell，避免 cmd 把正斜杠当开关；</li>
 *   <li><b>正斜杠批处理路径</b>：cmd 路由时只把首 token 的 {@code /} 转 {@code \}，不动参数与引号。</li>
 * </ol>
 *
 * <p>运行方式：</p>
 * <pre>
 * mvn -q -DskipTests -DskipFrontend=true test-compile
 * mvn -q org.codehaus.mojo:exec-maven-plugin:3.1.0:java \
 *     -Dexec.mainClass=com.example.agentdeepseek.util.CommandUtilsShellCommandTest \
 *     -Dexec.classpathScope=test -DskipFrontend=true
 * </pre>
 */
public class CommandUtilsShellCommandTest {

    private static int passed = 0;
    private static int failed = 0;

    public static void main(String[] args) throws Exception {
        testChainDetection();
        testExplicitCmdPayload();
        testExecutablePathResolution();
        if (CommandUtils.isWindows()) {
            testBatchArgsRouting();
            testLocalBatchRouting();
            testWindowsWrapping();
            testWindowsRuntime();
        } else {
            System.out.println("  [SKIP] 非 Windows 环境，跳过 cmd 包装与运行时断言");
        }

        System.out.println("\n========== 结果: " + passed + " passed, " + failed + " failed ==========");
        if (failed > 0) {
            System.exit(1);
        }
    }

    private static void testChainDetection() {
        // 真命令链
        check("&& 识别", CommandUtils.containsShellChain("echo a && echo b"));
        check("|| 识别", CommandUtils.containsShellChain("echo a || echo b"));
        check("单独 & 识别", CommandUtils.containsShellChain("echo a & echo b"));
        check("多段 & 识别", CommandUtils.containsShellChain("cmd1 & cmd2 & cmd3"));

        // 不应误判的场景
        check("引号内 && 不识别", !CommandUtils.containsShellChain("echo \"a && b\""));
        check("单引号内 & 不识别", !CommandUtils.containsShellChain("echo 'a & b'"));
        check("URL 参数 & 不识别", !CommandUtils.containsShellChain("curl \"https://x?a=1&b=2\""));
        check("无空白的 A&B 保守不识别", !CommandUtils.containsShellChain("echo A&B"));
        check("PowerShell 调用运算符不识别", !CommandUtils.containsShellChain("& \"C:/Program Files/App/app.exe\""));
        check("分号后的调用运算符不识别", !CommandUtils.containsShellChain("Get-Item x; & \"C:/App/app.exe\""));

        // 只检测单独 &
        check("单独 & 专项：命中", CommandUtils.containsSingleAmpersandChain("echo a & echo b"));
        check("单独 & 专项：&& 不算", !CommandUtils.containsSingleAmpersandChain("echo a && echo b"));
        check("单独 & 专项：引号内不算", !CommandUtils.containsSingleAmpersandChain("echo \"a & b\""));
    }

    private static void testExplicitCmdPayload() {
        check("cmd /c 提取命令体",
                "\"echo hi & echo bye\"".equals(CommandUtils.explicitCmdPayload("cmd /c \"echo hi & echo bye\"")));
        check("cmd.exe /C 提取命令体",
                "dir".equals(CommandUtils.explicitCmdPayload("cmd.exe /C dir")));
        check("前后空白与大小写",
                "echo hi".equals(CommandUtils.explicitCmdPayload("  CMD /c echo hi  ")));
        check("非 cmd 命令返回 null",
                CommandUtils.explicitCmdPayload("powershell -Command \"echo hi\"") == null);
        check("cmd /k 不当作直通",
                CommandUtils.explicitCmdPayload("cmd /k dir") == null);
        check("cmd /c 无命令体返回 null",
                CommandUtils.explicitCmdPayload("cmd /c") == null);
    }

    /** 相对路径预检必须按命令 cwd 解析，不能按 JVM 当前目录 */
    private static void testExecutablePathResolution() throws IOException {
        Path temp = Files.createTempDirectory("cc-precheck-");
        Path sub = Files.createDirectories(temp.resolve("sub"));
        Path script = sub.resolve("probe-args.bat");
        Path spacedDir = Files.createDirectories(temp.resolve("space dir"));
        Path spacedScript = spacedDir.resolve("probe-args.bat");
        Files.writeString(script, "@echo off\r\necho ok\r\n");
        Files.writeString(spacedScript, "@echo off\r\necho ok\r\n");
        try {
            check("相对路径预检：按 workDir 能找到",
                    CommandUtils.checkExecutableExists("sub/probe-args.bat", temp) == null);
            check("相对路径预检：错误 workDir 报不存在",
                    CommandUtils.checkExecutableExists("sub/probe-args.bat", temp.resolve("other")) != null);
            check("绝对路径预检：能找到",
                    CommandUtils.checkExecutableExists(script.toString(), null) == null);
            check("引号+空格路径预检：能找到",
                    CommandUtils.checkExecutableExists("\"" + spacedScript + "\"", null) == null);
            check("引号+空格相对路径预检：按 workDir 能找到",
                    CommandUtils.checkExecutableExists("\"space dir/probe-args.bat\"", temp) == null);
            if (CommandUtils.isWindows()) {
                check("裸文件名预检：按 workDir 能找到",
                        CommandUtils.checkExecutableExists("probe-args.bat", sub) == null);
            }
        } finally {
            Files.deleteIfExists(script);
            Files.deleteIfExists(spacedScript);
            Files.deleteIfExists(spacedDir);
            Files.deleteIfExists(sub);
            Files.deleteIfExists(temp);
        }
    }

    /** 批处理脚本 + -Dkey=value：必须直通 cmd，否则 PowerShell 会在 = 处拆参数 */
    private static void testBatchArgsRouting() throws IOException, InterruptedException {
        Path temp = Files.createTempDirectory("cc-batch-");
        Path bat = temp.resolve("mvnw.bat");
        Path sub = Files.createDirectories(temp.resolve("sub"));
        Path subBat = sub.resolve("mvnw.bat");
        Files.writeString(bat, "@echo off\r\necho STAR=[%*]\r\n");
        Files.writeString(subBat, "@echo off\r\necho SUB=[%*]\r\n");
        try {
            check("批处理 -Dk=v：按 workDir 识别",
                    CommandUtils.requiresCmdForBatchArgs("mvnw.bat -Dexec.mainClass=abc", temp.toString()));
            check("批处理 -Dk=v：绝对路径识别",
                    CommandUtils.requiresCmdForBatchArgs("\"" + bat + "\" -Dexec.mainClass=abc", null));
            check("批处理 -DskipTests：不触发",
                    !CommandUtils.requiresCmdForBatchArgs("mvnw.bat -DskipTests package", temp.toString()));
            check("非批处理 java：不触发",
                    !CommandUtils.requiresCmdForBatchArgs("java -Dfoo=bar -version", null));
            check("引号内 -D：不触发",
                    !CommandUtils.requiresCmdForBatchArgs("echo \"-Dfoo=bar\"", null));
            if (CommandUtils.findExecutableInPath("mvn") != null) {
                check("mvn -Dk=v：识别为批处理",
                        CommandUtils.requiresCmdForBatchArgs("mvn -Dexec.mainClass=abc package", null));
            }

            List<String> wrapped = CommandUtils.buildShellCommand(
                    "mvnw.bat -Dexec.mainClass=abc", temp.toString());
            check("批处理 -Dk=v：包装为 cmd.exe", isCmd(wrapped.get(0)));

            ProcessResult runtime = run(wrapped);
            check("批处理 -Dk=v 运行时：退出码 0", runtime.exitCode == 0);
            if (!runtime.output.contains("STAR=[-Dexec.mainClass=abc]")) {
                System.out.println("    [DEBUG] runtime output = "
                        + runtime.output.replace("\r", "\\r").replace("\n", "\\n"));
            }
            check("批处理 -Dk=v 运行时：参数未被拆开",
                    runtime.output.contains("STAR=[-Dexec.mainClass=abc]"));

            check("正斜杠批处理 -Dk=v：识别",
                    CommandUtils.requiresCmdForBatchArgs("sub/mvnw.bat -Dexec.mainClass=abc", temp.toString()));
            List<String> subWrapped = CommandUtils.buildCmdCommand(
                    "sub/mvnw.bat -Dexec.mainClass=abc", temp.toString());
            check("正斜杠批处理：包装为 cmd.exe", isCmd(subWrapped.get(0)));
            ProcessResult subRuntime = run(subWrapped);
            check("正斜杠批处理：退出码 0", subRuntime.exitCode == 0);
            check("正斜杠批处理：路径转反斜杠且参数完整",
                    subRuntime.output.contains("SUB=[-Dexec.mainClass=abc]"));
        } finally {
            Files.deleteIfExists(bat);
            Files.deleteIfExists(subBat);
            Files.deleteIfExists(sub);
            Files.deleteIfExists(temp);
        }
    }

    /** 裸批处理脚本：PowerShell 不搜 cwd，必须直通 cmd（含裸 mvnw / bare.bat） */
    private static void testLocalBatchRouting() throws IOException {
        Path temp = Files.createTempDirectory("cc-local-batch-");
        Path bat = temp.resolve("mvnw.bat");
        Files.writeString(bat, "@echo off\r\necho LOCAL-OK\r\n");
        try {
            check("裸批处理：bare .bat 识别",
                    CommandUtils.isBareLocalBatchScript("mvnw.bat", temp.toString()));
            check("裸批处理：bare 无扩展名识别",
                    CommandUtils.isBareLocalBatchScript("mvnw", temp.toString()));
            check("显式路径：不强制 cmd（PowerShell 可执行）",
                    !CommandUtils.isBareLocalBatchScript(bat.toString(), null));
            check("非本地批处理：mvn 不识别",
                    !CommandUtils.isBareLocalBatchScript("mvn", temp.toString()));
        } finally {
            Files.deleteIfExists(bat);
            Files.deleteIfExists(temp);
        }
    }

    private static void testWindowsWrapping() {
        List<String> explicit = CommandUtils.buildShellCommand("cmd /c \"echo cc-one & echo cc-two\"");
        check("显式 cmd /c：首项 cmd.exe", isCmd(explicit.get(0)));
        check("显式 cmd /c：第二项 /c", "/c".equalsIgnoreCase(explicit.get(1)));

        List<String> ampersand = CommandUtils.buildShellCommand("echo cc-amp-one & echo cc-amp-two");
        check("单独 &：降级为 cmd.exe", isCmd(ampersand.get(0)));
        check("单独 &：第二项 /c", "/c".equalsIgnoreCase(ampersand.get(1)));

        List<String> quoted = CommandUtils.buildShellCommand("echo \"a && b\"");
        check("引号内 &&：不降级为 cmd", !isCmd(quoted.get(0)));
    }

    private static void testWindowsRuntime() throws Exception {
        ProcessResult explicit = run(CommandUtils.buildShellCommand(
                "cmd /c \"echo cc-one & echo cc-two\""));
        check("显式 cmd /c 运行时：退出码 0", explicit.exitCode == 0);
        check("显式 cmd /c 运行时：两条 echo 都执行",
                explicit.output.contains("cc-one") && explicit.output.contains("cc-two"));

        ProcessResult ampersand = run(CommandUtils.buildShellCommand(
                "echo cc-amp-one & echo cc-amp-two"));
        check("单独 & 运行时：退出码 0", ampersand.exitCode == 0);
        check("单独 & 运行时：两条 echo 都执行",
                ampersand.output.contains("cc-amp-one") && ampersand.output.contains("cc-amp-two"));
    }

    private static ProcessResult run(List<String> commandLine) throws IOException, InterruptedException {
        ProcessBuilder pb = new ProcessBuilder(commandLine);
        pb.redirectErrorStream(true);
        Process process = pb.start();
        String output;
        try (InputStream in = process.getInputStream()) {
            output = new String(in.readAllBytes(), Charset.defaultCharset());
        }
        boolean finished = process.waitFor(20, TimeUnit.SECONDS);
        if (!finished) {
            process.destroyForcibly();
            return new ProcessResult(-1, output + "\n[timeout]");
        }
        return new ProcessResult(process.exitValue(), output);
    }

    private static boolean isCmd(String executable) {
        return executable != null && executable.toLowerCase(java.util.Locale.ROOT).endsWith("cmd.exe");
    }

    private static void check(String name, boolean condition) {
        if (condition) {
            passed++;
            System.out.println("  [PASS] " + name);
        } else {
            failed++;
            System.out.println("  [FAIL] " + name);
        }
    }

    private record ProcessResult(int exitCode, String output) {
    }
}
