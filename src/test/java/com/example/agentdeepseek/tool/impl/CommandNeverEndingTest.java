package com.example.agentdeepseek.tool.impl;

import com.example.agentdeepseek.tool.support.CommandEnvironmentService;
import com.fasterxml.jackson.databind.ObjectMapper;

/**
 * 「永不结束命令」识别规则的回归测试。
 *
 * <p>这类命令（{@code tail -f}、{@code journalctl -f}、{@code watch}、{@code top} 等）
 * 设计上不会自行退出，一旦放行，模型会陷入「wait 等不到结束 → logs 永远有新内容 →
 * 再等一轮」的死循环，把工具循环预算烧光。因此识别必须准确：</p>
 *
 * <ul>
 *   <li><b>该拦的必须拦住</b>：漏判的代价是死循环；</li>
 *   <li><b>不该拦的必须放行</b>：误判会让正常命令无法执行（比漏判更烦人）。</li>
 * </ul>
 *
 * <p>运行方式（main 方法，非 JUnit）：</p>
 * <pre>
 * mvn -q -DskipTests -DskipFrontend=true test-compile &amp;&amp;
 * mvn -q org.codehaus.mojo:exec-maven-plugin:3.1.0:java \
 *   -Dexec.mainClass=com.example.agentdeepseek.tool.impl.CommandNeverEndingTest \
 *   -Dexec.classpathScope=test -DskipFrontend=true
 * </pre>
 */
public class CommandNeverEndingTest {

    static int passed = 0;
    static int failed = 0;

    public static void main(String[] args) {
        CommandTool tool = new CommandTool(new ObjectMapper(), CommandEnvironmentService.createStandalone());

        System.out.println("=== 永不结束命令识别 回归测试 ===\n");
        System.out.println("-- 应拦截（会无限运行）--");
        mustReject(tool, "tail -f app.log", "跟随文件尾部");
        mustReject(tool, "tail -20f app.log", "跟随 + 行数简写");
        mustReject(tool, "tail --follow app.log", "长参数跟随");
        mustReject(tool, "journalctl -u nginx -f", "systemd 日志跟随");
        mustReject(tool, "docker logs -f mycontainer", "容器日志跟随");
        mustReject(tool, "docker logs mycontainer -f", "参数在目标之后");
        mustReject(tool, "docker compose logs -f web", "compose 日志跟随");
        mustReject(tool, "kubectl logs -f pod/web-0", "k8s 日志跟随");
        mustReject(tool, "watch -n 2 ls -la", "周期执行");
        mustReject(tool, "top", "交互式全屏");
        mustReject(tool, "htop", "交互式全屏");
        mustReject(tool, "ping baidu.com", "未指定次数的 ping");
        mustReject(tool, "ssh -N user@host", "常驻连接");
        mustReject(tool, "tcpdump -i eth0", "未指定次数的抓包");

        System.out.println("\n-- 应放行（会自行结束）--");
        mustAllow(tool, "tail -n 200 app.log", "一次性取尾部");
        mustAllow(tool, "journalctl -n 200 --no-pager", "一次性取日志");
        mustAllow(tool, "docker logs --tail 200 mycontainer", "一次性取容器日志");
        mustAllow(tool, "top -b -n 1", "快照模式");
        mustAllow(tool, "ping -c 4 baidu.com", "指定次数的 ping");
        mustAllow(tool, "tcpdump -i eth0 -c 10", "指定次数的抓包");
        mustAllow(tool, "mvn clean compile", "普通构建命令");
        mustAllow(tool, "npm run build", "普通构建命令");
        mustAllow(tool, "ls -la", "普通命令");
        mustAllow(tool, "git status", "普通命令");
        mustAllow(tool, "", "空命令");
        mustAllow(tool, null, "null 命令");

        System.out.println("\n=== 结果: " + passed + " 通过 / " + failed + " 失败 ===");
        if (failed > 0) {
            System.exit(1);
        }
    }

    private static void mustReject(CommandTool tool, String command, String desc) {
        String hint = tool.checkNeverEnding(command);
        if (hint != null) {
            passed++;
            System.out.println("  [PASS] 拦截「" + command + "」（" + desc + "）");
        } else {
            failed++;
            System.out.println("  [FAIL] 未拦截「" + command + "」（" + desc + "）");
        }
    }

    private static void mustAllow(CommandTool tool, String command, String desc) {
        String hint = tool.checkNeverEnding(command);
        if (hint == null) {
            passed++;
            System.out.println("  [PASS] 放行「" + command + "」（" + desc + "）");
        } else {
            failed++;
            System.out.println("  [FAIL] 误拦「" + command + "」（" + desc + "）");
        }
    }
}
