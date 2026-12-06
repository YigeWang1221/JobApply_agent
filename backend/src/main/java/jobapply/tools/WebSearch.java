package jobapply.tools;

import java.io.IOException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Function;
import java.util.function.Supplier;

/**
 * 网页搜索与远程读取（workflow.md「分层 Web 工具」；P-004 T05 照 OpenCode 的 websearch 选择与回退）。
 *
 * <p>提供方由设置浮窗「Web Search」决定（{@code auto} 默认）。auto 顺序：DeepSeek（填了官方 key 才用）→ Parallel / Exa
 * （不要 key，每个会话粘住成功过的那一家，失败才换另一家）→ Firecrawl（不要 key）→ 填了 key 的 Tavily、智谱、Brave →
 * DuckDuckGo → 本机 SearXNG（配了地址才有）。被限流（429）冷却 Retry-After 秒（没有给就 60 秒）；余额 / 额度用完
 * （402、432、MCP {@code isError}）冷却 15 分钟；key 无效（401 / 403）不回退，直接把哪家 key 有问题交给模型告诉用户；
 * 用户在设置里点名的提供方只用它、不回退；都失败时把每家的原因交给模型。冷却和粘住只放内存，重启清空。
 *
 * <p>{@link #read} 是 web_fetch 后端直读不够时的回退：DeepSeek Fetch（填了 key）→ Parallel web_fetch → Firecrawl scrape，
 * 都不行再由调用方开 Chrome。设置为 {@code off} 时不调任何第三方，搜索直接返回「已关闭」，读取直接交给 Chrome。
 */
public final class WebSearch {

    /** 最多给模型几条结果。 */
    public static final int RESULTS = 8;
    /** 每条摘要最多几个字（Parallel 的摘录很长）。 */
    static final int DESCRIPTION_LIMIT = 600;
    /** 远程读取少于这么多字时算没读到。 */
    static final int READ_MIN = 300;
    static final Duration CACHE_TTL = Duration.ofMinutes(20);
    static final Duration RATE_COOLDOWN = Duration.ofSeconds(60);
    static final Duration QUOTA_COOLDOWN = Duration.ofMinutes(15);
    private static final int CACHE_SIZE = 200;
    /** 要填 key 才能用的。 */
    private static final Set<String> KEY_REQUIRED = Set.of("deepseek", "tavily", "zhipu", "brave");
    /** 所有搜索提供方。 */
    private static final List<String> KNOWN = List.of("deepseek", "exa", "parallel", "firecrawl", "tavily", "zhipu",
            "brave", "searxng", "duckduckgo");
    /** 会话粘住的一对免费提供方，按初始优先顺序。 */
    private static final List<String> STICKY_PAIR = List.of("parallel", "exa");

    public record Result(String title, String url, String description) {
    }

    /**
     * @param results  找到的结果（最多 {@link #RESULTS} 条）
     * @param provider 用的是哪一家；都失败时为 null
     * @param tried    每一家试过的情况（例如「parallel：被限流（HTTP 429）」）
     * @param badKey   某家 key 无效时的说明（此时不回退）；没有时为 null
     */
    public record Outcome(List<Result> results, String provider, List<String> tried, String badKey) {
    }

    /**
     * @param page     读到的内容；都没读到时为 null
     * @param provider 哪一家读到的
     * @param tried    每一家试过的情况
     */
    public record ReadOutcome(Page page, String provider, List<String> tried) {

        public record Page(String title, String text) {
        }
    }

    private record Cached(Outcome outcome, Instant at) {
    }

    private record Cool(Instant until, String reason) {
    }

    @FunctionalInterface
    private interface Call<T> {
        T run(String key) throws IOException, InterruptedException;
    }

    private final SearchProviders api = new SearchProviders();
    private final String searxngUrl;
    private final Supplier<String> setting;
    private final Function<String, Optional<String>> keys;
    private final Clock clock;
    private final Map<String, Cached> cache = new LinkedHashMap<>(16, 0.75f, true) {
        @Override
        protected boolean removeEldestEntry(Map.Entry<String, Cached> eldest) {
            return size() > CACHE_SIZE;
        }
    };
    private final Map<String, Cool> cooling = new ConcurrentHashMap<>();
    private final Map<String, String> sticky = new ConcurrentHashMap<>();

    /**
     * @param searxngUrl 本机 SearXNG 的地址；为空时没有这一家
     * @param setting    设置里选的提供方（{@code auto} / 某一家 / {@code off}），每次搜索前读
     * @param keys       提供方 → key（{@code storage/settings/.env}，再看进程环境变量）
     */
    public WebSearch(String searxngUrl, Supplier<String> setting, Function<String, Optional<String>> keys) {
        this(searxngUrl, setting, keys, Clock.systemUTC());
    }

