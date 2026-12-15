package com.example.agentdeepseek.workspace.service.impl;

import com.example.agentdeepseek.workspace.service.CodeFormatService;
import jakarta.annotation.PostConstruct;
import lombok.extern.slf4j.Slf4j;
import org.eclipse.jdt.core.JavaCore;
import org.eclipse.jdt.core.ToolFactory;
import org.eclipse.jdt.core.formatter.CodeFormatter;
import org.eclipse.jdt.core.formatter.DefaultCodeFormatterConstants;
import org.eclipse.jface.text.Document;
import org.eclipse.text.edits.TextEdit;
import org.springframework.stereotype.Service;

import java.util.HashMap;
import java.util.Locale;
import java.util.Map;

/**
 * 代码格式化服务。
 *
 * <p><b>为什么 Java 走后端、其他语言走前端</b>：</p>
 * <ul>
 *   <li>Prettier 覆盖了前端全家桶（TS/JS/Vue/CSS/HTML/JSON/MD/YAML），但**不支持 Java**；</li>
 *   <li>Java 的格式化器都是 JVM 生态的库，放后端既省前端体积，也避免在渲染进程里跑重活。</li>
 * </ul>
 *
 * <p><b>为什么选 Eclipse JDT 而不是 google-java-format 系</b>：
 * google-java-format 和它的 palantir fork 都直接调用 javac 内部 API
 * （{@code com.sun.tools.javac.*}），JDK 16+ 默认不导出这些包，
 * 必须给 JVM 加一大串 add-exports 参数。本项目后端会被 Electron 打包分发，
 * 用户机器上的启动脚本不会跟着更新，漏一个参数就整功能失效（实测复现过）。
 * Eclipse JDT 是纯 Java 实现，不需要任何启动参数。</p>
 *
 * <p>格式化只作用在「编辑器里的内容」上，**不直接落盘** —— 用户仍能撤销、对比后再保存。</p>
 */
@Slf4j
@Service
public class CodeFormatServiceImpl implements CodeFormatService {

    /** 格式化上限：再大的文件多半是生成代码，格式化既慢又没意义 */
    private static final int MAX_SOURCE_BYTES = 2 * 1024 * 1024;

    /**
     * 格式化选项：对齐本项目代码风格。
     *
     * <p>4 空格缩进 / 120 列换行 / 保留注释 / 不强制重排已有 import。</p>
     */
    private static final Map<String, String> FORMATTER_OPTIONS = createOptions();

    private static Map<String, String> createOptions() {
        Map<String, String> options = new HashMap<>();
        options.put(DefaultCodeFormatterConstants.FORMATTER_TAB_CHAR, JavaCore.SPACE);
        options.put(DefaultCodeFormatterConstants.FORMATTER_TAB_SIZE, "4");
        options.put(DefaultCodeFormatterConstants.FORMATTER_INDENTATION_SIZE, "4");
        options.put(DefaultCodeFormatterConstants.FORMATTER_LINE_SPLIT, "120");
        // 方法链 / 二元表达式换行的保守设置：避免把本来一行的代码拆得稀碎
        options.put(DefaultCodeFormatterConstants.FORMATTER_JOIN_WRAPPED_LINES, JavaCore.DO_NOT_INSERT);
        options.put(DefaultCodeFormatterConstants.FORMATTER_NUMBER_OF_EMPTY_LINES_TO_PRESERVE, "1");
        return options;
    }

    /** 这个文件是否由后端负责格式化（目前只有 Java） */
    public boolean supports(String path) {
        return path != null && path.toLowerCase(Locale.ROOT).endsWith(".java");
    }

    /**
     * 启动自检：立刻跑一次格式化。
     *
     * <p>格式化器初始化失败时（缺依赖、JDK 不兼容等）在启动日志里说清楚，
     * 而不是等用户点「格式化」才给一句「格式化失败」。</p>
     */
    @PostConstruct
    public void selfCheck() {
        try {
            String out = formatJava("class A{void f(){int a=1;}}");
            log.info("Java 格式化器就绪（输出 {} 行）", out.split("\n").length);
        } catch (Throwable e) {
            log.warn("Java 格式化器不可用，Java 文件将无法格式化：{}", e.toString());
        }
    }

    /**
     * 格式化 Java 源码。
     *
     * @param content 源码全文
     * @return 格式化后的源码
     * @throws IllegalArgumentException 语法不合法、文件过大等情况
     */
    public String formatJava(String content) {
        if (content == null || content.isBlank()) {
            return content;
        }
        if (content.length() > MAX_SOURCE_BYTES) {
            throw new IllegalArgumentException("文件过大（超过 2MB），跳过格式化");
        }
        try {
            CodeFormatter formatter = ToolFactory.createCodeFormatter(FORMATTER_OPTIONS);
            TextEdit edit = formatter.format(
                    // K_COMPILATION_UNIT：按整个编译单元格式化（能正确处理 import/类体缩进）
                    // F_INCLUDE_COMMENTS：注释跟着代码一起移动，不被丢在原地
                    CodeFormatter.K_COMPILATION_UNIT | CodeFormatter.F_INCLUDE_COMMENTS,
                    content, 0, content.length(), 0, null);
            if (edit == null) {
                // JDT 对「无法解析」的输入返回 null（不是抛异常）
                throw new IllegalArgumentException("代码存在语法错误，无法格式化");
            }
            Document document = new Document(content);
            edit.apply(document);
            return document.get();
        } catch (IllegalArgumentException e) {
            throw e;
        } catch (Exception e) {
            String reason = e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
            log.debug("Java 格式化失败: {}", reason);
            throw new IllegalArgumentException("格式化失败：" + reason, e);
        }
    }
}
