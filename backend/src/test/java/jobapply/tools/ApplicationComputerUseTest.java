package jobapply.tools;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import jobapply.agents.AgentLauncher;
import jobapply.agents.Modes;
import jobapply.domain.Actor;
import jobapply.domain.AgentRun;
import jobapply.harness.policies.BrowserToolPolicy;
import jobapply.harness.runtime.RunControl;
import jobapply.persistence.TestStorage;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.SystemMessage;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.chat.prompt.ChatOptions;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.model.tool.ToolCallingChatOptions;
import org.springframework.ai.openai.OpenAiChatOptions;

/** Computer Use 驱动隔离底线：工具收口、首帧与状态顺序、同 URL 跨标签坐标隔离、运行期禁止切驱动、失败不偷偷切回 Playwright。 */
class ApplicationComputerUseTest {

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void computerUseInjectsGuidanceToolsAndFirstFrameWithoutTouchingPlaywright(boolean resumeFirst, @TempDir Path dir) {
        TestStorage storage = TestStorage.create(dir.resolve("storage"));
        storage.project("demo", "live");
        String session = storage.session("demo");
        var posting = TestStorage.posting("示例科技", "JD-1");
        String job = storage.ledger().addLead("demo", session, Actor.USER, posting, null).id();
        var chrome = new FakeChrome(FakeChrome.jobPageSnapshot("demo"));
        List<Prompt> requests = new ArrayList<>();
        ChatModel model = new ChatModel() {
            @Override
            public ChatOptions getOptions() {
                return OpenAiChatOptions.builder().model("fake-large").build();
            }

            @Override
            public ChatResponse call(Prompt prompt) {
                requests.add(prompt);
                return new ChatResponse(List.of(new Generation(new AssistantMessage("等用户继续。"))));
            }
        };
        try (var browser = new BrowserSession(chrome.launch(), () -> {
            throw new AssertionError("开启 Computer Use 时不应加载 Playwright");
        }, Map::of, true)) {
            var services = new AgentServices(storage.layout, storage.clock, browser, null, null, null,
                    null, null, null, null, null);
            var launcher = new AgentLauncher(() -> model, null, services);
            String opening = launcher.mode(Modes.APPLY).template(resumeFirst ? "opening-resume-first" : "opening-skipped",
                    Map.of("company", posting.company(), "title", posting.title()));
            launcher.apply(AgentRun.start("demo", job, session, posting.company(), posting.title(), posting.url(),
                    opening, resumeFirst), new RunControl(null, null, null, null), null);
        }
        assertThat(requests).hasSize(1);
        Prompt first = requests.getFirst();
        assertThat(systemText(first)).contains("# 当前浏览器驱动：Computer Use（纯视觉 Chrome 直连）");
        assertThat(toolNames(first)).contains("computer_use", "browser_file_upload", "browser_type")
                .doesNotContain("browser_click", "browser_press_key",
                        "browser_fill_form", "browser_select_option", "browser_set_date");
        boolean observed = !resumeFirst;
        assertThat(chrome.starts).isEqualTo(observed ? 1 : 0);
        var pictures = first.getInstructions().stream().filter(UserMessage.class::isInstance)
                .map(UserMessage.class::cast).filter(message -> !message.getMedia().isEmpty()).toList();
        assertThat(pictures).hasSize(observed ? 1 : 0);
        Message last = first.getInstructions().getLast();
        assertThat(last.getText()).contains("# 申请状态");
        if (observed) {
            UserMessage picture = pictures.getFirst();
            assertThat(last).isSameAs(picture);
            String text = picture.getText();
            assertThat(text.indexOf("frame=")).isGreaterThanOrEqualTo(0);
            assertThat(text.indexOf("# 申请状态")).isGreaterThan(text.indexOf("frame="));
        }
    }

    @Test
    void coordinatesStayOnTheRightTabAndSwitchingIsRefusedDuringApplication() {
        String url = "https://jobs.example.com/apply/1";
        FakeChrome chrome = new FakeChrome(FakeChrome.jobPageSnapshot("demo"));
        try (var browser = new BrowserSession(chrome.launch(), () -> null, Map::of, true)) {
            var page = browser.open(url, "A");
            browser.open(url, "B");
            assertThat(browser.duringApplication(() -> browser.switchComputerUse(false, () -> {}))).isFalse();

            var policy = BrowserToolPolicy.Context.model(SnapshotIndex.of(page), List.of(url), null);
            var observe = Map.<String, Object>of("action", "observe");
            var frame = browser.visual("A", observe, policy, () -> false).frame();
            browser.visual("B", observe, policy, () -> false);
            var click = Map.<String, Object>of("action", "click", "frame", frame.id(), "x", 24, "y", 15);
            // B 不能拿 A 的 frame 坐标点击；A 用过的 frame 也不能重放
            assertThatThrownBy(() -> browser.visual("B", click, policy, () -> false))
                    .isInstanceOf(BrowserException.ToolFailed.class);
            browser.visual("A", click, policy, () -> false);
            assertThatThrownBy(() -> browser.visual("A", click, policy, () -> false))
                    .isInstanceOf(BrowserException.ToolFailed.class);
            assertThat(chrome.actions).containsExactly("tab-1/observe", "tab-2/observe", "tab-1/click");

            assertThat(browser.switchComputerUse(false, () -> {})).isTrue();
            assertThat(browser.computerUseEnabled()).isFalse();
            assertThat(chrome.alive()).isFalse();
            assertThat(browser.ownsTab("A")).isFalse();
        }
    }

    @Test
    void computerUseFailureNeverLoadsPlaywright() {
        BrowserLaunch offline = new BrowserLaunch(Duration.ofSeconds(5), () -> {
            throw new BrowserException.Disconnected("连接被拒绝");
        });
        try (var browser = new BrowserSession(offline, () -> {
            throw new AssertionError("不应加载 Playwright");
        }, Map::of, true)) {
            assertThatThrownBy(browser::ensureConnected).isInstanceOf(BrowserException.Disconnected.class)
                    .hasMessageContaining("连接被拒绝");
            assertThat(browser.computerUseEnabled()).isTrue();
        }
    }

    private static String systemText(Prompt prompt) {
        return prompt.getInstructions().stream().filter(SystemMessage.class::isInstance)
                .map(Message::getText).collect(Collectors.joining("\n"));
    }

    private static List<String> toolNames(Prompt prompt) {
        return ((ToolCallingChatOptions) prompt.getOptions()).getToolCallbacks().stream()
                .map(callback -> callback.getToolDefinition().name()).toList();
    }
}
