package com.example.agentdeepseek.agent.service.subagent;

import com.example.agentdeepseek.service.impl.ToolLoopManager;
import com.example.agentdeepseek.llm.support.LLMClient;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import reactor.core.Disposable;

import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;

/**
 * 子Agent 流式响应聚合器（2026-12-08）。
 *
 * <h3>为什么单独成类</h3>
 * <p>子Agent 的模型调用要从「阻塞取完整 JSON」改成流式，但工具循环需要的是
 * <b>一次性拿到完整结果</b>（正文 + 思考 + 合并后的 tool_calls + finish_reason + usage）。
 * 把「订阅 / 拼帧 / 等结束 / 超时」收在这一个类里，{@code AgentForkManager} 的循环体
 * 保持原样只换一行调用，回归面最小。</p>
 *
 * <h3>线程模型</h3>
 * <p>调用方在子Agent自己的线程池线程上执行，{@code CountDownLatch.await} 阻塞等待是安全的
 * （不在 Reactor 的 non-blocking 线程上）。中断语义：线程被 interrupt 时 await 抛
 * {@code InterruptedException}，这里会先 dispose 订阅再抛出，避免「中断了但流还在烧 token」。</p>
 *
 * <h3>协议差异</h3>
 * <p>优先问适配器（{@code extractToolCallsFromStreamChunk} / {@code extractFinishReasonFromStreamChunk}）；
 * 适配器返回 null 时回退 OpenAI 的 {@code choices[].delta.tool_calls}。三段式与主链路一致，
 * 不在聚合器里判断 Provider 名字。</p>
 */
@Slf4j
@Component
public class SubAgentStreamAggregator {

    /**
     * 聚合结果（字段与阻塞式解析出的变量一一对应）。
     *
     * @param content      正文
     * @param reasoning    思考链（reasoning_content / thinking）
     * @param toolCalls    合并后的工具调用数组（OpenAI 结构；无调用为空数组）
     * @param finishReason stop / length / tool_calls（OpenAI 口径）
     * @param usageJson    最后一帧的 usage 原文（没有则 null）
     */
    public record StreamResult(String content, String reasoning, JsonNode toolCalls,
                               String finishReason, String usageJson) {
    }

    /** 增量回调（用于 P3 的实时推送；P2 传 null 即可） */
    public interface DeltaListener {
        void onDelta(String channel, String text);
    }

    private final ObjectMapper objectMapper;
    private final ToolLoopManager toolLoopManager;

    public SubAgentStreamAggregator(ObjectMapper objectMapper, ToolLoopManager toolLoopManager) {
        this.objectMapper = objectMapper;
        this.toolLoopManager = toolLoopManager;
    }

    /**
     * 订阅流式响应并聚合成完整结果。
     *
     * @param client      已解析的 Provider 客户端
     * @param body        请求体（由 buildRequestBody 构建）
     * @param timeout     等待上限（帧间隔超时由 WebClient 的 timeout 负责，这里兜底整体时长）
     * @param listener    增量回调（可为 null）
     * @param onSubscribe 订阅建立回调（调用方在此把句柄登记进取消表；可为 null）
     */
    public StreamResult aggregate(LLMClient client, Map<String, Object> body, Duration timeout,
                                  DeltaListener listener, Consumer<Disposable> onSubscribe) throws Exception {
        StringBuilder content = new StringBuilder();
        StringBuilder reasoning = new StringBuilder();
        Map<Integer, ObjectNode> accumulated = new LinkedHashMap<>();
        AtomicReference<String> finish = new AtomicReference<>("stop");
        AtomicReference<String> usage = new AtomicReference<>();
        AtomicReference<Throwable> errorRef = new AtomicReference<>();
        AtomicInteger frameCount = new AtomicInteger(0);
        CountDownLatch done = new CountDownLatch(1);

        Disposable disposable = client.streamChat(body).subscribe(
                frame -> {
                    try {
                        handleFrame(client, frame, content, reasoning, accumulated, finish, usage, listener, frameCount);
                    } catch (Exception e) {
                        // 单帧解析失败不终止整条流：继续收后续帧，最终以完整内容为准
                        log.debug("[SubAgent] 流式帧解析失败（忽略该帧）: {}", e.getMessage());
                    }
                },
                err -> {
                    errorRef.set(err);
                    done.countDown();
                },
                done::countDown
        );
        if (onSubscribe != null) {
            onSubscribe.accept(disposable);
        }

        boolean finished;
        try {
            finished = done.await(timeout.toMillis(), TimeUnit.MILLISECONDS);
        } catch (InterruptedException e) {
            // 取消/收集超时：先断开订阅，再保留中断标志让上层循环退出
            disposable.dispose();
            Thread.currentThread().interrupt();
            throw e;
        }
        if (!finished) {
            disposable.dispose();
            throw new TimeoutException("子Agent流式响应超时（" + timeout.toSeconds() + " 秒未结束）");
        }
        if (errorRef.get() != null) {
            throw new RuntimeException("子Agent流式调用失败: " + errorRef.get().getMessage(), errorRef.get());
        }

        JsonNode toolCalls = toolLoopManager.convertAccumulatedToolCallsToArray(accumulated);
        return new StreamResult(content.toString(), reasoning.toString(), toolCalls,
                finish.get() == null ? "stop" : finish.get(), usage.get());
    }

