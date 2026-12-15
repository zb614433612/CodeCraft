package com.example.agentdeepseek.chat.support;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 对话结果解析的行为护栏（批次 12d-2）。
 *
 * <p>这批方法原本长在 DeepSeekServiceImpl 里，靠反射测；搬到
 * {@link ChatResultParsing} 后变成 public static，直接调用即可。</p>
 */
class ChatResultParsingTest {

    @DisplayName("parseAskResult：拆出 36 位 uuid 与问题正文，旧前缀兼容，残缺返回 null")
    @Test
    void parseAskResult() {
        String uuid = "12345678-1234-1234-1234-123456789012";

        String[] r = ChatResultParsing.parseAskResult("__ASK_CLARIFICATION__:" + uuid + ":要改哪个文件？");
        assertEquals(uuid, r[0]);
        assertEquals("要改哪个文件？", r[1]);

        // 兼容旧前缀 ask_execution
        String[] r2 = ChatResultParsing.parseAskResult("__ASK_EXECUTION__:" + uuid + ":确认执行？");
        assertEquals(uuid, r2[0]);
        assertEquals("确认执行？", r2[1]);

        // 无前缀 → null
        assertNull(ChatResultParsing.parseAskResult("普通文本"));
        // 只有 uuid、缺「:问题」 → null
        assertNull(ChatResultParsing.parseAskResult("__ASK_CLARIFICATION__:" + uuid));
        // null → null
        assertNull(ChatResultParsing.parseAskResult(null));
    }

    @DisplayName("normalizeToolNames：git_* 归并成 git、桌面两件套归并成 desktop，且去重")
    @Test
    void normalizeToolNames() {
        assertEquals(List.of("git"), ChatResultParsing.normalizeToolNames(List.of("git_query")));
        assertEquals(List.of("git", "read_file"),
                ChatResultParsing.normalizeToolNames(List.of("git_query", "git_submit", "read_file")));
        assertEquals(List.of("desktop"),
                ChatResultParsing.normalizeToolNames(List.of("screen_capture", "desktop_control")));
        assertEquals(List.of("read_file"),
                ChatResultParsing.normalizeToolNames(Arrays.asList(null, "", "read_file")));
        assertEquals(List.of(), ChatResultParsing.normalizeToolNames(List.of()));
        assertNull(ChatResultParsing.normalizeToolNames(null));
    }

    @DisplayName("parseIterationExtendCount：数字照读，空白/非法/null 一律回落默认 20")
    @Test
    void parseIterationExtendCount() {
        assertEquals(30, ChatResultParsing.parseIterationExtendCount("30"));
        assertEquals(5, ChatResultParsing.parseIterationExtendCount(" 5 "));
        assertEquals(20, ChatResultParsing.parseIterationExtendCount("   "));
        assertEquals(20, ChatResultParsing.parseIterationExtendCount("abc"));
        assertEquals(20, ChatResultParsing.parseIterationExtendCount(null));
    }

    @DisplayName("judgeFallbackHasProgress：最后 6 条里出现非错误工具结果才算有进展")
    @Test
    void judgeFallbackHasProgress() {
        Map<String, Object> ok = Map.of("role", "tool", "content", "文件已写入");
        assertTrue(ChatResultParsing.judgeFallbackHasProgress(List.of(ok)));

        // 含「错误」/「失败」的工具结果不算进展
        assertFalse(ChatResultParsing.judgeFallbackHasProgress(
                List.of(Map.of("role", "tool", "content", "执行错误: x"))));
        assertFalse(ChatResultParsing.judgeFallbackHasProgress(
                List.of(Map.of("role", "tool", "content", "写入失败"))));

        // 没有 tool 消息
        assertFalse(ChatResultParsing.judgeFallbackHasProgress(
                List.of(Map.of("role", "user", "content", "hi"))));

        // 成功工具结果落在窗口外（倒数第 7 条）不算
        List<Map<String, Object>> outside = new ArrayList<>();
        outside.add(ok);
        for (int i = 0; i < 6; i++) {
            outside.add(Map.of("role", "assistant", "content", "x"));
        }
        assertFalse(ChatResultParsing.judgeFallbackHasProgress(outside));
    }

    @DisplayName("extractFinalAssistantContent：倒序找最后一条非空白 assistant 正文")
    @Test
    void extractFinalAssistantContent() {
        List<Map<String, Object>> msgs = new ArrayList<>();
        msgs.add(Map.of("role", "user", "content", "问"));
        msgs.add(Map.of("role", "assistant", "content", "第一答"));
        msgs.add(Map.of("role", "user", "content", "再问"));
        msgs.add(Map.of("role", "assistant", "content", "最终答"));
        assertEquals("最终答", ChatResultParsing.extractFinalAssistantContent(msgs));

        // 最后一条 assistant 是空白 → 继续向前找
        List<Map<String, Object>> blank = new ArrayList<>();
        blank.add(Map.of("role", "assistant", "content", "有效回答"));
        blank.add(Map.of("role", "assistant", "content", "   "));
        assertEquals("有效回答", ChatResultParsing.extractFinalAssistantContent(blank));

        // 没有 assistant → null
        assertNull(ChatResultParsing.extractFinalAssistantContent(
                List.of(Map.of("role", "user", "content", "hi"))));
    }
}
