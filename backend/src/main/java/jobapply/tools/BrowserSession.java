package jobapply.tools;

import java.util.List;
import java.util.Map;
import java.util.concurrent.locks.ReentrantReadWriteLock;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Supplier;
import jobapply.harness.policies.BrowserToolPolicy;

/** 只有当前选中的驱动能连接 Chrome。投递从组装工具到循环退出，始终使用同一个驱动。 */
public final class BrowserSession implements AutoCloseable {

    /** 认不出正在用的那一页时给模型的话。 */
    static final String LOST = "找不到你正在用的标签页（可能被关掉了）。可以用 browser_tabs list 看一下你还开着的页再 select；"
            + "也可以用 browser_navigate 重新打开要用的网址（系统会新开一个标签页）";

    /**
     * 一个标签页（本次连接的页编号、标题、网址）。
     *
     * @param inUse  这个使用者现在正在用的那一页（界面的列表里总是 false）
     * @param yours  这个使用者新开的、点击弹出的或者用户转交给它的（界面的列表里总是 false）
     * @param others 别的使用者（别的申请、调研）记下的页（界面的列表里总是 false）
     */
    public record TabInfo(int index, String title, String url, boolean inUse, boolean yours, boolean others) {
    }

    /** 本次工具调用的内存画面，不进快照、日志或报告。{@code id} 为 null 时表示只读概览图（不可直接点击）。 */
    record Frame(String id, int width, int height, byte[] jpeg, String note) {
        Frame(String id, int width, int height, byte[] jpeg) {
            this(id, width, height, jpeg, null);
        }
    }

    record Observation(PageSnapshot page, Frame frame) {
    }

    /** 使用者停下时怎么收拾它的标签页（{@link #leave}）。用户转交的、它切过去用的用户自己的页从不关。 */
    public enum Leave {
        /** 等用户回复、出错停下：页都留着。 */
        KEEP_ALL,
        /** 停在提交前等用户审阅：留下正在用的那页（填好的表），自己开的别的页（弹窗、多开的页）关掉。 */
        KEEP_CURRENT,
        /** 一次调研做完、申请彻底结束：自己开的页都关掉。 */
        CLOSE_ALL
    }

    /** 用户要转交的标签页已经不在、网址变了，或者别的使用者正在用：没有转交（接口 409）。 */
    public static final class HandoverRefused extends RuntimeException {

        HandoverRefused(String message) {
            super(message);
        }
    }

    /** 这个使用者还没有正在用的标签页，或者那一页认不出了：这次没有操作，说明交给模型。 */
    public static final class TabLost extends IllegalStateException {

        TabLost(String message) {
            super(message);
        }
    }

    private final BrowserLaunch chrome;
    private final Supplier<PlaywrightLaunch> playwright;
    private final Supplier<Map<String, String>> secrets;
    private final ReentrantReadWriteLock mode = new ReentrantReadWriteLock();
    private volatile BrowserEngine engine;
    private Consumer<BrowserState> listener = ignored -> {};

    /** 单驱动入口供既有测试与手动检查使用。 */
    public BrowserSession(PlaywrightLaunch launch) {
        this(launch, Map::of);
    }

    public BrowserSession(PlaywrightLaunch launch, Supplier<Map<String, String>> secrets) {
        this(null, () -> launch, secrets, false);
    }

    public BrowserSession(BrowserLaunch chrome) {
        this(chrome, Map::of);
    }

    public BrowserSession(BrowserLaunch chrome, Supplier<Map<String, String>> secrets) {
        this(chrome, null, secrets, true);
    }

    public BrowserSession(BrowserLaunch chrome, Supplier<PlaywrightLaunch> playwright,
                          Supplier<Map<String, String>> secrets, boolean enabled) {
        this.chrome = chrome;
        this.playwright = playwright;
        this.secrets = secrets;
        this.engine = create(enabled);
    }

    private BrowserEngine create(boolean enabled) {
        return enabled ? new ChromeSession(chrome, secrets) : new PlaywrightSession(playwright, secrets);
    }

    public boolean computerUseEnabled() {
        return engine instanceof ChromeSession;
    }

