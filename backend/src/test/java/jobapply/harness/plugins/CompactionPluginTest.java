package jobapply.harness.plugins;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import jobapply.agents.Mode;
import jobapply.agents.Modes;
import java.util.concurrent.atomic.AtomicInteger;
import jobapply.domain.AgentRun;
import jobapply.domain.ApplicationState;
import jobapply.harness.context.StateView;
import jobapply.harness.runtime.AgentLoopEngine;
import jobapply.harness.runtime.LoopEnd;
import jobapply.harness.runtime.RunControl;
import jobapply.harness.runtime.ToolBox;
import jobapply.persistence.SessionCompactions;
import jobapply.persistence.SessionRepository;
import jobapply.persistence.TestStorage;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.metadata.ChatResponseMetadata;
import org.springframework.ai.chat.metadata.DefaultUsage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.chat.prompt.ChatOptions;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.openai.OpenAiChatOptions;

/**
 * Session 上下文自动压缩（P-002 T05）：到 80% 才压缩、发给模型的是「摘要锚点 + 最近原文」、服务商报超长时压缩后重试一次、
 * {@code transcript.jsonl} 原文一字不改。
 */
class CompactionPluginTest {

    private static final int WINDOW = 1_000;
    private static final String SUMMARY = "## 用户目标与偏好\n找上海的后端实习";

    @TempDir
    Path dir;
    private TestStorage storage;
    private String session;
    private SessionCompactions store;
    private Summarizer summarizer;

    @BeforeEach
    void setUp() {
        storage = TestStorage.create(dir.resolve("storage"));
        storage.project("alpha", "live");
        session = storage.session("alpha");
        store = new SessionCompactions(storage.layout, "alpha", session);
        summarizer = new Summarizer();
    }

    @Test
    void compactsOnlyWhenTheEstimateReachesEightyPercent() {
        CompactionPlugin plugin = plugin();
        // 每条约 100 token（100 个汉字），7 条约 730：不到 800
        List<AgentRun.Turn> turns = rounds(7);
        ContextView view = view(turns);
        plugin.context(view);
        assertThat(store.read()).isEmpty();
        assertThat(summarizer.calls.get()).isZero();
        assertThat(view.turns()).hasSize(7);

        // 再加两条，约 930：超过 800，压缩
        List<AgentRun.Turn> longer = rounds(9);
        ContextView next = view(longer);
        plugin.context(next);
        assertThat(summarizer.calls.get()).isEqualTo(1);
        List<SessionCompactions.Record> records = store.read();
        assertThat(records).hasSize(1);
        assertThat(records.getFirst().reason()).isEqualTo(SessionCompactions.THRESHOLD);
        assertThat(records.getFirst().upTo()).isEqualTo(9);
        assertThat(records.getFirst().from()).isBetween(1, 7);
    }

    @Test
    void lastPromptTokensTriggerCompactionEvenWhenTheTextLooksShort() {
        CompactionPlugin plugin = plugin();
        // 约 310 token 的对话，自己估算远不到 800
        List<AgentRun.Turn> turns = new ArrayList<>(rounds(3));
        plugin.context(view(turns));
        assertThat(store.read()).isEmpty();
        // 服务商说上一次的提示已经有 700 token（工具定义、系统提示都算在里面），再加两条约 200：到了 80%
        plugin.response(usage(700));
        turns.addAll(rounds(5).subList(3, 5));
        plugin.context(view(turns));
        assertThat(store.read()).singleElement()
                .satisfies(record -> assertThat(record.tokens()).isGreaterThanOrEqualTo(800));
    }

    @Test
    void sendsSummaryAnchorPlusRecentTurnsAndReusesTheAnchor() {
        CompactionPlugin plugin = plugin();
        List<AgentRun.Turn> turns = rounds(9);
        ContextView view = view(turns);
        plugin.context(view);
        int from = store.read().getFirst().from();

        List<AgentRun.Turn> sent = view.turns();
        assertThat(sent.getFirst().role()).isEqualTo(AgentRun.Turn.NOTE);
        assertThat(sent.getFirst().text()).startsWith(CompactionPlugin.ANCHOR).endsWith(SUMMARY);
        assertThat(sent.subList(1, sent.size())).isEqualTo(turns.subList(from, turns.size()));
        assertThat(sent.get(1).role()).isNotEqualTo(AgentRun.Turn.TOOL);

        // 下一次调模型：沿用断点，不再写摘要
        turns.add(AgentRun.Turn.assistant("好", List.of()));
        ContextView again = view(turns);
        plugin.context(again);
        assertThat(summarizer.calls.get()).isEqualTo(1);
        assertThat(again.turns().getFirst().text()).endsWith(SUMMARY);
        assertThat(again.turns()).hasSize(turns.size() - from + 1);

        // 新的一次运行（新插件）从 compactions.jsonl 读回断点
        ContextView reloaded = view(turns);
        plugin().context(reloaded);
        assertThat(reloaded.turns().getFirst().text()).endsWith(SUMMARY);
    }

