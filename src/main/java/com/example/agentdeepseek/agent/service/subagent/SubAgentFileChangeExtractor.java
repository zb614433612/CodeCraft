package com.example.agentdeepseek.agent.service.subagent;

import com.example.agentdeepseek.util.ProjectRootContext;
import org.springframework.stereotype.Component;

import java.util.List;

/**
 * 从工具结果文本中提取文件变更（批次 10d 从 {@code AgentForkManager} 抽出）。
 *
 * <p><b>为什么单独成类</b>：这是纯文本解析 —— 输入「工具名 + 结果文本」，
 * 输出「哪些文件被改了」。它跟子 Agent 的运行态毫无关系，却原先混在 1800 行的调度器里，
 * 想加一种新的 file_writer 结果文案时得先翻半分钟找到位置。</p>
 *
 * <p><b>依赖的是 file_writer 的输出文案</b>（{@code 写入成功：} / {@code 编辑成功：} /
 * {@code 文件已删除：}）而不是结构化返回值。这是个已知的脆弱点：file_writer 改文案时
 * 这里会静默失效（变更列表变空）。所以识别失败要能降级为「不记录」而不是抛异常。</p>
 */
@Component
public class SubAgentFileChangeExtractor {

    /**
     * 从工具结果中提取文件变更信息。
     *
     * <p>支持：file_writer（写入成功 / 编辑成功 / 文件已删除 / 目录已删除）。
     * 其它工具与空内容直接忽略。</p>
     *
     * @param toolName       工具名（只有 file_writer 会被处理）
     * @param content        工具返回的文本
     * @param modifiedFiles  修改列表（原地追加）
     * @param createdFiles   新建列表（原地追加）
     */
    public void extract(String toolName, String content,
                        List<String> modifiedFiles, List<String> createdFiles) {
        if (content == null || content.isBlank()) return;
        if (!"file_writer".equals(toolName)) return;

        // file_writer action=write：✅ 写入成功：/path/to/file
        if (content.contains("写入成功")) {
            String path = extractPathAfterPrefix(content, "写入成功：");
            if (path != null) {
                createdFiles.add(normalizePath(path));
            }
            return;
        }
        // file_writer action=edit：✅ 编辑成功：/path/to/file
        if (content.contains("编辑成功")) {
            String path = extractPathAfterPrefix(content, "编辑成功：");
            if (path == null) path = extractPathAfterPrefix(content, "编辑成功（宽松匹配）：");
            if (path != null) {
                modifiedFiles.add(normalizePath(path));
            }
            return;
        }
        // file_writer action=delete：✅ 文件已删除：/path/to/file
        if (content.contains("文件已删除") || content.contains("目录已删除")) {
            String path = extractPathAfterPrefix(content, "文件已删除：");
            if (path == null) path = extractPathAfterPrefix(content, "目录已删除：");
            if (path != null) {
                modifiedFiles.add("[已删除] " + normalizePath(path));
            }
        }
    }

    /** 从文本中提取指定前缀后的文件路径（取到行尾） */
    String extractPathAfterPrefix(String text, String prefix) {
        int idx = text.indexOf(prefix);
        if (idx < 0) return null;
        int start = idx + prefix.length();
        if (start >= text.length()) return null;
        // 取到行尾
        int end = text.indexOf('\n', start);
        if (end < 0) end = text.indexOf('\r', start);
        if (end < 0) end = text.length();
        String path = text.substring(start, end).trim();
        return path.isEmpty() ? null : path;
    }

    /** 规范化文件路径：在项目根下的转成相对路径，否则原样返回 */
    String normalizePath(String absPath) {
        if (absPath == null) return null;
        String projectRoot = ProjectRootContext.get();
        if (projectRoot != null && absPath.startsWith(projectRoot)) {
            String relative = absPath.substring(projectRoot.length());
            // 去掉前导分隔符
            if (relative.startsWith("/") || relative.startsWith("\\")) {
                relative = relative.substring(1);
            }
            return relative;
        }
        return absPath;
    }
}