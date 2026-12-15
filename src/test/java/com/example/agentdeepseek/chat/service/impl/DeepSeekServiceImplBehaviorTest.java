package com.example.agentdeepseek.chat.service.impl;

import com.example.agentdeepseek.llm.support.LLMClient;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * DeepSeekServiceImpl 的纯逻辑行为护栏（批次 12c）。
 *
 * <p><b>为什么要它</b>：12d 要把这个 6553 行的中枢拆成若干组件，拆的时候最怕的不是编译错
 * （编译器会拦），而是「搬走之后某个 if 的条件写反了、默认值变了、边界差一位」——
 * 这些只有跑行为才能发现。本类先用测试把 <b>不依赖任何实例字段的纯逻辑</b> 钉住，
 * 拆分完成后它们必须原样通过。</p>
 *
 * <p><b>为什么全是反射调用</b>：这些方法都是 private，且都在 6553 行的同一个类里。
 * 为测试把它们逐一放宽可见性会动到生产代码（拆分时还要再改回来），项目里已有反射测试先例
 * （{@code ProxyResolverTest} 用 {@code getDeclaredMethod} + {@code setAccessible}），沿用。</p>
 */
class DeepSeekServiceImplBehaviorTest {

    /**
     * 34 个依赖全传 null：下面测的方法都不碰实例字段，构造器也只做字段赋值（无副作用）。
     * 这样既不需要为 34 个依赖造 mock，也能保证「测试只测纯逻辑」这条约束不被偷偷破坏
     * ——一旦哪个被测方法开始依赖字段，这里会立刻 NPE 报出来。
     */
    private static final DeepSeekServiceImpl SERVICE = new DeepSeekServiceImpl(
            null, null, null, null, null, null, null, null, null, null,
            null, null, null, null, null, null, null, null, null, null,
            null, null, null, null, null, null, null, null, null, null,
            null, null, null, null);

    /** 反射调用私有方法；签名对不上直接报「改名了？护栏需同步」，而不是含糊的 NPE */
    private static Object call(String name, Class<?>[] types, Object... args) {
        try {
            Method m = DeepSeekServiceImpl.class.getDeclaredMethod(name, types);
            m.setAccessible(true);
            return m.invoke(SERVICE, args);
        } catch (NoSuchMethodException e) {
            throw new AssertionError("私有方法签名不存在（是改名/改签名了？护栏需同步）: "
                    + name + Arrays.toString(types), e);
        } catch (Exception e) {
            throw new AssertionError("调用私有方法失败: " + name, e);
        }
    }

    // ==================== formatFileSize ====================

    @DisplayName("formatFileSize：按 1024 进制分级，边界不跨界")
    @Test
    void formatFileSize() {
        Class<?>[] t = {long.class};
        assertEquals("0B", call("formatFileSize", t, 0L));
        assertEquals("1023B", call("formatFileSize", t, 1023L));
        assertEquals("1.0KB", call("formatFileSize", t, 1024L));
        // %.1f 会四舍五入：1048575/1024.0 = 1023.999… → 1024.0KB
        assertEquals("1024.0KB", call("formatFileSize", t, 1024L * 1024 - 1));
        assertEquals("1.0MB", call("formatFileSize", t, 1024L * 1024));
        assertEquals("1.0GB", call("formatFileSize", t, 1024L * 1024 * 1024));
    }

    // ==================== buildImageRefMark ====================

    @DisplayName("buildImageRefMark：无图返回 null，有图给出张数与 id 列表")
    @Test
    void buildImageRefMark() {
        Class<?>[] t = {List.class};
        assertNull(call("buildImageRefMark", t, (Object) null));
        assertNull(call("buildImageRefMark", t, List.of()));

        String one = (String) call("buildImageRefMark", t, List.of(7L));
        assertTrue(one.contains("包含 1 张图片"), one);
        assertTrue(one.contains("file_asset_id=7"), one);

        String two = (String) call("buildImageRefMark", t, List.of(7L, 9L));
        assertTrue(two.contains("包含 2 张图片"), two);
        assertTrue(two.contains("file_asset_id=7,9"), two);
    }

    // ==================== parseIterationExtendCount ====================

    @DisplayName("parseIterationExtendCount：数字照读，空白/非法/null 一律回落默认 20")
    @Test
    void parseIterationExtendCount() {
        Class<?>[] t = {String.class};
        assertEquals(30, call("parseIterationExtendCount", t, "30"));
        assertEquals(5, call("parseIterationExtendCount", t, " 5 "));
        assertEquals(20, call("parseIterationExtendCount", t, "   "));
        assertEquals(20, call("parseIterationExtendCount", t, "abc"));
        assertEquals(20, call("parseIterationExtendCount", t, (Object) null));
    }

