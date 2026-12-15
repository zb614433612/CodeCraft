package com.example.agentdeepseek.tool;

import com.example.agentdeepseek.tool.support.CommandEnvironmentService;
import com.example.agentdeepseek.tool.impl.CommandTool;
import com.example.agentdeepseek.util.CommandUtils;
import com.example.agentdeepseek.util.ProjectRootContext;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.nio.file.Files;
import java.nio.file.Path;

/**
 * CommandTool 相对路径预检回归测试（main 方法，不依赖 JUnit）。
 *
 * <p>2026-12-07 修复点：相对路径的可执行文件必须按命令的 cwd 解析，
 * 不能用 JVM 的当前目录（桌面端是 CodeCraft runtime，导致项目根下的脚本被误报「文件不存在」）。</p>
 *
 * <p>运行方式：</p>
 * <pre>
 * mvn -q -DskipTests -DskipFrontend=true test-compile
 * mvn -q org.codehaus.mojo:exec-maven-plugin:3.1.0:java \
 *     -Dexec.mainClass=com.example.agentdeepseek.tool.CommandToolRelativePathTest \
 *     -Dexec.classpathScope=test -DskipFrontend=true
 * </pre>
 */
public class CommandToolRelativePathTest {

    private static int passed = 0;
    private static int failed = 0;

    public static void main(String[] args) throws Exception {
        if (!CommandUtils.isWindows()) {
            System.out.println("skip: Windows only");
            return;
        }
        ObjectMapper mapper = new ObjectMapper();
        CommandTool tool = new CommandTool(mapper, CommandEnvironmentService.createStandalone());
        ProjectRootContext.set(System.getProperty("user.dir"));

        Path temp = Files.createTempDirectory("cc-tool-cwd-");
        Path sub = Files.createDirectories(temp.resolve("sub"));
        Path script = sub.resolve("rel-echo.bat");
        Path bare = temp.resolve("bare-echo.bat");
        Files.writeString(script, "@echo off\r\necho REL-OK\r\n");
        Files.writeString(bare, "@echo off\r\necho BARE-OK\r\n");
        try {
            String result = tool.execute(execArgs(mapper, "sub/rel-echo.bat", temp.toString()));
            check("相对路径脚本：不误报文件不存在", !result.contains("【文件不存在】"));
            check("相对路径脚本：正常执行", result.contains("REL-OK"));
            check("相对路径脚本：退出码 0", result.contains("退出码：0"));

            String bareResult = tool.execute(execArgs(mapper, "bare-echo.bat", temp.toString()));
            check("裸批处理：不误报文件不存在", !bareResult.contains("【文件不存在】"));
            check("裸批处理：正常执行", bareResult.contains("BARE-OK"));
            check("裸批处理：退出码 0", bareResult.contains("退出码：0"));

            String missing = tool.execute(execArgs(mapper, "missing-dir/rel-echo.bat", temp.toString()));
            check("缺失相对路径：仍报文件不存在", missing.contains("【文件不存在】"));
            check("缺失相对路径：报出 cwd 下的完整路径", missing.contains(temp.toString()));
        } finally {
            Files.deleteIfExists(script);
            Files.deleteIfExists(bare);
            Files.deleteIfExists(sub);
            Files.deleteIfExists(temp);
        }

        System.out.println("\n========== 结果: " + passed + " passed, " + failed + " failed ==========");
        if (failed > 0) {
            System.exit(1);
        }
    }

    private static ObjectNode execArgs(ObjectMapper mapper, String command, String cwd) {
        ObjectNode args = mapper.createObjectNode();
        args.put("action", "exec");
        args.put("command", command);
        args.put("cwd", cwd);
        return args;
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
}
