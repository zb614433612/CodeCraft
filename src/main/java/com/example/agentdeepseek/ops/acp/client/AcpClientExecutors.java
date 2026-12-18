package com.example.agentdeepseek.ops.acp.client;

import com.example.agentdeepseek.ops.acp.AcpProperties;
import jakarta.annotation.PreDestroy;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.SynchronousQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * 方向 B 的专用线程池（**惰性创建**：没配置过任何外部 agent 就不建线程 —— 未启用零影响）。
 *
 * <ul>
 *   <li>{@code acp-client-io}：固定 N（默认 8），**队列 0 + AbortPolicy** —— 每连接 1 个常驻读循环；</li>
 *   <li>{@code acp-client-writer}：固定 1 + 有界队列 256 + AbortPolicy —— 串行写子进程 stdin；</li>
 *   <li>{@code acp-client-timer}：1 —— 请求超时 / 任务超时 / 反向请求超时；</li>
 *   <li>{@code acp-client-answer}：1 —— 审批回调后的回写（不占读线程）。</li>
 * </ul>
 *
 * <p><b>禁止</b>把子进程读/写丢进 Reactor 的 {@code boundedElastic} 或 Netty event loop
 * （K-1：阻塞会卡住整站流式）。</p>
 */
@Slf4j
@Component
public class AcpClientExecutors {

    private final AcpProperties properties;

    private volatile ThreadPoolExecutor io;
    private volatile ThreadPoolExecutor writer;
    private volatile ThreadPoolExecutor answer;
    private volatile ScheduledExecutorService timer;

    public AcpClientExecutors(AcpProperties properties) {
        this.properties = properties;
    }

    /** 首次使用时才建池（synchronized 双检） */
    public synchronized void ensureStarted() {
        if (io != null) {
            return;
        }
        int ioThreads = Math.max(1, properties.getClientIoThreads());
        int queue = Math.max(1, properties.getClientWriteQueue());
        io = new ThreadPoolExecutor(ioThreads, ioThreads, 0L, TimeUnit.MILLISECONDS,
                new SynchronousQueue<>(), named("acp-client-io"),
                new ThreadPoolExecutor.AbortPolicy());
        writer = new ThreadPoolExecutor(1, 1, 0L, TimeUnit.MILLISECONDS,
                new LinkedBlockingQueue<>(queue), named("acp-client-writer"),
                new ThreadPoolExecutor.AbortPolicy());
        answer = new ThreadPoolExecutor(1, 1, 0L, TimeUnit.MILLISECONDS,
                new LinkedBlockingQueue<>(256), named("acp-client-answer"),
                new ThreadPoolExecutor.AbortPolicy());
        ScheduledThreadPoolExecutor st = new ScheduledThreadPoolExecutor(1, named("acp-client-timer"));
        st.setRemoveOnCancelPolicy(true);
        timer = st;
        log.info("[ACP] 方向 B 线程池已创建: io={}, writeQueue={}", ioThreads, queue);
    }

    private static java.util.concurrent.ThreadFactory named(String prefix) {
        AtomicInteger seq = new AtomicInteger();
        return r -> {
            Thread t = new Thread(r, prefix + "-" + seq.incrementAndGet());
            t.setDaemon(true);
            return t;
        };
    }

    public ThreadPoolExecutor io() {
        ensureStarted();
        return io;
    }

    public ThreadPoolExecutor writer() {
        ensureStarted();
        return writer;
    }

    public ThreadPoolExecutor answer() {
        ensureStarted();
        return answer;
    }

    public ScheduledExecutorService timer() {
        ensureStarted();
        return timer;
    }

    /** 是否已经建过池（未建就没有线程需要回收） */
    public boolean started() {
        return io != null;
    }

    @PreDestroy
    public void shutdown() {
        if (io == null) {
            return;
        }
        io.shutdownNow();
        writer.shutdownNow();
        answer.shutdownNow();
        timer.shutdownNow();
        log.info("[ACP] 方向 B 线程池已关闭");
    }
}
