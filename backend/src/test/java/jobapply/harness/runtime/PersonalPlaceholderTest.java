package jobapply.harness.runtime;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Deque;
import java.util.LinkedList;
import java.util.List;
import java.util.Map;
import jobapply.agents.BaseAgent;
import jobapply.config.HarnessProperties;
import jobapply.config.PersonalSettingsService;
import jobapply.domain.Actor;
import jobapply.domain.AgentRun;
import jobapply.domain.JobPosting;
import jobapply.persistence.PersonalEnv;
import jobapply.persistence.TestStorage;
import jobapply.tools.AgentServices;
import jobapply.tools.BrowserSession;
import jobapply.tools.FakeChrome;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.ToolResponseMessage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.chat.prompt.ChatOptions;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.openai.OpenAiChatOptions;
import tools.jackson.databind.json.JsonMapper;

/**
 * C 级占位符端到端底线：资料登记 {@code {ID_NUMBER}}、personal.env 有值时，真实值只在发给浏览器的瞬间替换；
 * 模型请求、过程日志、填写报告、对话与 storage 其余文件都只有占位符。明文 C 级与空值占位符均拒绝；
 * 页面已有真实值时在快照交出前换回占位符。
 */
class PersonalPlaceholderTest {

    private static final String PROJECT = "demo";
    private static final String REAL = "ZX-ID-48151623";
    private static final String URL = "https://jobs.example.com/apply/c-class";

    @TempDir
    Path dir;

    @Test
    void theRealValueOnlyReachesTheBrowserAndPlaintextClassCIsStillRefused() throws Exception {
        TestStorage storage = TestStorage.create(dir.resolve("storage"));
        storage.project(PROJECT, "live");
        String session = storage.session(PROJECT);
        PersonalSettingsService settings = new PersonalSettingsService(storage.layout, storage.clock);
        settings.set("ID_NUMBER", REAL, null);
        settings.set("WORK_AUTHORIZATION", "虚构的授权", null);
        settings.clear("WORK_AUTHORIZATION");
        assertThat(storage.read(storage.layout.baseFacts())).contains("{ID_NUMBER}").contains("{WORK_AUTHORIZATION}")
                .doesNotContain(REAL);
        assertThat(settings.view().keys()).allSatisfy(row -> assertThat(row.toString()).doesNotContain(REAL));

        // 页面「姓名」框里用户亲手填了证件号：快照交给模型前必须还原为占位符
        String page = """
                - heading "示例科技 校园招聘" [level=1] [ref=e1]
                - textbox "姓名" [ref=e2]: %s
                - textbox "身份证号" [ref=e4]
                - textbox "工作授权" [ref=e5]
                - textbox "期望薪资（月薪，元）" [ref=e8]""".formatted(REAL);
        FakeChrome chrome = new FakeChrome(page);
        String job = storage.ledger().addLead(PROJECT, session, Actor.USER, new JobPosting("示例科技", "2027 校园招聘",
                "Backend Engineer", "JD-900", "campus-fulltime", List.of("上海"), URL, null,
                "self-campus", "user-link"), null).id();

        ScriptedModel model = new ScriptedModel(
                call("browser_type", Map.of("target", "e4", "element", "身份证号", "text", "{ID_NUMBER}",
                        "fact", "sensitive.id_number")),
                call("browser_type", Map.of("target", "e8", "element", "期望薪资（月薪，元）", "text", "30000")),
                call("browser_type", Map.of("target", "e5", "element", "是否已获得工作授权",
                        "text", "{WORK_AUTHORIZATION}")),
                text("能填的都填了，工作授权请你亲自选。"));

        AgentRun run;
        try (BrowserSession browser = new BrowserSession(chrome.launch(), new PersonalEnv(storage.layout)::values)) {
            BaseAgent agent = new BaseAgent(model, new AgentServices(storage.layout, storage.clock, browser, null,
                    null, null, null, null, null, HarnessProperties.defaults(), null));
            run = agent.apply(AgentRun.start(PROJECT, job, session, "示例科技", "Backend Engineer", URL, "开始申请。"),
                    new RunControl(null, null, null, HarnessProperties.defaults()::toolCallsPerRun), ignored -> {});
        }

        // 只有第一次填证件号发给了浏览器且已替换为真实值；明文薪资与空占位符都被拦下
        assertThat(chrome.typed).hasSize(1);
        assertThat(chrome.typed.getFirst().toString()).contains(REAL).doesNotContain("{ID_NUMBER}");
        assertThat(chrome.typed.toString()).doesNotContain("30000");

        // 模型看到的只有占位符；拒绝原因写明没有值与 C 级拦截
        String prompts = String.join("\n", model.prompts);
        assertThat(prompts).doesNotContain(REAL).contains("{ID_NUMBER}")
                .contains("{WORK_AUTHORIZATION} 在 personal.env 里没有值")
                .contains("「期望薪资（月薪，元）」是 C 级字段");
        assertThat(model.prompts.getFirst()).contains("textbox \"姓名\" [ref=e2]: {ID_NUMBER}");

        // 对话、报告、过程日志和 storage 里除 personal.env 外都没有真实值
        assertThat(JsonMapper.builder().build().writeValueAsString(run)).doesNotContain(REAL);
        assertThat(storage.read(storage.layout.fillReport(PROJECT, job))).contains("{ID_NUMBER}").doesNotContain(REAL);
        assertThat(storage.read(storage.layout.runLog(PROJECT, job))).doesNotContain(REAL);
        storage.snapshot().forEach((file, content) -> {
            if (!file.equals("settings/personal.env")) {
                assertThat(content).as(file).doesNotContain(REAL);
            }
        });
        assertThat(storage.read(storage.layout.personalEnvFile())).contains("ID_NUMBER=" + REAL);
    }

    private static AssistantMessage call(String tool, Map<String, Object> args) {
        return AssistantMessage.builder().content("").toolCalls(List.of(new AssistantMessage.ToolCall(
                "call-" + tool + "-" + args.hashCode(), "function", tool,
                JsonMapper.builder().build().writeValueAsString(args)))).build();
    }

    private static AssistantMessage text(String text) {
        return new AssistantMessage(text);
    }

    private static final class ScriptedModel implements ChatModel {

        final List<String> prompts = new ArrayList<>();
        private final Deque<AssistantMessage> replies;

        ScriptedModel(AssistantMessage... replies) {
            this.replies = new LinkedList<>(List.of(replies));
        }

        @Override
        public ChatOptions getOptions() {
            return OpenAiChatOptions.builder().model("fake-large").build();
        }

        @Override
        public ChatResponse call(Prompt prompt) {
            StringBuilder all = new StringBuilder();
            for (Message message : prompt.getInstructions()) {
                all.append(message.getText()).append('\n');
                if (message instanceof ToolResponseMessage tools) {
                    tools.getResponses().forEach(response -> all.append(response.responseData()).append('\n'));
                }
                if (message instanceof AssistantMessage assistant) {
                    assistant.getToolCalls().forEach(toolCall -> all.append(toolCall.arguments()).append('\n'));
                }
            }
            prompts.add(all.toString());
            AssistantMessage reply = replies.isEmpty() ? new AssistantMessage("没有了。") : replies.removeFirst();
            return new ChatResponse(List.of(new Generation(reply)));
        }
    }
}
