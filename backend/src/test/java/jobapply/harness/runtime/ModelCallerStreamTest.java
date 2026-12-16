package jobapply.harness.runtime;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import jobapply.config.ChatGptAccessTokens;
import jobapply.config.FakeModelServer;
import jobapply.config.ModelFactory;
import jobapply.domain.AgentRun;
import jobapply.harness.plugins.PluginChain;
import jobapply.tools.Tool;
import jobapply.tools.ToolOutcome;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.ai.tool.definition.ToolDefinition;
import tools.jackson.databind.json.JsonMapper;

/**
 * P002-T03：主循环的流式调用。三种接口格式（OpenAI 兼容、Anthropic、ChatGPT 套餐 Responses）各用本地 HttpServer
 * 回一段虚构的 SSE：增量按顺序推出、整段回复（正文、思考、工具调用、用量）和非流式一致；停止时立即取消流。
 * 不访问外部网络，Key 和令牌都是假的。
 */
class ModelCallerStreamTest {

    private static final String OPENAI_SSE = """
            data: {"id":"c1","object":"chat.completion.chunk","created":1,"model":"fake-large","choices":[{"index":0,"delta":{"role":"assistant","content":"","reasoning_content":"先想"},"finish_reason":null}]}

            data: {"id":"c1","object":"chat.completion.chunk","created":1,"model":"fake-large","choices":[{"index":0,"delta":{"reasoning_content":"一想"},"finish_reason":null}]}

            data: {"id":"c1","object":"chat.completion.chunk","created":1,"model":"fake-large","choices":[{"index":0,"delta":{"content":"你好"},"finish_reason":null}]}

            data: {"id":"c1","object":"chat.completion.chunk","created":1,"model":"fake-large","choices":[{"index":0,"delta":{"content":"，世界"},"finish_reason":null}]}

            data: {"id":"c1","object":"chat.completion.chunk","created":1,"model":"fake-large","choices":[{"index":0,"delta":{"tool_calls":[{"index":0,"id":"t1","type":"function","function":{"name":"jobapply_connection_probe","arguments":""}}]},"finish_reason":null}]}

            data: {"id":"c1","object":"chat.completion.chunk","created":1,"model":"fake-large","choices":[{"index":0,"delta":{"tool_calls":[{"index":0,"function":{"arguments":"{\\"ok\\":true}"}}]},"finish_reason":null}]}

            data: {"id":"c1","object":"chat.completion.chunk","created":1,"model":"fake-large","choices":[{"index":0,"delta":{},"finish_reason":"tool_calls"}]}

            data: {"id":"c1","object":"chat.completion.chunk","created":1,"model":"fake-large","choices":[],"usage":{"prompt_tokens":40,"completion_tokens":6,"total_tokens":46}}

            data: [DONE]

            """;

    private static final String ANTHROPIC_SSE = """
            event: message_start
            data: {"type":"message_start","message":{"id":"m1","type":"message","role":"assistant","model":"fake-claude","content":[],"stop_reason":null,"stop_sequence":null,"usage":{"input_tokens":30,"output_tokens":1}}}

            event: content_block_start
            data: {"type":"content_block_start","index":0,"content_block":{"type":"thinking","thinking":"","signature":""}}

            event: content_block_delta
            data: {"type":"content_block_delta","index":0,"delta":{"type":"thinking_delta","thinking":"想一想"}}

            event: content_block_delta
            data: {"type":"content_block_delta","index":0,"delta":{"type":"signature_delta","signature":"sig-fake"}}

            event: content_block_stop
            data: {"type":"content_block_stop","index":0}

            event: content_block_start
            data: {"type":"content_block_start","index":1,"content_block":{"type":"text","text":""}}

            event: content_block_delta
            data: {"type":"content_block_delta","index":1,"delta":{"type":"text_delta","text":"你好"}}

            event: content_block_delta
            data: {"type":"content_block_delta","index":1,"delta":{"type":"text_delta","text":"，世界"}}

            event: content_block_stop
            data: {"type":"content_block_stop","index":1}

            event: content_block_start
            data: {"type":"content_block_start","index":2,"content_block":{"type":"tool_use","id":"tu1","name":"jobapply_connection_probe","input":{}}}

            event: content_block_delta
            data: {"type":"content_block_delta","index":2,"delta":{"type":"input_json_delta","partial_json":"{\\"ok\\":"}}

            event: content_block_delta
            data: {"type":"content_block_delta","index":2,"delta":{"type":"input_json_delta","partial_json":"true}"}}

            event: content_block_stop
            data: {"type":"content_block_stop","index":2}

            event: message_delta
            data: {"type":"message_delta","delta":{"stop_reason":"tool_use","stop_sequence":null},"usage":{"output_tokens":9}}

            event: message_stop
            data: {"type":"message_stop"}

            """;

