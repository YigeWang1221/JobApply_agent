package jobapply.api;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Path;
import java.util.Map;
import jobapply.persistence.ComputerUseSettingsFile;
import jobapply.persistence.StorageLayout;
import jobapply.tools.BrowserSession;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/** 切换只更新驱动选择，不访问真实 Chrome。 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class ComputerUseSettingsControllerTest {

    @TempDir
    static Path root;

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        registry.add("jobapply.storage.root", () -> root.resolve("storage").toString());
    }

    @Test
    void switchesOnlyBetweenApplications(@LocalServerPort int port, @Autowired BrowserSession browser,
                                         @Autowired StorageLayout layout) {
        var api = new LocalApi(port);
        String path = "/api/settings/computer-use";
        var on = Map.of("enabled", true);
        var off = Map.of("enabled", false);
        assertThat(layout.root()).isEqualTo(root.resolve("storage"));
        assertThat(api.get(path).json()).isEqualTo(off);
        assertThat(layout.computerUseYaml()).doesNotExist();
        assertThat(api.putJson(path, on).json()).isEqualTo(on);
        assertThat(new ComputerUseSettingsFile(layout).enabled()).isTrue();

        var busy = browser.duringApplication(() -> api.putJson(path, off));
        assertThat(busy.status()).isEqualTo(409);
        assertThat(api.get(path).json()).isEqualTo(on);
        assertThat(new ComputerUseSettingsFile(layout).enabled()).isTrue();

        assertThat(api.putJson(path, off).json()).isEqualTo(off);
        assertThat(new ComputerUseSettingsFile(layout).enabled()).isFalse();
        assertThat(browser.isConnected()).isFalse();
    }
}
