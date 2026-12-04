package com.example.agentdeepseek.tool.impl.readfile;

import lombok.extern.slf4j.Slf4j;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.Charset;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * 流式文件读取引擎
 * <p>
 * 基于 {@link Files#lines(Path, Charset)} 实现流式读取，避免大文件 OOM。
 * 支持行范围模式、分页模式、单行截断、输出大小限制。
 */
@Slf4j
public final class FileReadEngine {

    private FileReadEngine() {}

    /** 单行最大字符数，超限截断 */
    public static final int MAX_LINE_LENGTH = 2000;

    /** 单行截断后缀 */
    public static final String LINE_TRUNCATION_SUFFIX =
            "... (line truncated to " + MAX_LINE_LENGTH + " chars)";

    /**
     * 输出大小硬上限（字节）。
     *
     * <p><b>必须小于 {@code tool.result-budget.tools.file_explorer}</b>（当前 40000 字符）。
     * 早期设 100KB，但工具结果在进入上下文前还会被 {@code ToolResultBudget} 裁到 16KB ——
     * 也就是每次读取有约 84% 的内容被丢掉，而截断标记又提示模型「分段读取」。
     * 模型据此反复回读同一文件，形成「永远读不完」的正反馈（实测单个 7000 行文件
     * 要读近 20 次，一次任务累计上百次 read 调用）。</p>
     *
     * <p>此后先收到 14KB（与当时的 16KB 字符预算对齐），解决了「二次裁剪」问题。
     * 但 14KB 装不下一个中等规模的 Java 文件（400~500 行、中文注释多时约 25~30KB），
     * 模型仍要读 2~3 次。现在提到 32KB 并同步把上下文预算提到 40000 字符：
     * 这类文件可以一次读完，总 token 反而更少（省掉重复的头部元信息与多轮对话开销）。</p>
     *
     * <p>⚠️ 两者必须同步调整：工具层给得比上下文预算大，会重新出现「读到的 ≠ 进上下文的」。
     * 另外工具描述（FileExplorerTool#getDescription 与 start_line 参数说明）和
     * prompts/code_agent_prompt.txt 里都写明了「32KB」，改动本常量时需一并更新。</p>
     */
    public static final long MAX_OUTPUT_BYTES = 32 * 1024; // 32KB（< 40000 字符上下文预算）

    /**
     * 未指定范围时默认读取行数。
     *
     * <p>与 {@link #MAX_OUTPUT_BYTES} 配合：<b>字节上限才是有效闸门</b>，行数上限只作防御
     * （防止超短行文件把行数撑爆）。32KB 预算下绝大多数代码文件先撞字节闸门，
     * 因此小文件可以一次读全，不需要模型自己翻页。</p>
     */
    public static final int DEFAULT_LIMIT = 5000;

    /** 默认分页大小 */
    public static final int DEFAULT_PAGE_SIZE = 50;

    /** 二进制检测采样大小 */
    private static final int BINARY_SAMPLE_SIZE = 4096;

    /** 二进制判定阈值（空字节比例） */
    private static final double BINARY_NULL_THRESHOLD = 0.05;

    // =========================== 主入口 ===========================

    /**
     * 流式读取文件内容
     *
     * @param filePath  文件路径
     * @param charset   字符编码（由外部检测传入）
     * @param startLine 起始行号（1-based），null 表示从第1行开始
     * @param endLine   结束行号（1-based），null 表示读到末尾/上限
     * @param page      页码（1-based），null 表示不使用分页
     * @param pageSize  每页行数，null 使用默认值
     * @return 读取结果
     * @throws IOException 读取异常
     */
    public static FileReadResult read(Path filePath, Charset charset,
                                      Integer startLine, Integer endLine,
                                      Integer page, Integer pageSize) throws IOException {
        // 确定读取范围
        int fromLine;
        int maxLines;

        boolean hasStartEnd = startLine != null || endLine != null;
        boolean hasPage = page != null;

        if (hasStartEnd) {
            // 行范围模式
            fromLine = (startLine != null) ? Math.max(1, startLine) : 1;
            int rawEnd = (endLine != null) ? endLine : Integer.MAX_VALUE;
            maxLines = (rawEnd >= fromLine) ? (rawEnd - fromLine + 1) : 0;
            // 不设硬上限，让 endLine 决定
            if (maxLines <= 0 || maxLines == Integer.MAX_VALUE) {
                maxLines = Integer.MAX_VALUE;
            }
        } else if (hasPage) {
            // 分页模式
            int p = Math.max(1, page);
            int ps = (pageSize != null) ? Math.max(1, pageSize) : DEFAULT_PAGE_SIZE;
            fromLine = (p - 1) * ps + 1;
            maxLines = ps;
        } else {
            // 默认模式：读取前 DEFAULT_LIMIT 行
            fromLine = 1;
            maxLines = DEFAULT_LIMIT;
        }

        // 流式读取
        return readLines(filePath, charset, fromLine, maxLines);
    }

    // =========================== 流式核心 ===========================

    /**
     * 流式读取指定范围的行
     */
    private static FileReadResult readLines(Path filePath, Charset charset,
                                             int fromLine, int maxLines) throws IOException {
        List<String> lines = new ArrayList<>();
        long totalSeen = 0;          // 所有遍历过的行（跳过+读取）
        boolean hasMore = false;
        boolean lineTruncated = false;
        boolean outputTruncated = false;
        long outputBytes = 0;

        try (Stream<String> stream = Files.lines(filePath, charset)) {
            Iterator<String> it = stream.iterator();

            while (it.hasNext()) {
                String rawLine = it.next();
                totalSeen++;

                if (totalSeen < fromLine) {
                    // 跳过起始行之前的内容
                    continue;
                }

                if (lines.size() >= maxLines) {
                    hasMore = true;
                    break;
                }

                // --- P1: 单行截断 ---
                String line = rawLine;
                if (line.length() > MAX_LINE_LENGTH) {
                    line = line.substring(0, MAX_LINE_LENGTH) + LINE_TRUNCATION_SUFFIX;
                    lineTruncated = true;
                }

                lines.add(line);

                // --- P2: 输出大小限制 ---
                outputBytes += estimateBytes(line, charset);
                if (outputBytes > MAX_OUTPUT_BYTES && lines.size() >= 10) {
                    // 至少输出 10 行，避免空结果
                    outputTruncated = true;
                    // 继续检查是否还有更多行
                    hasMore = it.hasNext();
                    break;
                }
            }
        }

        int actualStart = fromLine;
        int actualEnd = fromLine + lines.size() - 1;

        // 真实总行数：截断时需要额外统计一次（带缓存，同一文件反复续读不会重复遍历）；
        // 未截断说明已读到文件末尾，此时 totalSeen 就是真实行数，无需再统计
        long fileTotalLines = hasMore ? countTotalLines(filePath, charset) : totalSeen;

        return new FileReadResult(
                filePath, charset, lines,
                actualStart, actualEnd, totalSeen, fileTotalLines,
                hasMore, lineTruncated, outputTruncated
        );
    }

    // =========================== 目录读取 ===========================

    /**
     * 读取目录条目列表
     */
    public static FileReadResult readDirectory(Path dirPath) throws IOException {
        List<FileReadResult.DirectoryEntry> entries;
        try (Stream<Path> paths = Files.list(dirPath)) {
            entries = paths
                    .map(path -> {
                        String name = path.getFileName().toString();
                        boolean isDir = Files.isDirectory(path);
                        boolean isLink = Files.isSymbolicLink(path);
                        return new FileReadResult.DirectoryEntry(name, isDir, isLink);
                    })
                    .sorted(Comparator.comparing(FileReadResult.DirectoryEntry::displayName))
                    .collect(Collectors.toList());
        }
        return new FileReadResult(dirPath, entries);
    }

    // =========================== 二进制检测 ===========================

    /**
     * 检测文件是否为二进制（检查前 4KB 的空字节比例）
     */
    public static boolean isBinaryFile(Path filePath) throws IOException {
        long size = Files.size(filePath);
        if (size <= 0) return false;

        int sampleSize = (int) Math.min(size, BINARY_SAMPLE_SIZE);
        byte[] sample = new byte[sampleSize];
        try (InputStream is = Files.newInputStream(filePath)) {
            int bytesRead = is.read(sample);
            if (bytesRead <= 0) return false;

            int nullCount = 0;
            for (int i = 0; i < bytesRead; i++) {
                if (sample[i] == 0) nullCount++;
            }
            return (double) nullCount / bytesRead > BINARY_NULL_THRESHOLD;
        }
    }

    // =========================== 行数统计 ===========================

    /** 行数统计缓存（key = 绝对路径|大小|修改时间），避免续读时反复遍历同一文件 */
    private static final Map<String, Long> LINE_COUNT_CACHE = new ConcurrentHashMap<>();

    /** 缓存条目上限，超过则整体清空（场景简单，无需精细淘汰） */
    private static final int LINE_COUNT_CACHE_MAX = 64;

    /**
     * 统计文件真实总行数。
     *
     * <p>为什么需要：截断时 {@code totalSeen} 只是「已遍历的行数」，输出「至少 N 行」
     * 让模型无法判断还要读几次，只能一段段试——这正是反复读取的根源之一。
     * 给出真实行数后，输出层才能算出「还剩多少、续读从第几行开始」。</p>
     *
     * <p>成本：一次顺序遍历（10MB 文件约几十毫秒）。只在发生截断时调用，
     * 且按「路径 + 大小 + 修改时间」缓存，同一文件多次续读不会重复统计；
     * 文件被修改时缓存键自然失效。</p>
     *
     * @return 总行数；统计失败返回 -1（调用方应降级使用「已遍历行数」）
     */
    public static long countTotalLines(Path filePath, Charset charset) {
        String key;
        try {
            key = filePath.toAbsolutePath() + "|" + Files.size(filePath)
                    + "|" + Files.getLastModifiedTime(filePath).toMillis();
        } catch (Exception e) {
            return -1L;
        }
        Long cached = LINE_COUNT_CACHE.get(key);
        if (cached != null) {
            return cached;
        }
        long count;
        try (Stream<String> stream = Files.lines(filePath, charset)) {
            count = stream.count();
        } catch (Exception e) {
            log.debug("统计文件总行数失败: {} - {}", filePath, e.getMessage());
            return -1L;
        }
        if (LINE_COUNT_CACHE.size() >= LINE_COUNT_CACHE_MAX) {
            LINE_COUNT_CACHE.clear();
        }
        LINE_COUNT_CACHE.put(key, count);
        return count;
    }

    /** 清空行数缓存（测试用） */
    static void clearLineCountCache() {
        LINE_COUNT_CACHE.clear();
    }

    // =========================== 工具方法 ===========================

    /**
     * 估算字符串的字节数
     */
    private static long estimateBytes(String text, Charset charset) {
        return text.getBytes(charset).length + 1L; // +1 换行符
    }

    /**
     * 截断单行
     */
    public static String truncateLine(String line) {
        if (line.length() <= MAX_LINE_LENGTH) {
            return line;
        }
        return line.substring(0, MAX_LINE_LENGTH) + LINE_TRUNCATION_SUFFIX;
    }
}