    @Test
    void neverCutsBetweenAToolCallAndItsResult() {
        CompactionPlugin plugin = plugin();
        List<AgentRun.Turn> turns = new ArrayList<>(rounds(6));
        turns.add(AgentRun.Turn.assistant(null, List.of(new AgentRun.ToolCall("c1", "web_search", "{}"))));
        turns.add(AgentRun.Turn.tool(List.of(new AgentRun.ToolResult("c1", "web_search", "字".repeat(300)))));
        ContextView view = view(turns);
        plugin.context(view);
        List<AgentRun.Turn> sent = view.turns();
        assertThat(store.read()).hasSize(1);
        assertThat(sent.get(1).role()).isNotEqualTo(AgentRun.Turn.TOOL);
        assertThat(sent).anyMatch(turn -> AgentRun.Turn.TOOL.equals(turn.role()));
    }

    @Test
    void overflowErrorCompactsAndRetriesOnce() {
        CompactionPlugin plugin = plugin();
        // 估算远不到 80%，但服务商报超长
        List<AgentRun.Turn> history = List.of(AgentRun.Turn.user("早先的问题"), AgentRun.Turn.assistant("早先的回答",
                List.of()), AgentRun.Turn.user("中间的问题"), AgentRun.Turn.assistant("中间的回答", List.of()),
                AgentRun.Turn.user("现在的问题"));
        OverflowOnce main = new OverflowOnce();
        AgentLoopEngine engine = new AgentLoopEngine(main, "系统", false, new ToolBox(List.of()),
                new PluginChain(List.of(plugin)), new RunControl(null, null, null, null), storage.clock, history,
                null);
        LoopEnd end = engine.run();

        assertThat(end).isInstanceOf(LoopEnd.Answered.class);
        assertThat(((LoopEnd.Answered) end).text()).isEqualTo("好的");
        assertThat(main.calls.get()).isEqualTo(2);
        assertThat(store.read()).singleElement()
                .satisfies(record -> assertThat(record.reason()).isEqualTo(SessionCompactions.OVERFLOW));
        // 重试那次发的是锚点 + 最近的原文
        assertThat(main.lastPrompt.stream().anyMatch(m -> m.getText() != null
                && m.getText().startsWith(CompactionPlugin.ANCHOR))).isTrue();
        assertThat(main.lastPrompt.stream().noneMatch(m -> "早先的问题".equals(m.getText()))).isTrue();
    }

    @Test
    void otherErrorsAreNotRetried() {
        assertThat(plugin().overflow(new IllegalStateException("401 Unauthorized"))).isFalse();
        assertThat(CompactionPlugin.isOverflow(new RuntimeException("wrapped",
                new RuntimeException("This model's maximum context length is 128000 tokens")))).isTrue();
    }

    @Test
    void transcriptStaysByteForByteUnchanged() throws Exception {
        SessionRepository sessions = storage.sessions();
        rounds(9).forEach(turn -> sessions.appendTurn("alpha", session, turn));
        Path transcript = storage.layout.transcript("alpha", session);
        byte[] before = Files.readAllBytes(transcript);

        List<AgentRun.Turn> history = sessions.readTurns("alpha", session).stream()
                .map(SessionRepository.TimedTurn::turn).toList();
        CompactionPlugin plugin = plugin();
        ContextView view = view(history);
        plugin.context(view);
        plugin.context(view(history));

        assertThat(store.read()).hasSize(1);
        assertThat(view.turns()).hasSizeLessThan(history.size());
        assertThat(Files.readAllBytes(transcript)).isEqualTo(before);
        assertThat(sessions.readTurns("alpha", session)).hasSize(9);
    }

