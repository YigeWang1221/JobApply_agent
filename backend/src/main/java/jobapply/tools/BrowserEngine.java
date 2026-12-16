package jobapply.tools;

import java.util.List;
import java.util.Map;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import jobapply.harness.policies.BrowserToolPolicy;
import jobapply.tools.BrowserSession.Leave;
import jobapply.tools.BrowserSession.TabInfo;

/** 浏览器会话统一入口。每种实现独立持有连接、页归属和控件引用。 */
interface BrowserEngine extends AutoCloseable {
    PageSnapshot open(String url, String owner);
    PageSnapshot snapshot(String owner);
    PageSnapshot act(String owner, String tool, Map<String, Object> args, BrowserToolPolicy.Context context,
                     BooleanSupplier stopped);
    default BrowserSession.Observation visual(String owner, Map<String, Object> args, BrowserToolPolicy.Context context,
                                              BooleanSupplier stopped) {
        throw new BrowserException.ToolFailed("投递未开启 Computer Use");
    }
    String find(String owner, Map<String, Object> args, BrowserToolPolicy.Context context);
    String takeNotice(String owner);
    boolean takeReadBack(String owner);
    Map<String, String> cannotFill(String owner, Map<String, String> fields);
    List<TabInfo> tabs(String owner);
    PageSnapshot select(String owner, int index);
    List<TabInfo> unowned();
    TabInfo handOver(String owner, int index, String url);
    TabInfo takeHandover(String owner);
    boolean ownsTab(String owner);
    void leave(String owner, Leave keep);
    void release(String owner);
    List<String> openForUser(List<String> urls);
    String showForUser(String url);
    BrowserState reconnect();
    void ensureConnected();
    void retryOnNextUse();
    BrowserState state();
    void onChange(Consumer<BrowserState> listener);
    @Override void close();
}
