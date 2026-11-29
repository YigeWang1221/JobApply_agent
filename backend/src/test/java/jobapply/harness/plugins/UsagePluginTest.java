package jobapply.harness.plugins;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import jobapply.persistence.StorageLayout;
import jobapply.persistence.TestClock;
import jobapply.persistence.UsageLog;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.ai.chat.metadata.ChatResponseMetadata;
import org.springframework.ai.chat.metadata.DefaultUsage;
import org.springframework.ai.chat.metadata.Usage;
import org.springframework.ai.chat.model.ChatResponse;

/** 三种接口格式的用量 / 缓存字段换算，以及每次回复记一行（P-002 T01）。 */
class UsagePluginTest {

    @TempDir
    Path root;

    @Test
    void openAiPromptTokensAlreadyIncludeCachedTokens() {
        // Spring AI 把 prompt_tokens_details.cached_tokens 放进 cacheRead
        Usage usage = new DefaultUsage(1200, 80, 1280, null, 1000L, null);

        assertThat(UsagePlugin.tokens(usage, UsagePlugin.OPENAI))
                .isEqualTo(new UsagePlugin.Tokens(1200, 80, 1000, 0));
    }

    @Test
    void openAiFallsBackToNativeCachedTokens() {
        Usage usage = new DefaultUsage(900, 10, 910, Map.of("prompt_tokens_details", Map.of("cached_tokens", 512)));

        assertThat(UsagePlugin.tokens(usage, UsagePlugin.OPENAI).cacheRead()).isEqualTo(512);
    }

    @Test
    void anthropicInputTokensExcludeCacheSoTheyAreAddedBack() {
        // input_tokens=200，cache_read_input_tokens=1000，cache_creation_input_tokens=300
        Usage usage = new DefaultUsage(200, 50, 250, null, 1000L, 300L);

        assertThat(UsagePlugin.tokens(usage, UsagePlugin.ANTHROPIC))
                .isEqualTo(new UsagePlugin.Tokens(1500, 50, 1000, 300));
    }

    @Test
    void chatGptResponsesReadsCachedTokensFromInputTokenDetails() {
        // ChatGptResponsesChatModel 把 response.completed 的 usage 原样转成 Map 放进 nativeUsage
        Map<String, Object> raw = Map.of("input_tokens", 1500, "output_tokens", 60, "total_tokens", 1560,
                "input_tokens_details", Map.of("cached_tokens", 1024));
        Usage usage = new DefaultUsage(1500, 60, 1560, raw);

        assertThat(UsagePlugin.tokens(usage, UsagePlugin.CHATGPT))
                .isEqualTo(new UsagePlugin.Tokens(1500, 60, 1024, 0));
    }

    @Test
    void missingUsageIsZero() {
        assertThat(UsagePlugin.tokens(null, UsagePlugin.OPENAI)).isEqualTo(new UsagePlugin.Tokens(0, 0, 0, 0));
    }

    @Test
    void responseAppendsOneLineWithModelModeAndScope() {
        TestClock clock = TestClock.at("2026-10-22T14:00:00Z");
        UsageLog log = new UsageLog(new StorageLayout(root), clock);
        UsagePlugin plugin = new UsagePlugin(log, UsagePlugin.ANTHROPIC, "claude-default", "apply", "s1", "j1");

        plugin.response(new ChatResponse(List.of(), ChatResponseMetadata.builder().model("claude-sonnet-4-5")
                .usage(new DefaultUsage(200, 50, 250, null, 1000L, 300L)).build()));
        // 没报模型名时用默认模型
        plugin.response(new ChatResponse(List.of(), ChatResponseMetadata.builder()
                .usage(new DefaultUsage(10, 5)).build()));
        // 没有用量：不记
        plugin.response(new ChatResponse(List.of(), ChatResponseMetadata.builder().build()));

        List<UsageLog.Entry> entries = log.read(null);
        assertThat(entries).hasSize(2);
        UsageLog.Entry first = entries.getFirst();
        assertThat(first.provider()).isEqualTo("anthropic");
        assertThat(first.model()).isEqualTo("claude-sonnet-4-5");
        assertThat(first.mode()).isEqualTo("apply");
        assertThat(first.session()).isEqualTo("s1");
        assertThat(first.job()).isEqualTo("j1");
        assertThat(first.input()).isEqualTo(1500);
        assertThat(first.cacheRead()).isEqualTo(1000);
        assertThat(first.cacheWrite()).isEqualTo(300);
        assertThat(first.ts()).isEqualTo("2026-10-22T10:00:00-04:00");
        assertThat(entries.get(1).model()).isEqualTo("claude-default");
    }
}
