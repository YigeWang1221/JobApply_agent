package jobapply.persistence;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.function.Function;
import org.yaml.snakeyaml.error.YAMLException;

/**
 * 设置浮窗「Web Search」（P-004 T05）：选哪个搜索提供方存在 {@code storage/settings/web-search.yaml}（不含密钥）；
 * 各家 key 和模型 key 一样只落在 {@code storage/settings/.env}（{@link EnvFile}，权限 600），变量名见 {@link #KEY_NAMES}。
 * 读 key 时先看 {@code .env}，再看进程环境变量（兼容以前自己 {@code export BRAVE_API_KEY} 的用法）。值不进日志、不回显。
 */
public final class WebSearchSettingsFile {

    /** 默认按 auto 顺序试。 */
    public static final String AUTO = "auto";
    /** 关掉第三方搜索与读取。 */
    public static final String OFF = "off";
    /** 设置里能选的值，按界面顺序。 */
    public static final List<String> PROVIDERS = List.of(AUTO, "deepseek", "exa", "parallel", "firecrawl", "tavily",
            "zhipu", "brave", "searxng", "duckduckgo", OFF);
    /**
     * 能填 key 的提供方 → {@code .env} 变量名。DeepSeek 用单独的官方 key，不复用模型设置里的 key，所以变量名不叫
     * {@code DEEPSEEK_API_KEY}。
     */
    public static final Map<String, String> KEY_NAMES = keyNames();

    private final Path file;
    private final EnvFile env;
    private final Function<String, String> processEnv;

    public WebSearchSettingsFile(StorageLayout layout) {
        this(layout.settingsDir().resolve("web-search.yaml"), new EnvFile(layout.envFile()), System::getenv);
    }

    WebSearchSettingsFile(Path file, EnvFile env, Function<String, String> processEnv) {
        this.file = file;
        this.env = env;
        this.processEnv = processEnv;
    }

    /** 选中的提供方；没有文件或值认不出时为 {@link #AUTO}。 */
    public String provider() {
        if (!Files.exists(file)) {
            return AUTO;
        }
        Object loaded;
        try {
            loaded = FrontmatterFile.yaml().load(AtomicFiles.read(file));
        } catch (YAMLException e) {
            throw new StorageFormatException(file.toString(), "不是合法的 YAML：" + e.getMessage());
        }
        if (loaded instanceof Map<?, ?> map && map.get("provider") instanceof String value
                && PROVIDERS.contains(value.strip().toLowerCase(Locale.ROOT))) {
            return value.strip().toLowerCase(Locale.ROOT);
        }
        return AUTO;
    }

    public void writeProvider(String provider) {
        String value = provider == null ? "" : provider.strip().toLowerCase(Locale.ROOT);
        if (!PROVIDERS.contains(value)) {
            throw new IllegalArgumentException("不认识的搜索提供方：" + provider + "（可选：" + String.join("、", PROVIDERS) + "）");
        }
        Map<String, Object> root = new LinkedHashMap<>();
        root.put("provider", value);
        AtomicFiles.write(file, "# Web Search 提供方（设置 → Web Search 写入）。key 不在这里，在同目录 .env\n"
                + FrontmatterFile.yaml().dump(root));
    }

    /** 这家的 key：先 {@code .env}，再进程环境变量；没有或不能填 key 时为空。 */
    public Optional<String> key(String provider) {
        String name = KEY_NAMES.get(provider);
        if (name == null) {
            return Optional.empty();
        }
        Optional<String> stored = env.get(name).filter(value -> !value.isBlank());
        if (stored.isPresent()) {
            return stored;
        }
        String exported = processEnv.apply(name);
        return exported == null || exported.isBlank() ? Optional.empty() : Optional.of(exported.strip());
    }

    /** key 是不是填在 {@code .env} 里（设置页能清掉的那种）；进程环境变量里的不算。 */
    public boolean storedKey(String provider) {
        String name = KEY_NAMES.get(provider);
        return name != null && env.get(name).filter(value -> !value.isBlank()).isPresent();
    }

    public void setKey(String provider, String key) {
        env.set(nameOf(provider), key);
    }

    public void removeKey(String provider) {
        env.remove(nameOf(provider));
    }

    private static String nameOf(String provider) {
        String name = KEY_NAMES.get(provider);
        if (name == null) {
            throw new IllegalArgumentException(provider + " 不用填 key");
        }
        return name;
    }

    private static Map<String, String> keyNames() {
        Map<String, String> names = new LinkedHashMap<>();
        names.put("deepseek", "DEEPSEEK_SEARCH_API_KEY");
        names.put("exa", "EXA_API_KEY");
        names.put("parallel", "PARALLEL_API_KEY");
        names.put("firecrawl", "FIRECRAWL_API_KEY");
        names.put("tavily", "TAVILY_API_KEY");
        names.put("zhipu", "ZHIPU_SEARCH_API_KEY");
        names.put("brave", "BRAVE_API_KEY");
        return java.util.Collections.unmodifiableMap(names);
    }
}
