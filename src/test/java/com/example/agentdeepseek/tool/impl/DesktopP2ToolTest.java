package com.example.agentdeepseek.tool.impl;

import com.example.agentdeepseek.config.DesktopConfig;
import com.example.agentdeepseek.tool.desktop.CaptureContext;
import com.example.agentdeepseek.tool.desktop.CaptureContextRegistry;
import com.example.agentdeepseek.tool.desktop.DesktopElementRegistry;
import com.example.agentdeepseek.tool.desktop.DesktopPlatformAdapter;
import com.example.agentdeepseek.tool.desktop.DesktopVerifyRegistry;
import com.example.agentdeepseek.tool.desktop.DesktopWindowEnumerator;
import com.example.agentdeepseek.tool.desktop.DesktopWindowRegistry;
import com.example.agentdeepseek.tool.desktop.VerifyPreviewRenderer;
import com.example.agentdeepseek.util.ToolContext;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * P2 批次纯逻辑单元测试（impl 包）：应用黑名单判定。
 */
class DesktopP2ToolTest {

    @Test
    @DisplayName("应用黑名单：按窗口进程名匹配，大小写不敏感，空值不匹配")
    void blockedAppsMatchProcessNameIgnoringCase() {
        List<String> blocked = List.of("1Password", "keepassxc");
        assertTrue(DesktopControlTool.isBlockedApp("1password", blocked));
        assertTrue(DesktopControlTool.isBlockedApp("KeepassXC ", blocked), "两端空白 + 大小写不敏感");
        assertFalse(DesktopControlTool.isBlockedApp("notepad", blocked));
        assertFalse(DesktopControlTool.isBlockedApp("", blocked));
        assertFalse(DesktopControlTool.isBlockedApp(null, blocked));
        assertFalse(DesktopControlTool.isBlockedApp("1password", List.of()), "空黑名单不拦任何人");
        assertFalse(DesktopControlTool.isBlockedApp("1password", null));
    }

    @Test
    @DisplayName("TC-19 授权豁免判定：无截图基准时返回 false（不豁免，走正常授权）")
    void preflightExemptionIsFalseWithoutCaptureBaseline() throws Exception {
        DesktopConfig config = new DesktopConfig();
        config.getControl().setVerifyBeforeClick(true);
        // 空的 captureContextRegistry：该会话没有任何截图基准 → ctx == null → 授权豁免必须返回 false
        CaptureContextRegistry captureContextRegistry = new CaptureContextRegistry();
        DesktopControlTool tool = new DesktopControlTool(config, captureContextRegistry, null, null,
                new ObjectMapper(), new DesktopVerifyRegistry(), mock(VerifyPreviewRenderer.class),
                new DesktopElementRegistry(), new DesktopWindowRegistry(), null,
                null, null, null, null, null, null);
        ToolContext.set("auto", 1L);
        try {
            JsonNode args = new ObjectMapper().readTree(
                    "{\"actions\":[{\"action\":\"mouse_click\",\"x\":130,\"y\":220}]}");
            assertFalse(tool.isSideEffectFreePreflight(args),
                    "没有截图基准时不得豁免授权（防止 ctx==null 的提前 return 被删而悄悄放宽闸门）");
        } finally {
            ToolContext.set("auto", null);
        }
    }

    @Test
    @DisplayName("TC-25 窗口基准校验：枚举失败 / 抛异常都必须拒绕执行（【窗口基准校验失败】），不再放行")
    void windowBaselineRefusesWhenEnumerationFails() throws Exception {
        DesktopConfig config = new DesktopConfig();
        CaptureContextRegistry captureContextRegistry = new CaptureContextRegistry();
        captureContextRegistry.put(1L, new CaptureContext(0, 0, 800, 600, 800, 600, "f",
                System.currentTimeMillis(), 100L, "记事本", 0, 0, 800, 600, 96, "dwm"));
        DesktopPlatformAdapter adapter = mock(DesktopPlatformAdapter.class);
        when(adapter.isEnvironmentReady()).thenReturn(true);

        // ① 枚举返回失败（!current.ok()）
        DesktopWindowEnumerator failing = mock(DesktopWindowEnumerator.class);
        when(failing.list()).thenReturn(
                new DesktopWindowEnumerator.WindowList(List.of(), 0, false, "脚本超时"));
        // ② 枚举抛异常（走 catch 分支）
        DesktopWindowEnumerator throwing = mock(DesktopWindowEnumerator.class);
        when(throwing.list()).thenThrow(new IllegalStateException("worker died"));

        ToolContext.set("auto", 1L);
        try {
            String text1 = tool(config, captureContextRegistry, adapter, failing).execute(clickArgs());
            assertTrue(text1.startsWith("【窗口基准校验失败】"), "枚举失败必须拒绕且前缀正确：" + text1);
            assertFalse(text1.contains("已关闭或已最小化"), "不得把枚举失败报成窗口被关掉");
            assertTrue(text1.contains("全屏"), "必须保留第三条出口（改用全屏 capture）");

            String text2 = tool(config, captureContextRegistry, adapter, throwing).execute(clickArgs());
            assertTrue(text2.startsWith("【窗口基准校验失败】"), "枚举抛异常也必须拒绕：" + text2);
            assertFalse(text2.contains("已关闭或已最小化"));
            assertTrue(text2.contains("worker died"), "文案要带错误摘要：" + text2);
        } finally {
            ToolContext.set("auto", null);
        }
    }

    private static DesktopControlTool tool(DesktopConfig config, CaptureContextRegistry registry,
                                          DesktopPlatformAdapter adapter, DesktopWindowEnumerator enumerator) {
        return new DesktopControlTool(config, registry, adapter, null, new ObjectMapper(), null, null,
                new DesktopElementRegistry(), new DesktopWindowRegistry(), enumerator,
                null, null, null, null, null, null);
    }

    private static JsonNode clickArgs() throws Exception {
        return new ObjectMapper().readTree("{\"actions\":[{\"action\":\"mouse_click\",\"x\":130,\"y\":220}]}");
    }

    @Test
    @DisplayName("BUG-02 taskContextRegistry 为 null 时不得 NPE（构造调用 / 单测不注入该依赖的情形）")
    void executeToleratesNullTaskContextRegistry() throws Exception {
        DesktopConfig config = new DesktopConfig();
        CaptureContextRegistry registry = new CaptureContextRegistry();
        // 非窗口级基准：避开窗口基准校验，直接走到 hasActiveContexts / isCancelled 那两行
        registry.put(1L, new CaptureContext(0, 0, 800, 600, 800, 600, "f", System.currentTimeMillis()));
        DesktopPlatformAdapter adapter = mock(DesktopPlatformAdapter.class);
        when(adapter.isEnvironmentReady()).thenReturn(true);
        // 注意：tool(...) 里 taskContextRegistry 传的就是 null
        DesktopControlTool tool = tool(config, registry, adapter, mock(DesktopWindowEnumerator.class));

        ToolContext.set("auto", 1L);
        try {
            // 用 key 动作（无效键名）：不挑动真实鼠标，只需验证不会因注册表为 null 抛 NPE
            String out = assertDoesNotThrow(() -> tool.execute(
                    new ObjectMapper().readTree("{\"action\":\"key\",\"key\":\"__no_such_key__\"}")));
            assertTrue(out != null, "应返回文本（成功或错误文案），而不是抛异常");
            assertFalse(out.contains("NullPointerException"), "不得因 taskContextRegistry=null 抛 NPE：" + out);
        } finally {
            ToolContext.set("auto", null);
        }
    }
}
