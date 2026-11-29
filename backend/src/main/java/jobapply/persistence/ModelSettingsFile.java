package jobapply.persistence;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Pattern;
import org.yaml.snakeyaml.error.YAMLException;

/**
 * {@code storage/settings/models.yaml}：模型提供方和用途分配（ui.md「模型设置」）。Key 不在这里，这里只有占位符
 * {@code ${变量名}}，值在 {@code settings/.env}（{@link EnvFile}）。原子写入。
 * 读的时候保留未识别的字段，写回时原样带上。
 */
public final class ModelSettingsFile {

    public static final String MAIN = "main";
    public static final String AUXILIARY = "auxiliary";
    public static final String CROSS_CHECK = "cross_check";
    public static final List<String> USAGES = List.of(MAIN, AUXILIARY, CROSS_CHECK);
    /** {@code chatgpt}：用 ChatGPT 登录，走 Responses API（C028）。 */
    public static final Set<String> FORMATS = Set.of("openai", "anthropic", "chatgpt");

    private static final Pattern ID = Pattern.compile("[a-z0-9](?:[a-z0-9-]{0,38}[a-z0-9])?");
    private static final Set<String> PROVIDER_KEYS = Set.of(
            "id", "preset", "format", "base_url", "api_key", "models", "tested", "headers");
    private static final Pattern HEADER_NAME = Pattern.compile("[A-Za-z0-9][A-Za-z0-9-]{0,63}");
    static final int MAX_HEADER_VALUE = 1024;

    /** 最近一次「测试连接」的结果。{@code error} 是失败原因（不含 Key），成功时为 null。 */
    public record TestResult(String model, boolean ok, boolean tools, long latencyMs, String at, String error) {
    }

    /**
     * 一个提供方。
     *
     * @param apiKey  占位符 {@code ${变量名}}；本地模型不需要 Key 时为 null
     * @param headers 自定义请求头（C025）：名字 → 值，值可以是占位符 {@code ${变量名}}（密钥值在 .env），按写入顺序
     * @param extra   未识别的字段
     */
    public record Provider(String id, String preset, String format, String baseUrl, String apiKey,
                           List<String> models, List<TestResult> tested, Map<String, String> headers,
                           Map<String, Object> extra) {

        public Provider {
            models = models == null ? List.of() : List.copyOf(models);
            tested = tested == null ? List.of() : List.copyOf(tested);
            headers = headers == null ? Map.of() : Collections.unmodifiableMap(new LinkedHashMap<>(headers));
            extra = extra == null ? Map.of() : Map.copyOf(extra);
        }

        /** 没有自定义请求头的提供方。 */
        public Provider(String id, String preset, String format, String baseUrl, String apiKey,
                        List<String> models, List<TestResult> tested, Map<String, Object> extra) {
            this(id, preset, format, baseUrl, apiKey, models, tested, Map.of(), extra);
        }

        public Optional<TestResult> testOf(String model) {
            return tested.stream().filter(result -> result.model().equals(model)).findFirst();
        }

        /** 同一个模型只留最新一次结果。 */
        public Provider withTest(TestResult result) {
            List<TestResult> next = new ArrayList<>(tested.stream()
                    .filter(old -> !old.model().equals(result.model())).toList());
            next.add(result);
            return new Provider(id, preset, format, baseUrl, apiKey, models, next, headers, extra);
        }
    }

    /**
     * 一个用途分配给哪个提供方的哪个模型。
     *
     * @param showThinking 「显示思考」（C006-agent）。现在不改变请求：Anthropic 的 extended thinking 带工具调用时要把上一轮的
     *                     thinking 块（含签名）原样发回，本项目每一轮从存下的对话重新拼消息，Spring AI 2.0.1 的
     *                     thinking 内容类型不公开，拼不回去；OpenAI 兼容格式的推理字段不用开关，有就显示，
     *                     同一次运行里也发回给模型（{@code reasoning_content}，C016 实跑后修正）。
     * @param thinking     思考强度（C027）：{@link #THINKING} 之一，null = 默认（不发参数）
     * @param contextWindow 上下文窗口（token，P-002 上下文压缩）：{@code context_window}，覆盖按模型名取的默认值
     *                      （{@code ModelPresets#contextWindow}）；null = 用默认值
     */
    public record Assignment(String provider, String model, Boolean showThinking, String thinking,
                             Integer contextWindow) {

        public Assignment {
            showThinking = Boolean.TRUE.equals(showThinking);
            thinking = thinking == null || thinking.isBlank() ? null : thinking.strip().toLowerCase(Locale.ROOT);
            contextWindow = contextWindow == null || contextWindow <= 0 ? null : contextWindow;
        }

        public Assignment(String provider, String model, Boolean showThinking, String thinking) {
            this(provider, model, showThinking, thinking, null);
        }

        public Assignment(String provider, String model) {
            this(provider, model, false, null);
        }

        public Assignment(String provider, String model, Boolean showThinking) {
            this(provider, model, showThinking, null);
        }
    }

