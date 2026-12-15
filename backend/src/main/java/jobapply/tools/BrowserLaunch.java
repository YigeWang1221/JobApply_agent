package jobapply.tools;

import java.time.Duration;
import java.util.Objects;
import java.util.function.Supplier;

/** 用户正在用的 Chrome 的调试端点。只连接现有进程，首次使用时才向 Chrome 请求连接。 */
public final class BrowserLaunch {
    private final String endpoint;
    private final Duration callTimeout;
    private final Duration connectTimeout;
    private final Supplier<ChromeDriver> connect;

    public BrowserLaunch(String endpoint, Duration callTimeout, Duration connectTimeout) {
        if (endpoint == null || endpoint.isBlank()) {
            throw new IllegalArgumentException("缺少 Chrome 调试端点");
        }
        this.endpoint = endpoint;
        this.callTimeout = positive(callTimeout);
        this.connectTimeout = positive(connectTimeout == null ? callTimeout : connectTimeout);
        this.connect = () -> new CdpConnection(this);
    }

    /** 测试可注入连接工厂，离线测试使用替身。 */
    BrowserLaunch(Duration callTimeout, Supplier<ChromeDriver> connect) {
        this.endpoint = null;
        this.callTimeout = positive(callTimeout);
        this.connectTimeout = callTimeout;
        this.connect = Objects.requireNonNull(connect);
    }

    private static Duration positive(Duration timeout) {
        if (timeout == null || !timeout.isPositive()) {
            throw new IllegalArgumentException("浏览器超时必须为正");
        }
        return timeout;
    }

    ChromeDriver connect() {
        return connect.get();
    }

    public String endpoint() {
        return endpoint;
    }

    public Duration callTimeout() {
        return callTimeout;
    }

    public Duration connectTimeout() {
        return connectTimeout;
    }
}