    private static final String CHATGPT_SSE = """
            event: response.reasoning_summary_text.delta
            data: {"type":"response.reasoning_summary_text.delta","delta":"先想"}

            event: response.reasoning_summary_text.delta
            data: {"type":"response.reasoning_summary_text.delta","delta":"一想"}

            event: response.output_item.done
            data: {"type":"response.output_item.done","item":{"type":"reasoning","id":"rs_1","summary":[{"type":"summary_text","text":"先想一想"}],"encrypted_content":"ENC"}}

            event: response.output_text.delta
            data: {"type":"response.output_text.delta","delta":"你好"}

            event: response.output_text.delta
            data: {"type":"response.output_text.delta","delta":"，世界"}

            event: response.output_item.done
            data: {"type":"response.output_item.done","item":{"type":"message","content":[{"type":"output_text","text":"你好，世界"}]}}

            event: response.output_item.done
            data: {"type":"response.output_item.done","item":{"type":"function_call","id":"fc_1","call_id":"call_1","name":"jobapply_connection_probe","arguments":"{\\"ok\\":true}"}}

            event: response.completed
            data: {"type":"response.completed","response":{"id":"resp_1","model":"gpt-5.1","output":[],"usage":{"input_tokens":12,"output_tokens":5,"total_tokens":17}}}

            """;

    /** 假令牌源。 */
    private static final ChatGptAccessTokens TOKENS = new ChatGptAccessTokens() {
        @Override
        public String current() {
            return "tok-fake-123456";
        }

        @Override
        public void invalidate() {
        }
    };

    /** 只有定义的工具（不会被执行）。 */
    private static final class ProbeTool implements ToolCallback {

        @Override
        public ToolDefinition getToolDefinition() {
            return ToolDefinition.builder().name("jobapply_connection_probe").description("probe")
                    .inputSchema("{\"type\":\"object\",\"properties\":{\"ok\":{\"type\":\"boolean\"}}}").build();
        }

        @Override
        public String call(String toolInput) {
            throw new IllegalStateException("测试工具不应被执行");
        }
    }

    private HttpServer server;
    private final List<String> requests = new CopyOnWriteArrayList<>();

    @AfterEach
    void stop() {
        if (server != null) {
            server.stop(0);
        }
    }

    /**
     * 回 SSE 的本地服务：{@code body} 按空行分成事件逐个写出、立即 flush；{@code hang} 为 true 时写完第一个事件后
     * 一直不结束（直到连接被客户端断开或测试结束），{@code closed} 在服务端发现连接断开时倒数。
     */
    private String serve(String path, String body, boolean hang, CountDownLatch closed) throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext(path, exchange -> {
            requests.add(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            exchange.getResponseHeaders().add("Content-Type", "text/event-stream");
            exchange.sendResponseHeaders(200, 0);
            try (OutputStream out = exchange.getResponseBody()) {
                String[] events = body.split("\n\n");
                for (int i = 0; i < events.length; i++) {
                    if (events[i].isBlank()) {
                        continue;
                    }
                    out.write((events[i] + "\n\n").getBytes(StandardCharsets.UTF_8));
                    out.flush();
                    if (hang) {
                        // 一直写心跳注释，客户端断开时写失败
                        for (int beat = 0; beat < 200; beat++) {
                            Thread.sleep(50);
                            out.write(": ping\n\n".getBytes(StandardCharsets.UTF_8));
                            out.flush();
                        }
                        return;
                    }
                }
            } catch (IOException | InterruptedException e) {
                if (closed != null) {
                    closed.countDown();
                }
            }
        });
        server.start();
        return "http://127.0.0.1:" + server.getAddress().getPort();
    }

    private static Prompt prompt(ChatModel model) {
        return new Prompt(List.of(new UserMessage("你好")),
                ModelFactory.withTools(model, List.of(new ProbeTool())));
    }

