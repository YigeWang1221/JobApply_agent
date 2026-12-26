package jobapply.tools;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.BooleanSupplier;
import jobapply.harness.policies.BrowserToolPolicy;

/** 轻量内存 Chrome 替身，仅用于守底线的并发防串页、C 级占位符与驱动隔离验证。 */
public final class FakeChrome implements ChromeDriver {

    public final List<String> actions = new ArrayList<>();
    public final List<Map<String, Object>> typed = new ArrayList<>();
    private final List<Tab> tabs = new ArrayList<>();
    private final String snapshot;
    private boolean alive;
    private int lastId;
    public int starts;

    public FakeChrome(String snapshot) {
        this.snapshot = snapshot;
    }

    public static String jobPageSnapshot(String company) {
        return """
                - heading "%s 校园招聘" [level=1] [ref=e1]
                - textbox "姓名" [ref=e2]
                - textbox "身份证号" [ref=e4]
                - textbox "工作授权" [ref=e5]
                - textbox "期望薪资（月薪，元）" [ref=e8]
                - button "保存草稿" [ref=e9]""".formatted(company);
    }

    public BrowserLaunch launch() {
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
                if (BrowserToolPolicy.TYPE.equals(tool)) {
                    typed.add(Map.copyOf(args));
                    return true;
                }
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
