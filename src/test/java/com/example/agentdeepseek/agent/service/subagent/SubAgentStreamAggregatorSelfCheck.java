package com.example.agentdeepseek.agent.service.subagent;

import com.example.agentdeepseek.config.DeepSeekConfig;
import com.example.agentdeepseek.chat.service.AgentEventBus;
import com.example.agentdeepseek.chat.service.ToolLoopManager;
import com.example.agentdeepseek.llm.support.LLMClient;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.reactive.function.client.WebClient;
import reactor.core.publisher.Flux;

import java.time.Duration;
import java.util.List;
import java.util.Map;

/**
 * 子Agent流式聚合器自检（项目无 JUnit，按惯例用 main 方法）。
 *
 * <p>覆盖两条路径：</p>
 * <ol>
 *   <li><b>OpenAI 回退路径</b>：适配器钩子返回 null，聚合器按 {@code choices[].delta} 拼正文 /
 *       思考 / 增量工具调用 / finish_reason；</li>
 *   <li><b>适配器优先路径</b>：适配器返回 OpenAI 结构的工具增量（模拟 Anthropic 的翻译结果），
 *       聚合器不再走 {@code choices} 解析。</li>
 * </ol>
 *
 * <p>运行方式（先编译测试代码，再跑 main）：</p>
 * <pre>
 * mvn -q -DskipTests test-compile
 * java -cp "target/classes;target/test-classes;$(mvn -q dependency:build-classpath -Dmdep.outputFile=/dev/stdout)" \
 *      com.example.agentdeepseek.agent.service.subagent.SubAgentStreamAggregatorSelfCheck
 * </pre>
 */
public class SubAgentStreamAggregatorSelfCheck {

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static int passed = 0;
    private static int failed = 0;

    public static void main(String[] args) throws Exception {
        testOpenAiFallbackPath();
        testAdapterPreferredPath();

        System.out.println("SubAgentStreamAggregatorSelfCheck: passed=" + passed + ", failed=" + failed);
        if (failed > 0) {
            System.exit(1);
        }
    }

    /** OpenAI 路径：正文 / 思考 / 工具增量 / finish_reason 全部聚合正确 */
    private static void testOpenAiFallbackPath() throws Exception {
        LLMClient fake = new FakeClient(List.of(
                "{\"choices\":[{\"delta\":{\"content\":\"你好\"}}]}",
                "{\"choices\":[{\"delta\":{\"reasoning_content\":\"想一想\"}}]}",
                "{\"choices\":[{\"delta\":{\"tool_calls\":[{\"index\":0,\"id\":\"call_1\",\"type\":\"function\","
                        + "\"function\":{\"name\":\"file_writer\",\"arguments\":\"{\\\"path\\\":\"}}]}}]}",
                "{\"choices\":[{\"delta\":{\"tool_calls\":[{\"index\":0,"
                        + "\"function\":{\"arguments\":\"\\\"a.txt\\\"}\"}}]},\"finish_reason\":\"tool_calls\"}]}"
        ), false);

        SubAgentStreamAggregator aggregator = new SubAgentStreamAggregator(MAPPER, newToolLoopManager());
        SubAgentStreamAggregator.StreamResult result = aggregator.aggregate(
                fake, Map.of(), Duration.ofSeconds(5), null, null);

        check("openai.content", "你好", result.content());
        check("openai.reasoning", "想一想", result.reasoning());
        check("openai.finishReason", "tool_calls", result.finishReason());
        check("openai.toolCalls.size", 1, result.toolCalls().size());
        JsonNode call = result.toolCalls().get(0);
        check("openai.toolCalls[0].id", "call_1", call.path("id").asText());
        check("openai.toolCalls[0].name", "file_writer", call.path("function").path("name").asText());
        check("openai.toolCalls[0].args", "{\"path\":\"a.txt\"}", call.path("function").path("arguments").asText());
    }

    /** 适配器优先路径：钩子给出增量时不再解析 choices；停因由适配器帧提供 */
    private static void testAdapterPreferredPath() throws Exception {
        LLMClient fake = new FakeClient(List.of(
                "{\"kind\":\"text\",\"text\":\"hi\"}",
                "{\"kind\":\"tool\",\"index\":0,\"id\":\"toolu_1\",\"name\":\"command\",\"args\":\"{\\\"cmd\\\":\"}",
                "{\"kind\":\"tool\",\"index\":0,\"args\":\"\\\"ls\\\"}\"}",
                "{\"kind\":\"stop\",\"reason\":\"tool_use\"}"
        ), true);

        SubAgentStreamAggregator aggregator = new SubAgentStreamAggregator(MAPPER, newToolLoopManager());
        SubAgentStreamAggregator.StreamResult result = aggregator.aggregate(
                fake, Map.of(), Duration.ofSeconds(5), null, null);

        check("adapter.content", "hi", result.content());
        check("adapter.finishReason", "tool_calls", result.finishReason());
        check("adapter.toolCalls.size", 1, result.toolCalls().size());
        JsonNode call = result.toolCalls().get(0);
        check("adapter.toolCalls[0].id", "toolu_1", call.path("id").asText());
        check("adapter.toolCalls[0].name", "command", call.path("function").path("name").asText());
        check("adapter.toolCalls[0].args", "{\"cmd\":\"ls\"}", call.path("function").path("arguments").asText());
    }

