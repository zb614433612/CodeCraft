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

    /**
     * 单行最大字符数，超限截断。
     *
     * <p>2000 → 8000：压缩过的 JS / 单行 JSON / 长 SQL 动辄几万字符，2000 会把一行切碎，
     * 模型为了看全只能再读一次。8000 字符约 4K token，触发频率极低（只对压缩文件生效），
     * 但触发时必须能「一次看清一行」——否则这次读取就白费了。</p>
     */
    public static final int MAX_LINE_LENGTH = 8000;

    /** 单行截断后缀 */
    public static final String LINE_TRUNCATION_SUFFIX =
            "... (line truncated to " + MAX_LINE_LENGTH + " chars)";

    /**
     * 输出大小硬上限（字节）。
     *
     * <p><b>这个值的判据是「一次读取能不能让模型把活干完」，不是「截小一点省 token」。</b>
     * 按实测基准算账：<b>输入缓存命中价只有 0.04 元/百万 token</b>（未命中价通常高数十倍，
     * 按 2~4 元/百万估算），平均每轮输入约 30 万 token —— 也就是说
     * <b>「上下文大」本身几乎不花钱：30 万 token 全命中一轮才 0.012 元</b>。
     * 真正烧钱的是<b>重复调用</b>：多跑一轮约 0.1 元（历史命中 + 新增内容未命中），
     * 而一次多给 32KB（约 16K token，仅首次未命中）约 0.05 元，之后每轮命中只要 0.0006 元。
     * 所以「截断省 0.05 元、换来模型多跑一轮 0.1 元」是净亏 2 倍；多跑十几次就是十几倍。</p>
     *
     * <p>历史演进（每一步都是被「读不完 → 反复读」逼出来的）：100KB → 14KB（对齐 16K 字符预算）
     * → 32KB（对齐 40K 字符预算，中等 Java 文件可一次读完）→ 现在 96KB，上下文预算同步到 120K 字符：
     * 覆盖 95% 以上的单文件。本项目最大的源文件 383KB 仍会走骨架/分段——那是真该截断的量级。</p>
     *
     * <p><b>真正的上限约束</b>：单个工具结果不应超过上下文预算的约 20%——30 万 token 的 20%
     * 约合 6 万 token（≈120K 中文字符）。这是「别把上下文窗口挤爆」的硬约束，
     * 不是「省钱」——省钱的正道是少几轮调用，而不是少几 KB 内容。</p>
     *
     * <p>⚠️ 与 {@code tool.result-budget.tools.file_explorer}（120000 字符）必须同步：
     * 工具层给得比上下文预算大，会重新出现「读到的 ≠ 进上下文的」二次裁剪；
     * 工具描述与 prompts/code_agent_prompt.txt 里写明的数值也需一并更新。</p>
     */
    public static final long MAX_OUTPUT_BYTES = 96 * 1024;

    /**
     * 未指定范围时默认读取行数。
     *
     * <p>与 {@link #MAX_OUTPUT_BYTES} 配合：<b>字节上限才是有效闸门</b>，行数上限只作防御
     * （防止超短行文件把行数撑爆）。96KB 预算下绝大多数代码文件先撞字节闸门，
     * 因此小文件可以一次读全，不需要模型自己翻页。</p>
     *
     * <p>5000 → 20000：短行文件（日志 / CSV / 单行很短的配置）一行只有十几字符，
     * 5000 行才 60KB —— 字节预算还没用完，行数就先截断了，模型看到「还有剩余」只能再读一次。
     * 行数上限本意只是防御，不该成为实际闸门。</p>
     */
    public static final int DEFAULT_LIMIT = 20000;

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
