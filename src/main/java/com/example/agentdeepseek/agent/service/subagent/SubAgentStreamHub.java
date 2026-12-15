package com.example.agentdeepseek.agent.service.subagent;

import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import reactor.core.publisher.Sinks;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 子Agent 实时消息流（2026-12-08，P3）。
 *
 * <h3>为什么用 replay 而不是手写环形缓冲</h3>
 * <p>详情页是「点开才开始订阅」的——用户打开时子Agent 可能已经跑了十几轮。
 * {@code Sinks.many().replay().limit(200)} 会让晚订阅者先收到最近 200 条增量、
 * 再收后续实时增量，一个类就同时解决了「缓冲」和「注册」两件事，
 * 不需要自己维护 Deque + 锁 + 广播列表。</p>
 *
 * <h3>生命周期</h3>
 * <p>Agent 结束（完成/失败/取消）时调用 {@link #complete(String)}：发出完成信号、移除，
 * 并记入「已结束」集合。之后再订阅会拿到一条「订阅即完成」的空流（2026-12-08 修正）——
 * 那时详情页应该走 {@code /detail} + {@code /messages} 读最终结果，而不是继续听流。
 * 旧实现在这里会重建 sink，导致每次打开已结束的子Agent 都留下一条永不 complete 的流、
 * map 只增不减。</p>
 *
 * <h3>内存边界</h3>
 * <p>每条 Agent 最多 200 条增量（约 20KB），且只在运行期间存在；
 * 容器关闭时 {@code AgentForkManager} 会逐个 complete。</p>
 */
@Slf4j
@Component
public class SubAgentStreamHub {

    /** 每个 Agent 的增量事件最多缓存多少条（晚订阅者先收这些） */
    private static final int BACKLOG_LIMIT = 200;

    private final ObjectMapper objectMapper;

    /** agentId → 事件流（value 内容为 JSON：{channel, text}） */
    private final ConcurrentHashMap<String, Sinks.Many<String>> streams = new ConcurrentHashMap<>();

    /**
     * 已结束（complete / remove）的 agentId。
     *
     * <p>没有它时，complete 之后任何晚到的订阅都会重新建一个永不结束的 sink：
     * map 只增不减，订阅者也永远等不到完成信号。有了它就能给一条「订阅即完成」的空流。</p>
     */
    private final Set<String> terminated = ConcurrentHashMap.newKeySet();

    public SubAgentStreamHub(ObjectMapper objectMapper) {
        this.objectMapper = objectMapper;
    }

    /** 取（或创建）某个 Agent 的事件流；控制器直接订阅它的 Flux */
    public Sinks.Many<String> stream(String agentId) {
        // 已结束的不再重建（否则内存泄漏 + 订阅者挂一条永不结束的流）
        if (terminated.contains(agentId)) {
            Sinks.Many<String> ended = Sinks.<String>many().multicast().onBackpressureBuffer(1);
            ended.tryEmitComplete();
            return ended;
        }
        // reactor 3.4+：replay().limit(n) 直接返回 Many，无需再 .create()
        // 并发推送的串行化交给 push() 里的 emitNext + busyLooping（Sinks 没有 serialize()）
        return streams.computeIfAbsent(agentId, key -> Sinks.many().replay().<String>limit(BACKLOG_LIMIT));
    }

    /**
     * 推送一条增量。
     *
     * @param channel content（正文）/ reasoning（思考）
     */
    public void push(String agentId, String channel, String text) {
        if (agentId == null || text == null || text.isEmpty() || terminated.contains(agentId)) {
            return;
        }
        try {
            Sinks.Many<String> sink = stream(agentId);
            /*
              并发推送（2026-12-08）：Sinks 的 tryEmit* 不是线程安全的，
              子Agent 主循环与回调可能同时推，裸 tryEmitNext 会拿到 FAIL_NON_SERIALIZED 并丢事件。
              用 emitNext + busyLooping 让 Reactor 自己在串行化冲突上重试；
              超过 100ms 仍失败就放弃这一条（流只是观测通道，丢一帧不影响任务）。
             */
            sink.emitNext(toJson(channel, text),
                    Sinks.EmitFailureHandler.busyLooping(java.time.Duration.ofMillis(100)));
        } catch (Exception e) {
            // 推送失败不能影响子Agent 主循环（流只是观测通道）
            log.debug("子Agent {} 增量推送失败: {}", agentId, e.getMessage());
        }
    }

    /** 结束一个 Agent 的流（完成信号 + 移除 + 标记已结束） */
    public void complete(String agentId) {
        if (agentId == null) {
            return;
        }
        terminated.add(agentId);
        Sinks.Many<String> sink = streams.remove(agentId);
        if (sink != null) {
            sink.tryEmitComplete();
        }
    }

    /** 清理（会话删除 / 容器关闭） */
    public void remove(String agentId) {
        if (agentId != null) {
            terminated.add(agentId);
            streams.remove(agentId);
        }
    }

    /** 某个 Agent 当前是否还有活跃流（用于判断是否值得订阅） */
    public boolean isActive(String agentId) {
        return agentId != null && !terminated.contains(agentId) && streams.containsKey(agentId);
    }

    /**
     * 事件载荷用「旧格式」{@code {"content":"..."} / {"thinking":"..."}} 而非 {type,data}。
     *
     * <p>原因：前端只有一个 SSE 解析器（{@code SseParser}），它认识的正文/思考键就是
     * {@code content} / {@code thinking}；用 {type,data} 会被当成「未知 JSON」直接丢弃，
     * 表现为「订阅成功但一条消息都不涨」。</p>
     */
    private String toJson(String channel, String text) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("reasoning".equals(channel) ? "thinking" : "content", text);
        try {
            return objectMapper.writeValueAsString(payload);
        } catch (Exception e) {
            return "reasoning".equals(channel) ? "{\"thinking\":\"\"}" : "{\"content\":\"\"}";
        }
    }
}
