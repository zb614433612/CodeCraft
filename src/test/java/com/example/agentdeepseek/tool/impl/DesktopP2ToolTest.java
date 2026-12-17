package com.example.agentdeepseek.tool.impl;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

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
}
