package com.example.agentdeepseek.ops.acp.client;

import com.example.agentdeepseek.ops.acp.protocol.AcpMethods;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.File;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 方向 B 的反向请求判定表（2026-12-17 二期 F-77，对应 01 §6.3 / 04 §6.5）。
 *
 * <p>逐行钉死：**工作目录内（且非受保护目录）的读 → 两档位都自动通过**；其余（目录外读 / 受保护目录读 /
 * 写 / 终端 / 权限请求）→ 一律人工确认；写文件与 terminal **不提供**「本次任务内始终允许」。</p>
 */
class AcpPermissionGateTest {

    private static final String WORK_DIR = System.getProperty("java.io.tmpdir") + "/acp-gate-test";

    private AcpPermissionGate gate() {
        // 判定表是静态纯函数；构造实例只为测任务内批准缓存（连接传 null，不会用到）
        return new AcpPermissionGate(null, "call-1", WORK_DIR, "MANUAL", null);
    }

    @Test
    @DisplayName("工作目录内的读 → 两档位都自动通过（MANUAL 与 AUTO 同）")
    void readInsideWorkDirAutoApprovedBothLevels() {
        String path = WORK_DIR + "/src/Main.java";
        assertEquals(AcpPermissionGate.Decision.AUTO_APPROVED,
                AcpPermissionGate.decide("MANUAL", WORK_DIR, AcpMethods.FS_READ_TEXT_FILE, path));
        assertEquals(AcpPermissionGate.Decision.AUTO_APPROVED,
                AcpPermissionGate.decide("AUTO", WORK_DIR, AcpMethods.FS_READ_TEXT_FILE, path));
        // 相对路径也按工作目录解析
        assertEquals(AcpPermissionGate.Decision.AUTO_APPROVED,
                AcpPermissionGate.decide("MANUAL", WORK_DIR, AcpMethods.FS_READ_TEXT_FILE, "src/Main.java"));
    }

    @Test
    @DisplayName("目录外的读 → 人工确认（含路径穿越）")
    void readOutsideWorkDirNeedsApproval() {
        assertEquals(AcpPermissionGate.Decision.NEED_APPROVAL,
                AcpPermissionGate.decide("MANUAL", WORK_DIR, AcpMethods.FS_READ_TEXT_FILE, "/etc/passwd"));
        assertEquals(AcpPermissionGate.Decision.NEED_APPROVAL,
                AcpPermissionGate.decide("MANUAL", WORK_DIR, AcpMethods.FS_READ_TEXT_FILE,
                        WORK_DIR + "/../../other/secret.txt"));
        // 兄弟目录（同级前缀不同）：两平台都必定落在工作目录之外
        // ⚠️ 不能拿 "C:/Windows/win.ini" 当跨平台样本：Linux 上它是「相对路径」
        //    → 会相对工作目录解析、落回目录内 → 被判为 AUTO_APPROVED（Windows 风格盘符绝对路径只在 Windows 上才有绝对语义）
        assertEquals(AcpPermissionGate.Decision.NEED_APPROVAL,
                AcpPermissionGate.decide("AUTO", WORK_DIR, AcpMethods.FS_READ_TEXT_FILE,
                        WORK_DIR + "-outside/secret.txt"));
        // Windows 风格绝对路径（仅 Windows 上有「绝对」语义，单独断言）
        if (File.separatorChar == '\\') {
            assertEquals(AcpPermissionGate.Decision.NEED_APPROVAL,
                    AcpPermissionGate.decide("AUTO", WORK_DIR, AcpMethods.FS_READ_TEXT_FILE, "C:/Windows/win.ini"));
        }
    }

    @Test
    @DisplayName("受保护目录（.ssh 等）即使在工作目录内也要确认")
    void protectedDirNeedsApproval() {
        String path = WORK_DIR + "/.ssh/id_rsa";
        assertEquals(AcpPermissionGate.Decision.NEED_APPROVAL,
                AcpPermissionGate.decide("MANUAL", WORK_DIR, AcpMethods.FS_READ_TEXT_FILE, path));
    }

    @Test
    @DisplayName("写文件 / 终端 / 权限请求：任何档位都要人工确认")
    void writeTerminalPermissionAlwaysNeedApproval() {
        String inside = WORK_DIR + "/a.txt";
        assertEquals(AcpPermissionGate.Decision.NEED_APPROVAL,
                AcpPermissionGate.decide("MANUAL", WORK_DIR, AcpMethods.FS_WRITE_TEXT_FILE, inside));
        assertEquals(AcpPermissionGate.Decision.NEED_APPROVAL,
                AcpPermissionGate.decide("AUTO", WORK_DIR, AcpMethods.FS_WRITE_TEXT_FILE, inside));
        assertEquals(AcpPermissionGate.Decision.NEED_APPROVAL,
                AcpPermissionGate.decide("AUTO", WORK_DIR, AcpMethods.TERMINAL_CREATE, ""));
        assertEquals(AcpPermissionGate.Decision.NEED_APPROVAL,
                AcpPermissionGate.decide("AUTO", WORK_DIR, AcpMethods.SESSION_REQUEST_PERMISSION, ""));
    }

    @Test
    @DisplayName("「本次任务内始终允许」只对 permission 类开放；写文件与 terminal 恒 false（ARCH-5）")
    void alwaysInTaskOnlyForPermission() {
        assertTrue(AcpPermissionGate.allowsAlwaysInTask(AcpMethods.SESSION_REQUEST_PERMISSION));
        assertFalse(AcpPermissionGate.allowsAlwaysInTask(AcpMethods.FS_WRITE_TEXT_FILE));
        assertFalse(AcpPermissionGate.allowsAlwaysInTask(AcpMethods.TERMINAL_CREATE));
        assertFalse(AcpPermissionGate.allowsAlwaysInTask(AcpMethods.TERMINAL_WAIT_FOR_EXIT));
        assertFalse(AcpPermissionGate.allowsAlwaysInTask(AcpMethods.FS_READ_TEXT_FILE));
    }

    @Test
    @DisplayName("任务内批准缓存：初始为空；clearTaskApprovals 幂等（任务终态即清除，绝不滑成会话级）")
    void taskApprovalsStartEmptyAndClear() {
        AcpPermissionGate gate = gate();
        assertTrue(gate.approvedKeys().isEmpty(), "新任务不得继承任何批准");
        gate.clearTaskApprovals();
        gate.clearTaskApprovals();
        assertTrue(gate.approvedKeys().isEmpty());
        assertFalse(gate.isTaskApproved(AcpPermissionGate.approvalKey(
                AcpMethods.SESSION_REQUEST_PERMISSION, "x")));
    }

    @Test
    @DisplayName("批准键 = 方法 + 目标（同方法不同目标互不影响）")
    void approvalKeyIsMethodAndPath() {
        String k1 = AcpPermissionGate.approvalKey(AcpMethods.FS_READ_TEXT_FILE, "a.txt");
        String k2 = AcpPermissionGate.approvalKey(AcpMethods.FS_READ_TEXT_FILE, "b.txt");
        assertFalse(k1.equals(k2));
        assertTrue(k1.startsWith(AcpMethods.FS_READ_TEXT_FILE));
    }
}
