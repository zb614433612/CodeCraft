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

        StringBuilder sb = new StringBuilder();

        // --- 文件元信息 ---
        sb.append("路径: ").append(filePath.toAbsolutePath()).append("\n");
        sb.append("编码: ").append(result.getCharset().name()).append("\n");
        sb.append("类型: 文件\n");

        // --- 行数信息 ---
        // 关键改造：给出「文件真实总行数」与「剩余多少行、从第几行续读」。
        // 旧版只输出「至少 N 行」——那只是本次遍历到的行数，模型无法判断还要读几次，
        // 只能一段段盲目试，这是重复读取的直接诱因。
        long fileTotal = result.getFileTotalLines();
        if (fileTotal > 0) {
            sb.append("总行数: ").append(fileTotal).append(" 行\n");
            sb.append("本次显示: 第 ").append(startLine).append(" - ").append(endLine).append(" 行");
            int percent = (int) Math.round(Math.min(1.0d, (double) endLine / fileTotal) * 100);
            sb.append("（读到 ").append(percent).append("%）\n");
            if (endLine < fileTotal) {
                sb.append("剩余: 第 ").append(endLine + 1).append(" - ").append(fileTotal)
                        .append(" 行，共 ").append(fileTotal - endLine).append(" 行未读\n");
            }
        } else {
            // 降级：统计失败时退回「至少 N 行」的保守表述
            sb.append(hasMore ? "行数: 至少 " : "行数: ").append(totalLines).append(" 行");
            sb.append(" | 本次显示: ").append(startLine).append(" - ").append(endLine);
            sb.append("\n");
        }

        // 截断标记（单行超长属于字段级截断，保留；整条结果体积统一由 ToolResultBudget 处理）
        if (lineTruncated) {
            sb.append("注意: 部分行因超长已被截断（上限 ").append(FileReadEngine.MAX_LINE_LENGTH).append(" 字符）\n");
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
            sb.append("本次输出已截断，文件后续内容未读入上下文。");
            if (fileTotal > 0 && endLine < fileTotal) {
                int suggestEnd = (int) Math.min(fileTotal, endLine + 300);
                sb.append("续读可用 start_line=").append(endLine + 1)
                        .append(", end_line=").append(suggestEnd).append("；");
            }
            sb.append("若已能定位到要修改的位置，请直接开始修改，不要重复读取本文件；")
                    .append("确需补充时，优先用 symbol=\"方法名\" 精确取某个定义，")
                    .append("或用 action=\"grep\" 定位行号后只读该小段（单次不超过 300 行）。\n");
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
