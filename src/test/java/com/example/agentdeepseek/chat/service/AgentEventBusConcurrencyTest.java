package com.example.agentdeepseek.chat.service;

import com.example.agentdeepseek.chat.support.TaskEventEnvelope;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import reactor.core.publisher.Sinks;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * {@link AgentEventBus} 并发约束（2026-12-17 多智能体并行流式排查）：
 *
 * <p>旧实现 emit 是方法级 {@code synchronized}（整个 singleton 一把锁），多会话并行时
 * 所有会话的事件发射串行——任一通道下游慢（SSE 阻塞写），其余会话全部被卡住。
 * 现在锁粒度降到「按通道」，本测试锁住两条不变式：</p>
 * <ol>
 *   <li>一个通道的 tryEmitNext 卡住时，另一通道的 emit 不被阻塞（不会全局停摆）；</li>
 *   <li>同一通道并发 emit：仍串行化，seq 严格单调递增且事件不丢（Sinks.unsafe 的要求）。</li>
 * </ol>
 */
class AgentEventBusConcurrencyTest {

    @Test
    @DisplayName("通道隔离：A 通道 tryEmitNext 卡住时，B 通道 emit 不被阻塞")
    void blockedChannelDoesNotBlockOtherChannels() throws Exception {
        AgentEventBus bus = new AgentEventBus(new ObjectMapper());

        @SuppressWarnings("unchecked")
        Sinks.Many<TaskEventEnvelope> slowSink = mock(Sinks.Many.class);
        CountDownLatch enteredSlowEmit = new CountDownLatch(1);
        CountDownLatch releaseSlowEmit = new CountDownLatch(1);
        when(slowSink.tryEmitNext(any())).thenAnswer(inv -> {
            enteredSlowEmit.countDown();
            releaseSlowEmit.await(5, TimeUnit.SECONDS);
            return Sinks.EmitResult.OK;
        });
        bus.register(1L, slowSink);

        Thread blocked = new Thread(() -> bus.emit(1L, "slow"), "blocked-channel-emit");
        blocked.start();
        assertTrue(enteredSlowEmit.await(2, TimeUnit.SECONDS), "慢通道应已进入 tryEmitNext");

        Sinks.Many<TaskEventEnvelope> fastSink = Sinks.many().replay().limit(16);
        List<TaskEventEnvelope> got = Collections.synchronizedList(new ArrayList<>());
        fastSink.asFlux().subscribe(got::add);
        bus.register(2L, fastSink);

        long start = System.nanoTime();
        Sinks.EmitResult result = bus.emit(2L, "fast");
        long costMs = (System.nanoTime() - start) / 1_000_000;

        assertEquals(Sinks.EmitResult.OK, result);
        assertTrue(costMs < 500, "另一会话的 emit 不应被慢通道阻塞（实际耗时 " + costMs + "ms）");
        assertEquals(1, got.size(), "B 通道应收到事件");
        assertEquals("fast", got.get(0).getPayload());

        releaseSlowEmit.countDown();
        blocked.join(2000);
    }

    @Test
    @DisplayName("同通道并发 emit：seq 严格递增且不丢事件")
    void concurrentEmitsKeepSeqMonotonic() throws Exception {
        AgentEventBus bus = new AgentEventBus(new ObjectMapper());
        Sinks.Many<TaskEventEnvelope> sink = Sinks.many().replay().limit(2048);
        bus.register(7L, sink);
        List<TaskEventEnvelope> got = Collections.synchronizedList(new ArrayList<>());
        sink.asFlux().subscribe(got::add);

        int threads = 4;
        int perThread = 200;
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        CountDownLatch done = new CountDownLatch(threads);
        try {
            for (int t = 0; t < threads; t++) {
                final int tid = t;
                pool.submit(() -> {
                    try {
                        for (int i = 0; i < perThread; i++) {
                            bus.emit(7L, "t" + tid + "-" + i);
                        }
                    } finally {
                        done.countDown();
                    }
                });
            }
            assertTrue(done.await(10, TimeUnit.SECONDS), "并发 emit 应在 10s 内完成");
        } finally {
            pool.shutdownNow();
        }

        assertEquals(threads * perThread, got.size(), "并发 emit 不应丢事件");
        long prev = -1;
        for (TaskEventEnvelope env : got) {
            assertTrue(env.getSeq() > prev, "同一通道的 seq 必须严格递增");
            prev = env.getSeq();
        }
    }

    @Test
    @DisplayName("terminate：摘掉通道并让已订阅的流收尾（取消任务时用）")
    void terminateCompletesSubscribersAndDropsChannel() {
        AgentEventBus bus = new AgentEventBus(new ObjectMapper());
        Sinks.Many<TaskEventEnvelope> sink = Sinks.many().replay().limit(16);
        bus.register(11L, sink);
        List<TaskEventEnvelope> got = Collections.synchronizedList(new ArrayList<>());
        AtomicBoolean completed = new AtomicBoolean(false);
        sink.asFlux().subscribe(got::add, e -> { }, () -> completed.set(true));

        bus.emit(11L, "hello");
        assertEquals(1, got.size(), "terminate 前事件应正常进入通道");

        bus.terminate(11L);

        assertTrue(completed.get(), "terminate 必须 complete sink，否则订阅方永远收不到结束信号");
        assertNull(bus.getSink(11L), "通道应已从总线摘除");
        assertEquals(Sinks.EmitResult.FAIL_ZERO_SUBSCRIBER, bus.emit(11L, "late"), "摘除后迟到事件不得再进入通道");
    }
}