    private static ToolLoopManager newToolLoopManager() {
        return new ToolLoopManager(new DeepSeekConfig(), new JdbcTemplate(), new AgentEventBus(MAPPER));
    }

    private static void check(String name, Object expected, Object actual) {
        if (String.valueOf(expected).equals(String.valueOf(actual))) {
            passed++;
            System.out.println("  ✓ " + name);
        } else {
            failed++;
            System.out.println("  ✗ " + name + " expected=" + expected + " actual=" + actual);
        }
    }

    /**
     * 假客户端：只实现聚合器用到的四个方法。
     *
     * <p>{@code adapterMode=false} 时工具钩子返回 null（走 OpenAI 回退）；
     * {@code true} 时把自定义帧翻译成 OpenAI 增量，模拟 Anthropic/Ollama 适配器行为。</p>
     */
    static class FakeClient implements LLMClient {

        private final List<String> frames;
        private final boolean adapterMode;

        FakeClient(List<String> frames, boolean adapterMode) {
            this.frames = frames;
            this.adapterMode = adapterMode;
        }

        @Override
        public String getProviderCode() {
            return "fake";
        }

        @Override
        public WebClient getWebClient() {
            return null;
        }

        @Override
        public Map<String, Object> buildRequestBody(List<Map<String, Object>> messages, String model,
                                                    Double temperature, String thinkingMode,
                                                    boolean stream, List<Map<String, Object>> tools) {
            return Map.of();
        }

        @Override
        public Flux<String> streamChat(Map<String, Object> requestBody) {
            return Flux.fromIterable(frames);
        }

        @Override
        public String extractContentFromStreamChunk(String sseChunk) {
            try {
                JsonNode node = MAPPER.readTree(sseChunk);
                if (adapterMode) {
                    return "text".equals(node.path("kind").asText("")) ? node.path("text").asText("") : null;
                }
                JsonNode content = node.path("choices").get(0).path("delta").path("content");
                return content.isMissingNode() || content.isNull() ? null : content.asText();
            } catch (Exception e) {
                return null;
            }
        }

        @Override
        public String extractReasoningFromStreamChunk(String sseChunk) {
            if (adapterMode) return null;
            try {
                JsonNode node = MAPPER.readTree(sseChunk);
                JsonNode reasoning = node.path("choices").get(0).path("delta").path("reasoning_content");
                return reasoning.isMissingNode() || reasoning.isNull() ? null : reasoning.asText();
            } catch (Exception e) {
                return null;
            }
        }

        @Override
        public String extractContentFromBlockingResponse(String responseBody) {
            return null;
        }

        @Override
        public String blockingChat(Map<String, Object> requestBody, Duration timeout) {
            return null;
        }

        @Override
        public JsonNode extractToolCallsFromStreamChunk(String sseChunk) {
            if (!adapterMode) return null;
            try {
                JsonNode node = MAPPER.readTree(sseChunk);
                if (!"tool".equals(node.path("kind").asText(""))) return null;
                var calls = MAPPER.createArrayNode();
                var call = calls.addObject();
                call.put("index", node.path("index").asInt(0));
                if (!node.path("id").asText("").isBlank()) {
                    call.put("id", node.path("id").asText(""));
                    call.put("type", "function");
                }
                var fn = call.putObject("function");
                if (!node.path("name").asText("").isBlank()) {
                    fn.put("name", node.path("name").asText(""));
                }
                fn.put("arguments", node.path("args").asText(""));
                return calls;
            } catch (Exception e) {
                return null;
            }
        }

        @Override
        public String extractFinishReasonFromStreamChunk(String sseChunk) {
            if (!adapterMode) return null;
            try {
                JsonNode node = MAPPER.readTree(sseChunk);
                if (!"stop".equals(node.path("kind").asText(""))) return null;
                String reason = node.path("reason").asText("");
                return "tool_use".equals(reason) ? "tool_calls" : reason;
            } catch (Exception e) {
                return null;
            }
        }
    }
}