    /** P-005：在本地核对三种实际发出的请求。第一轮工具带图，第二轮只回文字，第三次请求不应重放图片。 */
    @ParameterizedTest
    @ValueSource(strings = {"openai", "anthropic", "chatgpt"})
    void observationOnlyTravelsWithItsToolResult(String format) throws IOException {
        ModelFactory.Endpoint endpoint = switch (format) {
            case "openai" -> new ModelFactory.Endpoint(format, serve("/v1/chat/completions", OPENAI_SSE, false, null)
                    + "/v1", FakeModelServer.OPENAI_KEY, "fake-large");
            case "anthropic" -> new ModelFactory.Endpoint(format, serve("/v1/messages", ANTHROPIC_SSE, false, null),
                    FakeModelServer.ANTHROPIC_KEY, "fake-claude");
            default -> new ModelFactory.Endpoint(format, serve("/v1/responses", CHATGPT_SSE, false, null)
                    + "/v1", null, "gpt-5.1").withChatGptTokens(TOKENS);
        };
        ChatModel model = ModelFactory.create(endpoint, Duration.ofSeconds(10));
        Tool tool = Tool.of(new ProbeTool().getToolDefinition(), in -> {
            ToolOutcome result = ToolOutcome.done(in.call(), "观察完成");
            return requests.size() == 1 ? result.withImage(new byte[] {1, 2, 3}).withText("已观察") : result;
        });
        AgentLoopEngine engine = new AgentLoopEngine(model, "系统", false, new ToolBox(List.of(tool)),
                new PluginChain(List.of()), new RunControl(null, null, null, () -> 2), Clock.systemUTC(),
                List.of(AgentRun.Turn.user("查看")), null);
        engine.run();

        assertThat(requests).hasSize(3);
        assertThat(requests.get(1)).contains("image/jpeg", "AQID", "调用 ID " + engine.turns().get(1).calls().getFirst().id());
        if ("chatgpt".equals(format)) {
            var input = JsonMapper.builder().build().readTree(requests.get(1)).path("input");
            var output = input.valueStream().filter(n -> "function_call_output".equals(n.path("type").asString("")))
                    .findFirst().orElseThrow().path("output");
            assertThat(output.isArray()).isTrue();
            assertThat(output.valueStream().anyMatch(n -> "input_image".equals(n.path("type").asString("")))).isTrue();
        }
        assertThat(requests.get(2)).doesNotContain("image/jpeg", "AQID");
        assertThat(JsonMapper.builder().build().writeValueAsString(engine.turns())).doesNotContain("image/jpeg", "AQID");
    }

    private static String joined(List<ModelCaller.Delta> deltas, String kind) {
        StringBuilder out = new StringBuilder();
        deltas.stream().filter(d -> d.kind().equals(kind)).forEach(d -> out.append(d.text()));
        return out.toString();
    }

    private static void assertWhole(ChatResponse response, String toolId) {
        AssistantMessage message = ModelCaller.message(response);
        assertThat(message.getText()).isEqualTo("你好，世界");
        assertThat(message.getToolCalls()).hasSize(1);
        assertThat(message.getToolCalls().getFirst().id()).isEqualTo(toolId);
        assertThat(message.getToolCalls().getFirst().name()).isEqualTo("jobapply_connection_probe");
        assertThat(message.getToolCalls().getFirst().arguments()).contains("\"ok\"").contains("true");
    }

    @Test
    void openAiStreamsTextAndReasoningThenReturnsTheWholeReply() throws IOException {
        String base = serve("/v1/chat/completions", OPENAI_SSE, false, null);
        ChatModel model = ModelFactory.create(new ModelFactory.Endpoint("openai", base + "/v1", "sk-fake-0000",
                "fake-large"), Duration.ofSeconds(10));
        List<ModelCaller.Delta> deltas = new CopyOnWriteArrayList<>();

        ChatResponse response = ModelCaller.stream(model, prompt(model), () -> false, deltas::add);

        assertThat(joined(deltas, ModelCaller.Delta.TEXT)).isEqualTo("你好，世界");
        assertThat(joined(deltas, ModelCaller.Delta.THINKING)).isEqualTo("先想一想");
        assertWhole(response, "t1");
        assertThat(ModelCaller.thinking(response)).isEqualTo("先想一想");
        assertThat(ModelCaller.tokens(response)).isEqualTo(46);
    }

