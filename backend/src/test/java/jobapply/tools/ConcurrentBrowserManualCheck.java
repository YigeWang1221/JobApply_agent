package jobapply.tools;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.assertj.core.api.Assertions.assertThat;

import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import jobapply.config.BrowserProperties;
import jobapply.harness.policies.BrowserToolPolicy;
import org.junit.jupiter.api.Test;
import org.springframework.boot.context.config.ConfigDataEnvironmentPostProcessor;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.core.env.StandardEnvironment;

/**
 * 两个 Worker 共用一条 Chrome Computer Use 连接。手动启用日常 Chrome 的远程调试并同意连接。
 * 只操作本机夹具，测试结束关闭自己创建的标签页。{@code mvn verify} 不跑它。
 * <pre>
 * mvn -B test -Dtest=ConcurrentBrowserManualCheck -Dsurefire.failIfNoSpecifiedTests=false
 * </pre>
 */
class ConcurrentBrowserManualCheck {

    /** 一行结果：场景、谁、做什么、相对开始的毫秒、通过没有、说明。 */
    private record Row(String scenario, String owner, String action, long start, long end, boolean ok, String detail) {
    }

    private final List<Row> rows = new CopyOnWriteArrayList<>();
    private long t0;
    private String base;
    private ChromeDriver chrome;
    private int connections;

    @Test
    void twoWorkersOnOneRealChrome() throws Exception {
        StandardEnvironment environment = new StandardEnvironment();
        ConfigDataEnvironmentPostProcessor.applyTo(environment);
        BrowserLaunch endpoint = Binder.get(environment).bind("jobapply.browser", BrowserProperties.class).get().toLaunch();
        // 用户打开第三页、手动关页也复用同一条连接，以目标 ID 操作测试页。
        BrowserLaunch launch = new BrowserLaunch(endpoint.callTimeout(), () -> {
            chrome = endpoint.connect();
            connections++;
            return chrome;
        });
        HttpServer pages = fixtureServer();
        base = "http://127.0.0.1:" + pages.getAddress().getPort();
        try (BrowserSession session = new BrowserSession(launch)) {
            t0 = System.currentTimeMillis();
            try (ExecutorService pool = Executors.newFixedThreadPool(4)) {
                run(session, pool);
            } catch (Exception e) {
                rows.add(new Row("中断", "-", "矩阵没跑完", now(), now(), false, rootMessage(e)));
            } finally {
                List.of("A", "B", "C", "D", "E", "F").forEach(session::release);
            }
        } finally {
            pages.stop(0);
        }
        System.out.println("\n==== Chrome Computer Use 并发检查（日常 Chrome，本机夹具页） ====");
        System.out.println("场景 | 谁 | 动作 | 开始–结束 ms | 结果 | 说明");
        rows.forEach(r -> System.out.printf("%s | %s | %s | %d–%d | %s | %s%n", r.scenario(), r.owner(), r.action(),
                r.start(), r.end(), r.ok() ? "通过" : "不通过", r.detail()));
        long failed = rows.stream().filter(r -> !r.ok()).count();
        assertThat(failed).as("未通过的并发检查").isZero();
    }

