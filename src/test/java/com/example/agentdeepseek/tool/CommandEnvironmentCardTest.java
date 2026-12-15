package com.example.agentdeepseek.tool;

import com.example.agentdeepseek.tool.support.CommandEnvironmentService;
import com.example.agentdeepseek.tool.support.ShellDiscoveryService;
import com.example.agentdeepseek.tool.impl.CommandTool;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;

/**
 * 命令环境卡回归测试（main 方法，不依赖 JUnit / Spring）。
 *
 * <p>验证三件事：</p>
 * <ol>
 *   <li>环境卡内容非空，且包含关键的环境说明；</li>
 *   <li>环境卡两次读取完全一致（保证 prompt 前缀稳定）；</li>
 *   <li>命令工具描述包含环境卡，且两次生成完全一致。</li>
 * </ol>
 *
 * <p>运行方式：</p>
 * <pre>
 * mvn -q -DskipTests -DskipFrontend=true test-compile &amp;&amp;
 * mvn -q org.codehaus.mojo:exec-maven-plugin:3.1.0:java \
 *   -Dexec.mainClass=com.example.agentdeepseek.tool.CommandEnvironmentCardTest \
 *   -Dexec.classpathScope=test -DskipFrontend=true
 * </pre>
 */
public class CommandEnvironmentCardTest {

    public static void main(String[] args) {
        CommandEnvironmentService environment = CommandEnvironmentService.createStandalone();
        String card = environment.getCard();

        System.out.println("=== 命令环境卡 ===");
        System.out.println(card);
        System.out.println("=== length=" + card.length() + " ===");

        assertTrue(!card.isBlank(), "环境卡非空");
        assertTrue(card.contains("当前执行环境"), "环境卡包含标题");
        assertTrue(card.contains("远程执行"), "环境卡包含远程执行约定");

        String secondRead = environment.getCard();
        assertTrue(card.equals(secondRead), "环境卡两次读取一致（prompt 前缀稳定）");

        CommandTool tool = new CommandTool(new ObjectMapper(), environment);
        String desc1 = tool.getDescription();
        String desc2 = tool.getDescription();
        assertTrue(desc1.equals(desc2), "工具描述两次生成一致（prompt 前缀稳定）");
        assertTrue(desc1.contains(card), "工具描述包含环境卡");
        String commandParamDesc = tool.getParameters()
                .path("properties").path("command").path("description").asText();
        assertTrue(commandParamDesc.contains("按工具描述末尾【当前执行环境】的 shell 语义编写"),
                "命令参数描述指向环境说明");

        System.out.println("工具描述总长度=" + desc1.length());

        // macOS / Linux 分支模拟：临时切换 os.name，验证 Unix 分支能正常生成卡片
        String originalOsName = System.getProperty("os.name");
        try {
            System.setProperty("os.name", "Linux");
            ShellDiscoveryService linuxShell = new ShellDiscoveryService();
            linuxShell.init();
            CommandEnvironmentService linuxEnvironment = new CommandEnvironmentService(linuxShell);
            linuxEnvironment.init();
            String linuxCard = linuxEnvironment.getCard();
            System.out.println("=== Linux 分支模拟 ===");
            System.out.println(linuxCard);
            assertTrue(linuxCard.contains("命令链：支持 &&、||、管道"), "Linux 分支命令链文案");
            assertTrue(linuxCard.contains("变量语法：$NAME"), "Linux 分支变量文案");
            assertTrue(!linuxCard.contains("cmd.exe"), "Linux 分支不出现 cmd.exe");
            assertTrue(!linuxCard.contains("PowerShell"), "Linux 分支不出现 PowerShell");
            assertTrue(linuxCard.equals(linuxEnvironment.getCard()), "Linux 分支环境卡稳定");
        } finally {
            if (originalOsName != null) {
                System.setProperty("os.name", originalOsName);
            }
        }

        // Spring 构造器注入验证：只装这三个 Bean，确认依赖链能正常装配
        try (AnnotationConfigApplicationContext context = new AnnotationConfigApplicationContext()) {
            context.registerBean(ObjectMapper.class);
            context.register(ShellDiscoveryService.class, CommandEnvironmentService.class, CommandTool.class);
            context.refresh();
            CommandTool bean = context.getBean(CommandTool.class);
            assertTrue(bean.getDescription().contains("当前执行环境"), "Spring 构造器注入可用");
        }

        System.out.println("=== 全部通过 ===");
    }

    private static void assertTrue(boolean condition, String message) {
        if (!condition) {
            throw new AssertionError(message);
        }
        System.out.println("[PASS] " + message);
    }
}
