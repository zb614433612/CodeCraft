package com.example.agentdeepseek.agent.service.subagent;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 子 Agent 实时流 Hub 的行为护栏（批次 10c）。
 *
 * <p><b>为什么这批测试必须先写</b>：Hub 的几条语义都是「出错时不会崩、只会静默漏东西」的类型 ——
 * 订阅者挂一条永不结束的流、map 只增不减、并发推送丢事件。没有断言就只能靠线上观察。</p>
 *
 * <p>重点覆盖 2026-12-08 那次修正：完整结束后<b>绝不能重建 sink</b>，
 * 再订阅必须拿到「订阅即完成」的空流。</p>
 */
class SubAgentStreamHubTest {

    private static final Duration WAIT = Duration.ofSeconds(3);

    private ObjectMapper objectMapper;
    private SubAgentStreamHub hub;

    @BeforeEach
    void setUp() {
        objectMapper = new ObjectMapper();
        hub = new SubAgentStreamHub(objectMapper);
    }

    @Test
    @DisplayName("运行中的 Agent：stream 返回同一 sink，isActive 为 true")
    void streamCreatesActiveSink() {
        var first = hub.stream("agent-1");
        var second = hub.stream("agent-1");

        assertNotNull(first, "首次 stream 不应返回 null");
        assertSameInstance(first, second);
        assertTrue(hub.isActive("agent-1"), "刚创建的流应处于活跃状态");
    }

    @Test
    @DisplayName("正文推送：载荷是 {\"content\":\"...\"}（前端 SseParser 只认这个键）")
    void pushContentUsesContentKey() throws Exception {
        hub.push("agent-1", "content", "你好");

        String raw = hub.stream("agent-1").asFlux().take(1).blockFirst(WAIT);
        assertNotNull(raw, "应能取到刚推送的一条");
        JsonNode node = objectMapper.readTree(raw);
        assertEquals("你好", node.get("content").asText(), "正文必须放在 content 键下");
        assertFalse(node.has("thinking"), "正文事件不应带 thinking 键");
    }

    @Test
    @DisplayName("思考推送：channel=reasoning 映射成 thinking 键（不是 reasoning）")
    void pushReasoningMapsToThinkingKey() throws Exception {
        hub.push("agent-1", "reasoning", "在思考");

        String raw = hub.stream("agent-1").asFlux().take(1).blockFirst(WAIT);
        assertNotNull(raw);
        JsonNode node = objectMapper.readTree(raw);
        assertEquals("在思考", node.get("thinking").asText(),
                "前端解析器认的是 thinking 键，写 reasoning 会被当成未知 JSON 丢弃");
        assertFalse(node.has("content"), "思考事件不应带 content 键");
    }

    @Test
    @DisplayName("晚订阅者能收到 backlog（replay 的意义：点开时已经跑了几轮）")
    void lateSubscriberReceivesBacklog() {
        hub.push("agent-1", "content", "第一句");
        hub.push("agent-1", "content", "第二句");
        hub.push("agent-1", "content", "第三句");

        // 此刻才订阅（模拟详情页打开）
        List<String> received = hub.stream("agent-1").asFlux()
                .take(3)
                .collectList()
                .block(WAIT);

        assertNotNull(received, "晚订阅者应能收到已有的增量");
        assertEquals(3, received.size(), "应重放 3 条 backlog");
    }

    @Test
    @DisplayName("complete 之后：stream 返回「订阅即完成」的空流，绝不重建 sink")
    void afterCompleteStreamIsImmediatelyCompleted() {
        hub.stream("agent-1");
        hub.push("agent-1", "content", "内容");
        hub.complete("agent-1");

        assertFalse(hub.isActive("agent-1"), "结束后不应再是活跃状态");

        // 关键：再订阅必须直接完成、拿到空流（旧实现在这里会重建一个永不 complete 的 sink）
        List<String> received = hub.stream("agent-1").asFlux()
                .collectList()
                .block(WAIT);

        assertNotNull(received, "已结束的流必须能立即完成（不能挂住）");
        assertTrue(received.isEmpty(), "已结束的 Agent 不应再重放 backlog，详情页应改走 /detail + /messages");
    }

    @Test
    @DisplayName("complete 之后 push 被丢弃（不抛异常、不重建 sink）")
    void pushAfterCompleteIsIgnored() {
        hub.complete("agent-1");

        // 不应抛异常
        hub.push("agent-1", "content", "迟到的增量");
        hub.push("agent-1", "reasoning", "迟到的思考");

        assertFalse(hub.isActive("agent-1"), "结束后 push 不应把流重新变活");
        List<String> received = hub.stream("agent-1").asFlux().collectList().block(WAIT);
        assertNotNull(received);
        assertTrue(received.isEmpty(), "结束后推送的内容不应被任何订阅者看到");
    }

    @Test
    @DisplayName("并发推送不丢事件（emitNext + busyLooping 串行化）")
    void concurrentPushDoesNotLoseEvents() throws Exception {
        int threads = 4;
        int perThread = 50;
        int total = threads * perThread;

        List<Thread> workers = new ArrayList<>();
        for (int t = 0; t < threads; t++) {
            Thread worker = new Thread(() -> {
                for (int i = 0; i < perThread; i++) {
                    hub.push("agent-1", "content", "x");
                }
            });
            workers.add(worker);
            worker.start();
        }
        for (Thread worker : workers) {
            worker.join();
        }

        List<String> received = hub.stream("agent-1").asFlux()
                .take(total)
                .collectList()
                .block(Duration.ofSeconds(5));

        assertNotNull(received, "并发推送后应能收齐事件");
        assertEquals(total, received.size(),
                "裸 tryEmitNext 会拿到 FAIL_NON_SERIALIZED 并丢事件，这里必须一条不少");
    }

    @Test
    @DisplayName("空文本入参：不抛异常、不建流；channel 为 null 按 content 处理")
    void nullAndBlankAreSafe() {
        hub.push(null, "content", "x");
        hub.push("agent-empty", "content", "");
        hub.push("agent-empty", "content", null);
        hub.complete(null);
        hub.remove(null);

        assertFalse(hub.isActive(null), "null agentId 不应变成活跃流");
        assertFalse(hub.isActive("agent-empty"), "空文本不应创建流");

        /*
           channel 为 null 时宽松按 content 处理（"reasoning".equals(null) 为 false）——
           这是有意的：调用方忘了传 channel 也不应该丢正文。这个用例把该行为钉死，
           避免以后有人加一段 channel 非空校验把正文推事件误伤掉。
         */
        hub.push("agent-null-channel", null, "正文内容");
        assertTrue(hub.isActive("agent-null-channel"), "channel 为 null 时应按 content 正常推送");
    }

    @Test
    @DisplayName("remove 也标记已结束（会话删除后不应再有活跃流）")
    void removeAlsoTerminates() {
        hub.stream("agent-1");
        hub.push("agent-1", "content", "内容");
        hub.remove("agent-1");

        assertFalse(hub.isActive("agent-1"), "remove 后不应活跃");
        assertTrue(hub.stream("agent-1").asFlux().collectList().block(WAIT).isEmpty(),
                "remove 后再订阅应拿到空流");
    }

    private static void assertSameInstance(Object expected, Object actual) {
        assertTrue(expected == actual, "同一个 agentId 应返回同一个 sink 实例");
    }
}