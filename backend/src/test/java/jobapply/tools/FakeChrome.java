package jobapply.tools;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.BooleanSupplier;

/** 只模拟内存中的目标页和帧编号，供两种投递模式的隔离验证使用。 */
final class FakeChrome implements ChromeDriver {
    final List<String> actions = new ArrayList<>();
    private final List<Tab> tabs = new ArrayList<>();
    private final String snapshot;
    private boolean alive;
    private int lastId;
    int starts;

    FakeChrome(String snapshot) {
        this.snapshot = snapshot;
    }

    BrowserLaunch launch() {
        return new BrowserLaunch(Duration.ofSeconds(5), () -> {
            starts++;
            alive = true;
            return this;
        });
    }

    @Override public boolean alive() { return alive; }
    @Override public void close() { alive = false; }
    @Override public List<Tab> tabs() { return List.copyOf(tabs); }
    @Override public void activate(String id) { throw new AssertionError("后台操作不应切换前台页"); }
    @Override public void closeTab(String id) { tabs.removeIf(tab -> tab.id().equals(id)); }

    @Override
    public String create(String url) {
        String id = "tab-" + ++lastId;
        tabs.add(new Tab(id, url, "Backend Engineer", null));
        return id;
    }

    @Override
    public ChromePage attach(String id) {
        Tab tab = tabs.stream().filter(t -> t.id().equals(id)).findFirst().orElseThrow();
        return new ChromePage() {
            @Override public void close() {}
            @Override public PageSnapshot snapshot() { return new PageSnapshot(tab.url(), tab.title(), snapshot, ""); }
            @Override public Map<String, Map<String, Object>> inspect(List<String> refs) { return Map.of(); }
            @Override public String find(Map<String, Object> args) { return ChromeView.find(snapshot(), args); }

            @Override
            public boolean act(String tool, Map<String, Object> args, BooleanSupplier stop) {
                throw new AssertionError("视觉动作不应转成 " + tool);
            }

            @Override
            public BrowserSession.Frame visual(Map<String, Object> args, BooleanSupplier stop) {
                actions.add(id + "/" + args.get("action"));
                return new BrowserSession.Frame("frame-" + actions.size(), 80, 80, new byte[]{1});
            }
        };
    }
}
