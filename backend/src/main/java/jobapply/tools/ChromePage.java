package jobapply.tools;

import java.util.List;
import java.util.Map;
import java.util.function.BooleanSupplier;

/** 已绑定的目标页。观察、键鼠和字段读回都由同一页执行，不依赖用户的前台焦点。 */
interface ChromePage extends AutoCloseable {
    PageSnapshot snapshot();

    BrowserSession.Frame visual(Map<String, Object> args, BooleanSupplier stopped);

    default BrowserSession.Frame visual(Map<String, Object> args, BooleanSupplier stopped, Map<String, String> secrets) {
        return visual(args, stopped);
    }

    /** 取走上一次视觉写动作的回执（与画面分开）；替身或只观察时为 null。 */
    default BrowserSession.Receipt takeReceipt() {
        return null;
    }

    boolean act(String tool, Map<String, Object> args, BooleanSupplier stop);

    Map<String, Map<String, Object>> inspect(List<String> refs);

    String find(Map<String, Object> args);

    /** 释放这一页的观察、输入与会话，保留标签页。 */
    @Override
    void close();
}
