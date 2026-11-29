package jobapply.harness.plugins;

import java.time.Clock;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.function.Supplier;
import jobapply.domain.AgentRun;
import jobapply.domain.Timestamps;
import jobapply.harness.context.Conversation;
import jobapply.persistence.SessionCompactions;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.chat.messages.SystemMessage;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.prompt.Prompt;

/**
 * Session 上下文自动压缩（P-002，参考 Deep Agents {@code SummarizationMiddleware}：窗口用到一定比例时把早期对话总结成
 * 一条摘要，只留最近的原文；服务商报超长时强制总结再重试）。
 * <ul>
 *   <li><b>何时压缩</b>：每次调模型前估算这次要发的 token 数——上一次回复的 {@code promptTokens} 加上之后新加的对话的
 *       估算；这次运行还没有回复时整段估算。到了窗口的 {@link #TRIGGER}（80%）就压缩；服务商报上下文超长时
 *       （{@link #overflow}）下一次拼消息强制压缩，循环重试一次。</li>
 *   <li><b>怎么压缩</b>：从后往前留约 {@link #KEEP} 窗口的最近原文（至少 {@link #MIN_KEPT} 条，不从工具结果中间切开；
 *       超长兜底时只留 {@link #MIN_KEPT} 条），
 *       之前的部分连同上一次的摘要交给模型写成结构化摘要（{@link #SUMMARY_SYSTEM}），追加一行断点到
 *       {@code compactions.jsonl}（{@link SessionCompactions}）。</li>
 *   <li><b>发给模型的</b>：「摘要锚点」一条 + 断点之后的原文。存下的对话（{@code transcript.jsonl}）一条都不改。</li>
 * </ul>
 * 必须排在 Mode 的 {@code plugins:} 最后：前面的插件按对话下标工作（最新页面、旧结果），它们改完以后这里再截掉前面、
 * 平移最新页面的下标。断点的 {@code from} 是 {@code transcript.jsonl} 的下标，所以只用于把全部对话交给循环的 Session。
 */
public final class CompactionPlugin implements Plugin {

    /** 估算到窗口的这个比例就压缩。 */
    static final double TRIGGER = 0.8;
    /** 压缩后留下的最近原文大约占窗口的这个比例。 */
    static final double KEEP = 0.2;
    /** 至少留下最近这么多条原文。 */
    static final int MIN_KEPT = 2;
    /** 交给摘要模型时，每条工具结果、调用参数最多留这么多字。 */
    static final int RESULT_CHARS = 2_000;
    static final int ARGS_CHARS = 500;
    /** 每条消息额外算这么多 token（角色、分隔）。 */
    private static final int PER_TURN = 4;

    /** 锚点的开头：发给模型的第一条对话。 */
    public static final String ANCHOR = "系统：这个对话太长，早期的内容已经压缩成下面的摘要（原文仍完整保存在对话记录里，"
            + "用户在界面上看得到）。摘要之后是最近的原文。需要早期的细节时重新读取、查候选池或问用户，不要凭摘要编造。\n\n";

    static final String SUMMARY_SYSTEM = """
            你是对话压缩器。把求职助手和用户的一段早期对话（以及已有的摘要）合并成一份新的结构化摘要，交给助手继续工作。
            只写对话里真的出现过的事实，不推测、不编造；保留 Job id、公司名、岗位名、链接、文件名等原样；用户的偏好和明确要求尽量保留原话。
            用中文，总长不超过 1500 字，严格按下面的标题输出（某一节没有内容写「无」）：

            ## 用户目标与偏好
            ## 已完成的工作与结论
            ## 岗位与线索（公司 · 岗位 · Job id · 链接 · 状态）
            ## 进行中与下一步
            ## 用户原话与约束
            """;