    // ==================== judgeFallbackHasProgress ====================

    @DisplayName("judgeFallbackHasProgress：最后 6 条里出现非错误工具结果才算有进展")
    @Test
    void judgeFallbackHasProgress() {
        Class<?>[] t = {List.class};

        Map<String, Object> ok = Map.of("role", "tool", "content", "文件已写入");
        assertTrue((Boolean) call("judgeFallbackHasProgress", t, List.of(ok)));

        // 含「错误」/「失败」的工具结果不算进展
        assertFalse((Boolean) call("judgeFallbackHasProgress", t,
                List.of(Map.of("role", "tool", "content", "执行错误: x"))));
        assertFalse((Boolean) call("judgeFallbackHasProgress", t,
                List.of(Map.of("role", "tool", "content", "写入失败"))));

        // 没有 tool 消息
        assertFalse((Boolean) call("judgeFallbackHasProgress", t,
                List.of(Map.of("role", "user", "content", "hi"))));

        // 成功工具结果落在窗口外（倒数第 7 条）不算
        List<Map<String, Object>> outside = new ArrayList<>();
        outside.add(ok);
        for (int i = 0; i < 6; i++) {
            outside.add(Map.of("role", "assistant", "content", "x"));
        }
        assertFalse((Boolean) call("judgeFallbackHasProgress", t, outside));
    }

    // ==================== normalizeToolNames ====================

    @DisplayName("normalizeToolNames：git_* 归并成 git、桌面两件套归并成 desktop，且去重")
    @Test
    void normalizeToolNames() {
        Class<?>[] t = {List.class};

        assertEquals(List.of("git"), call("normalizeToolNames", t, List.of("git_query")));
        assertEquals(List.of("git", "read_file"),
                call("normalizeToolNames", t, List.of("git_query", "git_submit", "read_file")));
        assertEquals(List.of("desktop"),
                call("normalizeToolNames", t, List.of("screen_capture", "desktop_control")));
        assertEquals(List.of("read_file"),
                call("normalizeToolNames", t, Arrays.asList(null, "", "read_file")));
        assertEquals(List.of(), call("normalizeToolNames", t, List.of()));
        assertNull(call("normalizeToolNames", t, (Object) null));
    }

    // ==================== parseAskResult ====================

    @DisplayName("parseAskResult：拆出 36 位 uuid 与问题正文，旧前缀兼容，残缺返回 null")
    @Test
    void parseAskResult() {
        Class<?>[] t = {String.class};
        String uuid = "12345678-1234-1234-1234-123456789012";

        String[] r = (String[]) call("parseAskResult", t, "__ASK_CLARIFICATION__:" + uuid + ":要改哪个文件？");
        assertEquals(uuid, r[0]);
        assertEquals("要改哪个文件？", r[1]);

        // 兼容旧前缀 ask_execution
        String[] r2 = (String[]) call("parseAskResult", t, "__ASK_EXECUTION__:" + uuid + ":确认执行？");
        assertEquals(uuid, r2[0]);
        assertEquals("确认执行？", r2[1]);

        // 无前缀 → null
        assertNull(call("parseAskResult", t, "普通文本"));
        // 只有 uuid、缺「:问题」 → null
        assertNull(call("parseAskResult", t, "__ASK_CLARIFICATION__:" + uuid));
        // null → null
        assertNull(call("parseAskResult", t, (Object) null));
    }

    // ==================== resolveMaxIterations ====================

    @DisplayName("resolveMaxIterations：默认 50，显式值生效并封顶 200，非正数/非数字回落默认")
    @Test
    void resolveMaxIterations() {
        Class<?>[] t = {Map.class};
        assertEquals(50, call("resolveMaxIterations", t, (Object) null));
        assertEquals(50, call("resolveMaxIterations", t, Map.of()));
        assertEquals(30, call("resolveMaxIterations", t, Map.of("_maxIterations", 30)));
        assertEquals(200, call("resolveMaxIterations", t, Map.of("_maxIterations", 999)));
        assertEquals(50, call("resolveMaxIterations", t, Map.of("_maxIterations", 0)));
        assertEquals(50, call("resolveMaxIterations", t, Map.of("_maxIterations", -1)));
        assertEquals(50, call("resolveMaxIterations", t, Map.of("_maxIterations", "30")));
    }

