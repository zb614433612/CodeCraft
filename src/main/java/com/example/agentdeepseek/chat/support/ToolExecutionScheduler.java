package com.example.agentdeepseek.chat.support;

import reactor.core.scheduler.Scheduler;
import reactor.core.scheduler.Schedulers;

/**
 * 工具执行专用调度器（2026-12-17）。
 *
 * <p><b>为什么单独开一个池</b>：工具执行里含大量<b>长阻塞</b>调用 ——
 * agent_invoke 的等待委托（waitBatch / awaitCompletion 最长 300~600 秒轮询）、
 * command 的 wait、编译/安装类命令、桌面自动化等待等。
 * 这些阻塞原先跑在 Reactor 的 {@code boundedElastic} 上，与<b>流式链路</b>
 * （每一轮工具循环的入口 subscribeOn、各处的异步步骤）共用同一个池。
 * 一旦某个工具长时间占住线程，同池里的其它流式环节就会排队 ——
 * 用户看到的就是「A 一进入等待委托，B 的流式输出就停住；A 的等待一结束，B 一次性涌出来」。</p>
 *
 * <p><b>隔离后的语义</b>：工具怎么阻塞只影响本池（池满排队，不抢别的池的线程）；
 * 等待类工具的时长上限（await/wait 的 timeout）仍由业务层自己兜底。</p>
 */
public final class ToolExecutionScheduler {

    /** 独立线程容量：8 与 2×核数 取大，够多路并行工具用 */
    private static final int MAX_THREADS = Math.max(8, Runtime.getRuntime().availableProcessors() * 2);

    /** 排队上限（超出后 Reactor 抛 RejectedExecution，避免无界堆积） */
    private static final int QUEUED_TASK_CAP = 2000;

    private static final Scheduler INSTANCE =
            Schedulers.newBoundedElastic(MAX_THREADS, QUEUED_TASK_CAP, "agent-tool");

    private ToolExecutionScheduler() {
    }

    /** 工具执行专用调度器（线程名前缀 agent-tool-） */
    public static Scheduler get() {
        return INSTANCE;
    }
}
