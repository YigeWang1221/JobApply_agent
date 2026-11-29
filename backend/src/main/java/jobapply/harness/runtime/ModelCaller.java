package jobapply.harness.runtime;

import java.lang.reflect.RecordComponent;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.metadata.ChatGenerationMetadata;
import org.springframework.ai.chat.metadata.ChatResponseMetadata;
import org.springframework.ai.chat.metadata.Usage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.chat.prompt.Prompt;
import reactor.core.Disposable;
import reactor.core.Exceptions;
import reactor.core.publisher.Flux;

/**
 * 调主模型（申请 Agent 和对话 Agent 共用）：网络或服务端暂时出错时等一会儿再试，最多 {@link #MODEL_RETRY}
 * （用户确认，2026-10-23）；请求本身不对、Key 不对、模型不存在时直接报错。
 * <p>
 * P002-T03：主循环走 {@link #stream}，文字和思考的增量边到边交给调用方（界面上的流式气泡，只在内存里推送），
 * 整段收完后拼成和 {@link #call} 一样的 {@link ChatResponse} 交回，落盘、执行工具照旧只发生一次。
 */
public final class ModelCaller {

    static final Duration MODEL_RETRY = Duration.ofMinutes(2);

    /** 流式时多久检查一次停止、多久把攒着的增量合成一条推出去。 */
    static final long STREAM_TICK_MS = 50;

    /**
     * 一段增量。{@code kind}：{@link #TEXT}（回复正文）、{@link #THINKING}（思考）、{@link #RESTART}
     * （出错重试，之前推过的增量作废，{@code text} 为空）。
     */
    public record Delta(String kind, String text) {

        public static final String TEXT = "text";
        public static final String THINKING = "thinking";
        public static final String RESTART = "restart";
    }

    /** 流式调用中用户要求停止：流已经取消，这一次没有回复。 */
    public static final class Stopped extends RuntimeException {

        Stopped() {
            super("用户要求停止，模型的流式回复已取消", null, false, false);
        }
    }

    private static final Object DONE = new Object();

    /** 这些错误重试也没用。按异常类名判断，不依赖具体的 SDK。 */
    private static final Set<String> NON_TRANSIENT = Set.of("BadRequestException", "UnauthorizedException",
            "PermissionDeniedException", "NotFoundException", "UnprocessableEntityException",
            "NonTransientAiException", "IllegalArgumentException");

    private ModelCaller() {
    }

    /**
     * @param stop 用户要求停止时返回 true：不再等待重试，直接把错误抛出去
     */
    public static ChatResponse call(ChatModel model, Prompt prompt, BooleanSupplier stop) {
        long deadline = System.nanoTime() + MODEL_RETRY.toNanos();
        long wait = 5_000;
        while (true) {
            try {
                return model.call(prompt);
            } catch (RuntimeException e) {
                if (!isTransient(e) || System.nanoTime() + wait * 1_000_000 > deadline || stop.getAsBoolean()) {
                    throw e;
                }
                try {
                    Thread.sleep(wait);
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    throw e;
                }
                wait = Math.min(wait * 2, 30_000);
            }
        }
    }

    /**
     * 流式调用：增量交给 {@code deltas}（在调用线程上，按 {@link #STREAM_TICK_MS} 合并），收完后返回拼好的整段回复。
     * 重试规则和 {@link #call} 一样；已经推过增量再重试时先推一条 {@link Delta#RESTART}。
     * {@code stop} 变成 true 时立即取消流、抛 {@link Stopped}。模型不支持流式（测试里的假模型）时退回 {@link #call}。
     */
    public static ChatResponse stream(ChatModel model, Prompt prompt, BooleanSupplier stop, Consumer<Delta> deltas) {
        long deadline = System.nanoTime() + MODEL_RETRY.toNanos();
        long wait = 5_000;
        boolean pushed = false;
        while (true) {
            Aggregate aggregate = new Aggregate();
            try {
                Flux<ChatResponse> flux;
                try {
                    flux = model.stream(prompt);
                } catch (UnsupportedOperationException e) {
                    return call(model, prompt, stop);
                }
                return once(flux, aggregate, stop, deltas);
            } catch (Stopped e) {
                throw e;
            } catch (RuntimeException e) {
                pushed |= aggregate.pushed;
                if (!isTransient(e) || System.nanoTime() + wait * 1_000_000 > deadline || stop.getAsBoolean()) {
                    throw e;
                }
                try {
                    Thread.sleep(wait);
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    throw e;
                }
                if (pushed) {
                    deltas.accept(new Delta(Delta.RESTART, ""));
                    pushed = false;
                }
                wait = Math.min(wait * 2, 30_000);
            }
        }
    }