    private void run(BrowserSession session, ExecutorService pool) throws Exception {
        session.reconnect();
        check("0 连接", "-", "建立共享连接", session.isConnected(), "状态 " + session.state().state());
        if (!session.isConnected()) {
            throw new IllegalStateException(session.state().reason());
        }
        long generation = session.state().generation();

        // 1. 同时开页、同时填写、同时取快照、同时点击
        both("1 同时", pool, "open",
                o -> session.open(base + "/form?n=" + o, o),
                (o, p) -> p.title().equals(o));
        both("1 同时", pool, "computer_use 观察、移动、再观察",
                o -> moveInFrame(session, o), (o, p) -> p.title().equals(o));
        both("1 同时", pool, "type",
                o -> session.act(o, BrowserToolPolicy.TYPE, Map.of("target", ref(session.snapshot(o), "textbox", "Name"),
                        "element", "Name", "text", "value-" + o), model(o, session)),
                (o, p) -> p.snapshot().contains("value-" + o) && !p.snapshot().contains("value-" + other(o)));
        both("1 同时", pool, "snapshot", session::snapshot, (o, p) -> p.title().equals(o));
        both("1 同时", pool, "click Go",
                o -> click(session, o, "button", "Go"),
                (o, p) -> p.snapshot().contains("clicked 1") && p.title().equals(o));

        // 2. A 被重定向（同站换网址）时 B 在填写
        Future<PageSnapshot> redirect = pool.submit(() -> timed("2 重定向", "A", "click Redirect",
                () -> click(session, "A", "button", "Redirect")));
        Future<PageSnapshot> typing = pool.submit(() -> timed("2 重定向", "B", "type",
                () -> session.act("B", BrowserToolPolicy.TYPE, Map.of("target", ref(session.snapshot("B"), "textbox", "Name"),
                        "element", "Name", "text", "during-redirect"), model("B", session))));
        redirect.get();
        PageSnapshot bTyped = typing.get();
        Thread.sleep(500);
        PageSnapshot aAfter = session.snapshot("A");
        check("2 重定向", "A", "redirect 后快照", aAfter.title().equals("A-step2") && session.ownsTab("A"),
                aAfter.url() + "；说明：" + session.takeNotice("A"));
        check("2 重定向", "B", "B 不受影响", bTyped.title().equals("B") && bTyped.snapshot().contains("during-redirect"),
                bTyped.url());

        // 3. A 点击弹出新标签页（window.open），同时 B 在点击
        Future<PageSnapshot> popup = pool.submit(() -> timed("3 弹窗", "A", "click Popup",
                () -> click(session, "A", "button", "Popup")));
        Future<PageSnapshot> bClick = pool.submit(() -> timed("3 弹窗", "B", "click Go",
                () -> click(session, "B", "button", "Go")));
        PageSnapshot aPopup = popup.get();
        PageSnapshot bAfterPopup = bClick.get();
        check("3 弹窗", "A", "弹窗归 A、A 切过去", aPopup.title().equals("A-step2-pop"),
                aPopup.url() + "；说明：" + session.takeNotice("A"));
        check("3 弹窗", "B", "B 的当前页不变", bAfterPopup.title().equals("B") && session.snapshot("B").title().equals("B"),
                bAfterPopup.url());
        List<String> ownedByB = ownedUrls(session, "B");
        List<String> ownedByA = ownedUrls(session, "A");
        check("3 弹窗", "B", "B 只拥有自己的页", ownedByB.equals(List.of(base + "/form?n=B")),
                "归属 B 的页数 " + ownedByB.size());
        check("3 弹窗", "A", "原页与弹窗归 A", ownedByA.size() == 2
                && ownedByA.containsAll(List.of(aAfter.url(), aPopup.url())), "归属 A 的页数 " + ownedByA.size());

        // 3b. noopener 弹窗（target=_blank 链接）
        selectFixture(session, "B", base + "/form?n=B");
        PageSnapshot blank = timed("3b noopener", "B", "click Blank link", () -> click(session, "B", "link", "Blank link"));
        check("3b noopener", "B", "target=_blank 的新页", blank.title().equals("B-blank"),
                blank.url() + "；说明：" + session.takeNotice("B"));
        selectFixture(session, "B", base + "/form?n=B");

        // 8. 用户在看第三个标签页：两个 Worker 的页都在后台，同时点击都不超时（焦点模拟）
        String userUrl = base + "/form?n=USER";
        String userTab = chrome.create(userUrl);
        try {
            chrome.activate(userTab);
            Thread.sleep(500);
            both("8 后台页", pool, "click Go（用户在看第三页）",
                    o -> click(session, o, "button", "Go"),
                    (o, p) -> p.snapshot().contains("clicked"));
            check("8 后台页", "-", "第三页不归任何人",
                    session.unowned().stream().anyMatch(t -> userUrl.equals(t.url())), "USER");
        } finally {
            chrome.closeTab(userTab);
        }

        // 6. 文件选择框 / 对话框出现在 C 的页上，B 同时动作
        session.open(base + "/form?n=C", "C");
        Future<PageSnapshot> chooser = pool.submit(() -> timed("6 文件选择框", "C", "click Upload",
                () -> click(session, "C", "button", "Upload")));
        Future<PageSnapshot> bDuring = pool.submit(() -> timed("6 文件选择框", "B", "snapshot",
                () -> session.snapshot("B")));
        String cModal = chooser.get().modalState();
        PageSnapshot bSnap = bDuring.get();
        check("6 文件选择框", "C", "C 看到文件选择框", cModal.contains("File chooser") || cModal.contains("文件选择框"), cModal);
        check("6 文件选择框", "B", "B 没有串到", bSnap.modalState().isEmpty() && bSnap.title().equals("B"), bSnap.modalState());

        session.open(base + "/form?n=D", "D");
        Future<PageSnapshot> alert = pool.submit(() -> timed("6 对话框", "D", "click Alert",
                () -> click(session, "D", "button", "Alert")));
        Future<PageSnapshot> bDuringAlert = pool.submit(() -> timed("6 对话框", "B", "click Go",
                () -> click(session, "B", "button", "Go")));
        String dModal = alert.get(40, TimeUnit.SECONDS).modalState();
        PageSnapshot bAlert = bDuringAlert.get(40, TimeUnit.SECONDS);
        check("6 对话框", "D", "D 看到对话框", dModal.contains("dialog"), dModal);
        check("6 对话框", "B", "B 没有串到", bAlert.modalState().isEmpty() && bAlert.title().equals("B"), bAlert.modalState());

        session.release("D");

        // 7. B 在动作中途抛出异常时，E 继续工作。
        Future<Object> thrower = pool.submit(() -> {
            session.snapshot("B");
            throw new IllegalStateException("B 的 Worker 抛异常");
        });
        Future<PageSnapshot> eGoes = pool.submit(() -> timed("7 抛异常", "E", "open + click",
                () -> {
                    session.open(base + "/form?n=E", "E");
                    return click(session, "E", "button", "Go");
                }));
        try {
            thrower.get();
        } catch (Exception expected) {
            // 预期
        }
        PageSnapshot eClicked = eGoes.get();
        check("7 抛异常", "E", "别的 Worker 继续", eClicked.snapshot().contains("clicked 1"), eClicked.url());

        // 5. B 的标签页被关掉：B 得到「页不见了」，E 继续
        String bTarget = chrome.tabs().stream().filter(t -> (base + "/form?n=B").equals(t.url()))
                .findFirst().orElseThrow().id();
        chrome.closeTab(bTarget);
        Thread.sleep(500);
        long s5 = now();
        try {
            PageSnapshot gone = session.snapshot("B");
            rows.add(new Row("5 关页", "B", "snapshot", s5, now(), false, "没有报页不见了：" + gone.url()));
        } catch (BrowserSession.TabLost lost) {
            rows.add(new Row("5 关页", "B", "snapshot", s5, now(), true, "TabLost：" + lost.getMessage()));
        }
        PageSnapshot eAfter = timed("5 关页", "E", "click Go", () -> click(session, "E", "button", "Go"));
        check("5 关页", "E", "E 继续", eAfter.title().equals("E"), eAfter.url());

        // 4. 一个 Worker 结束、另一个开始：不再弹允许（共享连接保持），CDP 连接数不变
        PageSnapshot f = timed("4 新 Worker", "F", "open", () -> session.open(base + "/form?n=F", "F"));
        check("4 新 Worker", "F", "新使用者开页", f.title().equals("F"), f.url());
        check("4 连接数", "-", "复用同一条连接", connections == 1 && session.state().generation() == generation,
                "连接数 " + connections + "，generation=" + session.state().generation());

        // 9. A 已经开着同站弹窗，原页上再弹对话框。
        selectFixture(session, "A", aAfter.url());
        Future<PageSnapshot> sameSite = pool.submit(() -> timed("9 同站对话框", "A", "click Alert（同站弹窗开着）",
                () -> click(session, "A", "button", "Alert")));
        Future<PageSnapshot> bSameSite = pool.submit(() -> timed("9 同站对话框", "E", "snapshot",
                () -> session.snapshot("E")));
        PageSnapshot a9 = sameSite.get(40, TimeUnit.SECONDS);
        check("9 同站对话框", "A", "看到对话框", a9.modalState().contains("dialog"), a9.modalState());
        try {
            PageSnapshot b9 = bSameSite.get(40, TimeUnit.SECONDS);
            check("9 同站对话框", "E", "E 没有卡住", b9.title().equals("E"), b9.url());
        } catch (Exception e) {
            check("9 同站对话框", "E", "E 没有卡住", false, rootMessage(e));
        }
        check("9 同站对话框", "-", "之后的连接状态", session.isConnected(), session.state().state() + " generation="
                + session.state().generation() + " reason=" + session.state().reason());
        try {
            PageSnapshot f9 = session.snapshot("F");
            check("9 同站对话框", "F", "之后 F 还能用", f9.title().equals("F"), f9.url());
        } catch (Exception e) {
            check("9 同站对话框", "F", "之后 F 还能用", false, rootMessage(e));
        }
    }

