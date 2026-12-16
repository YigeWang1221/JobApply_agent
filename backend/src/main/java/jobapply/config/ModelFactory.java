package jobapply.config;

import java.net.URI;
import java.time.Duration;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;
import org.springframework.ai.anthropic.AnthropicChatModel;
import org.springframework.ai.anthropic.AnthropicChatOptions;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.prompt.ChatOptions;
import org.springframework.ai.model.tool.StructuredOutputChatOptions;
import org.springframework.ai.model.tool.ToolCallingChatOptions;
import org.springframework.ai.openai.OpenAiChatModel;
import org.springframework.ai.openai.OpenAiChatOptions;
import org.springframework.ai.tool.ToolCallback;

/**
 * 按接口格式、Base URL、模型名和解析好的 Key 创建 {@link ChatModel}。不注册成 Spring Bean，不用自动配置。
 * 调用方直接调用 {@code ChatModel.call()} / {@code stream()}（主循环走流式，P002-T03），不用 {@code ChatClient}、不挂 advisor：交给模型的工具只有定义，
 * 模型返回的工具调用原样留在响应里，不会被执行（C004-A 小样核实，2026-10-22）。
 * Base URL 和 Key 一律显式传入：两个 SDK 在它们为 null 时会去读进程环境变量（{@code OPENAI_API_KEY}、
 * {@code ANTHROPIC_BASE_URL} 等），那样会用到用户没在设置页里配置的值。
 */
public final class ModelFactory {

    /** ChatGPT 套餐（C028）：OpenAI Responses API + 用 ChatGPT 登录得到的 access token，不用 Key。 */
    public static final String CHATGPT = "chatgpt";

    /** 失败时重试一次（SDK 默认两次）；测试连接用 0。 */
    static final int MAX_RETRIES = 1;

    /** 带工具的多轮调用（填表循环）在 Anthropic 格式下的 {@code max_tokens}：默认 4096 不够。 */
    public static final int TOOL_MAX_TOKENS = 16_000;

    private static final Pattern IMAGE_ECHO = Pattern.compile("(?i)data:image/|/9j/[a-z0-9+/]{64}|[a-z0-9+/=]{256}");

    /**
     * 一个可调用的端点。{@link #toString()} 不带 Key。
     *
     * @param apiKey  解析好的 Key；不需要 Key 时为 null
     * @param headers  解析好的自定义请求头（C025），没有时为空
     * @param thinking 思考强度（C027）：off / low / medium / high / max，null = 默认（不发参数）；只对 DeepSeek、Gemini 模型生效；
     *                 chatgpt 格式（C028）的 low / medium / high 发成 {@code reasoning.effort}
     * @param chatGptTokens chatgpt 格式（C028）每次请求时取 access token 的地方；别的格式为 null。
     *                      {@code ModelRegistry} / {@code ConnectionTester} 用 {@link #withChatGptTokens} 填上
     */
    public record Endpoint(String format, String baseUrl, String apiKey, String model, Map<String, String> headers,
                           String thinking, ChatGptAccessTokens chatGptTokens) {

        public Endpoint(String format, String baseUrl, String apiKey, String model) {
            this(format, baseUrl, apiKey, model, Map.of(), null, null);
        }

        public Endpoint(String format, String baseUrl, String apiKey, String model, Map<String, String> headers) {
            this(format, baseUrl, apiKey, model, headers, null, null);
        }

        public Endpoint(String format, String baseUrl, String apiKey, String model, Map<String, String> headers,
                        String thinking) {
            this(format, baseUrl, apiKey, model, headers, thinking, null);
        }

        public Endpoint {
            headers = headers == null ? Map.of() : Map.copyOf(headers);
            if (!"openai".equals(format) && !"anthropic".equals(format) && !CHATGPT.equals(format)) {
                throw new IllegalArgumentException("接口格式只能是 openai、anthropic 或 chatgpt");
            }
            if (baseUrl == null || baseUrl.isBlank()) {
                throw new IllegalArgumentException("Base URL 不能为空");
            }
            if (model == null || model.isBlank()) {
                throw new IllegalArgumentException("模型名不能为空");
            }
            if ("anthropic".equals(format) && (apiKey == null || apiKey.isBlank())) {
                throw new IllegalArgumentException("Anthropic 格式需要 Key");
            }
        }

        /** chatgpt 格式填上令牌源；别的格式原样返回。 */
        public Endpoint withChatGptTokens(ChatGptAccessTokens tokens) {
            return CHATGPT.equals(format) ? new Endpoint(format, baseUrl, apiKey, model, headers, thinking, tokens)
                    : this;
        }

        @Override
        public String toString() {
            return "Endpoint[format=" + format + ", baseUrl=" + baseUrl + ", model=" + model + ", key="
                    + (apiKey == null ? "无" : "已设置") + ", headers=" + headers.keySet() + ", thinking="
                    + (thinking == null ? "默认" : thinking) + "]";
        }
    }

