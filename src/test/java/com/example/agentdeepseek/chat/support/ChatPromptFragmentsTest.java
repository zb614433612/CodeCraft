package com.example.agentdeepseek.chat.support;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 对话提示词片段的行为护栏（批次 12d-1）。
 *
 * <p>这些方法原本长在 6553 行的 DeepSeekServiceImpl 里，12d-1 搬到
 * {@link ChatPromptFragments}。原来在 {@code DeepSeekServiceImplBehaviorTest} 里
 * 靠反射调的那几个用例迁到这里 —— 现在是 public static，直接调用即可，
 * 不用再反射。</p>
 *
 * <p>另把 {@link CharacterPromptUtil#buildCharacterSection} 的护栏也放这里：
 * 它是角色提示词段的「活版本」；DeepSeekServiceImpl 里那份死代码（判空条件写错，
 * 永远不返回 null）已随 12d-1 删除。</p>
 */
class ChatPromptFragmentsTest {

    // ==================== formatFileSize ====================

    @DisplayName("formatFileSize：按 1024 进制分级，边界不跨界")
    @Test
    void formatFileSize() {
        assertEquals("0B", ChatPromptFragments.formatFileSize(0L));
        assertEquals("1023B", ChatPromptFragments.formatFileSize(1023L));
        assertEquals("1.0KB", ChatPromptFragments.formatFileSize(1024L));
        // %.1f 会四舍五入：1048575/1024.0 = 1023.999… → 1024.0KB
        assertEquals("1024.0KB", ChatPromptFragments.formatFileSize(1024L * 1024 - 1));
        assertEquals("1.0MB", ChatPromptFragments.formatFileSize(1024L * 1024));
        assertEquals("1.0GB", ChatPromptFragments.formatFileSize(1024L * 1024 * 1024));
    }

    // ==================== imageRefMark ====================

    @DisplayName("imageRefMark：无图返回 null，有图给出张数与 id 列表")
    @Test
    void imageRefMark() {
        assertNull(ChatPromptFragments.imageRefMark(null));
        assertNull(ChatPromptFragments.imageRefMark(List.of()));

        String one = ChatPromptFragments.imageRefMark(List.of(7L));
        assertTrue(one.contains("包含 1 张图片"), one);
        assertTrue(one.contains("file_asset_id=7"), one);

        String two = ChatPromptFragments.imageRefMark(List.of(7L, 9L));
        assertTrue(two.contains("包含 2 张图片"), two);
        assertTrue(two.contains("file_asset_id=7,9"), two);
    }

    // ==================== appendToFirstSystem ====================

    @DisplayName("appendToFirstSystem：只追加到第一条真实 system，跳过注入块与已含动态注入标记的")
    @Test
    void appendToFirstSystem() {
        // 正常追加到 base_system
        List<Map<String, Object>> msgs = new ArrayList<>();
        Map<String, Object> sys = new HashMap<>();
        sys.put("role", "system");
        sys.put("content", "系统提示");
        sys.put("_messageType", "base_system");
        msgs.add(sys);
        ChatPromptFragments.appendToFirstSystem(msgs, "\n\n[补充]", "测试");
        assertEquals("系统提示\n\n[补充]", sys.get("content"));

        // inject_* 注入块不得被合并
        List<Map<String, Object>> injected = new ArrayList<>();
        Map<String, Object> injectSys = new HashMap<>();
        injectSys.put("role", "system");
        injectSys.put("content", "注入块");
        injectSys.put("_messageType", "inject_detour");
        injected.add(injectSys);
        ChatPromptFragments.appendToFirstSystem(injected, "\n\n[补充]", "测试");
        assertEquals("注入块", injectSys.get("content"));

        // 含「[动态运行时注入]」标记的已追加过 → 不重复追加
        List<Map<String, Object>> marked = new ArrayList<>();
        Map<String, Object> markedSys = new HashMap<>();
        markedSys.put("role", "system");
        markedSys.put("content", "系统提示 [动态运行时注入]");
        markedSys.put("_messageType", "base_system");
        marked.add(markedSys);
        ChatPromptFragments.appendToFirstSystem(marked, "\n\n[补充]", "测试");
        assertEquals("系统提示 [动态运行时注入]", markedSys.get("content"));

        // null / 空列表 / null 文本：静默返回，不崩
        ChatPromptFragments.appendToFirstSystem(null, "x", "t");
        ChatPromptFragments.appendToFirstSystem(new ArrayList<>(), "x", "t");
        ChatPromptFragments.appendToFirstSystem(msgs, null, "t");
    }

    // ==================== browserInjectNotice ====================

    @DisplayName("browserInjectNotice：带 browser 前缀与 snapshot 指引（不能提示按网格估算坐标）")
    @Test
    void browserInjectNotice() {
        String browser = ChatPromptFragments.browserInjectNotice();
        assertTrue(browser.startsWith("[系统] 网页截图已由 browser 工具自动注入"), browser);
        assertTrue(browser.contains("snapshot"), "应提示用 snapshot 拿元素编号: " + browser);
        assertFalse(browser.contains("坐标协议"), "网页截图没有坐标协议: " + browser);
    }

    // ==================== CharacterPromptUtil.buildCharacterSection ====================

    @DisplayName("CharacterPromptUtil.buildCharacterSection：角色字段拼段，空对象与非法 JSON 返回 null")
    @Test
    void buildCharacterSection() {
        String json = "{\"name\":\"圆圆\",\"species\":\"人\",\"age\":\"18\"}";
        String out = CharacterPromptUtil.buildCharacterSection(json);
        assertNotNull(out);
        assertTrue(out.contains("  姓名: 圆圆\n"), out);
        assertTrue(out.contains("  物种: 人\n"), out);
        assertTrue(out.contains("  年龄: 18\n"), out);

        // 空对象 → null（判空条件写对了；DeepSeekServiceImpl 里那份死代码判错，已删）
        assertNull(CharacterPromptUtil.buildCharacterSection("{}"));
        // 非法 JSON → null（被 catch 兜住，不崩）
        assertNull(CharacterPromptUtil.buildCharacterSection("{不是json"));
    }
}
