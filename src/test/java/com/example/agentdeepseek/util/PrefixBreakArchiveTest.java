package com.example.agentdeepseek.util;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.test.util.ReflectionTestUtils;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 前缀断裂档案与判定逻辑的单元测试。
 *
 * <p>覆盖产品约定的五条：</p>
 * <ol>
 *   <li>同一会话只保留最近一次请求的完整上下文；</li>
 *   <li>最多 5 个会话，超出淘汰最久未写入的；</li>
 *   <li>「上一轮」= 一次 API 请求；</li>
 *   <li>压缩 / 裁剪属合法缩减，不落盘；</li>
 *   <li>新会话首轮不检测。</li>
 * </ol>
 */
class PrefixBreakArchiveTest {

    @TempDir
    Path tempDir;

    private PrefixBreakArchive archive;
    private ContextFingerprint fingerprint;

    @BeforeEach
    void setUp() {
        // 落盘目录指向临时目录，避免污染项目 logs/
        System.setProperty("LOG_PATH", tempDir.toString());
        archive = new PrefixBreakArchive();
        fingerprint = new ContextFingerprint();
        ReflectionTestUtils.setField(fingerprint, "archive", archive);
    }

    @AfterEach
    void tearDown() {
        System.clearProperty("LOG_PATH");
    }

    // ==================== 用例 ====================

    @Test
    void firstTurnOfNewSessionIsNotChecked() throws Exception {
        fingerprint.checkMessages(1L, "t1", 0, List.of(
                msg("system", "sys"), msg("user", "你好")));

        assertTrue(archiveFiles().isEmpty(), "新会话首轮没有基线，不应产生断裂档案");
    }

    @Test
    void contextModeSwitchSkipsBreakDetection() throws Exception {
        List<Map<String, Object>> first = List.of(
                msg("system", "sys"), msg("user", "老提问"), msg("assistant", "老回答"));
        fingerprint.checkMessages(1L, "t1", 0, first, "balanced");

        // 切到精简档：历史 reasoning 被置空、工具结果摘要化，消息形态整体不同
        List<Map<String, Object>> second = List.of(
                msg("system", "sys"), msg("user", "老提问（精简版）"), msg("assistant", "老回答"));
        fingerprint.checkMessages(1L, "t2", 1, second, "compact");

        assertTrue(archiveFiles().isEmpty(), "上下文模式切换属合法变更，不应落盘");
    }

    @Test
    void afterModeSwitchBaselineIsRebuilt() throws Exception {
        fingerprint.checkMessages(1L, "t1", 0, List.of(msg("system", "sys"), msg("user", "q1")), "balanced");
        // 切档：清基线、本轮不判定
        fingerprint.checkMessages(1L, "t2", 1, List.of(msg("system", "sys"), msg("user", "q1")), "compact");
        // 仍在精简档，正常追加 → 基线已重建，不应落盘
        List<Map<String, Object>> grown = new ArrayList<>();
        grown.add(msg("system", "sys"));
        grown.add(msg("user", "q1"));
        grown.add(msg("assistant", "a1"));
        fingerprint.checkMessages(1L, "t3", 2, grown, "compact");

        assertTrue(archiveFiles().isEmpty(), "切档后基线重建，后续正常增长不应落盘");
    }

    @Test
    void modeSwitchThenRealRewriteStillArchives() throws Exception {
        /*
          切档后有两轮盲区（与压缩一致）：切档轮清基线 → 下一轮重建基线（prev 为空，按首轮处理）
          → 再下一轮才恢复比对。这里验证「盲区过后，真实改写仍必须落盘」。
         */
        fingerprint.checkMessages(1L, "t1", 0, List.of(msg("system", "sys"), msg("user", "q1")), "balanced");
        // t2：切档轮，清基线、不判定
        fingerprint.checkMessages(1L, "t2", 1, List.of(msg("system", "sys"), msg("user", "q1")), "compact");
        // t3：基线重建轮（无 prev，按首轮处理，不判定）
        fingerprint.checkMessages(1L, "t3", 2, List.of(msg("system", "sys"), msg("user", "q1")), "compact");
        // t4：恢复观测，此处改写必须落盘
        fingerprint.checkMessages(1L, "t4", 3, List.of(msg("system", "sys"), msg("user", "被改写的内容")), "compact");

        assertEquals(1, archiveFiles().size(), "切档盲区过后，真实改写仍必须落盘");
    }

    @Test
    void normalGrowthDoesNotArchive() throws Exception {
        List<Map<String, Object>> first = List.of(
                msg("system", "sys"), msg("user", "hello"));
        fingerprint.checkMessages(1L, "t1", 0, first);

        List<Map<String, Object>> second = new ArrayList<>(first);
        second.add(msg("assistant", "hi there"));
        fingerprint.checkMessages(1L, "t1", 1, second);

        assertTrue(archiveFiles().isEmpty(), "纯追加属于正常增长，不应落盘");
    }

    @Test
    void rewriteBreakArchivesBothRounds() throws Exception {
        List<Map<String, Object>> first = List.of(
                msg("system", "sys"), msg("user", "老内容"));
        fingerprint.checkMessages(1L, "t1", 0, first);

        // 第 2 条被改写（长度变化）：模拟「内存发出 vs 落库重建」口径不一致
        List<Map<String, Object>> second = List.of(
                msg("system", "sys"), msg("user", "新的、更长的内容"));
        fingerprint.checkMessages(1L, "t2", 1, second);

        List<Path> files = archiveFiles();
        assertEquals(1, files.size(), "改写型断裂必须落盘一份档案");

        String text = Files.readString(files.get(0));
        assertTrue(text.contains("前缀断裂档案"), "档案必须带可识别的标题");
        assertTrue(text.contains("上一轮完整上下文"), "必须包含上一轮分区");
        assertTrue(text.contains("老内容"), "必须原样保留上一轮正文");
        assertTrue(text.contains("本轮完整上下文"), "必须包含本轮分区");
        assertTrue(text.contains("新的、更长的内容"), "必须原样保留本轮正文");
    }