    // ---- 工具 ----

    private interface Act {
        PageSnapshot run(String owner) throws Exception;
    }

    private interface Expect {
        boolean ok(String owner, PageSnapshot page);
    }

    /** A、B 同时做同一件事（栅栏一起开始），各自记时间，再记一行「时间区间重叠」。 */
    private void both(String scenario, ExecutorService pool, String action, Act act,
                      Expect expect) throws Exception {
        CyclicBarrier start = new CyclicBarrier(2);
        List<Future<long[]>> futures = new ArrayList<>();
        for (String owner : List.of("A", "B")) {
            futures.add(pool.submit(() -> {
                start.await();
                long s = now();
                PageSnapshot page;
                try {
                    page = act.run(owner);
                } catch (Exception e) {
                    rows.add(new Row(scenario, owner, action, s, now(), false, rootMessage(e)));
                    return new long[] {s, now()};
                }
                long end = now();
                rows.add(new Row(scenario, owner, action, s, end, expect.ok(owner, page), page.title() + " " + page.url()));
                return new long[] {s, end};
            }));
        }
        long[] a = futures.get(0).get(60, TimeUnit.SECONDS);
        long[] b = futures.get(1).get(60, TimeUnit.SECONDS);
        rows.add(new Row(scenario, "A+B", action + "：时间区间重叠", Math.max(a[0], b[0]), Math.min(a[1], b[1]),
                Math.max(a[0], b[0]) < Math.min(a[1], b[1]), "A " + a[0] + "–" + a[1] + "，B " + b[0] + "–" + b[1]));
    }