    WebSearch(String searxngUrl, Supplier<String> setting, Function<String, Optional<String>> keys, Clock clock) {
        this.searxngUrl = searxngUrl == null ? "" : searxngUrl.strip();
        this.setting = setting == null ? () -> "auto" : setting;
        this.keys = keys == null ? name -> Optional.empty() : keys;
        this.clock = clock;
    }

    /** 设置里选的提供方；读不出时按 auto。 */
    public String mode() {
        try {
            String value = setting.get();
            return value == null || value.isBlank() ? "auto" : value.strip().toLowerCase(Locale.ROOT);
        } catch (RuntimeException e) {
            return "auto";
        }
    }

    /** 现在会用的提供方，按试的顺序（设置点名时只有那一家；关掉时为空）。 */
    public List<String> available() {
        String mode = mode();
        if ("off".equals(mode)) {
            return List.of();
        }
        return "auto".equals(mode) ? autoOrder("") : List.of(mode);
    }

    public Outcome search(String query) {
        return search(query, null, null);
    }

    /**
     * @param source  模型点名的提供方；设置里已经点名时以设置为准；为空或 {@code auto} 时按 auto 顺序
     * @param session 会话键（Parallel / Exa 粘住用）；可以为空
     */
    public Outcome search(String query, String source, String session) {
        String mode = mode();
        List<String> tried = new ArrayList<>();
        if ("off".equals(mode)) {
            tried.add("用户在 设置 → Web Search 里关掉了网页搜索");
            return new Outcome(List.of(), null, tried, null);
        }
        String asked = source == null || source.isBlank() ? "auto" : source.strip().toLowerCase(Locale.ROOT);
        String only = !"auto".equals(mode) ? mode : "auto".equals(asked) ? null : asked;
        String sessionKey = session == null ? "" : session;
        String text = query.strip();
        String cacheKey = (only == null ? "" : only + ":") + text.replaceAll("\\s+", " ").toLowerCase(Locale.ROOT);
        synchronized (cache) {
            Cached cached = cache.get(cacheKey);
            if (cached != null && cached.at().plus(CACHE_TTL).isAfter(clock.instant())) {
                return cached.outcome();
            }
        }
        List<String> order = only == null ? autoOrder(sessionKey) : List.of(only);
        for (String provider : order) {
            if (!KNOWN.contains(provider)) {
                tried.add(provider + "：没有这个提供方（可选：" + String.join("、", KNOWN) + "）");
                continue;
            }
            if (only == null) {
                String wait = coolingNote(provider);
                if (wait != null) {
                    tried.add(provider + "：" + wait);
                    continue;
                }
            }
            String key = keys.apply(provider).filter(value -> !value.isBlank()).orElse(null);
            if (KEY_REQUIRED.contains(provider) && key == null) {
                tried.add(provider + "：没有填 key（设置 → Web Search）");
                continue;
            }
            if ("searxng".equals(provider) && searxngUrl.isEmpty()) {
                tried.add("searxng：没有配置地址（application.yml 的 jobapply.search.searxng-url）");
                continue;
            }
            try {
                List<Result> results = trimmed(searchWith(provider, text, key));
                if (results.isEmpty()) {
                    tried.add(provider + "：没有结果");
                    continue;
                }
                if (STICKY_PAIR.contains(provider)) {
                    sticky.put(sessionKey, provider);
                }
                Outcome outcome = new Outcome(results, provider, tried, null);
                synchronized (cache) {
                    cache.put(cacheKey, new Cached(outcome, clock.instant()));
                }
                return outcome;
            } catch (SearchProviders.Failure failure) {
                String note = noteFailure(provider, failure);
                tried.add(provider + "：" + note);
                if (failure.kind == SearchProviders.Kind.BAD_KEY) {
                    return new Outcome(List.of(), null, tried, provider + " 的 key 无效或没有权限（" + failure.getMessage()
                            + "）。请用户到 设置 → Web Search 改正或清掉这个 key");
                }
            } catch (IOException | RuntimeException e) {
                tried.add(provider + "：" + (e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage()));
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                tried.add(provider + "：被中断");
                break;
            }
        }
        return new Outcome(List.of(), null, tried, null);
    }

