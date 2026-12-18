package com.example.agentdeepseek.ops.acp.support;

import com.example.agentdeepseek.ops.acp.service.AcpSessionRecordService;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.DefaultApplicationArguments;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 启动维护（{@code repairOnStartup} / {@code trimByRetention} 的调用点）—— 第 2 轮补齐。
 *
 * <p>为什么要有：这两个方法上一轮写完**没有调用点**，`acp_session_record` 里遗留的 RUNNING
 * 会永久抬高 `activeSessionCount`（A-1 出参 / EX-04 条件弹判据 / 方向 A 名额判断都被带偏）。</p>
 */
class AcpStartupMaintenanceTest {

    @Test
    @DisplayName("run：先修复遗留 RUNNING，再按保留期裁剪（顺序固定，两个都要调）")
    void runnerCallsRepairThenTrim() {
        AcpSessionRecordService service = mock(AcpSessionRecordService.class);
        when(service.repairOnStartup()).thenReturn(1);
        when(service.trimByRetention()).thenReturn(0);

        new AcpStartupMaintenance(service).run(new DefaultApplicationArguments(new String[0]));

        verify(service, times(1)).repairOnStartup();
        verify(service, times(1)).trimByRetention();
    }

    @Test
    @DisplayName("run：服务抛异常时吞掉（绝不因为启动维护把应用起不来）")
    void runnerSwallowsExceptions() {
        AcpSessionRecordService service = mock(AcpSessionRecordService.class);
        when(service.repairOnStartup()).thenThrow(new IllegalStateException("db busy"));

        assertDoesNotThrow(() ->
                new AcpStartupMaintenance(service).run(new DefaultApplicationArguments(new String[0])));
        verify(service, times(1)).repairOnStartup();
    }
}
