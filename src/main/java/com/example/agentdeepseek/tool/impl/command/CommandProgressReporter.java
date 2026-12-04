package com.example.agentdeepseek.tool.impl.command;

import com.example.agentdeepseek.service.impl.AgentEventBus;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import lombok.extern.slf4j.Slf4j;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 命令执行进度上报器。
 *
 * <p><b>解决什么问题</b>：命令执行期间前端只有一张转圈卡片（长任务可能转几分钟），
 * 用户分不清「在干活」和「卡死了」。本类把命令输出增量实时推给前端渲染，
 * 让等待过程可见。</p>
 *
 * <p><b>三条硬约束</b>（设计时就必须守住，否则会污染上下文或拖慢主流程）：</p>
 * <ol>
 *   <li><b>不落库</b>：只走事件通道的瞬时事件，绝不写消息表；</li>
 *   <li><b>不进上下文</b>：不调用任何「注入消息」的接口，模型永远看不到进度事件；</li>
 *   <li><b>失败静默</b>：上报链路任何异常都吞掉——进度是锦上添花，
 *       绝不能因为推送失败影响命令执行本身。</li>
 * </ol>
 *
 * <p><b>为什么要限频</b>：{@code docker pull}、{@code npm install} 这类命令每秒可能刷上百行。
 * 不限频会同时打爆事件通道（发射方加锁）、SSE 带宽和前端 DOM。这里按
 * 「时间间隔 + 单次行数」双重限制，积压过多时只报最新内容。</p>
 */
@Slf4j
public class CommandProgressReporter {

    /** 两次上报的最小间隔（毫秒） */
    private static final long FLUSH_INTERVAL_MS = 500;

    /** 单次事件最多携带的行数（超出的折叠成一行提示） */
    private static final int MAX_LINES_PER_EVENT = 20;

    /** 缓冲上限：超过后丢弃旧内容，避免内存堆积 */
    private static final int MAX_BUFFER_LINES = 500;

    /** 单行最大长度：过长的行截断，避免单条事件过大 */
    private static final int MAX_LINE_LENGTH = 300;

    private final AgentEventBus eventBus;
    private final ObjectMapper objectMapper;
    private final Long conversationId;
    private final int taskId;
    private final String command;
    private final long startTime;

    /** 待上报的行 */
    private final ConcurrentLinkedQueue<String> buffer = new ConcurrentLinkedQueue<>();

    /**
     * 缓冲中的行数（近似值）。
     *
     * <p><b>为什么不用 {@code buffer.size()}</b>：{@link ConcurrentLinkedQueue#size()} 要遍历整个队列，
     * 而 {@link #onLine} 是「每输出一行调用一次」的高频路径——输出密集的命令（每秒几百行）
     * 若每行都遍历一次最多 500 个元素，等于每秒几万次无意义的链表走查。
     * 这里用计数器把判断降到 O(1)。</p>
     */
    private final AtomicInteger pendingCount = new AtomicInteger(0);

    /** 上次上报时间（毫秒），用于限频 */
    private final AtomicLong lastFlushAt = new AtomicLong(0);

    /** 累计输出行数（含未上报的） */
    private final AtomicInteger totalLines = new AtomicInteger(0);

    public CommandProgressReporter(AgentEventBus eventBus, ObjectMapper objectMapper,
                                   Long conversationId, int taskId, String command, long startTime) {
        this.eventBus = eventBus;
        this.objectMapper = objectMapper;
        this.conversationId = conversationId;
        this.taskId = taskId;
        this.command = command;
        this.startTime = startTime;
    }

    /** 上报链路是否可用（无会话上下文 / 无事件总线时直接跳过，零开销） */
    public boolean isEnabled() {
        return eventBus != null && conversationId != null;
    }

    /**
     * 接到一行新输出。
     *
     * <p>由命令输出线程调用，因此不能做重活：只进缓冲 + 判限频，
     * 真正的序列化与发射在满足间隔时才发生。</p>
     */
    public void onLine(String line) {
        totalLines.incrementAndGet();
        if (!isEnabled()) {
            return;
        }
        if (pendingCount.get() < MAX_BUFFER_LINES) {
            buffer.add(line == null ? "" : line);
            pendingCount.incrementAndGet();
        }
        long now = System.currentTimeMillis();
        long last = lastFlushAt.get();
        if (now - last >= FLUSH_INTERVAL_MS && lastFlushAt.compareAndSet(last, now)) {
            flush();
        }
    }

    /**
     * 立即上报一次（任务结束前调用，把尾部输出补齐给前端）。
     */
    public void flushNow() {
        if (!isEnabled()) {
            return;
        }
        flush();
    }

    /** 实际发射：取一批待上报行 → 组装事件 → 瞬时发射（失败静默） */
    private void flush() {
        if (buffer.isEmpty()) {
            return;
        }
        List<String> lines = new ArrayList<>();
        String line;
        while (lines.size() < MAX_LINES_PER_EVENT && (line = buffer.poll()) != null) {
            pendingCount.decrementAndGet();
            lines.add(truncate(line));
        }
        int remaining = Math.max(0, pendingCount.get());
        if (remaining > 0) {
            // 积压过多时丢弃旧内容：用户要看的是「最新进展」，不是完整的每一条历史
            buffer.clear();
            pendingCount.set(0);
        }

        try {
            ObjectNode event = objectMapper.createObjectNode();
            event.put("event", "tool_progress");
            event.put("tool", "command");
            event.put("taskId", taskId);
            event.put("command", truncate(command));
            ArrayNode linesNode = event.putArray("lines");
            for (String l : lines) {
                linesNode.add(l);
            }
            if (remaining > 0) {
                linesNode.add("…（另有 " + remaining + " 行输出未显示）");
            }
            event.put("totalLines", totalLines.get());
            event.put("elapsedSeconds", Math.max(0, (System.currentTimeMillis() - startTime) / 1000));

            eventBus.emitEphemeral(conversationId, objectMapper.writeValueAsString(event));
        } catch (Exception e) {
            // 进度上报失败不影响命令执行本身，也不刷日志噪音
            log.debug("命令进度上报失败（已忽略）: {}", e.getMessage());
        }
    }

    private String truncate(String text) {
        if (text == null) {
            return "";
        }
        if (text.length() <= MAX_LINE_LENGTH) {
            return text;
        }
        return text.substring(0, MAX_LINE_LENGTH) + "…";
    }
}