    /**
     * 思考强度（C027）：{@code assignments.<用途>.thinking}。只对 DeepSeek / Gemini 模型生效（{@code ModelFactory}；{@code medium} 是 C027-fix 为 Gemini 加的）；
     * 不写 = 默认，请求里不带思考参数。
     */
    public static final Set<String> THINKING = Set.of("off", "low", "medium", "high", "max");

    /**
     * @param assignments 用途 → 分配；没有分配的用途不在里面
     * @param extra       未识别的顶层字段
     */
    public record Settings(List<Provider> providers, Map<String, Assignment> assignments,
                           Map<String, Object> assignmentsExtra, Map<String, Object> extra) {

        public Settings {
            providers = providers == null ? List.of() : List.copyOf(providers);
            assignments = assignments == null ? Map.of() : Map.copyOf(assignments);
            assignmentsExtra = assignmentsExtra == null ? Map.of() : Map.copyOf(assignmentsExtra);
            extra = extra == null ? Map.of() : Map.copyOf(extra);
        }

        public static Settings empty() {
            return new Settings(List.of(), Map.of(), Map.of(), Map.of());
        }

        public Optional<Provider> provider(String id) {
            return providers.stream().filter(provider -> provider.id().equals(id)).findFirst();
        }

        public Optional<Assignment> assignment(String usage) {
            return Optional.ofNullable(assignments.get(usage));
        }

        /** 正在使用这个提供方的用途。 */
        public List<String> usagesOf(String providerId) {
            return USAGES.stream()
                    .filter(usage -> assignment(usage).map(a -> a.provider().equals(providerId)).orElse(false))
                    .toList();
        }

        /** 新建或替换同 id 的提供方，顺序不变。 */
        public Settings withProvider(Provider provider) {
            List<Provider> next = new ArrayList<>();
            boolean replaced = false;
            for (Provider old : providers) {
                if (old.id().equals(provider.id())) {
                    next.add(provider);
                    replaced = true;
                } else {
                    next.add(old);
                }
            }
            if (!replaced) {
                next.add(provider);
            }
            return new Settings(next, assignments, assignmentsExtra, extra);
        }

        /** 删掉提供方，连同指向它的用途分配（C025-fix：清掉的用途由用户重新分配）。 */
        public Settings withoutProvider(String id) {
            return new Settings(providers.stream().filter(p -> !p.id().equals(id)).toList(),
                    assignmentsWhere(a -> !a.provider().equals(id)), assignmentsExtra, extra);
        }

        /** 去掉指向这个提供方、但模型不在 {@code models} 里的用途分配（C025-fix）。 */
        public Settings withoutAssignmentsOutside(String providerId, List<String> models) {
            return new Settings(providers, assignmentsWhere(a -> !a.provider().equals(providerId)
                    || models.contains(a.model())), assignmentsExtra, extra);
        }

        private Map<String, Assignment> assignmentsWhere(java.util.function.Predicate<Assignment> keep) {
            Map<String, Assignment> kept = new LinkedHashMap<>();
            assignments.forEach((usage, a) -> {
                if (keep.test(a)) {
                    kept.put(usage, a);
                }
            });
            return kept;
        }

        public Settings withAssignments(Map<String, Assignment> next) {
            return new Settings(providers, next, assignmentsExtra, extra);
        }
    }

    private final StorageLayout layout;

    public ModelSettingsFile(StorageLayout layout, Clock clock) {
        this.layout = layout;
    }

