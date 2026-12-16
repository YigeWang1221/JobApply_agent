package jobapply.config;

import java.util.List;
import java.util.Locale;
import java.util.Optional;

/**
 * ui.md「预设」表。选了预设就自动填好接口格式和 Base URL，用户只需要填 Key 和选模型。
 * Base URL 按各厂商的官方文档核对（2026-10-22，来源见 plan/coding/02-core-agent/C004-A-model-guard.md「实际结果」）。
 * OpenAI 兼容格式的 Base URL 带版本路径（例如 {@code /v1}），SDK 在后面接 {@code chat/completions}；
 * Anthropic 格式的 Base URL 不带 {@code /v1}，SDK 自己接 {@code v1/messages}。
 */
public final class ModelPresets {

    /**
     * @param format      {@code openai}、{@code anthropic} 或 {@code chatgpt}；自定义时为 null（用户自己选）
     * @param baseUrl     默认 Base URL；自定义时为 null
     * @param keyRequired 本地模型不需要 Key
     * @param note        给用户看的提示，可以为 null
     */
    public record Preset(String id, String label, String format, String baseUrl, boolean keyRequired, String note) {
    }

    public static final String CUSTOM = "custom";
    /** C028：用 ChatGPT 登录的预设，同时也是它的接口格式名。 */
    public static final String CHATGPT = "chatgpt";

    public static final List<Preset> ALL = List.of(
            new Preset("openai", "OpenAI", "openai", "https://api.openai.com/v1", true, null),
            new Preset("anthropic", "Anthropic", "anthropic", "https://api.anthropic.com", true, null),
            new Preset("gemini", "Google Gemini", "openai",
                    "https://generativelanguage.googleapis.com/v1beta/openai/", true, "使用 Gemini 的 OpenAI 兼容端点"),
            new Preset("deepseek", "DeepSeek", "openai", "https://api.deepseek.com", true, null),
            new Preset("dashscope", "通义千问（DashScope）", "openai",
                    "https://dashscope.aliyuncs.com/compatible-mode/v1", true,
                    "北京地域；新加坡地域改成 https://dashscope-intl.aliyuncs.com/compatible-mode/v1，Key 不能跨地域使用"),
            new Preset("moonshot", "Moonshot / Kimi", "openai", "https://api.moonshot.cn/v1", true, null),
            new Preset("zhipu", "智谱 GLM", "openai", "https://open.bigmodel.cn/api/paas/v4/", true, null),
            new Preset("openrouter", "OpenRouter", "openai", "https://openrouter.ai/api/v1", true, "一个 Key 接很多模型"),
            // OpenCode Go 订阅（C025，opencode.ai/docs/go，2026-11-05）：GLM、Kimi、DeepSeek、MiMo 等走 OpenAI 兼容端点
            new Preset("opencode-go", "OpenCode Go", "openai", "https://opencode.ai/inference/go/openai/v1", true,
                    "OpenCode 的订阅；Key 在 OpenCode Console 里复制。只有走 Chat Completions 的模型能用（GLM、Kimi、"
                            + "DeepSeek、MiMo 等）；Qwen、MiniMax M3、Claude 走 Anthropic 端点，GPT、Grok、Gemini 走别的接口，"
                            + "这里用不了"),
            // C028：官方 Sign in with ChatGPT（preview），不填 Key，用订阅额度走 Responses API
            new Preset(CHATGPT, "ChatGPT 套餐（Sign in with ChatGPT）", "chatgpt", "https://api.openai.com/v1", false,
                    "用 ChatGPT 订阅额度（preview，需要 Plus / Pro 等套餐）；在浏览器里登录，不用 Key；只能加一个"),
            new Preset("ollama", "Ollama / LM Studio（本地）", "openai", "http://localhost:11434/v1", false,
                    "不需要 Key，数据不出本机；LM Studio 的默认地址是 http://localhost:1234/v1"),
            new Preset(CUSTOM, "自定义", null, null, true, "公司内网网关、自建代理等；两种接口格式任选"));

    /** 认不出的模型按这个上下文窗口算（P-002 上下文压缩；宁小勿大，小了只是早一点压缩）。 */
    public static final int DEFAULT_CONTEXT_WINDOW = 128_000;

    private ModelPresets() {
    }

    public static Optional<Preset> find(String id) {
        return ALL.stream().filter(preset -> preset.id().equals(id)).findFirst();
    }

    /**
     * 模型的默认上下文窗口（token），按模型名的系列粗略取保守值；用户可以在 {@code models.yaml} 的
     * {@code assignments.<用途>.context_window} 覆盖（{@code ModelRegistry#contextWindow}）。
     */
    public static int contextWindow(String model) {
        String name = model == null ? "" : model.toLowerCase(Locale.ROOT);
        if (name.contains("claude")) {
            return 200_000;
        }
        if (name.contains("gemini") || name.contains("gpt-4.1")) {
            return 1_000_000;
        }
        if (name.contains("deepseek-v4")) {
            return 512_000;
        }
        if (name.contains("gpt-5") || name.contains("gpt-6")) {
            return 400_000;
        }
        if (name.startsWith("o1") || name.startsWith("o3") || name.startsWith("o4")) {
            return 200_000;
        }
        return DEFAULT_CONTEXT_WINDOW;
    }
}
