package com.example.agentdeepseek.ops.acp;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 守卫：{@code ops/acp/protocol/**} 与 {@code ops/acp/server/**} <b>不得依赖容器框架</b>。
 *
 * <p>为什么（05 评审 R-4 / D-04）：桥进程（{@code --acp-stdio}）不启容器就直接跑这两个包的类。
 * 一旦里面混进 Spring 的注解 / 工具类，桥进程就会被动拉起容器或引入 web 栈。
 * 只挡 {@code import org.springframework} 是不够的 —— <b>静态导入</b>（{@code import static ...}）
 * 与<b>全限定名</b>（直接写 {@code org.springframework.util.StringUtils.hasText(x)}）都绕得过去，
 * 所以本测试的规则是：<b>文件任一非注释行包含 {@code org.springframework.} 即失败</b>。</p>
 */
class NoSpringImportTest {

    /** 被守卫的两个包（桥进程侧；AcpProperties 在后端侧，故意不在其中） */
    private static final List<Path> GUARDED_DIRS = List.of(
            Paths.get("src", "main", "java", "com", "example", "agentdeepseek", "ops", "acp", "protocol"),
            Paths.get("src", "main", "java", "com", "example", "agentdeepseek", "ops", "acp", "server"));

    @Test
    @DisplayName("桥进程侧两个包不得出现 org.springframework.* 的 import / 静态导入 / 全限定名")
    void noSpringReferenceInBridgeSidePackages() throws IOException {
        List<String> violations = new ArrayList<>();
        for (Path dir : GUARDED_DIRS) {
            assertTrue(Files.isDirectory(dir), "目录缺失：" + dir.toAbsolutePath());
            try (Stream<Path> walk = Files.walk(dir)) {
                for (Path file : walk.filter(p -> p.toString().endsWith(".java")).sorted().toList()) {
                    List<String> lines = Files.readAllLines(file, StandardCharsets.UTF_8);
                    for (int i = 0; i < lines.size(); i++) {
                        String line = lines.get(i);
                        if (isCommentLine(line)) {
                            continue;
                        }
                        if (line.contains("org.springframework.")) {
                            violations.add(file.getFileName() + ":" + (i + 1) + " → " + line.trim());
                        }
                    }
                }
            }
        }
        assertTrue(violations.isEmpty(),
                "桥进程侧不得依赖容器框架，命中行：\n" + String.join("\n", violations));
    }

    @Test
    @DisplayName("桥进程侧不得出现 @ConfigurationProperties 或 AcpProperties 的类型引用（配置只能由 handshake 下发）")
    void noConfigurationPropertiesOrAcpPropertiesReference() throws IOException {
        List<String> violations = new ArrayList<>();
        for (Path dir : GUARDED_DIRS) {
            try (Stream<Path> walk = Files.walk(dir)) {
                for (Path file : walk.filter(p -> p.toString().endsWith(".java")).sorted().toList()) {
                    List<String> lines = Files.readAllLines(file, StandardCharsets.UTF_8);
                    for (int i = 0; i < lines.size(); i++) {
                        String line = lines.get(i);
                        if (isCommentLine(line)) {
                            continue;
                        }
                        if (line.contains("@ConfigurationProperties") || line.contains("AcpProperties")) {
                            violations.add(file.getFileName() + ":" + (i + 1) + " → " + line.trim());
                        }
                    }
                }
            }
        }
        assertTrue(violations.isEmpty(),
                "桥进程侧不得引用 AcpProperties / @ConfigurationProperties，命中行：\n"
                        + String.join("\n", violations));
    }

    /** 简单注释行判定：块注释（* / /*）与行注释 */
    private static boolean isCommentLine(String line) {
        String t = line.trim();
        return t.startsWith("*") || t.startsWith("/*") || t.startsWith("//");
    }
}