    /** 写入失败保留原模式。切换后丢弃全部旧会话和引用，用户的 Chrome 标签页保持打开。 */
    public boolean switchComputerUse(boolean enabled, Runnable save) {
        if (!mode.writeLock().tryLock()) {
            return false;
        }
        try {
            if (enabled != computerUseEnabled()) {
                BrowserEngine old = engine;
                BrowserEngine next = create(enabled);
                save.run();
                old.onChange(ignored -> {});
                engine = next;
                next.onChange(listener);
                try {
                    old.close();
                } finally {
                    listener.accept(next.state());
                }
            }
            return true;
        } finally {
            mode.writeLock().unlock();
        }
    }

    /** 不同投递可并行。即使当前正在等模型，也不能把已有页面引用交给另一种驱动。 */
    public <T> T duringApplication(Supplier<T> run) {
        mode.readLock().lock();
        try {
            return run.get();
        } finally {
            mode.readLock().unlock();
        }
    }

    private <T> T use(Function<BrowserEngine, T> action) {
        return duringApplication(() -> action.apply(engine));
    }

    private void perform(Consumer<BrowserEngine> action) {
        use(driver -> {
            action.accept(driver);
            return null;
        });
    }

    public PageSnapshot open(String url, String owner) {
        return use(driver -> driver.open(url, owner));
    }

    public PageSnapshot snapshot(String owner) {
        return use(driver -> driver.snapshot(owner));
    }

    public PageSnapshot act(String owner, String tool, Map<String, Object> args, BrowserToolPolicy.Context context) {
        return act(owner, tool, args, context, () -> false);
    }

    public PageSnapshot act(String owner, String tool, Map<String, Object> args, BrowserToolPolicy.Context context,
                            BooleanSupplier stopped) {
        return use(driver -> driver.act(owner, tool, args, context, stopped));
    }

    Observation visual(String owner, Map<String, Object> args, BrowserToolPolicy.Context context,
                       BooleanSupplier stopped) {
        return use(driver -> driver.visual(owner, args, context, stopped));
    }

    public String find(String owner, Map<String, Object> args, BrowserToolPolicy.Context context) {
        return use(driver -> driver.find(owner, args, context));
    }

    public String takeNotice(String owner) {
        return use(driver -> driver.takeNotice(owner));
    }

    public boolean takeReadBack(String owner) {
        return use(driver -> driver.takeReadBack(owner));
    }

    public Map<String, String> cannotFill(String owner, Map<String, String> fields) {
        return use(driver -> driver.cannotFill(owner, fields));
    }

    public List<TabInfo> tabs(String owner) {
        return use(driver -> driver.tabs(owner));
    }

    public PageSnapshot select(String owner, int index) {
        return use(driver -> driver.select(owner, index));
    }

    public List<TabInfo> unowned() {
        return use(BrowserEngine::unowned);
    }

    public TabInfo handOver(String owner, int index, String url) {
        return use(driver -> driver.handOver(owner, index, url));
    }

    public TabInfo takeHandover(String owner) {
        return use(driver -> driver.takeHandover(owner));
    }

    public boolean ownsTab(String owner) {
        return use(driver -> driver.ownsTab(owner));
    }

    public void leave(String owner, Leave keep) {
        perform(driver -> driver.leave(owner, keep));
    }

    public void release(String owner) {
        perform(driver -> driver.release(owner));
    }

    public List<String> openForUser(List<String> urls) {
        return use(driver -> driver.openForUser(urls));
    }

    public String showForUser(String url) {
        return use(driver -> driver.showForUser(url));
    }

    public BrowserState reconnect() {
        return use(BrowserEngine::reconnect);
    }

    public void ensureConnected() {
        perform(BrowserEngine::ensureConnected);
    }

    public void retryOnNextUse() {
        perform(BrowserEngine::retryOnNextUse);
    }

    public BrowserState state() {
        return engine.state();
    }

    public void onChange(Consumer<BrowserState> listener) {
        mode.writeLock().lock();
        try {
            this.listener = listener == null ? ignored -> {} : listener;
            engine.onChange(this.listener);
        } finally {
            mode.writeLock().unlock();
        }
    }

    public boolean isConnected() {
        return state().connected();
    }

    @Override
    public void close() {
        mode.writeLock().lock();
        try {
            engine.close();
        } finally {
            mode.writeLock().unlock();
        }
    }
}
