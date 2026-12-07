package com.example.agentdeepseek.tool;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

/**
 * 定时任务权限档位的单元测试（2026-12-08）。
 *
 * <p>档位是 ThreadLocal 状态：设置、读取、清除、拒绝空白值。
 * 三层权限本身的判定由 ToolExecutionPipeline 覆盖，这里只验证档位这条新增状态线，
 * 以及「普通会话不启用档位限制」（默认 null）这一关键前提。</p>
 */
class PermissionContextTaskLevelTest {

    @AfterEach
    void cleanup() {
        PermissionContext.clear();
    }

    @Test
    @DisplayName("默认档位为空：普通会话不启用定时任务限制")
    void defaultLevelIsNull() {
        assertNull(PermissionContext.getTaskPermissionLevel());
    }

    @Test
    @DisplayName("设置 read 后可读取")
    void setAndGetRead() {
        PermissionContext.setTaskPermissionLevel("read");
        assertEquals("read", PermissionContext.getTaskPermissionLevel());
    }

    @Test
    @DisplayName("传入 null 清除档位")
    void nullClearsLevel() {
        PermissionContext.setTaskPermissionLevel("full");
        PermissionContext.setTaskPermissionLevel(null);
        assertNull(PermissionContext.getTaskPermissionLevel());
    }

    @Test
    @DisplayName("传入空白清除档位")
    void blankClearsLevel() {
        PermissionContext.setTaskPermissionLevel("workspace");
        PermissionContext.setTaskPermissionLevel("   ");
        assertNull(PermissionContext.getTaskPermissionLevel());
    }

    @Test
    @DisplayName("clear 同时清理档位（防止线程复用时串档）")
    void clearRemovesLevel() {
        PermissionContext.setTaskPermissionLevel("read");
        PermissionContext.clear();
        assertNull(PermissionContext.getTaskPermissionLevel());
    }
}