    @Test
    void applyCompactionIncludesPlanStateAndUserTurnsAndPreservesTail() {
        String job = "2026-10-22-001";
        SessionCompactions jobStore = SessionCompactions.forJob(storage.layout, "alpha", job);
        ApplicationState state = new ApplicationState("第 2/4 步：教育经历",
                List.of(new ApplicationState.Step("核对简历", "done"),
                        new ApplicationState.Step("填写教育经历", "doing")),
                List.of(new ApplicationState.Field("edu.school", "教育经历", "学校", "text", "Example Univ",
                        "edu.school", ApplicationState.VERIFIED, null, List.of(), null)),
                List.of("站点日期框需要点确定"));
        String stateText = StateView.render("Example · Backend Intern", state);
        String prompt = Modes.get(storage.layout, Modes.APPLY).template(Mode.COMPACTION, Map.of());
        CompactionPlugin plugin = new CompactionPlugin(summarizer, UsagePlugin.OPENAI, WINDOW, jobStore,
                storage.clock, prompt, () -> stateText);

        List<AgentRun.Turn> turns = new ArrayList<>();
        turns.add(AgentRun.Turn.user("优先用英文简历，遇到城市写 Shanghai"));
        turns.addAll(rounds(8));
        List<AgentRun.Turn> snapshot = List.copyOf(turns);
        ContextView view = view(turns);
        view.tail(stateText);

        plugin.context(view);

        assertThat(jobStore.read()).hasSize(1);
        assertThat(summarizer.lastSystem).isEqualTo(prompt);
        assertThat(summarizer.lastInput)
                .contains("第 2/4 步：教育经历")
                .contains("[doing] 填写教育经历")
                .contains("优先用英文简历，遇到城市写 Shanghai");
        assertThat(view.tail()).isEqualTo(stateText);
        assertThat(view.turns().getFirst().role()).isEqualTo(AgentRun.Turn.NOTE);
        assertThat(view.turns().getFirst().text()).startsWith(CompactionPlugin.ANCHOR);
        assertThat(turns).isEqualTo(snapshot);
    }

    @Test
    void anthropicCacheTokensCountTowardEightyPercentThreshold() {
        CompactionPlugin plugin = new CompactionPlugin(summarizer, UsagePlugin.ANTHROPIC, WINDOW, store,
                storage.clock, sessionPrompt(), null);
        List<AgentRun.Turn> turns = new ArrayList<>(rounds(3));
        plugin.context(view(turns));
        assertThat(store.read()).isEmpty();

        // Anthropic：input_tokens=50 只算未命中部分，加上 cacheRead=600 + cacheWrite=100 才反映真实 750 token 上下文
        ChatResponse response = new ChatResponse(List.of(new Generation(new AssistantMessage("x"))),
                ChatResponseMetadata.builder()
                        .usage(new DefaultUsage(50, 10, 60, null, 600L, 100L))
                        .build());
        plugin.response(response);
        turns.addAll(rounds(5).subList(3, 5));
        plugin.context(view(turns));

        assertThat(store.read()).singleElement()
                .satisfies(record -> assertThat(record.tokens()).isGreaterThanOrEqualTo(800));
    }

    private CompactionPlugin plugin() {
        return new CompactionPlugin(summarizer, UsagePlugin.OPENAI, WINDOW, store, storage.clock, sessionPrompt(),
                null);
    }

    /** 摘要提示词在 Mode 里（P-003）：用内置 session Mode 的 templates.compaction。 */
    private String sessionPrompt() {
        return Modes.get(storage.layout, Modes.SESSION).template(Mode.COMPACTION, Map.of());
    }

    private static ContextView view(List<AgentRun.Turn> turns) {
        return new ContextView("系统", turns);
    }

    /** 用户和助手交替，每条 100 个汉字（约 100 token）。 */
    private static List<AgentRun.Turn> rounds(int count) {
        List<AgentRun.Turn> turns = new ArrayList<>();
        for (int i = 0; i < count; i++) {
            String text = "第" + i + "条" + "字".repeat(96);
            turns.add(i % 2 == 0 ? AgentRun.Turn.user(text) : AgentRun.Turn.assistant(text, List.of()));
        }
        return turns;
    }

    private static ChatResponse usage(int promptTokens) {
        return new ChatResponse(List.of(new Generation(new AssistantMessage("x"))),
                ChatResponseMetadata.builder().usage(new DefaultUsage(promptTokens, 10)).build());
    }

    /** 写摘要的模型：数一下被调了几次，记住最近一次收到的系统与输入。 */
    private static final class Summarizer implements ChatModel {

        final AtomicInteger calls = new AtomicInteger();
        String lastSystem;
        String lastInput;

        @Override
        public ChatResponse call(Prompt prompt) {
            calls.incrementAndGet();
            List<Message> instructions = prompt.getInstructions();
            if (instructions.size() >= 2) {
                lastSystem = instructions.get(0).getText();
                lastInput = instructions.get(1).getText();
            }
            return new ChatResponse(List.of(new Generation(new AssistantMessage(SUMMARY))));
        }
    }

    /** 主模型：第一次报上下文超长，第二次回一句话。 */
    private static final class OverflowOnce implements ChatModel {

        final AtomicInteger calls = new AtomicInteger();
        List<Message> lastPrompt = List.of();

        @Override
        public ChatOptions getOptions() {
            return OpenAiChatOptions.builder().model("fake-large").build();
        }

        @Override
        public ChatResponse call(Prompt prompt) {
            lastPrompt = prompt.getInstructions();
            if (calls.incrementAndGet() == 1) {
                throw new IllegalArgumentException("400 Bad Request: context_length_exceeded");
            }
            return new ChatResponse(List.of(new Generation(new AssistantMessage("好的"))));
        }
    }
}