    /** 单帧处理：适配器优先，OpenAI 结构兜底 */
    private void handleFrame(LLMClient client, String frame, StringBuilder content, StringBuilder reasoning,
                             Map<Integer, ObjectNode> accumulated, AtomicReference<String> finish,
                             AtomicReference<String> usage, DeltaListener listener,
                             AtomicInteger frameCount) throws Exception {
        int frameNo = frameCount.getAndIncrement();
        if (frameNo < 5 && log.isDebugEnabled()) {
            // 诊断用（默认 debug）：确认 WebClient 交过来的帧格式（SSE 行 / 非流式完整 JSON）
            log.debug("[SubAgent] 原始帧[{}]={}", frameNo,
                    frame == null ? "null" : (frame.length() > 400 ? frame.substring(0, 400) : frame));
        }
        if (frame == null || frame.isBlank()) {
            return;
        }

        /*
          2026-12-08 实测修复：WebClient 的 bodyToFlux(String.class) 对 text/event-stream
          返回的是【带 "data: " 前缀的原始行】，而非纯 JSON。直接用 readTree 解析会失败，
          各 extractXxx 也全部返回 null —— 症状是「子Agent 能跑完，但正文与工具调用全为空」
          （实测 verify-readme 两轮 content=""、无工具调用记录）。
          主链路一直是先剥前缀再解析（DeepSeekServiceImpl 的 flatMap），这里必须对齐。
         */
        String data = frame.trim();
        if (data.startsWith("data:")) {
            data = data.substring(5).trim();
        }
        if (data.isEmpty() || "[DONE]".equals(data)) {
            return;
        }

        String chunk = client.extractContentFromStreamChunk(data);
        if (chunk != null && !chunk.isEmpty()) {
            content.append(chunk);
            if (listener != null) listener.onDelta("content", chunk);
        }

        String think = client.extractReasoningFromStreamChunk(data);
        if (think != null && !think.isEmpty()) {
            reasoning.append(think);
            if (listener != null) listener.onDelta("reasoning", think);
        }

        // 停因：每帧都问一次（Anthropic 的 stop_reason 在 message_delta 帧，与工具增量不同帧）
        String adapterFinish = client.extractFinishReasonFromStreamChunk(data);
        if (adapterFinish != null && !adapterFinish.isEmpty()) {
            finish.set(adapterFinish);
        }

        // 优先：适配器把非 OpenAI 协议的增量翻译成 OpenAI delta 结构
        JsonNode toolDelta = client.extractToolCallsFromStreamChunk(data);
        if (toolDelta != null) {
            if (toolDelta.isArray() && !toolDelta.isEmpty()) {
                toolLoopManager.mergeToolCalls(accumulated, toolDelta);
            }
            return;
        }

        // 回退：OpenAI 结构（choices[].delta.tool_calls / finish_reason / usage）
        JsonNode node = objectMapper.readTree(data);
        /*
          用量帧先取（2026-12-08 修复）：OpenAI 协议在 stream_options.include_usage 打开时，
          末尾会单独发一帧 {"choices":[],"usage":{...}} —— 它没有 choices，
          旧实现在下面直接 return，导致用量永远读不到（子Agent 的 token 统计恒为空）。
          用量与正文无关，必须先取再判 choices。
         */
        JsonNode usageNode = node.path("usage");
        if (!usageNode.isMissingNode() && !usageNode.isNull()) {
            usage.set(usageNode.toString());
        }
        JsonNode choices = node.path("choices");
        if (!choices.isArray() || choices.isEmpty()) {
            return;
        }
        JsonNode choice = choices.get(0);

        /*
          非流式兜底（2026-12-08）：部分网关会忽略 stream 参数，直接返回完整 JSON
          （object=chat.completion + choices[0].message）。按 delta 解析会全部为空，
          这里一次性取出正文/思考/工具调用，复用同一份合并逻辑。
         */
        JsonNode messageNode = choice.path("message");
        if (!messageNode.isMissingNode() && messageNode.isObject()) {
            String fullContent = messageNode.path("content").asText("");
            if (!fullContent.isEmpty()) {
                content.append(fullContent);
                if (listener != null) listener.onDelta("content", fullContent);
            }
            String fullReasoning = messageNode.path("reasoning_content").asText("");
            if (!fullReasoning.isEmpty()) {
                reasoning.append(fullReasoning);
                if (listener != null) listener.onDelta("reasoning", fullReasoning);
            }
            JsonNode fullCalls = messageNode.path("tool_calls");
            if (fullCalls.isArray() && !fullCalls.isEmpty()) {
                // 完整响应里的 tool_calls 没有 index，mergeToolCalls 会按数组位置兜底
                toolLoopManager.mergeToolCalls(accumulated, fullCalls);
            }
            String fullFinish = choice.path("finish_reason").asText("");
            if (!fullFinish.isEmpty()) {
                finish.set(fullFinish);
            }
            JsonNode fullUsage = node.path("usage");
            if (!fullUsage.isMissingNode() && !fullUsage.isNull()) {
                usage.set(fullUsage.toString());
            }
            return;
        }

        JsonNode deltaToolCalls = choice.path("delta").path("tool_calls");
        if (deltaToolCalls.isArray() && !deltaToolCalls.isEmpty()) {
            toolLoopManager.mergeToolCalls(accumulated, deltaToolCalls);
        }
        String finishReason = choice.path("finish_reason").asText("");
        if (!finishReason.isEmpty()) {
            finish.set(finishReason);
        }
    }
}
