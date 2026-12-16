package jobapply.tools;

import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;
import java.util.function.Function;
import java.util.function.Supplier;
import jobapply.harness.policies.BrowserToolPolicy;
import jobapply.harness.policies.SnapshotRedactor;
import jobapply.tools.BrowserSession.Frame;
import jobapply.tools.BrowserSession.HandoverRefused;
import jobapply.tools.BrowserSession.Leave;
import jobapply.tools.BrowserSession.Observation;
import jobapply.tools.BrowserSession.TabInfo;
import jobapply.tools.BrowserSession.TabLost;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * 全应用共用一条 Chrome 连接。每个任务直接绑定目标页，按任务串行、跨任务并行。
 * 连接断开后同时丢弃这一代的页、帧和控件引用。只自动重连一次，绝不重发输入。
 */
final class ChromeSession extends AbstractBrowserEngine {

    private static final Logger log = LoggerFactory.getLogger(ChromeSession.class);

    /** Chrome 返回的列表会重排。已显示给用户的编号永远指向原来的 targetId。 */
    static final class Connection {
        final ChromeDriver driver;
        final Map<String, String> claims = new ConcurrentHashMap<>();
        final Map<String, ChromeOwner> owners = new ConcurrentHashMap<>();
        private final Map<String, Integer> numbers = new ConcurrentHashMap<>();
        private final AtomicInteger next;

        Connection(ChromeDriver driver, AtomicInteger next) {
            this.driver = driver;
            this.next = next;
        }

        List<ChromeDriver.Tab> tabs() {
            List<ChromeDriver.Tab> tabs = driver.tabs();
            for (var tab : tabs) {
                numbers.computeIfAbsent(tab.id(), ignored -> next.getAndIncrement());
            }
            return tabs;
        }

        ChromeDriver.Tab tab(int index) {
            return tabs().stream().filter(t -> numbers.get(t.id()) == index).findFirst().orElse(null);
        }

        TabInfo info(ChromeDriver.Tab tab, String owner, String current) {
            String claimed = claims.get(tab.id());
            return new TabInfo(numbers.get(tab.id()), tab.title(), tab.url(), tab.id().equals(current),
                    claimed != null && claimed.equals(owner), claimed != null && !claimed.equals(owner));
        }
    }

    private final BrowserLaunch launch;
    private final AtomicInteger nextNumber = new AtomicInteger();
    private volatile Connection connection;

    ChromeSession(BrowserLaunch launch, Supplier<Map<String, String>> secrets) {
        super(secrets);
        this.launch = launch;
    }

    @Override
    public PageSnapshot open(String url, String owner) {
        return masked(with(owner, page -> page.open(url)));
    }

    @Override
    public PageSnapshot snapshot(String owner) {
        if (!ownsTab(owner)) {
            throw new TabLost("还没有你在用的标签页，不能取快照");
        }
        return masked(with(owner, ChromeOwner::snapshot));
    }

    @Override
    public PageSnapshot act(String owner, String tool, Map<String, Object> args, BrowserToolPolicy.Context context,
                            BooleanSupplier stopped) {
        BrowserToolPolicy.check(tool, args, context);
        return masked(with(owner, page -> page.act(tool, args, stopped)));
    }

    /** 整个操作在目标页锁内完成。已知敏感值在内存中按矩形遮蔽后交付画面，快照文本同步替换为占位符。 */
    @Override
    public Observation visual(String owner, Map<String, Object> args, BrowserToolPolicy.Context context,
                              BooleanSupplier stopped) {
        BrowserToolPolicy.check(BrowserToolPolicy.VISUAL, args, context);
        return with(owner, page -> {
            Map<String, String> known = knownSecrets();
            Observation seen = page.visual(args, stopped, known);
            PageSnapshot safe = SnapshotRedactor.withoutValues(seen.page(), known);
            Frame frame = seen.frame();
            page.observed(frame);
            return new Observation(safe, frame, seen.receipt());
        });
    }

    @Override
    public String find(String owner, Map<String, Object> args, BrowserToolPolicy.Context context) {
        BrowserToolPolicy.check(BrowserToolPolicy.FIND, args, context);
        return maskedText(with(owner, page -> page.find(args)));
    }

    @Override
    public String takeNotice(String owner) {
        return maskedText(local(owner, ChromeOwner::takeNotice, null));
    }

    @Override
    public boolean takeReadBack(String owner) {
        return local(owner, ChromeOwner::takeReadBack, false);
    }

    @Override
    protected Map<String, Map<String, Object>> inspectFields(String owner, List<String> refs) {
        return with(owner, page -> page.inspect(refs));
    }

    @Override
    public List<TabInfo> tabs(String owner) {
        return with(owner, ChromeOwner::tabs);
    }

    @Override
    public PageSnapshot select(String owner, int index) {
        return masked(with(owner, page -> page.select(index)));
    }

    @Override
    public List<TabInfo> unowned() {
        return use(connected(), c -> c.tabs().stream().filter(tab -> !c.claims.containsKey(tab.id()))
                .map(tab -> c.info(tab, null, null)).toList());
    }

    @Override
    public TabInfo handOver(String owner, int index, String url) {
        Connection current = connected();
        return use(current, c -> {
            ChromeDriver.Tab tab = c.tab(index);
            if (tab == null || !tab.url().equals(url)) {
                throw new HandoverRefused("标签页已经关闭或网址变了，请刷新后重新选择");
            }
            return owned(c, owner, page -> page.handOver(tab));
        });
    }

    @Override
    public TabInfo takeHandover(String owner) {
        return local(owner, ChromeOwner::takeHandover, null);
    }

