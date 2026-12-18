package com.example.agentdeepseek.ops.acp.client;

import com.example.agentdeepseek.ops.acp.mapper.AcpAgentConfigMapper;
import com.example.agentdeepseek.ops.acp.model.entity.AcpAgentConfig;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;

import java.lang.management.ManagementFactory;
import java.util.Optional;

/**
 * 孤儿进程兜底（T17 / AC6「不残留进程」的第二段）。
 *
 * <p>三段兜底：① 拉起时把 PID 写进 {@code acp_agent_config.last_child_pid}；
 * ② **本类**：应用启动时扫一遍，若该 PID 仍存活且其启动时间<b>早于本次 JVM</b>（防 PID 复用误杀）→ 强杀；
 * ③ 连接关闭 / 应用退出时 {@code AcpClientManager.shutdown()} 递归回收进程树。</p>
 */
@Slf4j
@Component
@Order(Ordered.LOWEST_PRECEDENCE)
public class AcpProcessGuard implements ApplicationRunner {

    private final AcpAgentConfigMapper mapper;

    public AcpProcessGuard(AcpAgentConfigMapper mapper) {
        this.mapper = mapper;
    }

    /** 拉起成功后由管理器调用（PID 已随 updateRuntime 落库；这里只留调用点，便于以后加第三方记录） */
    public static void recordPid(AcpAgentConfig cfg, Long pid) {
        if (cfg != null && pid != null) {
            log.debug("[ACP] 记录子进程 PID: id={}, pid={}", cfg.getId(), pid);
        }
    }

    @Override
    @Order(Ordered.LOWEST_PRECEDENCE)
    public void run(ApplicationArguments args) {
        try {
            sweep();
        } catch (Exception e) {
            log.warn("[ACP] 孤儿进程扫描失败（不影响启动）: {}", e.getMessage());
        }
    }

    /** 扫描并回收上次残留的外部 Agent 子进程；返回强杀个数 */
    public int sweep() {
        long jvmStart = ManagementFactory.getRuntimeMXBean().getStartTime();
        int killed = 0;
        for (AcpAgentConfig cfg : mapper.selectAll()) {
            Long pid = cfg.getLastChildPid();
            if (pid == null || pid <= 0) {
                continue;
            }
            Optional<ProcessHandle> handle = ProcessHandle.of(pid);
            if (handle.isEmpty() || !handle.get().isAlive()) {
                continue;
            }
            Optional<java.time.Instant> started = handle.get().info().startInstant();
            boolean olderThanJvm = started.isPresent() && started.get().toEpochMilli() < jvmStart;
            if (olderThanJvm) {
                handle.get().descendants().forEach(ProcessHandle::destroyForcibly);
                boolean ok = handle.get().destroyForcibly();
                if (ok) {
                    killed++;
                    log.warn("[ACP] 已回收上次残留的外部 Agent 子进程: id={}, pid={}", cfg.getId(), pid);
                }
            } else {
                log.info("[ACP] PID {} 的启动时间晚于本次 JVM，判定为 PID 复用，不回收", pid);
            }
        }
        return killed;
    }
}