    private PageSnapshot timed(String scenario, String owner, String action, Callable<PageSnapshot> call) {
        long s = now();
        try {
            PageSnapshot page = call.call();
            rows.add(new Row(scenario, owner, action, s, now(), true, page.title() + " " + page.url()));
            return page;
        } catch (Exception e) {
            rows.add(new Row(scenario, owner, action, s, now(), false, rootMessage(e)));
            throw new IllegalStateException(e);
        }
    }

    private void check(String scenario, String owner, String what, boolean ok, String detail) {
        rows.add(new Row(scenario, owner, what, now(), now(), ok, detail));
    }

    private PageSnapshot moveInFrame(BrowserSession session, String owner) {
        BrowserToolPolicy.Context policy = model(owner, session);
        BrowserSession.Frame frame = session.visual(owner, Map.of("action", "observe"), policy, () -> false).frame();
        if (frame == null || frame.jpeg().length == 0) {
            throw new IllegalStateException("未取得当前任务的画面");
        }
        BrowserSession.Observation moved = session.visual(owner, Map.of("action", "move", "frame", frame.id(),
                "x", frame.width() / 2, "y", frame.height() / 2), policy, () -> false);
        if (moved.frame() == null || moved.frame().jpeg().length == 0 || frame.id().equals(moved.frame().id())) {
            throw new IllegalStateException("鼠标移动后未取得新画面");
        }
        return moved.page();
    }

