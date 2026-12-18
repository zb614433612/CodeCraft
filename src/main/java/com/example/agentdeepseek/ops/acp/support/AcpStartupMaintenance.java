package com.example.agentdeepseek.ops.acp.support;

import com.example.agentdeepseek.ops.acp.service.AcpSessionRecordService;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;

/**
 * ACP 启动维护（T4 的调用点）：遗留 RUNNING 会话修复 + 保留期裁剪。
 *
 * <p><b>为什么必须有</b>：{@code activeSessionCount}（A-1 出参 / EX-04 条件弹判据）与方向 A 的名额
 * 判断都读 {@code acp_session_record} 里 RUNNING 的条数。上次未正常结束（崩溃 / 断电 / 强杀）的会话
 * 会永久停在 RUNNING，把活跃数永久抬高（且 ARCH-3 ① 要求启动时把它们置 FAILED 并给可读原因）。</p>
 *
 * <p><b>为什么放 ApplicationRunner</b>：启动期不拖慢、失败不阻断 —— 任何异常都吞掉并告警，
 * 绝不因为它把应用起不来。顺序取 {@code LOWEST_PRECEDENCE}（等其它 Runner 跑完）。</p>
 *
 * <p>未启用 ACP 时本 bean 依然存在，但只做两次很轻的查询（RUNNING 计数 / 总计数），
 * 无 RUNNING 且未超保留上限时不产生任何写操作。</p>
 */
@Slf4j
@Component
@Order(Ordered.LOWEST_PRECEDENCE)
public class AcpStartupMaintenance implements ApplicationRunner {

    private final AcpSessionRecordService sessionRecordService;

    public AcpStartupMaintenance(AcpSessionRecordService sessionRecordService) {
        this.sessionRecordService = sessionRecordService;
    }

    @Override
    public void run(ApplicationArguments args) {
        try {
            int repaired = sessionRecordService.repairOnStartup();
            int trimmed = sessionRecordService.trimByRetention();
            if (repaired > 0 || trimmed > 0) {
                log.info("[ACP] 启动维护完成: 修复遗留 RUNNING {} 条，保留期裁剪 {} 条", repaired, trimmed);
            }
        } catch (Exception e) {
            // 启动维护失败不影响主流程（宁可记录少修几条，也不能让应用起不来）
            log.warn("[ACP] 启动维护失败（不影响启动）: {}", e.getMessage());
        }
    }
}
