package jobapply.config;

import java.time.Duration;
import jobapply.tools.BrowserLaunch;
import org.springframework.boot.context.properties.ConfigurationProperties;

/** Chrome Computer Use 直连用户当前的 Chrome，各平台共用浏览器级 CDP 端点。 */
@ConfigurationProperties("jobapply.browser")
public record BrowserProperties(String endpoint, Duration callTimeout, Duration connectTimeout) {

    public BrowserLaunch toLaunch() {
        return new BrowserLaunch(endpoint, callTimeout, connectTimeout);
    }
}