    static final String APPLY_SUMMARY_SYSTEM = """
            你是求职投递工作台的对话压缩器。把投递助手和用户的一段早期步骤/对话（以及已有的摘要）结合当前申请状态与 Plan，合并成一份新的结构化摘要，交给助手继续填表。
            注意：系统的「# 申请状态」（当前阶段、Plan 步骤、字段清单与状态、决定和站点规律）每一步都会自动附在对话末尾，不需要在这里逐条抄写字段表；重点保留结构化状态里没有的对话脉络、用户原话和踩坑经验。
            只写对话与状态里真的出现过的事实，不推测、不编造；用户的回答、插话、偏好和明确约束尽量保留原话。
            用中文，总长不超过 1500 字，严格按下面的标题输出（某一节没有内容写「无」）：

            ## 用户原话与约束（回答、插话、偏好原样保留）
            ## 简历选择与修改结论
            ## 已完成的 Plan 阶段与页面进展
            ## 站点/控件踩坑与有效做法
            ## 待解决与下一步
            """;

    private static final Logger log = LoggerFactory.getLogger(CompactionPlugin.class);

    private final ChatModel summarizer;
    private final String provider;
    private final int window;
    private final SessionCompactions store;
    private final Clock clock;
    private final Supplier<String> stateSupplier;
    private SessionCompactions.Record anchor;
    private boolean loaded;
    /** 上一次回复的 promptTokens 和那次发出时对话有几条；没有时为 0 / -1。 */
    private long lastPrompt;
    private int lastTurns = -1;
    private int sentTurns;
    /** 服务商报了超长：下一次拼消息时不看阈值，直接压缩。 */
    private boolean force;

    /**
     * @param summarizer 写摘要的模型（主模型或辅助模型）
     * @param window     上下文窗口（token）
     * @param store      断点存在哪
     */
    public CompactionPlugin(ChatModel summarizer, int window, SessionCompactions store, Clock clock) {
        this(summarizer, UsagePlugin.OPENAI, window, store, clock, null);
    }

    /**
     * @param summarizer    写摘要的模型（主模型或辅助模型）
     * @param provider      接口格式（{@link UsagePlugin#OPENAI} / {@link UsagePlugin#ANTHROPIC} / {@link UsagePlugin#CHATGPT}）
     * @param window        上下文窗口（token）
     * @param store         断点存在哪
     * @param stateSupplier 投递工作台模式提供最新申请状态与 Plan；Session 模式为 null
     */
    public CompactionPlugin(ChatModel summarizer, String provider, int window, SessionCompactions store, Clock clock,
                            Supplier<String> stateSupplier) {
        this.summarizer = summarizer;
        this.provider = provider == null ? UsagePlugin.OPENAI : provider;
        this.window = window;
        this.store = store;
        this.clock = clock;
        this.stateSupplier = stateSupplier;
    }

    @Override
    public void context(ContextView view) {
        if (!loaded) {
            anchor = store.latest().orElse(null);
            loaded = true;
        }
        List<AgentRun.Turn> turns = view.turns();
        sentTurns = turns.size();
        long estimate = estimate(view);
        if (force || estimate >= TRIGGER * window) {
            compact(turns, estimate, force ? SessionCompactions.OVERFLOW : SessionCompactions.THRESHOLD);
            force = false;
        }
        apply(view);
    }

    @Override
    public boolean overflow(RuntimeException error) {
        if (!isOverflow(error)) {
            return false;
        }
        force = true;
        return true;
    }

    @Override
    public void response(ChatResponse response) {
        var usage = response == null || response.getMetadata() == null ? null : response.getMetadata().getUsage();
        long prompt = UsagePlugin.tokens(usage, provider).input();
        if (prompt > 0) {
            lastPrompt = prompt;
            lastTurns = sentTurns;
        } else {
            lastPrompt = 0;
            lastTurns = -1;
        }
    }

    /** 这次要发的 token 数：有上一次的 promptTokens 时加上新对话的估算，否则整段估算（断点之前的换成摘要）。 */
    long estimate(ContextView view) {
        List<AgentRun.Turn> turns = view.turns();
        if (lastPrompt > 0 && lastTurns >= 0 && lastTurns <= turns.size()) {
            return lastPrompt + tokens(turns.subList(lastTurns, turns.size()));
        }
        int from = anchor == null ? 0 : Math.min(anchor.from(), turns.size());
        return tokens(view.system()) + tokens(view.context()) + tokens(view.tail())
                + (anchor == null ? 0 : tokens(anchor.summary()))
                + tokens(turns.subList(from, turns.size()));
    }

