package com.example.agentdeepseek.tool.desktop;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 内嵌 PowerShell 脚本的释放工具（desktop 自动化专用）。
 *
 * <p><b>为什么脚本不内联成 Java 字符串</b>：脚本含大量 UIAutomation / WinRT 调用与引号，
 * 放独立 {@code .ps1} 才能被 PowerShell 正常解析、也便于单独调试；运行时释放到临时文件后
 * 交由 {@code powershell -File} 执行（不经 shell，避免命令行转义与编码问题）。</p>
 *
 * <p><b>释放策略</b>：按资源路径缓存临时文件（JVM 生命周期内复用，进程退出自动删除）；
 * 资源缺失或临时目录不可写时抛 {@link IllegalStateException}，由调用方统一降级。</p>
 */
final class EmbeddedScript {

    /** 资源路径 → 已释放的临时文件 */
    private static final Map<String, Path> EXTRACTED = new ConcurrentHashMap<>();

    private EmbeddedScript() {
    }

    /**
     * 确保 classpath 脚本已释放到临时文件。
     *
     * @param resourcePath classpath 绝对路径（以 {@code /} 开头）
     * @param tempPrefix   临时文件前缀（便于排查；后缀固定 {@code .ps1}）
     * @return 可执行的脚本临时文件路径
     */
    static Path ensureExtracted(String resourcePath, String tempPrefix) {
        Path cached = EXTRACTED.get(resourcePath);
        if (cached != null && Files.isRegularFile(cached)) {
            return cached;
        }
        synchronized (EmbeddedScript.class) {
            cached = EXTRACTED.get(resourcePath);
            if (cached != null && Files.isRegularFile(cached)) {
                return cached;
            }
            try (InputStream in = EmbeddedScript.class.getResourceAsStream(resourcePath)) {
                if (in == null) {
                    throw new IllegalStateException("内嵌脚本资源缺失: " + resourcePath);
                }
                Path script = Files.createTempFile(tempPrefix, ".ps1");
                Files.write(script, in.readAllBytes());
                script.toFile().deleteOnExit();
                EXTRACTED.put(resourcePath, script);
                return script;
            } catch (IOException e) {
                throw new IllegalStateException("内嵌脚本释放失败: " + resourcePath, e);
            }
        }
    }
}