    public static boolean isValidId(String id) {
        return id != null && ID.matcher(id).matches();
    }

    public static String requireId(String id) {
        if (!isValidId(id)) {
            throw new IllegalArgumentException("提供方 id 只允许小写字母、数字和 -，不超过 40 个字符，首尾不能是 -");
        }
        return id;
    }

    /** 由提供方 id 生成 .env 里的变量名：大写，{@code -} 换成 {@code _}，加上 {@code _API_KEY}。 */
    public static String envName(String providerId) {
        return requireId(providerId).toUpperCase(Locale.ROOT).replace('-', '_') + "_API_KEY";
    }

    /** 请求头名字：字母、数字、-，不超过 64 个字符。 */
    public static boolean isValidHeaderName(String name) {
        return name != null && HEADER_NAME.matcher(name).matches();
    }

    /** 请求头的值：不超过 1024 个字符，不能含换行和 NUL。错误信息里不带值。 */
    public static void requireHeaderValue(String name, String value) {
        if (value == null || value.isBlank() || value.length() > MAX_HEADER_VALUE
                || value.chars().anyMatch(c -> c == '\n' || c == '\r' || c == 0)) {
            throw new IllegalArgumentException("请求头 " + name + " 的值不能为空、不能超过 " + MAX_HEADER_VALUE
                    + " 个字符、不能含换行");
        }
    }

    /** 密钥请求头在 .env 里的变量名：{@code <提供方>_HEADER_<名字>}，大写，{@code -} 换成 {@code _}。 */
    public static String headerEnvName(String providerId, String header) {
        return requireId(providerId).toUpperCase(Locale.ROOT).replace('-', '_') + "_HEADER_"
                + header.toUpperCase(Locale.ROOT).replace('-', '_');
    }

    public static String placeholder(String providerId) {
        return "${" + envName(providerId) + "}";
    }

    public synchronized Settings read() {
        Path file = layout.modelsYaml();
        if (!Files.exists(file)) {
            return Settings.empty();
        }
        Object loaded;
        try {
            loaded = FrontmatterFile.yaml().load(AtomicFiles.read(file));
        } catch (YAMLException e) {
            throw new StorageFormatException(file.toString(), "不是合法的 YAML：" + e.getMessage());
        }
        if (loaded == null) {
            return Settings.empty();
        }
        Map<String, Object> root = map(file, loaded, "顶层");
        List<Provider> providers = new ArrayList<>();
        for (Object item : list(file, root.get("providers"), "providers")) {
            providers.add(provider(file, map(file, item, "providers 的每一项")));
        }
        Map<String, Assignment> assignments = new LinkedHashMap<>();
        Map<String, Object> assignmentsExtra = new LinkedHashMap<>();
        if (root.get("assignments") != null) {
            for (Map.Entry<String, Object> entry : map(file, root.get("assignments"), "assignments").entrySet()) {
                if (!USAGES.contains(entry.getKey())) {
                    assignmentsExtra.put(entry.getKey(), entry.getValue());
                } else if (entry.getValue() != null) {
                    Map<String, Object> value = map(file, entry.getValue(), "assignments." + entry.getKey());
                    String thinking = string(value.get("thinking"));
                    assignments.put(entry.getKey(), new Assignment(string(value.get("provider")),
                            string(value.get("model")), Boolean.TRUE.equals(value.get("show_thinking")),
                            thinking != null && THINKING.contains(thinking) ? thinking : null,
                            value.get("context_window") instanceof Number window ? window.intValue() : null));
                }
            }
        }
        Map<String, Object> extra = new LinkedHashMap<>(root);
        extra.remove("providers");
        extra.remove("assignments");
        return new Settings(providers, assignments, assignmentsExtra, extra);
    }