    /** 留最近的原文，前面的（连同上一次的摘要）写成新摘要，记一行断点。写不出摘要时这次不压缩。 */
    private void compact(List<AgentRun.Turn> turns, long estimate, String reason) {
        int n = turns.size();
        int start = anchor == null ? 0 : Math.min(anchor.from(), n);
        // 服务商已经说超长了：只留最近 MIN_KEPT 条原文
        long budget = SessionCompactions.OVERFLOW.equals(reason) ? 0 : (long) (KEEP * window);
        int keep = n;
        long kept = 0;
        while (keep > start) {
            long size = tokens(turns.get(keep - 1));
            if (n - keep >= MIN_KEPT && kept + size > budget) {
                break;
            }
            kept += size;
            keep--;
        }
        // 不从工具结果中间切开：留下的第一条是工具结果时，把发出调用的那条也留下
        while (keep > start && keep < n && AgentRun.Turn.TOOL.equals(turns.get(keep).role())) {
            keep--;
        }
        if (keep <= start) {
            return;
        }
        String summary = summarize(anchor == null ? null : anchor.summary(), turns.subList(start, keep));
        if (summary == null) {
            return;
        }
        SessionCompactions.Record record = new SessionCompactions.Record(Timestamps.now(clock), keep, n, summary,
                reason, estimate, window);
        store.append(record);
        anchor = record;
        // 上一次的 promptTokens 是压缩前的，作废
        lastPrompt = 0;
        lastTurns = -1;
    }

    /** 让模型写摘要；出错或写了空的时为 null（记日志，不挡住这次对话）。 */
    private String summarize(String previous, List<AgentRun.Turn> turns) {
        String systemPrompt;
        String input;
        int clipLimit = Math.max(4_000, window / 2);
        if (stateSupplier == null) {
            systemPrompt = SUMMARY_SYSTEM;
            input = "# 已有的摘要\n\n" + (previous == null ? "（还没有）" : previous)
                    + "\n\n# 需要并入摘要的对话\n\n" + clip(render(turns), clipLimit);
        } else {
            systemPrompt = APPLY_SUMMARY_SYSTEM;
            String state = stateSupplier.get();
            String userTurns = renderUserTurns(turns);
            input = "# 已有的摘要\n\n" + (previous == null ? "（还没有）" : previous)
                    + "\n\n# 当前申请状态与 Plan（系统实时维护，后续每步仍会自动提供）\n\n"
                    + (state == null || state.isBlank() ? "（无）" : state)
                    + "\n\n# 早期对话里的用户原话与插话\n\n" + userTurns
                    + "\n\n# 需要并入摘要的早期步骤\n\n" + clip(render(turns), clipLimit);
        }
        try {
            ChatResponse response = summarizer.call(new Prompt(List.of(new SystemMessage(systemPrompt),
                    new UserMessage(input))));
            String text = response == null || response.getResults().isEmpty() ? null
                    : response.getResults().getLast().getOutput().getText();
            return text == null || text.isBlank() ? null : text.strip();
        } catch (RuntimeException e) {
            log.warn("上下文压缩没有写出摘要：{}", e.getMessage());
            return null;
        }
    }

    private static String renderUserTurns(List<AgentRun.Turn> turns) {
        StringBuilder out = new StringBuilder();
        for (AgentRun.Turn turn : turns) {
            if (AgentRun.Turn.USER.equals(turn.role())) {
                String content = text(turn.text());
                if (!content.isEmpty()) {
                    out.append("- ").append(content).append('\n');
                }
            }
        }
        return out.isEmpty() ? "（无）" : out.toString().stripTrailing();
    }

    /** 发给模型的：锚点 + 断点之后的原文；最新页面的下标跟着平移。 */
    private void apply(ContextView view) {
        if (anchor == null) {
            return;
        }
        List<AgentRun.Turn> turns = view.turns();
        int from = Math.min(anchor.from(), turns.size());
        while (from < turns.size() && AgentRun.Turn.TOOL.equals(turns.get(from).role())) {
            from++;
        }
        List<AgentRun.Turn> out = new ArrayList<>(turns.size() - from + 1);
        out.add(AgentRun.Turn.note(ANCHOR + anchor.summary()));
        out.addAll(turns.subList(from, turns.size()));
        view.turns(out);
        view.latest(shift(view.latest(), from));
    }