    // ==================== extractFinalAssistantContent ====================

    @DisplayName("extractFinalAssistantContent：倒序找最后一条非空白 assistant 正文")
    @Test
    void extractFinalAssistantContent() {
        Class<?>[] t = {List.class};

        List<Map<String, Object>> msgs = new ArrayList<>();
        msgs.add(Map.of("role", "user", "content", "问"));
        msgs.add(Map.of("role", "assistant", "content", "第一答"));
        msgs.add(Map.of("role", "user", "content", "再问"));
        msgs.add(Map.of("role", "assistant", "content", "最终答"));
        assertEquals("最终答", call("extractFinalAssistantContent", t, msgs));

        // 最后一条 assistant 是空白 → 继续向前找
        List<Map<String, Object>> blank = new ArrayList<>();
        blank.add(Map.of("role", "assistant", "content", "有效回答"));
        blank.add(Map.of("role", "assistant", "content", "   "));
        assertEquals("有效回答", call("extractFinalAssistantContent", t, blank));

        // 没有 assistant → null
        assertNull(call("extractFinalAssistantContent", t, List.of(Map.of("role", "user", "content", "hi"))));
    }

    // ==================== resolveProviderCode ====================

    @DisplayName("resolveProviderCode：从请求里的 _llmClient 取 providerCode，缺省返回 null")
    @Test
    void resolveProviderCode() {
        Class<?>[] t = {Map.class};
        assertNull(call("resolveProviderCode", t, (Object) null));
        assertNull(call("resolveProviderCode", t, Map.of()));

        LLMClient client = mock(LLMClient.class);
        when(client.getProviderCode()).thenReturn("deepseek");
        assertEquals("deepseek", call("resolveProviderCode", t, Map.of("_llmClient", client)));
    }

    // ==================== 三个 token 读值小方法 ====================

    @DisplayName("三个 token 读取方法：null 或非数字一律返回 0，数字原样返回")
    @Test
    void tokenReaders() {
        Class<?>[] t = {Map.class};

        assertEquals(0, call("readEstimatedPromptTokens", t, (Object) null));
        assertEquals(1234, call("readEstimatedPromptTokens", t, Map.of("_estimatedPromptTokens", 1234)));
        assertEquals(0, call("readEstimatedPromptTokens", t, Map.of("_estimatedPromptTokens", "x")));

        assertEquals(0, call("readToolsRawTokens", t, (Object) null));
        assertEquals(88, call("readToolsRawTokens", t, Map.of("_toolsRawTokens", 88)));

        assertEquals(0, call("readRequestChars", t, (Object) null));
        assertEquals(4096, call("readRequestChars", t, Map.of("_requestChars", 4096)));
    }

    // ==================== appendToFirstSystem ====================

    @DisplayName("appendToFirstSystem：只追加到第一条真实 system，跳过注入块与已含动态注入标记的")
    @Test
    void appendToFirstSystem() {
        Class<?>[] t = {List.class, String.class, String.class};

        // 正常追加到 base_system
        List<Map<String, Object>> msgs = new ArrayList<>();
        Map<String, Object> sys = new HashMap<>();
        sys.put("role", "system");
        sys.put("content", "系统提示");
        sys.put("_messageType", "base_system");
        msgs.add(sys);
        call("appendToFirstSystem", t, msgs, "\n\n[补充]", "测试");
        assertEquals("系统提示\n\n[补充]", sys.get("content"));

        // inject_* 注入块不得被合并
        List<Map<String, Object>> injected = new ArrayList<>();
        Map<String, Object> injectSys = new HashMap<>();
        injectSys.put("role", "system");
        injectSys.put("content", "注入块");
        injectSys.put("_messageType", "inject_detour");
        injected.add(injectSys);
        call("appendToFirstSystem", t, injected, "\n\n[补充]", "测试");
        assertEquals("注入块", injectSys.get("content"));

        // 含「[动态运行时注入]」标记的已追加过 → 不重复追加
        List<Map<String, Object>> marked = new ArrayList<>();
        Map<String, Object> markedSys = new HashMap<>();
        markedSys.put("role", "system");
        markedSys.put("content", "系统提示 [动态运行时注入]");
        markedSys.put("_messageType", "base_system");
        marked.add(markedSys);
        call("appendToFirstSystem", t, marked, "\n\n[补充]", "测试");
        assertEquals("系统提示 [动态运行时注入]", markedSys.get("content"));

        // null / 空列表 / null 文本：静默返回，不崩
        call("appendToFirstSystem", t, (Object) null, "x", "t");
        call("appendToFirstSystem", t, new ArrayList<>(), "x", "t");
        call("appendToFirstSystem", t, msgs, (Object) null, "t");
    }