    public synchronized void write(Settings settings, String message) {
        for (Provider provider : settings.providers()) {
            requireId(provider.id());
            if (!FORMATS.contains(provider.format())) {
                throw new IllegalArgumentException("接口格式只能是 openai、anthropic 或 chatgpt");
            }
        }
        Map<String, Object> root = new LinkedHashMap<>();
        List<Object> providers = new ArrayList<>();
        for (Provider provider : settings.providers()) {
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("id", provider.id());
            out.put("preset", provider.preset());
            out.put("format", provider.format());
            out.put("base_url", provider.baseUrl());
            out.put("api_key", provider.apiKey());
            out.put("models", new ArrayList<>(provider.models()));
            List<Object> tested = new ArrayList<>();
            for (TestResult result : provider.tested()) {
                Map<String, Object> entry = new LinkedHashMap<>();
                entry.put("model", result.model());
                entry.put("ok", result.ok());
                entry.put("tools", result.tools());
                entry.put("latency_ms", result.latencyMs());
                entry.put("at", result.at());
                if (result.error() != null) {
                    entry.put("error", result.error());
                }
                tested.add(entry);
            }
            out.put("tested", tested);
            if (!provider.headers().isEmpty()) {
                out.put("headers", new LinkedHashMap<>(provider.headers()));
            }
            out.putAll(provider.extra());
            providers.add(out);
        }
        root.put("providers", providers);
        Map<String, Object> assignments = new LinkedHashMap<>();
        for (String usage : USAGES) {
            assignments.put(usage, settings.assignment(usage).map(a -> {
                Map<String, Object> value = new LinkedHashMap<>();
                value.put("provider", a.provider());
                value.put("model", a.model());
                if (Boolean.TRUE.equals(a.showThinking())) {
                    value.put("show_thinking", true);
                }
                if (a.thinking() != null) {
                    value.put("thinking", a.thinking());
                }
                if (a.contextWindow() != null) {
                    value.put("context_window", a.contextWindow());
                }
                return (Object) value;
            }).orElse(null));
        }
        assignments.putAll(settings.assignmentsExtra());
        root.put("assignments", assignments);
        root.putAll(settings.extra());
        Path file = layout.modelsYaml();
        AtomicFiles.write(file, "# 模型设置。Key 不在这里：api_key 是占位符，值在 settings/.env\n"
                + FrontmatterFile.yaml().dump(root));
    }

    private static Provider provider(Path file, Map<String, Object> map) {
        String id = string(map.get("id"));
        if (!isValidId(id)) {
            throw new StorageFormatException(file.toString(), "提供方 id 不合法：" + id);
        }
        List<String> models = list(file, map.get("models"), "models").stream().map(String::valueOf).toList();
        List<TestResult> tested = new ArrayList<>();
        for (Object item : list(file, map.get("tested"), "tested")) {
            Map<String, Object> entry = map(file, item, "tested 的每一项");
            tested.add(new TestResult(string(entry.get("model")), Boolean.TRUE.equals(entry.get("ok")),
                    Boolean.TRUE.equals(entry.get("tools")),
                    entry.get("latency_ms") instanceof Number n ? n.longValue() : 0L,
                    string(entry.get("at")), string(entry.get("error"))));
        }
        Map<String, String> headers = new LinkedHashMap<>();
        if (map.get("headers") != null) {
            map(file, map.get("headers"), "headers").forEach((name, value) -> {
                if (!isValidHeaderName(name) || value == null) {
                    throw new StorageFormatException(file.toString(), "提供方 " + id + " 的请求头不合法：" + name);
                }
                headers.put(name, String.valueOf(value));
            });
        }
        Map<String, Object> extra = new LinkedHashMap<>(map);
        extra.keySet().removeAll(PROVIDER_KEYS);
        return new Provider(id, string(map.get("preset")), string(map.get("format")), string(map.get("base_url")),
                string(map.get("api_key")), models, tested, headers, extra);
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> map(Path file, Object value, String what) {
        if (!(value instanceof Map<?, ?> map)) {
            throw new StorageFormatException(file.toString(), what + " 必须是映射");
        }
        for (Object key : map.keySet()) {
            if (!(key instanceof String)) {
                throw new StorageFormatException(file.toString(), what + " 的键必须是字符串：" + key);
            }
        }
        return (Map<String, Object>) map;
    }

    private static List<?> list(Path file, Object value, String what) {
        if (value == null) {
            return List.of();
        }
        if (!(value instanceof List<?> list)) {
            throw new StorageFormatException(file.toString(), what + " 必须是列表");
        }
        return list;
    }

    private static String string(Object value) {
        return value == null ? null : String.valueOf(value);
    }
}
