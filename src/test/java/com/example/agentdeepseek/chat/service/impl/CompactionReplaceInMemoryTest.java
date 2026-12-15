package com.example.agentdeepseek.chat.service.impl;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * 压缩内存态替换（replaceInMemoryCore）— 自检程序
 *
 * <p>覆盖 2026-12-06 的两处修复。这两处错误的共同特点是<b>不报异常</b>，只表现为
 * 「模型突然不知道为什么之前聊过什么」或「缓存命中率莫名下降」，所以必须锁死行为：</p>
 *
 * <ol>
 *   <li><b>旧摘要不能先删后判</b>：真实历史不足以撑起保护带时（长工具循环里很常见），
 *       旧实现先删旧摘要、再因上界 &lt;= 0 直接返回 → 本轮历史背景凭空消失，
 *       而数据库里摘要还在，下一轮重建又回来；</li>
 *   <li><b>旧摘要不参与轮次计数</b>：它也是 role=user，算进去会让定位点前移，
 *       结果压出「两条摘要 + 新摘要没覆盖任何真实历史」；</li>
 *   <li><b>注入块的位置口径</b>：压缩区间内丢弃、保护带内保留、真实系统提示词永远保留。</li>
 * </ol>
 *
 * <p>运行方式（mvn test-compile 后）：
 * {@code java -cp target/classes;target/test-classes com.example.agentdeepseek.service.impl.CompactionReplaceInMemoryTest}</p>
 */
public class CompactionReplaceInMemoryTest {

    static int passed = 0;
    static int failed = 0;

    /** 与 CompactionService.HISTORY_SUMMARY_PREFIX 的开头一致（识别旧摘要靠前 12 字符） */
    static final String SUMMARY_PREFIX = "【历史对话摘要 · 仅供背景参考】";

    public static void main(String[] args) {
        System.out.println("═══════════════════════════════════════════");
        System.out.println("  压缩内存态替换 — 自检");
        System.out.println("═══════════════════════════════════════════\n");

        // ===== 修复一：旧摘要不能先删后判 =====
        test("T1 真实历史不足保护带 → 旧摘要必须原样保留", () -> {
            List<Map<String, Object>> msgs = list(
                    sys("你是助手"),
                    summary("旧摘要内容"),
                    user("问题1"),
                    asst("回答1"));
            // 保护 3 轮，但真实提问只有 1 条 → 上界为 -1
            CompactionService.replaceInMemoryCore(msgs, 3, "新摘要");
            assertEquals(4, msgs.size(), "消息数必须不变");
            assertTrue(contains(msgs, "旧摘要内容"), "旧摘要必须保留（这是修复点：旧实现会先删掉它）");
            assertTrue(!contains(msgs, "新摘要"), "不应插入新摘要");
        });

        test("T2 只有系统提示词 → 不插入、不删除", () -> {
            List<Map<String, Object>> msgs = list(sys("你是助手"));
            CompactionService.replaceInMemoryCore(msgs, 2, "新摘要");
            assertEquals(1, msgs.size(), "消息数不变");
            assertTrue(!contains(msgs, "新摘要"), "不应插入摘要");
        });

        // ===== 正常压缩 =====
        test("T3 正常压缩 → 旧摘要被新摘要替换，且只留一条", () -> {
            List<Map<String, Object>> msgs = list(
                    sys("你是助手"),
                    summary("旧摘要内容"),
                    user("问题1"), asst("回答1"),
                    user("问题2"), asst("回答2"));
            CompactionService.replaceInMemoryCore(msgs, 1, "新摘要");
            assertEquals(4, msgs.size(), "期望 system + 新摘要 + Q2 + A2");
            assertTrue(contains(msgs, "新摘要"), "新摘要必须插入");
            assertTrue(!contains(msgs, "旧摘要内容"), "旧摘要必须被替换掉");
            assertTrue(!contains(msgs, "问题1"), "压缩区间内的提问被移除");
            assertTrue(!contains(msgs, "回答1"), "压缩区间内的回答被移除");
            assertTrue(contains(msgs, "问题2") && contains(msgs, "回答2"), "保护带必须保留");
            assertEquals(1, countSummaries(msgs), "只能有一条摘要（出现两条说明定位点前移了）");
        });

        test("T4 旧摘要不参与轮次计数 → 不会压出两条摘要", () -> {
            List<Map<String, Object>> msgs = list(
                    sys("你是助手"),
                    summary("旧摘要内容"),
                    user("问题1"), asst("回答1"));
            // 保护 2 轮：若旧摘要被当成一轮，"倒数第 2 条 user"正好落在旧摘要上，
            // 压缩区间只含 system，旧摘要留在原地 + 兜底插入新摘要 → 两条摘要。
            CompactionService.replaceInMemoryCore(msgs, 2, "新摘要");
            assertEquals(1, countSummaries(msgs), "不允许出现两条摘要");
            assertTrue(contains(msgs, "旧摘要内容"), "本次未压缩，旧摘要应保持原样");
        });

        // ===== 注入块与系统提示词 =====
        test("T5 压缩区间内的注入块被丢弃，保护带内保留", () -> {
            List<Map<String, Object>> msgs = list(
                    sys("你是助手"),
                    injected("注入块A"),
                    user("问题1"), asst("回答1"),
                    injected("注入块B"),
                    user("问题2"), asst("回答2"));
            CompactionService.replaceInMemoryCore(msgs, 1, "新摘要");
            assertTrue(!contains(msgs, "注入块A"), "压缩区间内的注入块应被丢弃");
            assertTrue(!contains(msgs, "注入块B"), "紧邻压缩边界的注入块也应被丢弃（与重建侧 id<=水位线 口径一致）");
            assertTrue(contains(msgs, "你是助手"), "真实系统提示词必须保留");
            assertTrue(contains(msgs, "问题2") && contains(msgs, "回答2"), "保护带保留");
        });

        test("T6 摘要插在真实系统提示词之后，不能顶到最前", () -> {
            List<Map<String, Object>> msgs = list(
                    sys("你是助手"),
                    user("问题1"), asst("回答1"),
                    user("问题2"), asst("回答2"));
            CompactionService.replaceInMemoryCore(msgs, 1, "新摘要");
            assertEquals("system", String.valueOf(msgs.get(0).get("role")), "第一条必须仍是 system");
            assertTrue(String.valueOf(msgs.get(1).get("content")).contains("新摘要"),
                    "摘要必须紧跟系统提示词之后");
        });

        test("T7 旧格式动态注入块按内容识别，同样被丢弃", () -> {
            Map<String, Object> legacy = new HashMap<>();
            legacy.put("role", "system");
            legacy.put("content", "[动态运行时注入] 当前工作目录：E:/proj");
            List<Map<String, Object>> msgs = list(
                    sys("你是助手"),
                    legacy,
                    user("问题1"), asst("回答1"),
                    user("问题2"), asst("回答2"));
            CompactionService.replaceInMemoryCore(msgs, 1, "新摘要");
            assertTrue(!contains(msgs, "动态运行时注入"), "旧格式动态块也应随压缩被丢弃");
        });

        // ===== 边界 =====
        test("T8 null / 空列表不抛异常", () -> {
            CompactionService.replaceInMemoryCore(null, 2, "新摘要");
            List<Map<String, Object>> empty = new ArrayList<>();
            CompactionService.replaceInMemoryCore(empty, 2, "新摘要");
            assertTrue(empty.isEmpty(), "空列表仍为空");
        });

        System.out.println("\n═══════════════════════════════════════════");
        System.out.println("  通过 " + passed + " / " + (passed + failed) + "，失败 " + failed);
        System.out.println("═══════════════════════════════════════════");
        if (failed > 0) {
            System.exit(1);
        }
    }

