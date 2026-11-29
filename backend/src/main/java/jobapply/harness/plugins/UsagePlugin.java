package jobapply.harness.plugins;

import java.util.Map;
import jobapply.persistence.UsageLog;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.chat.metadata.Usage;
import org.springframework.ai.chat.model.ChatResponse;

/**
 * 用量插件（P-002 用量面板）：每次调模型之后把 Token 用量记进 {@link UsageLog}（{@code storage/usage/YYYY-MM.jsonl}）。
 * 由 {@code BaseAgent} 给每次运行自动接在插件链最后，不用写进 Mode 的 {@code plugins:}。只记数，不计价。
 * <p>
 * 三种接口格式的缓存字段不一样，这里统一成「输入 = 全部输入（含缓存命中）、cacheRead = 缓存命中」：
 * <ul>
 *   <li>openai（Chat Completions）：{@code prompt_tokens} 已含缓存；命中数 Spring AI 放在
 *       {@link Usage#getCacheReadInputTokens()}（来自 {@code prompt_tokens_details.cached_tokens}）；</li>
 *   <li>anthropic（Messages）：{@code input_tokens} 不含缓存，要加上 {@code cache_read_input_tokens} 和
 *       {@code cache_creation_input_tokens}；</li>
 *   <li>chatgpt（Responses）：{@code input_tokens} 已含缓存；命中数在原始用量的
 *       {@code input_tokens_details.cached_tokens}。</li>
 * </ul>
 * 写盘失败只记日志，不打断这次运行（用量统计不是流程的一部分）。
 */
public final class UsagePlugin implements Plugin {

    public static final String OPENAI = "openai";
    public static final String ANTHROPIC = "anthropic";
    public static final String CHATGPT = "chatgpt";

    private static final Logger log = LoggerFactory.getLogger(UsagePlugin.class);

    /** 统一后的一次用量。 */
    public record Tokens(long input, long output, long cacheRead, long cacheWrite) {
    }

    /** 每次调模型之后要知道用量的一方（申请工作台计数、记过程日志）。 */
    @FunctionalInterface
    public interface Listener {
        Listener NONE = (input, output) -> {
        };

        /** 调了一次模型：统一口径的输入、输出 token（服务商没报时为 0）。 */
        void called(long input, long output);
    }

    private final UsageLog usage;
    private final String provider;
    private final String defaultModel;
    private final String mode;
    private final String session;
    private final String job;
    private final Listener listener;

    /**
     * @param provider     接口格式（{@link #OPENAI} / {@link #ANTHROPIC} / {@link #CHATGPT}）
     * @param defaultModel 响应里没带模型名时记这个；可为 null
     */
    public UsagePlugin(UsageLog usage, String provider, String defaultModel, String mode, String session,
                       String job) {
        this(usage, provider, defaultModel, mode, session, job, null);
    }

    /** @param listener 每次调模型之后都通知（包括服务商没报用量时）；为 null 时不通知 */
    public UsagePlugin(UsageLog usage, String provider, String defaultModel, String mode, String session,
                       String job, Listener listener) {
        this.usage = usage;
        this.provider = provider;
        this.defaultModel = defaultModel;
        this.mode = mode;
        this.session = session;
        this.job = job;
        this.listener = listener == null ? Listener.NONE : listener;
    }

    @Override
    public void response(ChatResponse response) {
        Usage raw = response == null || response.getMetadata() == null ? null : response.getMetadata().getUsage();
        Tokens tokens = tokens(raw, provider);
        listener.called(tokens.input(), tokens.output());
        if (raw == null) {
            return;
        }
        if (tokens.input() == 0 && tokens.output() == 0) {
            // 服务商没报用量（或空回复）：不记一行 0
            return;
        }
        String model = response.getMetadata().getModel();
        if (model == null || model.isBlank()) {
            model = defaultModel;
        }
        try {
            usage.append(new UsageLog.Entry(usage.now(), provider, model, mode, session, job, tokens.input(),
                    tokens.output(), tokens.cacheRead(), tokens.cacheWrite()));
        } catch (RuntimeException e) {
            log.warn("用量没记上：{}", e.getMessage());
        }
    }

    /** 把 Spring AI 的 {@link Usage} 按接口格式换算成统一口径；没有用量时全为 0。 */
    public static Tokens tokens(Usage usage, String provider) {
        if (usage == null) {
            return new Tokens(0, 0, 0, 0);
        }
        long prompt = value(usage.getPromptTokens());
        long output = value(usage.getCompletionTokens());
        long read = value(usage.getCacheReadInputTokens());
        long write = value(usage.getCacheWriteInputTokens());
        Map<?, ?> nativeUsage = usage.getNativeUsage() instanceof Map<?, ?> map ? map : Map.of();
        return switch (provider == null ? OPENAI : provider) {
            case ANTHROPIC -> new Tokens(prompt + read + write, output, read, write);
            case CHATGPT -> new Tokens(prompt, output,
                    read > 0 ? read : nested(nativeUsage, "input_tokens_details", "cached_tokens"), 0);
            default -> new Tokens(prompt, output,
                    read > 0 ? read : nested(nativeUsage, "prompt_tokens_details", "cached_tokens"), write);
        };
    }

    private static long value(Number number) {
        return number == null ? 0 : number.longValue();
    }

    private static long nested(Map<?, ?> map, String outer, String inner) {
        return map.get(outer) instanceof Map<?, ?> details && details.get(inner) instanceof Number n
                ? n.longValue() : 0;
    }
}
