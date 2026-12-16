package jobapply.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * {@code jobapply.search.*}：Session 对话的搜索（C005）。{@code searxng-url} 是本机 SearXNG 的地址，没写时没有这一家。
 * 提供方选择与各家 key（含 Brave 的 {@code BRAVE_API_KEY}）在设置浮窗「Web Search」里改（P-004 T05，
 * {@code persistence.WebSearchSettingsFile}），不在这里。
 */
@ConfigurationProperties("jobapply.search")
public record SearchProperties(String searxngUrl) {

    public SearchProperties {
        searxngUrl = searxngUrl == null ? "" : searxngUrl.strip();
    }
}