    private static Conversation.LatestPage shift(Conversation.LatestPage page, int from) {
        if (page == null || page.turn() < from) {
            return null;
        }
        return new Conversation.LatestPage(page.page(), page.turn() - from + 1, page.resultId(),
                shift(page.base(), from));
    }

    /** 交给摘要模型的对话原文：一条一段，工具结果和参数截短，页面不放。 */
    static String render(List<AgentRun.Turn> turns) {
        StringBuilder out = new StringBuilder();
        for (AgentRun.Turn turn : turns) {
            switch (turn.role()) {
                case AgentRun.Turn.USER -> out.append("[用户] ").append(text(turn.text()));
                case AgentRun.Turn.ASSISTANT -> {
                    out.append("[助手] ").append(text(turn.text()));
                    for (AgentRun.ToolCall call : turn.calls()) {
                        out.append("\n  调用 ").append(call.name()).append(' ')
                                .append(clip(text(call.arguments()), ARGS_CHARS));
                    }
                }
                case AgentRun.Turn.TOOL -> {
                    for (AgentRun.ToolResult result : turn.results()) {
                        out.append("[工具结果 ").append(result.name()).append("] ")
                                .append(clip(text(result.text()), RESULT_CHARS)).append('\n');
                    }
                }
                case AgentRun.Turn.PAGE -> out.append("[页面快照，已省略]");
                default -> out.append("[系统说明] ").append(clip(text(turn.text()), RESULT_CHARS));
            }
            out.append("\n\n");
        }
        return out.toString();
    }

    /** 超长时留开头 30% 和结尾 70%（最早的目标和最近的进展都在）。 */
    static String clip(String text, int max) {
        if (text.length() <= max) {
            return text;
        }
        int head = max * 3 / 10;
        return text.substring(0, head) + "\n……（中间省略）……\n" + text.substring(text.length() - (max - head));
    }

    private static String text(String value) {
        return value == null ? "" : value.strip();
    }

    static long tokens(List<AgentRun.Turn> turns) {
        long total = 0;
        for (AgentRun.Turn turn : turns) {
            total += tokens(turn);
        }
        return total;
    }

    static long tokens(AgentRun.Turn turn) {
        long total = PER_TURN + tokens(turn.text()) + tokens(turn.thinking());
        for (AgentRun.ToolCall call : turn.calls()) {
            total += tokens(call.name()) + tokens(call.arguments());
        }
        for (AgentRun.ToolResult result : turn.results()) {
            total += tokens(result.text());
        }
        return total;
    }

    /** 粗略估算：中日韩字一个算一个 token，其余每 4 个字符算一个。 */
    static long tokens(String text) {
        if (text == null || text.isEmpty()) {
            return 0;
        }
        long cjk = 0;
        long other = 0;
        for (int i = 0; i < text.length(); ) {
            int cp = text.codePointAt(i);
            Character.UnicodeScript script = Character.UnicodeScript.of(cp);
            if (script == Character.UnicodeScript.HAN || script == Character.UnicodeScript.HIRAGANA
                    || script == Character.UnicodeScript.KATAKANA || script == Character.UnicodeScript.HANGUL) {
                cjk++;
            } else {
                other++;
            }
            i += Character.charCount(cp);
        }
        return cjk + (other + 3) / 4;
    }

    /** 服务商报上下文超长（按错误原文认，不依赖具体 SDK；参考 Deep Agents {@code _is_context_overflow}）。 */
    static boolean isOverflow(Throwable error) {
        for (Throwable e = error; e != null; e = e.getCause() == e ? null : e.getCause()) {
            String message = e.getMessage() == null ? "" : e.getMessage().toLowerCase(Locale.ROOT);
            for (String marker : OVERFLOW_MARKERS) {
                if (message.contains(marker)) {
                    return true;
                }
            }
        }
        return false;
    }

    private static final List<String> OVERFLOW_MARKERS = List.of("context_length_exceeded",
            "contextwindowexceeded", "maximum context length", "exceeds the context window",
            "exceeds the available context size", "context window exceeded", "context limit exceeded",
            "input tokens exceed", "prompt is too long", "input is too long", "too many tokens",
            "context length", "reduce the length of the messages");
}
