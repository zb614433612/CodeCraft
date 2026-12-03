package com.example.agentdeepseek.tool.impl.readfile;

import java.nio.file.Path;
import java.util.List;

/**
 * 文件读取结果格式化器
 * <p>
 * 将 {@link FileReadResult} 转换为结构化的文本输出，供 LLM 解析。
 * 输出格式包含文件元信息（路径、编码、行数范围）和带行号的内容。
 */
public final class FileOutputFormatter {

    private FileOutputFormatter() {}

    /** 分隔线长度 */
    private static final int SEPARATOR_LENGTH = 60;

    /**
     * 格式化文件读取结果
     */
    public static String format(FileReadResult result) {
        if (result.isDirectory()) {
            return formatDirectory(result);
        }
        return formatFile(result);
    }

    /**
     * 格式化目录列表
     */
    private static String formatDirectory(FileReadResult result) {
        Path dirPath = result.getFilePath();
        List<FileReadResult.DirectoryEntry> entries = result.getDirectoryEntries();

        StringBuilder sb = new StringBuilder();
        sb.append("路径: ").append(dirPath.toAbsolutePath()).append("\n");
        sb.append("类型: 目录\n");
        sb.append("条目数: ").append(entries.size()).append("\n");
        sb.append(separator()).append("\n");

        for (FileReadResult.DirectoryEntry entry : entries) {
            sb.append(entry.displayName()).append("\n");
        }

        sb.append(separator());
        return sb.toString();
    }

    /**
     * 格式化文件内容
     */
    private static String formatFile(FileReadResult result) {
        Path filePath = result.getFilePath();
        List<String> lines = result.getLines();
        int startLine = result.getStartLine();
        int endLine = result.getEndLine();
        long totalLines = result.getTotalLines();
        boolean hasMore = result.isHasMore();
        boolean lineTruncated = result.isLineTruncated();
        boolean outputTruncated = result.isOutputTruncated();

        StringBuilder sb = new StringBuilder();

        // --- 文件元信息 ---
        sb.append("路径: ").append(filePath.toAbsolutePath()).append("\n");
        sb.append("编码: ").append(result.getCharset().name()).append("\n");
        sb.append("类型: 文件\n");

        // 行数信息（去掉「(未完)」：是否够用应由模型按任务判断，而不是被系统暗示「必须读完」）
        sb.append("行数: ").append(totalLines).append(" 行");
        sb.append(" | 本次显示: ").append(startLine).append(" - ").append(endLine);
        sb.append("\n");

        // 截断标记
        if (lineTruncated) {
            sb.append("注意: 部分行因超长已被截断（上限 ").append(FileReadEngine.MAX_LINE_LENGTH).append(" 字符）\n");
        }
        if (outputTruncated) {
            sb.append("注意: 单次输出已达上限（")
                    .append(FileReadEngine.MAX_OUTPUT_BYTES / 1024)
                    .append(" KB），后续内容未包含在本次结果中；如需补充，请用 start_line/end_line 精确读取指定行段。\n");
        }

        sb.append(separator()).append("\n");

        // --- 内容主体 ---
        if (lines.isEmpty()) {
            sb.append("（文件为空）\n");
        } else {
            int lineNumWidth = String.valueOf(endLine).length();
            for (int i = 0; i < lines.size(); i++) {
                String lineNum = String.format("%" + lineNumWidth + "d", startLine + i);
                sb.append(" ").append(lineNum).append(" │ ").append(lines.get(i)).append("\n");
            }
        }

        sb.append(separator()).append("\n");

        /*
          翻页提示（治本改造：从「催你继续读」改为「够用就动手」）。

          原文案是「还有约 N 行未显示，使用 page/page_size 参数分页查看」——
          模型会把它当成系统指令，一路翻页直到把整个文件读完，单个大文件因此
          要调用十几次 read，轮次成本远超省下的那点 token。

          现在明确给出「定位到就动手」的默认动作，并给续读加上具体上限
          （单次不超过 300 行），把开放式翻页收敛成按需取段。
         */
        if (hasMore) {
            long remaining = Math.max(0, totalLines - endLine);
            sb.append("本次未显示的约 ").append(remaining).append(" 行未读入上下文。")
                    .append("若已能定位到要修改的位置，请直接开始修改，不要重复读取本文件；")
                    .append("确需补充时，先用 action=\"grep\" 定位行号，")
                    .append("再用 start_line/end_line 只读该小段（单次不超过 300 行）。\n");
        }

        return sb.toString();
    }

    private static String separator() {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < SEPARATOR_LENGTH; i++) {
            sb.append('━');
        }
        return sb.toString();
    }
}
