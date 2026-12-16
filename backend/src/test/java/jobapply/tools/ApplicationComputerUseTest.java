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
import org.junit.jupiter.params.provider.CsvSource;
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

/** 从工作台开场白到第一轮模型请求，检查提示、工具、首帧和实际连接的驱动一致。 */
class ApplicationComputerUseTest {

    @ParameterizedTest
    @CsvSource({"false,false", "true,false", "true,true"})
    void applicationUsesOnlyTheSelectedDriver(boolean enabled, boolean resumeFirst, @TempDir Path dir) {
        TestStorage storage = TestStorage.create(dir.resolve("storage"));
        storage.project("demo", "live");
        String session = storage.session("demo");
        var posting = TestStorage.posting("示例科技", "JD-1");
        String job = storage.ledger().addLead("demo", session, Actor.USER, posting, null).id();
        String page = FakeBrowser.jobPageSnapshot("demo");
        var chrome = new FakeChrome(page);
        var playwright = FakeBrowser.create(dir.resolve("mcp")).page(posting.url(), posting.title(), page);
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
        try (var browser = new BrowserSession(chrome.launch(), playwright::launch, Map::of, enabled)) {
            var services = services(storage, browser);
            var launcher = new AgentLauncher(() -> model, null, services);
            String opening = launcher.mode(Modes.APPLY).template(resumeFirst ? "opening-resume-first" : "opening-skipped",
                    Map.of("company", posting.company(), "title", posting.title()));
            assertThat(opening).doesNotContain("computer_use");
            launcher.apply(AgentRun.start("demo", job, session, posting.company(), posting.title(), posting.url(),
                    opening, resumeFirst), new RunControl(null, null, null, null), null);
        }
        assertThat(requests).hasSize(1);
        Prompt first = requests.getFirst();
        String system = systemText(first);
        assertThat(system.contains("computer_use")).isEqualTo(enabled);
        assertThat(system).contains(enabled ? "# 当前浏览器驱动：Computer Use（纯视觉 Chrome 直连）"
                : "# 当前浏览器驱动：Playwright MCP");
        var names = toolNames(first);
        if (enabled) {
            assertThat(names).contains("computer_use", "browser_file_upload", "browser_type")
                    .doesNotContain("browser_click", "browser_press_key",
                            "browser_fill_form", "browser_select_option", "browser_set_date");
            assertThat(playwright.records()).isEmpty();
        } else {
            assertThat(names).contains("browser_click", "browser_press_key").doesNotContain("computer_use");
            assertThat(playwright.toolCalls()).contains("browser_snapshot");
        }
        boolean observed = enabled && !resumeFirst;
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
            int frameAt = text.indexOf("frame=");
            int stateAt = text.indexOf("# 申请状态");
            assertThat(frameAt).isGreaterThanOrEqualTo(0);
            assertThat(stateAt).isGreaterThan(frameAt);
            assertThat(text.substring(stateAt)).doesNotContain("frame=").doesNotContain("当前 Chrome 投递页");
        }
    }

    @Test
    void switchingDriverUpdatesInjectedGuidanceAndTools(@TempDir Path dir) {
        TestStorage storage = TestStorage.create(dir.resolve("storage"));
        storage.project("demo", "live");
        String session = storage.session("demo");
        var posting = TestStorage.posting("示例科技", "JD-2");
        String job = storage.ledger().addLead("demo", session, Actor.USER, posting, null).id();
        String page = FakeBrowser.jobPageSnapshot("demo");
        var chrome = new FakeChrome(page);
        var playwright = FakeBrowser.create(dir.resolve("mcp")).page(posting.url(), posting.title(), page);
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
        try (var browser = new BrowserSession(chrome.launch(), playwright::launch, Map::of, false)) {
            var launcher = new AgentLauncher(() -> model, null, services(storage, browser));
            String opening = launcher.mode(Modes.APPLY).template("opening-skipped",
                    Map.of("company", posting.company(), "title", posting.title()));
            launcher.apply(AgentRun.start("demo", job, session, posting.company(), posting.title(), posting.url(),
                    opening, false), new RunControl(null, null, null, null), null);
            assertThat(browser.switchComputerUse(true, () -> {})).isTrue();
            assertThat(browser.computerUseEnabled()).isTrue();
            launcher.apply(AgentRun.start("demo", job, session, posting.company(), posting.title(), posting.url(),
                    opening, false), new RunControl(null, null, null, null), null);
            assertThat(browser.switchComputerUse(false, () -> {})).isTrue();
            assertThat(browser.computerUseEnabled()).isFalse();
            assertThat(chrome.alive()).isFalse();
        }
        assertThat(requests).hasSize(2);
        Prompt playwrightPrompt = requests.get(0);
        assertThat(systemText(playwrightPrompt)).contains("# 当前浏览器驱动：Playwright MCP")
                .doesNotContain("computer_use");
        assertThat(toolNames(playwrightPrompt)).contains("browser_click", "browser_press_key")
                .doesNotContain("computer_use");

        Prompt computerUsePrompt = requests.get(1);
        assertThat(systemText(computerUsePrompt)).contains("# 当前浏览器驱动：Computer Use（纯视觉 Chrome 直连）")
                .contains("computer_use");
        assertThat(toolNames(computerUsePrompt)).contains("computer_use", "browser_file_upload", "browser_type")
                .doesNotContain("browser_click", "browser_press_key",
                        "browser_fill_form", "browser_select_option", "browser_set_date");
        String lastText = computerUsePrompt.getInstructions().getLast().getText();
        assertThat(lastText.indexOf("frame=")).isGreaterThanOrEqualTo(0);
        assertThat(lastText.indexOf("# 申请状态")).isGreaterThan(lastText.indexOf("frame="));
    }

    @Test
    void switchingDropsOldClaimsAndCoordinatesStayOnTheRightTabEvenAtTheSameUrl(@TempDir Path dir) {
        String url = "https://jobs.example.com/apply/1";
        FakeBrowser playwright = FakeBrowser.create(dir);
        FakeChrome chrome = new FakeChrome(FakeBrowser.jobPageSnapshot("demo"));
        try (var browser = new BrowserSession(chrome.launch(), playwright::launch, Map::of, false)) {
            assertThat(browser.computerUseEnabled()).isFalse();
            browser.open(url, "A");
            long pid = ((Number) playwright.records().getFirst().get("pid")).longValue();
            assertThat(browser.duringApplication(() -> browser.switchComputerUse(true, () -> {}))).isFalse();
            assertThat(browser.switchComputerUse(true, () -> {})).isTrue();
            assertThat(browser.computerUseEnabled()).isTrue();
            assertThat(ProcessHandle.of(pid).map(ProcessHandle::isAlive).orElse(false)).isFalse();
            assertThat(browser.ownsTab("A")).isFalse();

            var page = browser.open(url, "A");
            browser.open(url, "B");
            var policy = BrowserToolPolicy.Context.model(SnapshotIndex.of(page), List.of(url), null);
            var observe = Map.<String, Object>of("action", "observe");
            var frame = browser.visual("A", observe, policy, () -> false).frame();
            browser.visual("B", observe, policy, () -> false);
            var click = Map.<String, Object>of("action", "click", "frame", frame.id(), "x", 24, "y", 15);
            assertThatThrownBy(() -> browser.visual("B", click, policy, () -> false))
                    .isInstanceOf(BrowserException.ToolFailed.class);
            browser.visual("A", click, policy, () -> false);
            assertThatThrownBy(() -> browser.visual("A", click, policy, () -> false))
                    .isInstanceOf(BrowserException.ToolFailed.class);
            assertThat(chrome.actions).containsExactly("tab-1/observe", "tab-2/observe", "tab-1/click");
            assertThat(playwright.starts()).isOne();
            assertThat(browser.switchComputerUse(false, () -> {})).isTrue();
            assertThat(browser.computerUseEnabled()).isFalse();
            assertThat(chrome.alive()).isFalse();
        }
    }

    private static AgentServices services(TestStorage storage, BrowserSession browser) {
        return new AgentServices(storage.layout, storage.clock, browser, null, null, null,
                null, null, null, null, null);
    }

    private static String systemText(Prompt prompt) {
        return prompt.getInstructions().stream().filter(SystemMessage.class::isInstance)
                .map(Message::getText).collect(Collectors.joining("\n"));
    }

    private static List<String> toolNames(Prompt prompt) {
        return ((ToolCallingChatOptions) prompt.getOptions()).getToolCallbacks().stream()
                .map(callback -> callback.getToolDefinition().name()).toList();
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
}