    private ModelFactory() {
    }

    /** 有的服务会把无效的图片输入回显在报错里。工作台会连同异常链落日志，命中时只交回简短说明。 */
    public static RuntimeException observationError(RuntimeException error) {
        for (Throwable e = error; e != null; e = e.getCause() == e ? null : e.getCause()) {
            if (e.getMessage() != null && IMAGE_ECHO.matcher(e.getMessage()).find()) {
                return new NonTransientAiException("模型处理工具画面失败（" + e.getClass().getSimpleName()
                        + "）。请确认主模型支持图片和工具调用，或改用文字观察。");
            }
        }
        return error;
    }

    public static ChatModel create(Endpoint endpoint, Duration timeout) {
        return create(endpoint, timeout, MAX_RETRIES);
    }

    static ChatModel create(Endpoint endpoint, Duration timeout, int maxRetries) {
        if (CHATGPT.equals(endpoint.format())) {
            // 只在 401 时刷新令牌重试一次；别的重试交给 ModelCaller
            return new ChatGptResponsesChatModel(endpoint.baseUrl(), endpoint.model(), endpoint.thinking(),
                    endpoint.headers(), endpoint.chatGptTokens(), timeout);
        }
        if ("anthropic".equals(endpoint.format())) {
            return AnthropicChatModel.builder().options(AnthropicChatOptions.builder()
                    .baseUrl(endpoint.baseUrl().strip())
                    .apiKey(endpoint.apiKey())
                    .model(endpoint.model())
                    .timeout(timeout)
                    .maxRetries(maxRetries)
                    .customHeaders(endpoint.headers())
                    .build())
                    .httpClientBuilderCustomizer(http -> http.interceptor(OpenCodeSession.INTERCEPTOR))
                    .build();
        }
        return OpenAiChatModel.builder().options(OpenAiChatOptions.builder()
                .baseUrl(endpoint.baseUrl().strip())
                // 空字符串 = 不发 Authorization（本地模型）；不能传 null，否则 SDK 会读 OPENAI_API_KEY
                .apiKey(endpoint.apiKey() == null ? "" : endpoint.apiKey())
                .model(endpoint.model())
                .timeout(timeout)
                .maxRetries(maxRetries)
                .customHeaders(endpoint.headers())
                .extraBody(thinkingBody(endpoint))
                .build())
                // C027-fix：Gemini 的思考签名在拦截器里记下、下一轮补回（只对 generativelanguage.googleapis.com）
                .httpClientBuilderCustomizer(http -> http.interceptor(OpenCodeSession.INTERCEPTOR)
                        .interceptor(GeminiThoughtSignatures.INTERCEPTOR))
                .build();
    }

    /**
     * 思考强度对应的请求字段（C027）。认 DeepSeek（OpenAI 格式、模型名含 {@code deepseek}）：
     * 关 = {@code thinking.type=disabled}；低 / 高 / 最高 = {@code thinking.type=enabled} + {@code reasoning_effort}
     * （api-docs.deepseek.com/guides/thinking_mode）。没设或不是 DeepSeek 时为 null，请求不变。
     * 两个字段都走 {@code extraBody}（顶层 body 字段，{@code mutate()} 会带到每次带工具的请求里）；
     * 不用 {@code reasoningEffort(...)}，因为 {@code max} 不是 OpenAI SDK 已知的取值。
     * Gemini（C027-fix，模型名含 {@code gemini}）：关 = {@code reasoning_effort=none}，低 / 中 / 高 = 同名值
     * （ai.google.dev/gemini-api/docs/openai）。以后别家模型在这里加分支。
     */
    static Map<String, Object> thinkingBody(Endpoint endpoint) {
        String thinking = endpoint.thinking();
        if (thinking == null || !"openai".equals(endpoint.format())) {
            return null;
        }
        String model = endpoint.model().toLowerCase(Locale.ROOT);
        if (model.contains("deepseek")) {
            return switch (thinking) {
                case "off" -> Map.of("thinking", Map.of("type", "disabled"));
                case "low", "medium", "high", "max" ->
                        Map.of("thinking", Map.of("type", "enabled"), "reasoning_effort", thinking);
                default -> null;
            };
        }
        if (model.contains("gemini")) {
            // C027-fix：Gemini 的 OpenAI 兼容端点只发 reasoning_effort（不能和 thinking_config 同时发）；
            // none 只有 2.5 能关，界面只给 2.5 Flash 「关」；max 没有对应值，不发
            return switch (thinking) {
                case "off" -> Map.of("reasoning_effort", "none");
                case "low", "medium", "high" -> Map.of("reasoning_effort", thinking);
                default -> null;
            };
        }
        return null;
    }