    /**
     * 用第三方接口读一页（web_fetch 后端直读不够时）。网址检查由调用方先做。
     *
     */
    public ReadOutcome read(String url) {
        String mode = mode();
        List<String> tried = new ArrayList<>();
        if ("off".equals(mode)) {
            tried.add("设置里关掉了第三方搜索与读取");
            return new ReadOutcome(null, null, tried);
        }
        List<String> order = new ArrayList<>(List.of("deepseek", "parallel", "firecrawl"));
        if (order.remove(mode)) {
            order.addFirst(mode);
        }
        for (String provider : order) {
            String wait = coolingNote(provider);
            if (wait != null) {
                tried.add(provider + "：" + wait);
                continue;
            }
            String key = keys.apply(provider).filter(value -> !value.isBlank()).orElse(null);
            if ("deepseek".equals(provider) && key == null) {
                continue;
            }
            try {
                SearchProviders.Page page = switch (provider) {
                    case "deepseek" -> api.deepseekFetch(url, key);
                    case "parallel" -> api.parallelFetch(url, key);
                    default -> api.firecrawlScrape(url, key);
                };
                String text = page.text() == null ? "" : page.text().strip();
                if (text.length() < READ_MIN) {
                    tried.add(provider + "：内容太少（" + text.length() + " 字）");
                    continue;
                }
                return new ReadOutcome(new ReadOutcome.Page(page.title(), text), provider, tried);
            } catch (SearchProviders.Failure failure) {
                String note = noteFailure(provider, failure);
                tried.add(provider + "：" + (failure.kind == SearchProviders.Kind.BAD_KEY
                        ? "key 无效或没有权限（" + note + "），请用户到 设置 → Web Search 改正" : note));
            } catch (IOException | RuntimeException e) {
                tried.add(provider + "：" + (e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage()));
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                tried.add(provider + "：被中断");
                break;
            }
        }
        return new ReadOutcome(null, null, tried);
    }

    private List<Result> searchWith(String provider, String query, String key) throws IOException, InterruptedException {
        return switch (provider) {
            case "deepseek" -> api.deepseek(query, key);
            case "exa" -> api.exa(query, key);
            case "parallel" -> api.parallel(query, key);
            case "firecrawl" -> api.firecrawl(query, key);
            case "tavily" -> api.tavily(query, key);
            case "zhipu" -> api.zhipu(query, key);
            case "brave" -> api.brave(query, key);
            case "searxng" -> api.searxng(searxngUrl, query);
            default -> api.duckDuckGo(query);
        };
    }

    /** auto 顺序（见类说明）；要 key 的没填就不列。 */
    private List<String> autoOrder(String session) {
        List<String> order = new ArrayList<>();
        if (hasKey("deepseek")) {
            order.add("deepseek");
        }
        String first = sticky.getOrDefault(session, STICKY_PAIR.getFirst());
        order.add(first);
        STICKY_PAIR.stream().filter(name -> !name.equals(first)).forEach(order::add);
        order.add("firecrawl");
        for (String keyed : List.of("tavily", "zhipu", "brave")) {
            if (hasKey(keyed)) {
                order.add(keyed);
            }
        }
        order.add("duckduckgo");
        if (!searxngUrl.isEmpty()) {
            order.add("searxng");
        }
        return order;
    }

    private boolean hasKey(String provider) {
        try {
            return keys.apply(provider).filter(value -> !value.isBlank()).isPresent();
        } catch (RuntimeException e) {
            return false;
        }
    }

    /** 记下冷却，返回给模型看的原因。 */
    private String noteFailure(String provider, SearchProviders.Failure failure) {
        Duration cool = switch (failure.kind) {
            case RATE_LIMITED -> failure.retryAfter != null ? failure.retryAfter : RATE_COOLDOWN;
            case QUOTA -> QUOTA_COOLDOWN;
            default -> null;
        };
        if (cool == null) {
            return failure.getMessage();
        }
        cooling.put(provider, new Cool(clock.instant().plus(cool), failure.getMessage()));
        return failure.getMessage() + "，先歇 " + cool.toSeconds() + " 秒";
    }

    private String coolingNote(String provider) {
        Cool cool = cooling.get(provider);
        if (cool == null) {
            return null;
        }
        long left = Duration.between(clock.instant(), cool.until()).toSeconds();
        if (left <= 0) {
            cooling.remove(provider, cool);
            return null;
        }
        return "冷却中（还要 " + left + " 秒；上次：" + cool.reason() + "）";
    }

    private static List<Result> trimmed(List<Result> results) {
        List<Result> out = new ArrayList<>();
        for (Result r : results) {
            if (r.url() == null || r.url().isBlank()) {
                continue;
            }
            String description = r.description() == null ? "" : r.description().replaceAll("\\s+", " ").strip();
            if (description.length() > DESCRIPTION_LIMIT) {
                description = description.substring(0, DESCRIPTION_LIMIT) + "…";
            }
            out.add(new Result(r.title() == null ? "" : r.title().strip(), r.url().strip(), description));
            if (out.size() >= RESULTS) {
                break;
            }
        }
        return out;
    }
}