    // ==================== 构造工具 ====================

    @SafeVarargs
    static List<Map<String, Object>> list(Map<String, Object>... items) {
        return new ArrayList<>(Arrays.asList(items));
    }

    static Map<String, Object> sys(String content) {
        Map<String, Object> m = new HashMap<>();
        m.put("role", "system");
        m.put("content", content);
        return m;
    }

    /** 上下文注入块（新版：带 _messageType=inject_*） */
    static Map<String, Object> injected(String content) {
        Map<String, Object> m = new HashMap<>();
        m.put("role", "system");
        m.put("content", content);
        m.put("_messageType", "inject_skill");
        return m;
    }

    static Map<String, Object> user(String content) {
        Map<String, Object> m = new HashMap<>();
        m.put("role", "user");
        m.put("content", content);
        return m;
    }

    static Map<String, Object> asst(String content) {
        Map<String, Object> m = new HashMap<>();
        m.put("role", "assistant");
        m.put("content", content);
        return m;
    }

    /** 上一版压缩摘要（role=user + 固定前缀） */
    static Map<String, Object> summary(String text) {
        return user(SUMMARY_PREFIX + "\n" + text);
    }

    // ==================== 断言工具 ====================

    static void test(String name, Runnable body) {
        try {
            body.run();
            passed++;
            System.out.println("  [OK] " + name);
        } catch (AssertionError e) {
            failed++;
            System.out.println("  [FAIL] " + name + " — " + e.getMessage());
        } catch (Exception e) {
            failed++;
            System.out.println("  [FAIL] " + name + " — 异常: " + e);
        }
    }

    static void assertTrue(boolean cond, String msg) {
        if (!cond) {
            throw new AssertionError(msg);
        }
    }

    static void assertEquals(long expected, long actual, String msg) {
        if (expected != actual) {
            throw new AssertionError(msg + "（期望 " + expected + "，实际 " + actual + "）");
        }
    }

    static void assertEquals(String expected, String actual, String msg) {
        if (!expected.equals(actual)) {
            throw new AssertionError(msg + "（期望 " + expected + "，实际 " + actual + "）");
        }
    }

    static boolean contains(List<Map<String, Object>> msgs, String text) {
        for (Map<String, Object> m : msgs) {
            Object c = m.get("content");
            if (c instanceof String s && s.contains(text)) {
                return true;
            }
        }
        return false;
    }

    /** 数「摘要消息」条数：role=user 且带固定前缀 */
    static int countSummaries(List<Map<String, Object>> msgs) {
        int n = 0;
        for (Map<String, Object> m : msgs) {
            if (!"user".equals(m.get("role"))) {
                continue;
            }
            Object c = m.get("content");
            if (c instanceof String s && s.startsWith(SUMMARY_PREFIX.substring(0, 12))) {
                n++;
            }
        }
        return n;
    }
}