    private static List<String> ownedUrls(BrowserSession session, String owner) {
        return session.tabs(owner).stream().filter(BrowserSession.TabInfo::yours).map(BrowserSession.TabInfo::url).toList();
    }

    private static void selectFixture(BrowserSession session, String owner, String url) {
        int index = session.tabs(owner).stream().filter(t -> t.yours() && url.equals(t.url()))
                .findFirst().orElseThrow().index();
        session.select(owner, index);
    }

    private PageSnapshot click(BrowserSession session, String owner, String role, String name) {
        PageSnapshot page = session.snapshot(owner);
        return session.act(owner, BrowserToolPolicy.CLICK, Map.of("target", ref(page, role, name), "element", name),
                BrowserToolPolicy.Context.model(SnapshotIndex.of(page), List.of(base), null));
    }

    private BrowserToolPolicy.Context model(String owner, BrowserSession session) {
        return BrowserToolPolicy.Context.model(SnapshotIndex.of(session.snapshot(owner)), List.of(base), null);
    }

    private static String ref(PageSnapshot page, String role, String name) {
        Matcher m = Pattern.compile(role + " \"" + Pattern.quote(name) + "\"[^\\n]*\\[ref=([a-z0-9]+)]").matcher(page.snapshot());
        if (!m.find()) {
            throw new IllegalStateException("快照里没有 " + role + " \"" + name + "\"");
        }
        return m.group(1);
    }

    private static String other(String owner) {
        return "A".equals(owner) ? "B" : "A";
    }

    private long now() {
        return System.currentTimeMillis() - t0;
    }

    private static String rootMessage(Throwable e) {
        Throwable t = e;
        while (t.getCause() != null) {
            t = t.getCause();
        }
        return t.getClass().getSimpleName() + ": " + t.getMessage();
    }

    /** 本机夹具页：标题是 n，带输入框、按钮、弹窗、重定向、对话框、上传。全部虚构。 */
    private static HttpServer fixtureServer() throws IOException {
        HttpServer server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        server.createContext("/form", exchange -> {
            String query = exchange.getRequestURI().getQuery();
            String n = query == null ? "T" : query.replaceFirst("^n=", "");
            String html = """
                    <!doctype html><html><head><title>%1$s</title></head><body>
                    <h1>page %1$s</h1>
                    <input aria-label="Name">
                    <button onclick="window.k=(window.k||0)+1;document.getElementById('c').textContent='clicked '+window.k">Go</button>
                    <span id="c">none</span>
                    <button onclick="window.open('/form?n=%1$s-pop')">Popup</button>
                    <a href="/form?n=%1$s-blank" target="_blank">Blank link</a>
                    <button onclick="setTimeout(()=>location.href='/form?n=%1$s-step2',200)">Redirect</button>
                    <button onclick="alert('hi %1$s')">Alert</button>
                    <button onclick="document.getElementById('f').click()">Upload</button>
                    <input type="file" id="f" aria-label="Resume" style="display:none">
                    <script>window.raf=0;(function r(){window.raf++;requestAnimationFrame(r)})();</script>
                    </body></html>""".formatted(n);
            byte[] body = html.getBytes(UTF_8);
            exchange.getResponseHeaders().set("content-type", "text/html; charset=utf-8");
            exchange.sendResponseHeaders(200, body.length);
            exchange.getResponseBody().write(body);
            exchange.close();
        });
        server.start();
        return server;
    }
}
