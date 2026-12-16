package jobapply.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import jobapply.persistence.EnvFile;
import jobapply.persistence.ModelSettingsFile;
import jobapply.persistence.ModelSettingsFile.Assignment;
import jobapply.persistence.ModelSettingsFile.Provider;
import jobapply.persistence.ModelSettingsFile.Settings;
import jobapply.persistence.ModelSettingsFile.TestResult;
import jobapply.persistence.TestStorage;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class ModelSettingsServiceTest {

    @TempDir
    Path root;

    @Test
    void sameEndpointIgnoresOnlyWritingDifferences() {
        assertThat(ModelSettingsService.sameEndpoint("https://api.example.com/v1", "https://api.example.com/v1/"))
                .isTrue();
        assertThat(ModelSettingsService.sameEndpoint("https://API.Example.com/v1", "https://api.example.com/v1"))
                .isTrue();
        assertThat(ModelSettingsService.sameEndpoint("https://api.example.com:443/v1", "https://api.example.com/v1"))
                .isTrue();
        assertThat(ModelSettingsService.sameEndpoint("http://127.0.0.1:80/v1", "http://127.0.0.1/v1")).isTrue();
        assertThat(ModelSettingsService.sameEndpoint(" ${BASE_URL} ", "${BASE_URL}/")).isTrue();

        assertThat(ModelSettingsService.sameEndpoint("https://api.example.com/v1", "https://api.example.com/v2"))
                .isFalse();
        assertThat(ModelSettingsService.sameEndpoint("https://api.example.com/v1", "http://api.example.com/v1"))
                .isFalse();
        assertThat(ModelSettingsService.sameEndpoint("http://127.0.0.1:8080/v1", "http://127.0.0.1:9090/v1"))
                .isFalse();
        assertThat(ModelSettingsService.sameEndpoint("https://a.example.com/v1", "https://b.example.com/v1"))
                .isFalse();
        assertThat(ModelSettingsService.sameEndpoint("${BASE_URL}", "${OTHER_URL}")).isFalse();
    }

    @Test
    void contextWindowPresetsRecognizeDeepSeekV4AndGpt6() {
        assertThat(ModelPresets.contextWindow("deepseek-v4.1-flash")).isEqualTo(512_000);
        assertThat(ModelPresets.contextWindow("deepseek/DeepSeek-V4")).isEqualTo(512_000);
        assertThat(ModelPresets.contextWindow("gpt-6-sol")).isEqualTo(400_000);
        assertThat(ModelPresets.contextWindow("gpt-5.4")).isEqualTo(400_000);
        assertThat(ModelPresets.contextWindow("unknown-model")).isEqualTo(ModelPresets.DEFAULT_CONTEXT_WINDOW);
    }

    @Test
    void assignSavesKeepsAndClearsContextWindow() {
        TestStorage storage = TestStorage.create(root);
        ModelSettingsFile file = new ModelSettingsFile(storage.layout, storage.clock);
        EnvFile env = new EnvFile(storage.layout.envFile(), name -> null);
        ModelRegistry registry = new ModelRegistry(file, env);
        ModelSettingsService service = new ModelSettingsService(file, env, registry, null, null, storage.clock, null);
        file.write(Settings.empty().withProvider(new Provider(
                "opencode", "opencode-go", "openai", "https://api.example.com/v1", "${KEY}",
                List.of("deepseek-v4.1-flash"),
                List.of(new TestResult("deepseek-v4.1-flash", true, true, 120, "2026-12-15T00:00:00Z", null)),
                Map.of())), "init");

        // 1. 设置自定义窗口
        service.assign(new ModelSettingsService.AssignmentUpdate(
                new Assignment("opencode", "deepseek-v4.1-flash", false, null, 256_000), false), null, null);
        assertThat(registry.contextWindow(ModelSettingsFile.MAIN)).isEqualTo(256_000);

        // 2. 不传窗口（clearWindow=false）时沿用已有覆盖值
        service.assign(new Assignment("opencode", "deepseek-v4.1-flash"), null, null);
        assertThat(registry.contextWindow(ModelSettingsFile.MAIN)).isEqualTo(256_000);

        // 3. 显式清空（clearWindow=true）后恢复按模型默认识别（512k）
        service.assign(new ModelSettingsService.AssignmentUpdate(
                new Assignment("opencode", "deepseek-v4.1-flash", false, null, null), true), null, null);
        assertThat(registry.contextWindow(ModelSettingsFile.MAIN)).isEqualTo(512_000);

        // 4. 越界值拒绝
        assertThatThrownBy(() -> service.assign(new ModelSettingsService.AssignmentUpdate(
                new Assignment("opencode", "deepseek-v4.1-flash", false, null, 1024), false), null, null))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("上下文窗口");
    }
}