    // ==================== extractToolsJsonForFingerprint ====================

    @DisplayName("extractToolsJsonForFingerprint：无 tools 返回空串，有则取 toString")
    @Test
    void extractToolsJsonForFingerprint() {
        Class<?>[] t = {Map.class};
        assertEquals("", call("extractToolsJsonForFingerprint", t, new HashMap<>()));

        Map<String, Object> withTools = new HashMap<>();
        withTools.put("tools", List.of("a", "b"));
        assertEquals("[a, b]", call("extractToolsJsonForFingerprint", t, withTools));
    }

    // ==================== buildCharacterSection ====================

    @DisplayName("buildCharacterSection：角色字段拼成提示词段，非法 JSON 返回 null")
    @Test
    void buildCharacterSection() {
        Class<?>[] t = {String.class};

        String json = "{\"name\":\"圆圆\",\"species\":\"人\",\"age\":\"18\"}";
        String out = (String) call("buildCharacterSection", t, json);
        assertNotNull(out);
        assertTrue(out.contains("  姓名: 圆圆\n"), out);
        assertTrue(out.contains("  物种: 人\n"), out);
        assertTrue(out.contains("  年龄: 18\n"), out);

        // 非法 JSON → 返回 null（被 catch 兜住，不崩）
        assertNull(call("buildCharacterSection", t, "{不是json"));

        // 空对象 {}：当前实现下这个判空条件永远为 false（初始串 13 字符 > 比较用的 11 字符），
        // 所以仍返回模板头而不是 null —— 护栏按现状锁住，改那个判断时这里会红，提醒顺带修
        String empty = (String) call("buildCharacterSection", t, "{}");
        assertNotNull(empty);
        assertTrue(empty.startsWith("\n\n请扮演以下角色设定：\n"), empty);
        assertFalse(empty.contains("姓名:"));
    }

    // ==================== createCompactionStatusEvent ====================

    @DisplayName("createCompactionStatusEvent：event/status/耗时齐全，conversationId 与 message 空值按约定处理")
    @Test
    void createCompactionStatusEvent() {
        Class<?>[] t6 = {Long.class, String.class, int.class, String.class, int.class, int.class};

        String withBatches = (String) call("createCompactionStatusEvent", t6, 5L, "running", 12, "压缩中", 2, 5);
        assertTrue(withBatches.contains("\"event\":\"compaction_status\""), withBatches);
        assertTrue(withBatches.contains("\"conversationId\":5"), withBatches);
        assertTrue(withBatches.contains("\"status\":\"running\""), withBatches);
        assertTrue(withBatches.contains("\"elapsedSec\":12"), withBatches);
        assertTrue(withBatches.contains("\"message\":\"压缩中\""), withBatches);
        assertTrue(withBatches.contains("\"batch\":2"), withBatches);
        assertTrue(withBatches.contains("\"totalBatches\":5"), withBatches);

        // 4 参重载：batch/totalBatches 缺省 0 → 不带 batch 字段；conversationId 为 null 时省略；message null 变空串
        Class<?>[] t4 = {Long.class, String.class, int.class, String.class};
        String plain = (String) call("createCompactionStatusEvent", t4, null, "done", 3, null);
        assertFalse(plain.contains("conversationId"), plain);
        assertFalse(plain.contains("batch"), plain);
        assertTrue(plain.contains("\"message\":\"\""), plain);
    }

    // ==================== 注入提示文案 ====================

    @DisplayName("注入提示：browser 截图提示带 snapshot 指引；desktop 无坐标上下文时只给基础前缀")
    @Test
    void injectNotices() {
        String browser = (String) call("buildBrowserInjectNotice", new Class<?>[0]);
        assertTrue(browser.startsWith("[系统] 网页截图已由 browser 工具自动注入"), browser);
        assertTrue(browser.contains("snapshot"), "应提示用 snapshot 拿元素编号: " + browser);

        // captureContextRegistry 未注入（null）→ 只返回基础前缀，不带坐标协议段
        String desktop = (String) call("buildDesktopInjectNotice", new Class<?>[] {Long.class}, 5L);
        assertTrue(desktop.startsWith("[系统] 桌面截图已由工具自动注入（screen_capture）"), desktop);
        assertFalse(desktop.contains("坐标协议"), "无坐标上下文时不应带坐标协议段: " + desktop);
    }
}