    /**
     * 带工具定义的单次请求选项（工具只有定义，{@code call()} 由调用方保证不会被用到）。
     * 必须写上模型名：单次请求的选项没写模型名时，SDK 会填它自己的默认值（OpenAI 是 {@code gpt-5-mini}，
     * Anthropic 是 {@code claude-haiku-4-5}），合并时还会盖掉创建模型时设的名字（C004-A 手动检查发现，2026-10-22）。
     */
    public static ChatOptions withTools(Endpoint endpoint, List<ToolCallback> tools) {
        if ("anthropic".equals(endpoint.format())) {
            return AnthropicChatOptions.builder().model(endpoint.model()).toolCallbacks(tools).build();
        }
        if (CHATGPT.equals(endpoint.format())) {
            return ChatGptResponsesOptions.builder().model(endpoint.model()).toolCallbacks(tools).build();
        }
        return OpenAiChatOptions.builder().model(endpoint.model()).toolCallbacks(tools).build();
    }

    /**
     * 带工具定义的单次请求选项，从模型创建时的选项复制（{@code mutate()}），模型名、Base URL 等不会被 SDK 默认值盖掉。
     * 主模型只有 {@link ChatModel}（来自 {@code ModelRegistry}），拿不到 {@link Endpoint}，所以用这个版本。
     * Anthropic 格式把 {@code max_tokens} 调到 {@link #TOOL_MAX_TOKENS}；OpenAI 格式不设。
     */
    public static ChatOptions withTools(ChatModel model, List<ToolCallback> tools) {
        if (!(model.getOptions() instanceof ToolCallingChatOptions options)) {
            throw new IllegalArgumentException("这个模型不支持工具调用");
        }
        // 主循环走流式（P002-T03）：异步请求的拦截器跑在 SDK 的线程上，拿不到 OpenCodeSession 的会话 id，
        // 所以发往 OpenCode 时在调用线程上把 x-opencode-session 写进这次请求的头
        if (options instanceof AnthropicChatOptions anthropic) {
            AnthropicChatOptions.Builder builder = anthropic.mutate();
            builder.toolCallbacks(tools).maxTokens(TOOL_MAX_TOKENS);
            Map<String, String> headers = anthropic.getHttpHeaders() == null ? Map.of() : anthropic.getHttpHeaders();
            Map<String, String> withSession = OpenCodeSession.withHeader(host(anthropic.getBaseUrl()), headers);
            if (withSession != headers) {
                builder.httpHeaders(withSession);
            }
            return builder.build();
        }
        if (options instanceof OpenAiChatOptions openAi) {
            OpenAiChatOptions.Builder builder = openAi.mutate();
            builder.toolCallbacks(tools);
            Map<String, String> headers = openAi.getCustomHeaders() == null ? Map.of() : openAi.getCustomHeaders();
            Map<String, String> withSession = OpenCodeSession.withHeader(host(openAi.getBaseUrl()), headers);
            if (withSession != headers) {
                builder.customHeaders(withSession);
            }
            return builder.build();
        }
        return options.mutate().toolCallbacks(tools).build();
    }

    private static String host(String baseUrl) {
        try {
            return baseUrl == null ? null : URI.create(baseUrl.strip()).getHost();
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    /**
     * 要求按 JSON Schema 返回的单次请求选项（OpenAI 格式发 {@code response_format.json_schema}，Anthropic 格式发
     * {@code output_config.format}）。从模型创建时的选项复制，模型名不会被 SDK 默认值盖掉（C004-A-2 小样核实）。
     * Anthropic 的 {@code max_tokens} 默认只有 4096，抽取结果可能更长，所以改成 {@code anthropicMaxTokens}；
     * OpenAI 格式不设（较新的模型不接受 {@code max_tokens}）。
     */
    public static ChatOptions withSchema(ChatModel model, String schema, int anthropicMaxTokens) {
        if (!(model.getOptions() instanceof StructuredOutputChatOptions options)) {
            throw new IllegalArgumentException("这个模型不支持按 JSON Schema 返回");
        }
        StructuredOutputChatOptions.Builder<?> builder = options.mutate().outputSchema(schema);
        if (options instanceof AnthropicChatOptions) {
            builder.maxTokens(anthropicMaxTokens);
        }
        return builder.build();
    }
}
