package com.example.agentdeepseek.chat.service;

import com.example.agentdeepseek.chat.support.TaskEventEnvelope;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import reactor.core.publisher.Sinks;

import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Agent事件总线
 * 作为 DeepSeekServiceImpl 和 AgentForkManager 之间的中介，
 * 持有 SSE 事件通道（conversationId → Sink），
 * 允许子Agent通过主Agent的事件通道发送 ask_user 事件到前端。
 * 打破 DeepSeekServiceImpl ↔ AgentForkManager 的循环依赖。
 * <p>
 * v2（方案B·游标续传）：Sink 内事件统一封装为 {@link TaskEventEnvelope}，
 * 每个会话维护单调递增 seq 计数器，所有事件（含 ask_user）经 {@link #emit} 统一发射点分配 seq。
 * 重连时前端携带 cursor，后端 skipWhile(seq &lt;= cursor) 只推增量，历史内容由 DB 兜底，
 * 根治「重放历史 ask_user 重复弹窗」「重放历史 content 重复追加」两个 bug。
 * </p>
 * <p>
 * v2.1（M7/Low3 修复，Phase 18）：
 * - 原「sink Map + seq counter Map」双 Map 在 register/unregister/emit 之间存在 check-then-act 竞态
 *   （如 emit 拿到 sink 但 counter 未 put → seq 从 1 重置，与旧游标冲突）。
 *   合并为单 Map&lt;conversationId, EventChannel&gt;（sink + lastSeq 一个 holder），操作原子化。
 * - seq 改用<b>全局单调递增</b>计数器（跨会话共享）：解决「任务代 gap」——旧任务代的 seq 在
 *   register 时重置为 0，前端带着旧游标重连新任务代会跳过新任务代前 seq 个事件。
 *   全局 seq 保证新任务代第一个事件的 seq 永远大于任何旧游标，游标续传不丢事件。
 * </p>
 */
@Slf4j
@Component
public class AgentEventBus {

    private final ObjectMapper objectMapper;

    /** 会话事件通道：单 Map 原子操作（sink + lastSeq 一个 holder），消除双 Map check-then-act 竞态 */
    private final ConcurrentHashMap<Long, EventChannel> channels = new ConcurrentHashMap<>();

    /** 全局单调递增 seq（跨会话共享，跨任务代不重置——Low3 修复） */
    private final AtomicLong globalSeq = new AtomicLong(0);

    /** 事件通道 holder：Sink + 该会话最后一次分配到的全局 seq（同时作为该通道的锁对象） */
    private static class EventChannel {
        final Sinks.Many<TaskEventEnvelope> sink;
        volatile long lastSeq;
        EventChannel(Sinks.Many<TaskEventEnvelope> sink) {
            this.sink = sink;
        }
    }

    public AgentEventBus(ObjectMapper objectMapper) {
        this.objectMapper = objectMapper;
    }

    /**
     * 注册会话的SSE事件通道
     */
    public void register(Long conversationId, Sinks.Many<TaskEventEnvelope> sink) {
        if (conversationId != null && sink != null) {
            channels.put(conversationId, new EventChannel(sink));
        }
    }

    /**
     * 移除会话的SSE事件通道
     */
    public void unregister(Long conversationId) {
        if (conversationId != null) {
            channels.remove(conversationId);
        }
    }

    /**
     * 终止会话的 SSE 事件通道：摘掉通道并让已订阅的流立即收尾（2026-12-18 修复）。
     *
     * <p><b>为什么不能只用 {@link #unregister(Long)}</b>：取消任务不是「正常完成」，
     * 不会走任务完成回调里的 {@code sink.tryEmitComplete()}；只摘通道而不 complete，
     * 已订阅这条通道的 SSE 连接就永远收不到结束信号 —— 而 {@code SseBatchUtil} 的 15s 心跳
     * 还会让它一直有数据、前端的空闲超时也永远不触发，页面永久停在「执行中」。
     * （典型场景：A 用 agent_invoke 取消 B 的任务，用户正看着 B 的会话。）</p>
     *
     * <p>先摘通道再 complete：旧任务的迟到事件因此经总线打不进新任务的通道
     * （新任务会另行 register 一条新 sink）；complete 对已完成的 sink 是幂等的。</p>
     */
    public void terminate(Long conversationId) {
        if (conversationId == null) {
            return;
        }
        EventChannel channel = channels.remove(conversationId);
        if (channel != null) {
            channel.sink.tryEmitComplete();
        }
    }

    /**
     * 条件注销：仅当会话当前通道仍是给定 sink 时才移除（2026-09-21 双写修复配套）
     * <p>
     * 任务终态回调清理自身通道时使用：旧任务的清理回调可能晚于新任务注册
     * （准入等待超时放行的残余并行窗口），无条件 unregister 会把新任务通道误拆导致其事件丢失；
     * 身份比对 + computeIfPresent 原子完成，不误拆新通道。
     * </p>
     */
    public void unregisterIfSame(Long conversationId, Sinks.Many<TaskEventEnvelope> sink) {
        if (conversationId == null || sink == null) {
            return;
        }
        channels.computeIfPresent(conversationId, (k, ch) -> ch.sink == sink ? null : ch);
    }

    /**
     * 获取会话的SSE事件通道
     */
    public Sinks.Many<TaskEventEnvelope> getSink(Long conversationId) {
        EventChannel channel = conversationId != null ? channels.get(conversationId) : null;
        return channel != null ? channel.sink : null;
    }

    /**
     * 统一事件发射点：分配全局单调递增 seq 并封装为信封发射
     * <p>
     * M4 修复：加 synchronized 保证「seq 分配 + lastSeq 更新 + tryEmitNext」原子性——
     * 并发 emit 同一会话时，若三步非原子，replay sink 中出现乱序 seq，
     * 会破坏重连游标 skipWhile(seq &lt;= cursor) 的单调性假设。
     * 事件发射是轻量操作（内存写入），锁开销可忽略。
     * </p>
     * <p>
     * M2 修复：<b>成功入 buffer 后才推进 lastSeq 游标</b>——原实现先写 lastSeq 再 tryEmitNext，
     * 若 emit 失败（buffer 满等），游标已推进但事件未入 buffer，
     * 订阅方携带该游标重连时 skipWhile(seq &lt;= cursor) 会跳过「本应推送但未入 buffer 的事件」→ 丢事件。
     * 成功后再推进则游标永远 ≤ 已入 buffer 的最大 seq，重连至多多推（幂等），不会丢。
     * </p>
     *
     * <p>串行化保证（2026-12-17 改）：原先是对本对象整体 {@code synchronized}（全局一把锁，所有会话共用）——
     * 多智能体并行时所有会话的事件发射会被串成一个队列，任一通道的下游（如慢客户端的 SSE 写出）
     * 拖慢 {@code tryEmitNext}，其余会话也跟着卡住／一起涌出，表现为「全部会话同时顿一下」。
     * 现在改为按 {@link EventChannel} 加锁：同一 sink 的 seq 仍严格单调、满足 Sinks.unsafe 的串行化要求，
     * 不同会话互不阻塞。</p>
     *
     * @return Sinks.EmitResult.OK 表示成功；无事件通道返回 FAIL_ZERO_SUBSCRIBER
     */
    public Sinks.EmitResult emit(Long conversationId, String payload) {
        EventChannel channel = conversationId != null ? channels.get(conversationId) : null;
        return emitToChannel(channel, payload);
    }

    /**
     * 发射「瞬时事件」：实时推给前端，重连时不重放。
     *
     * <p>当前生产者：工具参数生成进度（tool_call_progress，见 {@link ToolCallProgressEmitter}，
     * 2026-12-18 方案 A）——模型吐大段工具参数期间给前端一个看得见的进度。
     * 这类事件不落库、不进上下文，重连时由 {@code subscribeToTask} 按 isEphemeral 过滤。</p>
     */
    public Sinks.EmitResult emitEphemeral(Long conversationId, String payload) {
        EventChannel channel = conversationId != null ? channels.get(conversationId) : null;
        return emitToChannel(channel, payload, true);
    }

    /**
     * 条件发射（身份校验版）：仅当会话当前通道仍是给定 sink 时发射。
     * <p>
     * 任务 error 回调使用（用户友好错误反馈配套）：错误事件必须发到「本任务自己的事件通道」——
     * 若通道已被新任务替换（准入等待超时放行的残余清理窗口），不得把旧任务的错误事件
     * 误发到新任务的流上。语义与 {@link #unregisterIfSame} 对称。
     * </p>
     */
    public Sinks.EmitResult emitIfSame(Long conversationId, Sinks.Many<TaskEventEnvelope> sink, String payload) {
        EventChannel channel = conversationId != null ? channels.get(conversationId) : null;
        if (channel == null || channel.sink != sink) {
            return Sinks.EmitResult.FAIL_ZERO_SUBSCRIBER;
        }
        return emitToChannel(channel, payload);
    }

    /** 发射实现（调用方需持有本对象锁）：分配 seq → tryEmitNext → 成功后推进游标 */
    private Sinks.EmitResult emitToChannel(EventChannel channel, String payload) {
        return emitToChannel(channel, payload, false);
    }

    /**
     * 发射实现（带瞬时标记）。
     *
     * <p>瞬时事件与普通事件<b>共用同一序号空间</b>——序号单调性是重连游标的前提，
     * 不能因为「不重放」就绕开分配；重连侧按 {@link TaskEventEnvelope#isEphemeral()} 过滤即可。</p>
     */
    private Sinks.EmitResult emitToChannel(EventChannel channel, String payload, boolean ephemeral) {
        if (channel == null) {
            return Sinks.EmitResult.FAIL_ZERO_SUBSCRIBER;
        }
        /*
          按通道加锁（2026-12-17）：旧实现是方法级 synchronized（本对象全局一把锁）——
          多会话并行时所有事件发射串行化，任一通道的 tryEmitNext 被下游拖慢（Sinks.unsafe 在发射线程
          同步派发给订阅方），其余会话也卡在锁外；现在锁粒度降到通道，不同会话互不阻塞。
          seq 分配仍在锁内 —— 保证同一通道内「seq 分配 + 发射 + 游标推进」原子，seq 严格单调。
         */
        synchronized (channel) {
            long seq = globalSeq.incrementAndGet();
            Sinks.EmitResult result = channel.sink.tryEmitNext(new TaskEventEnvelope(seq, payload, ephemeral));
            // M2：仅发射成功才推进游标（见类注释）
            if (result == Sinks.EmitResult.OK) {
                channel.lastSeq = seq;
            }
            return result;
        }
    }

    /**
     * 通过主Agent的SSE事件通道发送 ask_user 事件
     *
     * @param conversationId 主Agent的会话ID
     * @param uuid           问题UUID
     * @param question       问题文本
     * @param askType        事件类型：permission / clarification
     * @return true 发送成功，false 发送失败（无事件通道）
     */
    public boolean emitAskUser(Long conversationId, String uuid, String question, String askType) {
        Sinks.Many<TaskEventEnvelope> sink = getSink(conversationId);
        if (sink == null) {
            log.warn("会话 {} 无SSE事件通道，无法发送 ask_user 事件", conversationId);
            return false;
        }
        try {
            ObjectNode event = objectMapper.createObjectNode();
            event.put("event", "ask_user");
            event.put("uuid", uuid);
            event.put("question", question);
            event.put("askType", askType);
            String eventStr = objectMapper.writeValueAsString(event);
            Sinks.EmitResult result = emit(conversationId, eventStr);
            if (result != Sinks.EmitResult.OK) {
                log.warn("发送 ask_user 事件失败: conversationId={}, result={}", conversationId, result);
                return false;
            }
            log.info("已发送 ask_user 事件: conversationId={}, uuid={}, question={}",
                    conversationId, uuid, question.length() > 50 ? question.substring(0, 50) + "..." : question);
            return true;
        } catch (Exception e) {
            log.error("创建 ask_user 事件失败", e);
            return false;
        }
    }

    /**
     * 通过主Agent的SSE事件通道发送 ask_user_answered 事件（2026-12-21 新增）。
     *
     * <p>为什么需要：ask_user 的答复不一定来自聊天页那一次点击 —— 桌宠「授权值守」会经
     * {@code POST /api/deepseek/answer} 自动批准。此时页面上那张授权卡片自己永远等不到
     * 用户点按钮，会一直挂到整轮结束（用户看到的「批准成功了但弹框还在」）。
     * 这里在答复落定后广播一条 ask_user_answered（带 uuid），聊天页据此把对应卡片收掉。</p>
     *
     * @param conversationId 主Agent的会话ID
     * @param uuid           被回答的问题UUID
     * @return true 发送成功，false 发送失败（无事件通道 / 无会话）
     */
    public boolean emitAskUserAnswered(Long conversationId, String uuid) {
        if (conversationId == null || uuid == null) {
            return false;
        }
        Sinks.Many<TaskEventEnvelope> sink = getSink(conversationId);
        if (sink == null) {
            // 聊天页自己点击答复也走本方法（页面本来就自己清卡片）—— 没通道属正常，不必告警
            return false;
        }
        try {
            ObjectNode event = objectMapper.createObjectNode();
            event.put("event", "ask_user_answered");
            event.put("uuid", uuid);
            String eventStr = objectMapper.writeValueAsString(event);
            Sinks.EmitResult result = emit(conversationId, eventStr);
            if (result != Sinks.EmitResult.OK) {
                log.warn("发送 ask_user_answered 事件失败: conversationId={}, result={}", conversationId, result);
                return false;
            }
            log.info("已发送 ask_user_answered 事件: conversationId={}, uuid={}", conversationId, uuid);
            return true;
        } catch (Exception e) {
            log.error("创建 ask_user_answered 事件失败", e);
            return false;
        }
    }

    /**
     * 检查会话是否有注册的事件通道
     */
    public boolean hasSink(Long conversationId) {
        return conversationId != null && channels.containsKey(conversationId);
    }

    /**
     * 获取会话当前最新事件序号（重连游标：前端携带此值，后端跳过 seq &lt;= cursor 的历史事件）
     * 全局 seq 方案下返回该会话最后一次发射的全局 seq；未注册过返回 0
     */
    public long getLatestSeq(Long conversationId) {
        EventChannel channel = conversationId != null ? channels.get(conversationId) : null;
        return channel != null ? channel.lastSeq : 0;
    }
}
