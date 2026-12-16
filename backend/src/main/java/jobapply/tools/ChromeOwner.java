package jobapply.tools;

import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.BooleanSupplier;
import java.util.stream.Collectors;
import jobapply.harness.policies.BrowserToolPolicy;
import jobapply.tools.BrowserSession.TabInfo;

/** 一个任务独占的目标页。调用方按此对象加锁，不同任务可同时操作各自的页面。 */
final class ChromeOwner {

    private final ChromeSession.Connection connection;
    private final String owner;
    private final Set<String> opened = new HashSet<>();
    private String current;
    private ChromePage page;
    private String frame;
    private TabInfo handed;
    private String notice;
    private boolean readBack;

    ChromeOwner(ChromeSession.Connection connection, String owner) {
        this.connection = connection;
        this.owner = owner;
    }

    boolean ownsTab() {
        return current != null;
    }

    private ChromePage page() {
        if (current == null) {
            throw new BrowserSession.TabLost(BrowserSession.LOST);
        }
        if (page == null) {
            page = connection.driver.attach(current);
        }
        return page;
    }

    private void bind(String id, boolean created) {
        String other = connection.claims.putIfAbsent(id, owner);
        if (other != null && !owner.equals(other)) {
            throw new BrowserSession.HandoverRefused("标签页正由另一个任务使用，请选择其他页面");
        }
        if (created) {
            opened.add(id);
        }
        if (!id.equals(current)) {
            detach();
            current = id;
        }
    }

    PageSnapshot open(String url) {
        bind(connection.driver.create(url), true);
        return snapshot();
    }

    PageSnapshot snapshot() {
        return page().snapshot();
    }

    String find(Map<String, Object> args) {
        return page().find(args);
    }

    Map<String, Map<String, Object>> inspect(List<String> refs) {
        return page().inspect(refs);
    }

    PageSnapshot act(String tool, Map<String, Object> args, BooleanSupplier stop) {
        boolean navigate = BrowserToolPolicy.NAVIGATE.equals(tool);
        if (current == null && navigate) {
            return open((String) args.get("url"));
        }
        frame = null;
        readBack = false;
        try {
            Set<String> before = BrowserToolPolicy.CLICK.equals(tool) ? popups() : null;
            readBack = page().act(tool, args, stop);
            if (before != null) {
                followPopup(before);
            }
            return snapshot();
        } catch (BrowserSession.TabLost e) {
            if (!navigate) {
                throw e;
            }
            lost();
            return open((String) args.get("url"));
        }
    }

    BrowserSession.Observation visual(Map<String, Object> args, BooleanSupplier stop) {
        return visual(args, stop, Map.of());
    }

    BrowserSession.Observation visual(Map<String, Object> args, BooleanSupplier stop, Map<String, String> secrets) {
        String action = (String) args.get("action");
        if (!"observe".equals(action) && (frame == null || !frame.equals(args.get("frame")))) {
            throw new BrowserException.ToolFailed("未执行，请先观察这个标签页并使用最新画面");
        }
        frame = null;
        Set<String> before = "click".equals(action) || "double_click".equals(action) ? popups() : null;
        if (stop.getAsBoolean()) {
            throw new BrowserException.ToolFailed("已停止，未执行视觉操作");
        }
        // 字段证据只用于本地核对和报告，执行端仅接收实际动作。
        var input = new LinkedHashMap<>(args);
        input.keySet().removeAll(Set.of("value", "field", "element", "fact", "confidence", "language"));
        if (!"type".equals(action)) {
            input.remove("target");
        }
        BrowserSession.Frame next = page().visual(input, stop, secrets);
        // 回执在补取弹窗画面前取走，弹窗画面不会冲掉原页动作的进度。
        BrowserSession.Receipt receipt = page().takeReceipt();
        if (before != null && followPopup(before)) {
            // 新弹窗刚绑定时先等加载就绪再采集画面，原页画面与新页控件绝不混用。
            next = stop.getAsBoolean() ? null : page().visual(Map.of("action", "observe"), stop, secrets);
        }
        return new BrowserSession.Observation(snapshot(), next, receipt);
    }

    /** 只认确实交给了模型的画面。遮值失败、换页及输入中断后，旧坐标立即失效。 */
    void observed(BrowserSession.Frame seen) {
        frame = seen == null ? null : seen.id();
    }

    private Set<String> popups() {
        return connection.driver.tabs().stream().filter(t -> t.openerId() != null && t.openerId().equals(current))
                .map(ChromeDriver.Tab::id).collect(Collectors.toSet());
    }

    private boolean followPopup(Set<String> before) {
        Set<String> after = popups();
        after.removeAll(before);
        if (after.size() != 1) {
            return false;
        }
        bind(after.iterator().next(), true);
        notice = "这次点击打开了新标签页，现已绑定新页，请重新观察。原页仍保留。";
        return true;
    }

    List<TabInfo> tabs() {
        return connection.tabs().stream().map(tab -> connection.info(tab, owner, current)).toList();
    }

    PageSnapshot select(int index) {
        ChromeDriver.Tab target = connection.tab(index);
        if (target == null) {
            throw new IllegalArgumentException("没有序号 " + index + " 的标签页，先重新列出标签页");
        }
        try {
            bind(target.id(), false);
        } catch (BrowserSession.HandoverRefused e) {
            throw new BrowserException.ToolFailed(e.getMessage());
        }
        return snapshot();
    }

    TabInfo handOver(ChromeDriver.Tab tab) {
        if (current == null) {
            bind(tab.id(), false);
        } else {
            String other = connection.claims.putIfAbsent(tab.id(), owner);
            if (other != null && !owner.equals(other)) {
                throw new BrowserSession.HandoverRefused("别的任务正在使用该标签页");
            }
        }
        // 即使已有目标页，转交也不抢焦点，留给模型在下一次观察前选择。
        handed = connection.info(tab, owner, null);
        return handed;
    }

    TabInfo takeHandover() {
        TabInfo result = handed;
        handed = null;
        return result;
    }

    boolean takeReadBack() {
        boolean verified = readBack;
        readBack = false;
        return verified;
    }

    String takeNotice() {
        String result = notice;
        notice = null;
        return result;
    }

    private void detach() {
        frame = null;
        readBack = false;
        ChromePage old = page;
        page = null;
        if (old != null) {
            try {
                old.close();
            } catch (BrowserSession.TabLost ignored) {
                // 已关闭的页没有需要解绑的会话。
            }
        }
    }

    void lost() {
        if (current != null) {
            connection.claims.remove(current, owner);
            opened.remove(current);
            current = null;
        }
        detach();
    }

    /** 只关闭本任务创建的目标 ID。交过来的页即使 URL 相同也不会被关闭。 */
    void leave(BrowserSession.Leave leave) {
        detach();
        if (leave == BrowserSession.Leave.KEEP_ALL) {
            return;
        }
        for (String id : Set.copyOf(opened)) {
            if (leave == BrowserSession.Leave.KEEP_CURRENT && id.equals(current)) {
                continue;
            }
            try {
                connection.driver.closeTab(id);
            } catch (BrowserSession.TabLost ignored) {
                // 用户已关闭这个目标。
            }
            opened.remove(id);
            connection.claims.remove(id, owner);
        }
        if (leave == BrowserSession.Leave.CLOSE_ALL) {
            connection.claims.values().removeIf(owner::equals);
            current = null;
            handed = null;
        }
    }
}