    @Test
    void compactionWithChangedSummaryIsSkipped() throws Exception {
        List<Map<String, Object>> first = new ArrayList<>();
        first.add(msg("system", "sys"));
        first.add(msg("user", "【历史对话摘要 · 仅供背景参考】第一版摘要"));
        first.add(msg("assistant", "旧回答"));
        first.add(msg("user", "老提问"));
        fingerprint.checkMessages(1L, "t1", 0, first);

        // 压缩后：摘要换成第二版，中间历史被覆盖
        List<Map<String, Object>> second = new ArrayList<>();
        second.add(msg("system", "sys"));
        second.add(msg("user", "【历史对话摘要 · 仅供背景参考】第二版摘要，内容更长"));
        second.add(msg("user", "老提问"));
        fingerprint.checkMessages(1L, "t2", 1, second);

        assertTrue(archiveFiles().isEmpty(), "压缩属于合法缩减，不应落盘");
    }

    @Test
    void compactionWithShrunkMessagesIsSkipped() throws Exception {
        List<Map<String, Object>> first = List.of(
                msg("system", "sys"),
                msg("user", "a"), msg("assistant", "b"), msg("user", "c"));
        fingerprint.checkMessages(1L, "t1", 0, first);

        // 条数减少且无摘要变化：按裁剪处理
        List<Map<String, Object>> second = List.of(
                msg("system", "sys"), msg("user", "c"));
        fingerprint.checkMessages(1L, "t2", 1, second);

        assertTrue(archiveFiles().isEmpty(), "条数缩减属于合法裁剪，不应落盘");
    }

    @Test
    void snapshotKeepsOnlyLatestRequestPerSession() {
        List<Map<String, Object>> first = List.of(msg("user", "第一次"));
        List<Map<String, Object>> second = List.of(msg("user", "第二次"), msg("assistant", "回答"));

        assertNull(archive.swap(1L, first, null), "首次写入没有上一轮快照");
        PrefixBreakArchive.Snapshot prev = archive.swap(1L, second, null);

        assertNotNull(prev, "第二次写入应返回上一轮快照");
        assertEquals(1, prev.messageCount(), "上一轮快照应只包含第一次请求的 1 条消息");
        assertTrue(prev.hasContent(), "上一轮快照应保留完整内容");
    }

    @Test
    void snapshotEvictsOldestSessionBeyondFive() {
        for (long i = 1; i <= 6; i++) {
            archive.swap(i, List.of(msg("user", "会话" + i)), null);
        }

        assertNull(archive.swap(1L, List.of(msg("user", "再来一次")), null),
                "第 6 个会话写入时应淘汰最久未写入的会话 1");
        assertNotNull(archive.swap(6L, List.of(msg("user", "再来一次")), null),
                "最近写入的会话 6 应保留");
    }

    @Test
    void archiveKeepsAtMostTenFilesAndDropsOldest() throws Exception {
        // 连续制造 12 次改写型断裂（每次两次请求：建立基线 + 改写）
        for (int i = 0; i < 12; i++) {
            fingerprint.checkMessages(1L, "t" + i, 0, List.of(
                    msg("system", "sys"), msg("user", "旧-" + i)));
            fingerprint.checkMessages(1L, "t" + i, 1, List.of(
                    msg("system", "sys"), msg("user", "新-" + i + "-改写")));
            // 拉开写入时间，保证「最老」判定稳定（文件时间精度为毫秒）
            Thread.sleep(5);
        }

        List<Path> files = archiveFiles();
        assertEquals(10, files.size(), "档案最多保留 10 份");
        assertFalse(files.stream().anyMatch(p -> p.getFileName().toString().contains("-t0-")),
                "最老的档案（t0）应已被清理");
    }

    @Test
    void dynamicInjectedBlockDoesNotTriggerBreak() throws Exception {
        List<Map<String, Object>> first = new ArrayList<>();
        first.add(msg("system", "sys"));
        first.add(msg("user", "q1"));
        first.add(msg("system", "[动态运行时注入] 执行模式：自动"));
        fingerprint.checkMessages(1L, "t1", 0, first);

        // 注入块换位置 + 内容变化，其余消息不变：不应判为断裂
        List<Map<String, Object>> second = new ArrayList<>();
        second.add(msg("system", "sys"));
        second.add(msg("user", "q1"));
        second.add(msg("assistant", "a1"));
        second.add(msg("system", "[动态运行时注入] 执行模式：手动"));
        fingerprint.checkMessages(1L, "t1", 1, second);

        assertTrue(archiveFiles().isEmpty(), "动态注入块不参与比对，不应落盘");
    }

    // ==================== 工具方法 ====================

    private static Map<String, Object> msg(String role, String content) {
        Map<String, Object> m = new HashMap<>();
        m.put("role", role);
        m.put("content", content);
        return m;
    }

    private List<Path> archiveFiles() throws Exception {
        Path dir = tempDir.resolve("prefix-breaks");
        if (!Files.isDirectory(dir)) {
            return List.of();
        }
        try (Stream<Path> stream = Files.list(dir)) {
            return stream.filter(Files::isRegularFile).sorted().toList();
        }
    }
}