    @Override
    public boolean ownsTab(String owner) {
        return local(owner, ChromeOwner::ownsTab, false);
    }

    /** 只解绑已有连接，收尾不能发起新的连接请求。 */
    @Override
    public void leave(String owner, Leave keep) {
        Connection current = connection;
        if (current == null || owner == null || !current.owners.containsKey(owner)) {
            return;
        }
        try {
            use(current, c -> owned(c, owner, page -> {
                page.leave(keep);
                return null;
            }));
        } catch (BrowserException | TabLost e) {
            log.warn("收尾时未能完整释放 Chrome 标签页：{}", e.getClass().getSimpleName());
        }
    }

    @Override
    public void release(String owner) {
        Connection current = connection;
        leave(owner, Leave.CLOSE_ALL);
        if (current != null && owner != null) {
            current.owners.remove(owner);
            current.claims.values().removeIf(owner::equals);
        }
    }

    /** 给用户本人开页，不记到任务名下。一个站点只开一次。 */
    @Override
    public List<String> openForUser(List<String> urls) {
        return use(connected(), c -> openDistinctSites(
                c.tabs().stream().map(ChromeDriver.Tab::url).toList(),
                urls,
                url -> c.driver.activate(c.driver.create(url))));
    }

    /** 用户主动点「去 Chrome」时才切到前台。 */
    @Override
    public String showForUser(String url) {
        return use(connected(), c -> showSiteTarget(
                c.tabs().stream().filter(t -> !c.claims.containsKey(t.id())).toList(),
                url, ChromeDriver.Tab::url,
                tab -> c.driver.activate(tab.id()),
                u -> c.driver.activate(c.driver.create(u))));
    }

    private <T> T local(String owner, Function<ChromeOwner, T> action, T empty) {
        Connection current = connection;
        ChromeOwner page = current == null || owner == null ? null : current.owners.get(owner);
        if (page == null) {
            return empty;
        }
        synchronized (page) {
            return current == connection ? action.apply(page) : empty;
        }
    }

    private <T> T with(String owner, Function<ChromeOwner, T> action) {
        return use(connected(), c -> owned(c, owner, action));
    }

    private <T> T owned(Connection current, String owner, Function<ChromeOwner, T> action) {
        ChromeOwner page = current.owners.computeIfAbsent(owner, id -> new ChromeOwner(current, id));
        synchronized (page) {
            if (current != connection) {
                throw new BrowserException.Disconnected("Chrome 已重新连接，请重新观察");
            }
            try {
                return action.apply(page);
            } catch (TabLost lost) {
                page.lost();
                throw lost;
            }
        }
    }

    private <T> T use(Connection current, Function<Connection, T> action) {
        try {
            T result = action.apply(current);
            if (state.stalled()) {
                mark(current, BrowserState.CONNECTED, null);
            }
            return result;
        } catch (BrowserException.Disconnected e) {
            mark(current, BrowserState.DISCONNECTED, e.getMessage());
            throw e;
        } catch (BrowserException.Stalled e) {
            mark(current, BrowserState.STALLED, e.getMessage());
            throw e;
        } catch (BrowserException.ToolFailed e) {
            throw maskedError(e);
        }
    }

    @Override
    public BrowserState reconnect() {
        Connection current = connection;
        if (current != null && state.connected() && current.driver.alive()) {
            return state;
        }
        if (current != null) {
            try {
                current.tabs();
                mark(current, BrowserState.CONNECTED, null);
                return state;
            } catch (BrowserException e) {
                mark(current, BrowserState.DISCONNECTED, "Chrome 没有响应，正在重新连接");
            }
        }
        retryLeft = true;
        try {
            ensureConnected();
        } catch (BrowserException e) {
            // 具体原因已经写入连接状态，界面通过状态显示并提供重连。
        }
        return state;
    }

    @Override
    public void ensureConnected() {
        connected();
    }

    private synchronized Connection connected() {
        if (connection != null) {
            if (connection.driver.alive()) {
                return connection;
            }
            mark(connection, BrowserState.DISCONNECTED, "Chrome 连接已断开");
        }
        boolean retrying = state.disconnected();
        if (retrying && !retryLeft) {
            throw waitingForReconnect();
        }
        moveTo(BrowserState.CONNECTING, null, state.generation());
        ChromeDriver driver = null;
        try {
            driver = launch.connect();
            Connection current = new Connection(driver, nextNumber);
            current.tabs();
            connection = current;
            moveTo(BrowserState.CONNECTED, null, state.generation() + 1);
            return current;
        } catch (RuntimeException e) {
            if (driver != null) {
                driver.close();
            }
            retryLeft = !retrying;
            String reason = e instanceof BrowserException.Stalled
                    ? "等待 Chrome 允许连接超时，请在 Chrome 中确认后重试"
                    : e instanceof BrowserException ? maskedText(e.getMessage()) : "请检查 Chrome 的远程调试设置";
            moveTo(BrowserState.DISCONNECTED, reason, state.generation());
            throw new BrowserException.Disconnected("连不上 Chrome：" + reason);
        }
    }

    private synchronized void mark(Connection current, String next, String reason) {
        if (current != connection) {
            return;
        }
        if (BrowserState.DISCONNECTED.equals(next)) {
            connection = null;
            retryLeft = true;
            current.driver.close();
        }
        moveTo(next, reason, state.generation());
    }

    @Override
    public synchronized void close() {
        Connection current = connection;
        connection = null;
        if (current != null) {
            current.driver.close();
        }
        moveTo(BrowserState.NOT_CONNECTED, null, state.generation());
    }
}
