package jobapply.workflow;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.awaitility.Awaitility.await;

import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Function;
import jobapply.domain.AgentRun;
import jobapply.harness.plugins.DesktopPlugin;
import jobapply.persistence.TestStorage;
import jobapply.tools.BrowserSession;
import jobapply.tools.FakeBrowser;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.chat.prompt.ChatOptions;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.model.tool.ToolCallingChatOptions;
import org.springframework.ai.openai.OpenAiChatOptions;
import reactor.core.publisher.Flux;

/** Session 本机操作的底线保障：接管与排队保护、插件化统一能力、实例级独占锁。只跑假模型，不调用本机输入。 */
class DesktopSessionTest {

    @Test
    void holdsQueuedMessagesThroughStopAndHandoffUntilExplicitResume(@TempDir Path dir) {
        TestStorage storage = TestStorage.create(dir.resolve("storage"));
        storage.project("alpha", "live");
        String id = storage.session("alpha");
        List<String> requests = new CopyOnWriteArrayList<>();
        ChatModel model = fakeModel(prompt -> {
            String text = prompt.getInstructions().getLast().getText();
            requests.add(text);
            if ("开始".equals(text)) {
                return Flux.never();
            }
            AssistantMessage answer = "继续".equals(text) ? AssistantMessage.builder().content("")
                    .toolCalls(List.of(new AssistantMessage.ToolCall("handoff", "function", "ask_user",
                            "{\"message\":\"请确认窗口\"}"))).build() : new AssistantMessage("已完成");
            return Flux.just(new ChatResponse(List.of(new Generation(answer))));
        });
        try (BrowserSession browser = new BrowserSession(FakeBrowser.create(dir.resolve("browser")).launch());
             JobThreadService jobs = new JobThreadService(storage.layout, storage.clock, browser, () -> model, null);
             SessionRunner runner = new SessionRunner(storage.layout, storage.clock, browser, () -> model, null,
                     null, jobs)) {
            runner.send(id, "开始", List.of(), false, true);
            await().until(() -> requests.size() == 1);
            runner.send(id, "插话", List.of(), false, true);
            runner.send(id, "排队", List.of(), true, true);
            runner.stop(id);
            await().until(() -> runner.activeSessions().isEmpty());
            assertThat(requests).containsExactly("开始");
            assertThat(runner.desktopPaused(id)).isTrue();
            assertThatThrownBy(() -> runner.regenerate(id)).isInstanceOf(ApplicationException.Conflict.class);
            runner.send(id, "继续", List.of(), false, true);
            await().until(() -> runner.activeSessions().isEmpty());
            assertThat(runner.queued(id)).extracting(AgentRun.Turn::text).containsExactly("排队");
            runner.send(id, "已确认", List.of(), false, true);
            await().until(() -> runner.activeSessions().isEmpty());
            assertThat(requests).containsExactly("开始", "继续", "已确认", "排队");
            assertThat(runner.desktopPaused(id)).isFalse();
        }
    }

    @Test
    void desktopSessionKeepsUnifiedSessionToolsAndInjectsDesktopGuidance(@TempDir Path dir) {
        TestStorage storage = TestStorage.create(dir.resolve("storage"));
        storage.project("alpha", "live");
        String desktopSession = storage.session("alpha");
        String normalSession = storage.session("alpha");
        List<Prompt> prompts = new CopyOnWriteArrayList<>();
        ChatModel model = fakeModel(prompt -> {
            prompts.add(prompt);
            return Flux.just(new ChatResponse(List.of(new Generation(new AssistantMessage("已收到")))));
        });
        try (BrowserSession browser = new BrowserSession(FakeBrowser.create(dir.resolve("browser")).launch());
             JobThreadService jobs = new JobThreadService(storage.layout, storage.clock, browser, () -> model, null);
             SessionRunner runner = new SessionRunner(storage.layout, storage.clock, browser, () -> model, null,
                     null, jobs)) {
            runner.send(desktopSession, "参考简历帮我在文本编辑里起草一段自我介绍", List.of(), false, true);
            await().until(() -> runner.activeSessions().isEmpty());
            assertThat(prompts).hasSize(1);
            Prompt desktopPrompt = prompts.getFirst();
            String desktopSystem = desktopPrompt.getInstructions().getFirst().getText();
            assertThat(desktopSystem)
                    .contains("你是用户的求职助手")
                    .contains(DesktopPlugin.GUIDANCE);
            List<String> desktopTools = toolNames(desktopPrompt);
            assertThat(desktopTools)
                    .contains("desktop", "read_resume", "list_jobs", "remember", "ask_user", "web_search")
                    .doesNotHaveDuplicates();

            runner.send(normalSession, "帮我看看候选池", List.of(), false, false);
            await().until(() -> runner.activeSessions().isEmpty());
            assertThat(prompts).hasSize(2);
            Prompt normalPrompt = prompts.get(1);
            assertThat(normalPrompt.getInstructions().getFirst().getText())
                    .contains("你是用户的求职助手")
                    .doesNotContain(DesktopPlugin.GUIDANCE);
            assertThat(toolNames(normalPrompt))
                    .contains("read_resume", "list_jobs", "remember", "ask_user")
                    .doesNotContain("desktop");
        }
    }

    private static List<String> toolNames(Prompt prompt) {
        ToolCallingChatOptions options = (ToolCallingChatOptions) prompt.getOptions();
        return options.getToolCallbacks().stream().map(cb -> cb.getToolDefinition().name()).toList();
    }

    private static ChatModel fakeModel(Function<Prompt, Flux<ChatResponse>> handler) {
        return new ChatModel() {
            @Override
            public ChatOptions getOptions() {
                return OpenAiChatOptions.builder().model("fake-large").build();
            }

            @Override
            public ChatResponse call(Prompt prompt) {
                throw new UnsupportedOperationException();
            }

            @Override
            public Flux<ChatResponse> stream(Prompt prompt) {
                return handler.apply(prompt);
            }
        };
    }
}
