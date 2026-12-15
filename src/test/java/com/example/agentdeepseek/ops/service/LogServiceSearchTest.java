package com.example.agentdeepseek.ops.service;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 日志搜索分页语义测试（批次 11c-3：由 main 自检转为 JUnit）。
 *
 * <p><b>为什么必须转 JUnit</b>：原来这些断言写在 {@code main} 方法里，
 * 单元测试框架不会执行它 —— 也就是说这几条规则<b>从来没进过 CI</b>。
 * 改完之后它们才真正跟着 {@code mvn test} 一起跑。</p>
 *
 * <p><b>为什么需要这层测试</b>：这是一次「静默失效」型 bug：代码不报错、不抛异常、
 * 接口照常返回 200，只是<b>返回的是文件里最旧的那一段</b>。用户看到的现象是
 * 「09:55 之后的日志不见了」，实际一条都没丢 —— 这类问题只能靠数据断言发现，
 * 肉眼审查极易漏掉。</p>
 *
 * <h3>回归目标（修复的核心契约）</h3>
 * <ol>
 *   <li><b>page=1 必须是最新的一页</b>，而非文件开头的一页；</li>
 *   <li><b>total 必须是真实命中总数</b>，不受分页窗口大小影响；</li>
 *   <li><b>page 递增 = 向更早翻页</b>，且相邻页不重叠（滚动加载不会出现重复行）；</li>
 *   <li><b>滑动窗口不能丢最新数据</b>：即使命中数远超 page*size，最新几条仍要取得到；</li>
 *   <li><b>页码越界时返回空页但 total 仍准确</b>（不能把总数一起弄丢）。</li>
 * </ol>
 */
class LogServiceSearchTest {

    /** 日志行数：远超 page*size，用来暴露「只收集最旧 N 条」的旧缺陷 */
    private static final int TOTAL_LINES = 5000;

    private static final DateTimeFormatter TIME_FMT = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss.SSS");

    @TempDir
    Path tempDir;

    private LogService service;

    @BeforeEach
    void setUp() throws IOException {
        Path appLog = tempDir.resolve("app.log");
        // 生成 TOTAL_LINES 行递增时间戳日志：第 1 行最旧，最后一行最新
        // 每行都带唯一序号 SEQ=i，便于断言「取到的是哪一段」
        StringBuilder sb = new StringBuilder();
        LocalDate base = LocalDate.now();
        for (int i = 0; i < TOTAL_LINES; i++) {
            String time = base.atStartOfDay()
                    .plusSeconds(i)
                    .atZone(ZoneId.systemDefault())
                    .format(TIME_FMT);
            sb.append(time).append(" INFO  com.example.Demo - line SEQ=").append(i).append('\n');
        }
        Files.writeString(appLog, sb.toString(), StandardCharsets.UTF_8);
        // app.log 的修改时间必须是今天，否则「可用日期」里不会包含它，搜索直接返回空
        Files.setLastModifiedTime(appLog, FileTime.fromMillis(System.currentTimeMillis()));

        System.setProperty("LOG_PATH", tempDir.toString());
        service = new LogService();
    }

    @AfterEach
    void tearDown() {
        // 系统属性是全局的，不清理会污染同一 JVM 里的其它用例
        System.clearProperty("LOG_PATH");
    }

    @Test
    @DisplayName("page=1 返回最新一页，而不是文件开头")
    void pageOneIsNewest() {
        int size = 20;
        LogService.SearchResult r = service.search(null, null, null, 1, size);

        assertFalse(r.lines().isEmpty(), "应有结果");
        // 该页最后一行应当是整个文件里最新的一行
        assertTrue(r.lines().get(r.lines().size() - 1).content().contains("SEQ=" + (TOTAL_LINES - 1)),
                "page=1 的最后一行应是最新一条（SEQ=" + (TOTAL_LINES - 1) + "）");
        // 该页最早一行 = 最新一条往前数 size-1 条
        assertTrue(r.lines().get(0).content().contains("SEQ=" + (TOTAL_LINES - size)),
                "page=1 的第一行应是 SEQ=" + (TOTAL_LINES - size));
    }

    @Test
    @DisplayName("total 是真实命中总数，不被分页窗口截断")
    void totalIsAccurate() {
        // 不带关键词 = 全部行命中
        LogService.SearchResult r = service.search(null, null, null, 1, 20);
        assertEquals(TOTAL_LINES, r.total(), "total 应为全部行数，而不是本页条数");
    }

