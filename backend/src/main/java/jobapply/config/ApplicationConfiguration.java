package jobapply.config;

import jobapply.memory.ExperienceIndex;
import java.nio.file.Path;
import java.time.Clock;
import jobapply.persistence.WebSearchSettingsFile;
import jobapply.persistence.ModelSettingsFile;
import jobapply.persistence.PersonalEnv;
import jobapply.persistence.StorageLayout;
import jobapply.persistence.StorageMigration;
import jobapply.tools.BrowserSession;
import jobapply.tools.WebFetch;
import jobapply.tools.WebSearch;
import jobapply.workflow.JobThreadService;
import jobapply.workflow.StatusCheckBatch;
import jobapply.workflow.RuntimeEvents;
import jobapply.workflow.SessionRunner;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.ConfigurableEnvironment;

/**
 * 申请线程用到的 Bean。浏览器连接在第一次调用接口时才建立，应用启动时不连接 Chrome、不写 storage。
 * 主模型在 Agent 循环用到时才从 {@link ModelRegistry} 取，所以启动时可以还没有配置；没有配置时申请线程的状态里会显示
 * 「还没有配置主模型」。Session 对话（{@link SessionRunner}）同样每次运行时才取主模型。
 */
@Configuration
@EnableConfigurationProperties({StorageProperties.class, BrowserMcpProperties.class, HarnessProperties.class,
        SearchProperties.class, WebProperties.class})
public class ApplicationConfiguration {

    @Bean
    Clock clock() {
        return Clock.systemDefaultZone();
    }

    /** storage 根目录从哪来（命令行 / 环境变量 → app.yaml → 默认，C017 第 3 节）；启动时定下，换位置要重启。 */
    @Bean
    StorageLocation storageLocation(ConfigurableEnvironment env, StorageProperties properties) {
        return StorageLocation.resolve(env, properties);
    }

    /**
     * storage 布局。选好数据位置以后先跑一次性存储迁移（P-003 D，{@link StorageMigration}：幂等，没有旧格式时不写任何
     * 文件），保证别的 Bean 读到的都是新格式。
     */
    @Bean
    StorageLayout storageLayout(StorageLocation location, Clock clock) {
        StorageLayout layout = new StorageLayout(location.root());
        if (!location.needsChoice()) {
            new StorageMigration(layout, clock).run();
        }
        return layout;
    }

    @Bean(destroyMethod = "close")
    BrowserSession browserSession(BrowserMcpProperties properties, StorageLayout layout, StorageLocation location) {
        // 启动参数里的脚本会写进 storage/cache；还没选数据位置时（C017）先写到临时目录，不在默认位置建文件夹。选完会重启
        StorageLayout scripts = location.needsChoice()
                ? new StorageLayout(Path.of(System.getProperty("java.io.tmpdir"), "jobapply-unchosen")) : layout;
        // personal.env 的真实值在快照交出去之前换回占位符（C014-D）
        return new BrowserSession(properties.toLaunch(scripts), new PersonalEnv(layout)::values);
    }

    /** 应用级事件日志（C006-fix）：两个 Runner、台账和 {@code GET /api/events} 共用一个。 */
    @Bean
    RuntimeEvents runtimeEvents(Clock clock, BrowserSession browser) {
        RuntimeEvents events = new RuntimeEvents(clock);
        // 浏览器连接状态变了发全局事件 browser（C006-fix-browser 第 1 节），界面顶部的状态条跟着它
        browser.onChange(events::browser);
        return events;
    }

    /** 统一 Job 线程（C030）：每个 Job 的投递段和后续段，Mode 只看 job.md 的 phase。 */
    @Bean(destroyMethod = "close")
    JobThreadService jobThreadService(StorageLayout layout, Clock clock, BrowserSession browser,
                                      ModelRegistry models, HarnessProperties limits, RuntimeEvents events,
                                      ExperienceIndex experience, WebFetch fetch) {
        return new JobThreadService(layout, clock, browser, models::main,
                () -> models.contextWindow(ModelSettingsFile.MAIN), limits, events, experience, fetch);
    }

    @Bean
    WebSearch webSearch(SearchProperties properties, StorageLayout layout) {
        // 提供方与各家 key 来自设置浮窗「Web Search」（P-004 T05）：每次搜索前读，改了马上生效
        WebSearchSettingsFile settings = new WebSearchSettingsFile(layout);
        return new WebSearch(properties.searxngUrl(), settings::provider, settings::key);
    }

    @Bean
    WebFetch webFetch(StorageLayout layout, WebProperties web) {
        return new WebFetch(layout.cacheDir().resolve("web"), "cache/web", web.activeBlocklist());
    }

    @Bean(destroyMethod = "close")
    SessionRunner sessionRunner(StorageLayout layout, Clock clock, BrowserSession browser, ModelRegistry models,
                                WebSearch search, WebFetch fetch, JobThreadService applications) {
        return new SessionRunner(layout, clock, browser, models::main,
                () -> models.contextWindow(ModelSettingsFile.MAIN), search, fetch, applications);
    }

    /** 查状态（C026）：单个和批量，每一份都是一个 portal-check Subagent（C030），不进工作台对话。 */
    @Bean
    StatusCheckBatch statusCheckBatch(StorageLayout layout, Clock clock, BrowserSession browser,
                                      JobThreadService threads) {
        return new StatusCheckBatch(layout, clock, browser, threads);
    }
}