    /** 订阅一次流：分片放进队列，调用线程取出来拼、推增量、查停止；离开时取消订阅（停止时就是断开连接）。 */
    private static ChatResponse once(Flux<ChatResponse> flux, Aggregate aggregate, BooleanSupplier stop,
                                     Consumer<Delta> deltas) {
        LinkedBlockingQueue<Object> queue = new LinkedBlockingQueue<>();
        Disposable subscription = flux.subscribe(queue::add, queue::add, () -> queue.add(DONE));
        long flushed = System.nanoTime();
        try {
            while (true) {
                Object item = queue.poll(STREAM_TICK_MS, TimeUnit.MILLISECONDS);
                if (stop.getAsBoolean()) {
                    throw new Stopped();
                }
                List<Object> batch = new ArrayList<>();
                if (item != null) {
                    batch.add(item);
                    queue.drainTo(batch);
                }
                for (Object next : batch) {
                    if (next == DONE) {
                        aggregate.flush(deltas);
                        return aggregate.result(deltas);
                    }
                    if (next instanceof Throwable error) {
                        aggregate.flush(deltas);
                        Throwable cause = Exceptions.unwrap(error);
                        throw cause instanceof RuntimeException runtime ? runtime : new RuntimeException(cause);
                    }
                    aggregate.add((ChatResponse) next);
                }
                if (item == null || System.nanoTime() - flushed >= STREAM_TICK_MS * 1_000_000) {
                    aggregate.flush(deltas);
                    flushed = System.nanoTime();
                }
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new Stopped();
        } finally {
            subscription.dispose();
        }
    }

    /**
     * 把流式分片拼成一条完整回复（三种格式的分片约定）：
     * <ul>
     *   <li>正文：每片 {@code getText()} 是新增的文字，依次拼接；</li>
     *   <li>思考：OpenAI 兼容格式和 ChatGPT 套餐把到目前为止的思考全文放在 metadata {@code reasoningContent}，
     *       增量是和上一片相比多出来的部分，最后一片的全文落盘；Anthropic 的流式分片不带思考原文（Spring AI 2.0.1 只在
     *       最后一片的 {@code anthropicThinkingContents} 里给全文），收完时一次推出；</li>
     *   <li>工具调用、用量、id、模型名：OpenAI 的工具调用分片已由 SDK 合并，Anthropic 的在最后一片；用量取最后一个非空的
     *       （原样保留，三协议的缓存命中字段都在里面）。</li>
     * </ul>
     */
    private static final class Aggregate {

        private final StringBuilder text = new StringBuilder();
        private final StringBuilder pendingText = new StringBuilder();
        private final StringBuilder pendingThinking = new StringBuilder();
        private final List<AssistantMessage.ToolCall> calls = new ArrayList<>();
        private final Map<String, Object> properties = new LinkedHashMap<>();
        private String reasoning = "";
        private ChatGenerationMetadata generation = ChatGenerationMetadata.NULL;
        private Usage usage;
        private String id = "";
        private String model = "";
        private boolean pushed;

        void add(ChatResponse chunk) {
            for (Generation result : chunk.getResults()) {
                if (result.getMetadata() != null && result.getMetadata() != ChatGenerationMetadata.NULL) {
                    generation = result.getMetadata();
                }
                AssistantMessage output = result.getOutput();
                if (output == null) {
                    continue;
                }
                String piece = output.getText();
                if (piece != null && !piece.isEmpty()) {
                    text.append(piece);
                    pendingText.append(piece);
                }
                properties.putAll(output.getMetadata());
                if (output.getMetadata().get("reasoningContent") instanceof String sofar && !sofar.isEmpty()) {
                    if (sofar.startsWith(reasoning)) {
                        pendingThinking.append(sofar, reasoning.length(), sofar.length());
                    }
                    reasoning = sofar;
                }
                for (AssistantMessage.ToolCall call : output.getToolCalls()) {
                    if (calls.stream().noneMatch(known -> !known.id().isEmpty() && known.id().equals(call.id()))) {
                        calls.add(call);
                    }
                }
            }
            ChatResponseMetadata metadata = chunk.getMetadata();
            if (metadata != null) {
                Usage current = metadata.getUsage();
                if (current != null && (positive(current.getPromptTokens())
                        || positive(current.getCompletionTokens()))) {
                    usage = current;
                }
                if (metadata.getId() != null && !metadata.getId().isEmpty()) {
                    id = metadata.getId();
                }
                if (metadata.getModel() != null && !metadata.getModel().isEmpty()) {
                    model = metadata.getModel();
                }
            }
        }

        void flush(Consumer<Delta> deltas) {
            if (!pendingThinking.isEmpty()) {
                deltas.accept(new Delta(Delta.THINKING, pendingThinking.toString()));
                pendingThinking.setLength(0);
                pushed = true;
            }
            if (!pendingText.isEmpty()) {
                deltas.accept(new Delta(Delta.TEXT, pendingText.toString()));
                pendingText.setLength(0);
                pushed = true;
            }
        }

        /** 整段回复；Anthropic 的思考只在这时拿得到，先作为一段思考增量推出去。 */
        ChatResponse result(Consumer<Delta> deltas) {
            // Anthropic 思考分片的标记，不是回复的属性
            properties.remove("thinking");
            String anthropic = anthropicThinking(properties.get("anthropicThinkingContents"));
            if (reasoning.isEmpty() && anthropic != null) {
                reasoning = anthropic;
                deltas.accept(new Delta(Delta.THINKING, anthropic));
            }
            properties.put("reasoningContent", reasoning);
            AssistantMessage message = AssistantMessage.builder().content(text.toString()).properties(properties)
                    .toolCalls(calls).build();
            ChatResponseMetadata.Builder metadata = ChatResponseMetadata.builder().id(id).model(model);
            if (usage != null) {
                metadata.usage(usage);
            }
            return new ChatResponse(List.of(new Generation(message, generation)), metadata.build());
        }

        private static boolean positive(Integer value) {
            return value != null && value > 0;
        }
    }

    /**
     * Anthropic 流式最后一片里的思考块（{@code AnthropicChatModel.AnthropicThinkingContent}，包内可见的 record）：
     * 按 record 组件 {@code thinking} 读出原文拼起来；读不到时为 null（只是少了思考，不影响回复）。
     */
    private static String anthropicThinking(Object contents) {
        if (!(contents instanceof List<?> blocks) || blocks.isEmpty()) {
            return null;
        }
        List<String> parts = new ArrayList<>();
        for (Object block : blocks) {
            if (block == null || !block.getClass().isRecord()) {
                continue;
            }
            for (RecordComponent component : block.getClass().getRecordComponents()) {
                if (!component.getName().equals("thinking")) {
                    continue;
                }
                try {
                    var accessor = component.getAccessor();
                    accessor.setAccessible(true);
                    if (accessor.invoke(block) instanceof String thought && !thought.isBlank()) {
                        parts.add(thought.strip());
                    }
                } catch (ReflectiveOperationException | RuntimeException e) {
                    return null;
                }
            }
        }
        return parts.isEmpty() ? null : String.join("\n\n", parts);
    }

    static boolean isTransient(Throwable error) {
        for (Throwable e = error; e != null; e = e.getCause() == e ? null : e.getCause()) {
            if (NON_TRANSIENT.contains(e.getClass().getSimpleName())) {
                return false;
            }
        }
        return true;
    }

    /**
     * 模型的回复：最后一个 generation。Anthropic 的回复里有 thinking 块时，Spring AI 把每个 thinking 块单独放成一个
     * generation 排在前面（{@code AnthropicChatModel.buildGenerations}），带文字和工具调用的那条在最后；
     * 没有 thinking 时只有一个，和 {@code getResult()} 一样。
     */
    public static AssistantMessage message(ChatResponse response) {
        List<Generation> results = response == null ? List.of() : response.getResults();
        return results.isEmpty() ? null : results.getLast().getOutput();
    }

    /**
     * 供应商真的给出的思考原文；没有时为 null（C006-agent）。只读回复里实际存在的字段，不推测：
     * <ul>
     *   <li>Anthropic：前面那些带 {@code signature} 属性的 generation（thinking 块），文字就是思考原文；</li>
     *   <li>OpenAI 兼容：Spring AI 把 {@code reasoning_content}（或 {@code reasoning}）放进 AssistantMessage 的
     *       metadata {@code reasoningContent}（{@code OpenAiChatModel.getReasoningContent}），没有时是空字符串。</li>
     * </ul>
     */
    public static String thinking(ChatResponse response) {
        List<Generation> results = response == null ? List.of() : response.getResults();
        if (results.isEmpty()) {
            return null;
        }
        List<String> parts = new ArrayList<>();
        for (Generation generation : results.subList(0, results.size() - 1)) {
            AssistantMessage block = generation.getOutput();
            if (block != null && block.getMetadata().containsKey("signature") && block.getText() != null
                    && !block.getText().isBlank()) {
                parts.add(block.getText().strip());
            }
        }
        AssistantMessage last = results.getLast().getOutput();
        if (last != null && last.getMetadata().get("reasoningContent") instanceof String reasoning
                && !reasoning.isBlank()) {
            parts.add(reasoning.strip());
        }
        return parts.isEmpty() ? null : String.join("\n\n", parts);
    }

    /** 这次调用的 token 数（输入 + 输出）；没有用量信息时为 0。 */
    public static long tokens(ChatResponse response) {
        var usage = response == null || response.getMetadata() == null ? null : response.getMetadata().getUsage();
        if (usage == null) {
            return 0;
        }
        return (usage.getPromptTokens() == null ? 0 : usage.getPromptTokens())
                + (usage.getCompletionTokens() == null ? 0 : usage.getCompletionTokens());
    }
}