    @Test
    @DisplayName("page=2 比 page=1 更旧")
    void pagingGoesBackward() {
        int size = 20;
        LogService.SearchResult p1 = service.search(null, null, null, 1, size);
        LogService.SearchResult p2 = service.search(null, null, null, 2, size);

        assertFalse(p1.lines().isEmpty(), "page=1 应有结果");
        assertFalse(p2.lines().isEmpty(), "page=2 应有结果");

        int p1FirstSeq = extractSeq(p1.lines().get(0).content());
        int p2LastSeq = extractSeq(p2.lines().get(p2.lines().size() - 1).content());
        assertTrue(p2LastSeq < p1FirstSeq,
                "page=2 的最后一行应比 page=1 的第一行更旧：" + p2LastSeq + " vs " + p1FirstSeq);
    }

    @Test
    @DisplayName("相邻页首尾衔接，无重叠无缺口")
    void pagesDoNotOverlap() {
        int size = 20;
        LogService.SearchResult p1 = service.search(null, null, null, 1, size);
        LogService.SearchResult p2 = service.search(null, null, null, 2, size);

        assertFalse(p1.lines().isEmpty(), "page=1 应有结果");
        assertFalse(p2.lines().isEmpty(), "page=2 应有结果");

        int p1FirstSeq = extractSeq(p1.lines().get(0).content());
        int p2LastSeq = extractSeq(p2.lines().get(p2.lines().size() - 1).content());
        assertEquals(p1FirstSeq - 1, p2LastSeq,
                "page=2 的最后一行应紧邻 page=1 第一行的前一条（重叠会让滚动加载出现重复行）");
    }

    @Test
    @DisplayName("大页尺寸下窗口保留全部行，末行最新")
    void largePageSizeKeepsAllRows() {
        // 取一个很大的 size，让 maxCollect 远超总行数，验证窗口没有丢数据
        LogService.SearchResult r = service.search(null, null, null, 1, TOTAL_LINES);

        assertEquals(TOTAL_LINES, r.lines().size(), "size 足够大时应返回全部行");
        assertTrue(r.lines().get(r.lines().size() - 1).content().contains("SEQ=" + (TOTAL_LINES - 1)),
                "末行应是最新一条");
    }

    @Test
    @DisplayName("小窗口下仍取最新 5 行")
    void smallPageReturnsNewestFive() {
        LogService.SearchResult r = service.search(null, null, null, 1, 5);

        assertEquals(5, r.lines().size(), "应返回 5 行");
        assertEquals(TOTAL_LINES - 1, extractSeq(r.lines().get(4).content()), "最后一行是最新一条");
        assertEquals(TOTAL_LINES - 5, extractSeq(r.lines().get(0).content()), "第一行是往前数第 5 条");
    }

    @Test
    @DisplayName("页码越界：返回空页，但 total 仍是真实命中数")
    void outOfRangePageKeepsRealTotal() {
        // page 极大时 (page-1)*size 在 int 上会溢出 —— 代码用 long 计算 + clamp 规避，
        // 表现为「返回空页」，而非窗口算错导致的异常或总数为 0
        LogService.SearchResult r = service.search(null, null, null, 500000, 5000);

        assertTrue(r.lines().isEmpty(), "越界页应返回空列表");
        assertEquals(TOTAL_LINES, r.total(), "total 不能因为翻到越界页就变成 0");
    }

    @Test
    @DisplayName("关键词过滤：total 是过滤后的命中数")
    void keywordFilterCountsFilteredTotal() {
        // SEQ=4999 这个串只在该行出现（SEQ=499 会被 4999 包含，所以必须用完整序号）
        LogService.SearchResult r = service.search("SEQ=4999", null, null, 1, 20);

        assertEquals(1, r.total(), "精确序号只应命中 1 行");
        assertEquals(1, r.lines().size(), "该页应返回 1 行");
        assertNotNull(r.date(), "结果应带上目标日期");
    }

    /** 从句子里抽出 SEQ=N 的 N */
    private int extractSeq(String line) {
        int idx = line.lastIndexOf("SEQ=");
        if (idx < 0) return -1;
        int start = idx + 4;
        int end = start;
        while (end < line.length() && Character.isDigit(line.charAt(end))) end++;
        return Integer.parseInt(line.substring(start, end));
    }
}
