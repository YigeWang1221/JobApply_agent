package jobapply.tools;

import java.time.Clock;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Supplier;
import jobapply.harness.policies.BrowserToolPolicy;
import jobapply.harness.policies.SnapshotRedactor;
import jobapply.tools.BrowserSession.TabLost;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * {@link BrowserEngine} 的公共基类：统一维护连接状态与监听、personal.env 敏感值脱敏、
 * 填写前不可填字段检查模板，以及给用户开页/切页的站点去重与匹配规则。
 */
abstract class AbstractBrowserEngine implements BrowserEngine {

    private static final Logger log = LoggerFactory.getLogger(AbstractBrowserEngine.class);

    /** personal.env 里的真实值：交出去的快照、查找结果和报错里出现时换回占位符。 */
    protected final Supplier<Map<String, String>> secrets;
    protected final Clock clock;
    /** 连接状态（{@link BrowserState}）；读不拿锁。 */
    protected volatile BrowserState state;
    /** {@code disconnected} 时还能不能自动再连一次。 */
    protected volatile boolean retryLeft = true;
    private volatile Consumer<BrowserState> listener = ignored -> {
    };

    protected AbstractBrowserEngine(Supplier<Map<String, String>> secrets) {
        this.secrets = secrets == null ? Map::of : secrets;
        this.clock = Clock.systemUTC();
        this.state = new BrowserState(BrowserState.NOT_CONNECTED, null, clock.instant(), 0);
    }

    /** 现在的连接状态（不拿锁）。 */
    @Override
    public final BrowserState state() {
        return state;
    }

    /** 状态每次变化时通知 {@code listener}（不要在里面用浏览器）。 */
    @Override
    public final void onChange(Consumer<BrowserState> listener) {
        this.listener = listener == null ? ignored -> {
        } : listener;
    }

    /** 仅在已断开时恢复一次自动重连机会；连接正常时什么都不做。 */
    @Override
    public final void retryOnNextUse() {
        if (state.disconnected()) {
            retryLeft = true;
        }
    }

    protected final void moveTo(String next, String reason, int generation) {
        BrowserState changed = new BrowserState(next, reason, clock.instant(), generation);
        state = changed;
        try {
            listener.accept(changed);
        } catch (RuntimeException e) {
            log.warn("浏览器状态通知出错：{}", e.getClass().getSimpleName());
        }
    }

    protected final BrowserException.Disconnected waitingForReconnect() {
        return new BrowserException.Disconnected("还没有重新连上，上次的原因：" + state.reason()
                + "。用户发下一条消息或点「重新连接」时会再连");
    }

    protected final Map<String, String> knownSecrets() {
        Map<String, String> known = secrets.get();
        return known == null ? Map.of() : known;
    }

    protected final PageSnapshot masked(PageSnapshot page) {
        return SnapshotRedactor.withoutValues(page, knownSecrets());
    }

    protected final String maskedText(String text) {
        return text == null ? null : SnapshotRedactor.withoutValues(text, knownSecrets());
    }

    protected final BrowserException.ToolFailed maskedError(BrowserException.ToolFailed e) {
        return new BrowserException.ToolFailed(maskedText(e.getMessage()),
                e.options().stream().map(this::maskedText).toList(), e.needDay());
    }

    /**
     * 填写之前的只读预检：返回键入 / 填写不会生效的 ref → 原因。
     * 检查本身出错或还没有标签页时返回空（由实际操作报错）；连接断开、卡住照常抛出。
     */
    @Override
    public final Map<String, String> cannotFill(String owner, Map<String, String> fields) {
        if (fields == null || fields.isEmpty() || !ownsTab(owner)) {
            return Map.of();
        }
        Map<String, Map<String, Object>> found;
        try {
            found = inspectFields(owner, List.copyOf(fields.keySet()));
        } catch (BrowserException.ToolFailed | TabLost e) {
            return Map.of();
        }
        if (found == null || found.isEmpty()) {
            return Map.of();
        }
        Map<String, String> out = new LinkedHashMap<>();
        fields.forEach((ref, type) -> {
            String reason = BrowserTools.cannotFill(found.get(ref), type);
            if (reason != null) {
                out.put(ref, maskedText(reason));
            }
        });
        return out;
    }

    /** 读取指定 ref 的控件属性，供 {@link #cannotFill} 预检使用。 */
    protected abstract Map<String, Map<String, Object>> inspectFields(String owner, List<String> refs);

    /** 给用户按站点去重开页：Chrome 里已开着同站点的页就跳过，单页失败只记警告。 */
    protected final List<String> openDistinctSites(List<String> existingUrls, List<String> urls,
                                                   Consumer<String> openUrl) {
        Set<String> sites = new HashSet<>();
        for (String existing : existingUrls) {
            sites.add(BrowserToolPolicy.siteOf(existing));
        }
        List<String> opened = new ArrayList<>();
        for (String url : urls) {
            String site = BrowserToolPolicy.siteOf(url);
            if (site == null || !sites.add(site)) {
                continue;
            }
            try {
                openUrl.accept(url);
                opened.add(url);
            } catch (BrowserException.ToolFailed e) {
                log.warn("未能为用户打开门户页：{}", e.getClass().getSimpleName());
            }
        }
        return opened;
    }

    /** 在未认领标签页中按网址找目标：完全同址优先，其次同站点首个；都未命中返回 null。 */
    protected static <T> T selectSiteTarget(List<T> free, String url, Function<T, String> urlOf) {
        String site = BrowserToolPolicy.siteOf(url);
        return free.stream().filter(tab -> url != null && url.equals(urlOf.apply(tab))).findFirst()
                .or(() -> site == null ? Optional.empty() : free.stream()
                        .filter(tab -> site.equals(BrowserToolPolicy.siteOf(urlOf.apply(tab)))).findFirst())
                .orElse(null);
    }

    /** 切到匹配的未认领标签页，或新开一页；返回最终展示页的网址。 */
    protected final <T> String showSiteTarget(List<T> free, String url, Function<T, String> urlOf,
                                              Consumer<T> activate, Consumer<String> openNew) {
        T target = selectSiteTarget(free, url, urlOf);
        if (target == null) {
            openNew.accept(url);
            return url;
        }
        activate.accept(target);
        return urlOf.apply(target);
    }
}