    @Test
    void anthropicStreamsTextAndReturnsThinkingToolCallAndUsage() throws IOException {
        String base = serve("/v1/messages", ANTHROPIC_SSE, false, null);
        ChatModel model = ModelFactory.create(new ModelFactory.Endpoint("anthropic", base, "sk-ant-fake-0000",
                "fake-claude"), Duration.ofSeconds(10));
        List<ModelCaller.Delta> deltas = new CopyOnWriteArrayList<>();

        ChatResponse response = ModelCaller.stream(model, prompt(model), () -> false, deltas::add);

        assertThat(joined(deltas, ModelCaller.Delta.TEXT)).isEqualTo("你好，世界");
        // Spring AI 的 Anthropic 分片不带思考原文：收完时一次推出
        assertThat(joined(deltas, ModelCaller.Delta.THINKING)).isEqualTo("想一想");
        assertWhole(response, "tu1");
        assertThat(ModelCaller.thinking(response)).isEqualTo("想一想");
        assertThat(ModelCaller.tokens(response)).isEqualTo(39);
    }

    @Test
    void chatGptResponsesStreamsTextAndSummaryThenReturnsTheWholeReply() throws IOException {
        String base = serve("/v1/responses", CHATGPT_SSE, false, null);
        ChatModel model = ModelFactory.create(new ModelFactory.Endpoint("chatgpt", base + "/v1", null, "gpt-5.1",
                null, null).withChatGptTokens(TOKENS), Duration.ofSeconds(10));
        List<ModelCaller.Delta> deltas = new CopyOnWriteArrayList<>();

        ChatResponse response = ModelCaller.stream(model, prompt(model), () -> false, deltas::add);

        assertThat(joined(deltas, ModelCaller.Delta.TEXT)).isEqualTo("你好，世界");
        assertThat(joined(deltas, ModelCaller.Delta.THINKING)).isEqualTo("先想一想");
        assertWhole(response, "call_1");
        assertThat(ModelCaller.thinking(response)).isEqualTo("先想一想");
        assertThat(ModelCaller.tokens(response)).isEqualTo(17);
    }

    @Test
    void stopCancelsAnOpenAiStreamImmediately() throws Exception {
        CountDownLatch closed = new CountDownLatch(1);
        String base = serve("/v1/chat/completions", OPENAI_SSE.replace("\"reasoning_content\":\"先想\"",
                "\"content\":\"开头\""), true, closed);
        ChatModel model = ModelFactory.create(new ModelFactory.Endpoint("openai", base + "/v1", "sk-fake-0000",
                "fake-large"), Duration.ofSeconds(30));
        assertStopCancels(model, closed);
    }

    @Test
    void stopCancelsAChatGptStreamImmediately() throws Exception {
        CountDownLatch closed = new CountDownLatch(1);
        String base = serve("/v1/responses", CHATGPT_SSE.replaceFirst("reasoning_summary_text.delta\",\"delta\"",
                "output_text.delta\",\"delta\""), true, closed);
        ChatModel model = ModelFactory.create(new ModelFactory.Endpoint("chatgpt", base + "/v1", null, "gpt-5.1",
                null, null).withChatGptTokens(TOKENS), Duration.ofSeconds(30));
        assertStopCancels(model, closed);
    }

    /** 收到第一段正文后要求停止：马上抛 {@link ModelCaller.Stopped}，服务端看到连接断开，之后不再推增量。 */
    private static void assertStopCancels(ChatModel model, CountDownLatch closed) throws InterruptedException {
        AtomicBoolean stop = new AtomicBoolean();
        List<ModelCaller.Delta> deltas = new CopyOnWriteArrayList<>();
        long begin = System.nanoTime();

        assertThatThrownBy(() -> ModelCaller.stream(model, prompt(model), stop::get, delta -> {
            deltas.add(delta);
            stop.set(true);
        })).isInstanceOf(ModelCaller.Stopped.class);

        assertThat(Duration.ofNanos(System.nanoTime() - begin)).isLessThan(Duration.ofSeconds(5));
        assertThat(deltas).extracting(ModelCaller.Delta::kind).containsOnly(ModelCaller.Delta.TEXT);
        assertThat(closed.await(5, TimeUnit.SECONDS)).isTrue();
        int seen = deltas.size();
        Thread.sleep(200);
        assertThat(deltas).hasSize(seen);
    }
}
