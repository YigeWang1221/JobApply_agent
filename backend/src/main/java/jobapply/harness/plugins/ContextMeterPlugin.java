package jobapply.harness.plugins;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import jobapply.domain.AgentRun;
import jobapply.domain.ContextUse;
import jobapply.harness.context.Conversation;
import jobapply.tools.Tool;

/**
 * 上下文明细（P-004 T04，仿 Claude Code 的 Context 面板）：只量不改。由 {@code BaseAgent} 在会自动压缩的 Mode 里接在
 * 插件链靠后（{@code CompactionPlugin} 与收尾插件之后、用量插件之前），所以看到的是最终要发出去的那份
 * {@link ContextView}。
 * <ul>
 *   <li>{@link #tools}：记下最终交给模型的工具定义（名字、说明、参数 Schema）的估算；</li>
 *   <li>{@link #context}：把这次要发的内容按类别估算（字符数估算，同 {@code CompactionPlugin#tokens(String)}）——
 *       系统提示词、上下文里的 skill 目录、其余上下文（资料 / 记忆）、申请状态、最新页面快照、压缩摘要、对话历史；</li>
 *   <li>{@link #use}：拿到服务商报的真实输入 token 后按比例校正，使各类之和正好等于真实已用。</li>
 * </ul>
 */
public final class ContextMeterPlugin implements Plugin {

    /** 上下文里 skill 目录那一节的标题开头（ResearchContextPlugin、FollowupContextPlugin、FillContext 都这样写）。 */
    static final String SKILL_SECTION = "# skill 目录";

    private long toolTokens;
    private Map<String, Long> estimate = Map.of();

    @Override
    public List<Tool> tools(List<Tool> tools) {
        long total = 0;
        for (Tool tool : tools) {
            if (tool.advertised()) {
                var definition = tool.definition();
                total += CompactionPlugin.tokens(definition.name()) + CompactionPlugin.tokens(definition.description())
                        + CompactionPlugin.tokens(definition.inputSchema());
            }
        }
        toolTokens = total;
        return tools;
    }

    @Override
    public void context(ContextView view) {
        Map<String, Long> parts = new LinkedHashMap<>();
        parts.put(ContextUse.SYSTEM, CompactionPlugin.tokens(view.system()));
        parts.put(ContextUse.TOOLS, toolTokens);
        long skills = 0;
        long memory = 0;
        for (String section : sections(view.context())) {
            if (section.startsWith(SKILL_SECTION)) {
                skills += CompactionPlugin.tokens(section);
            } else {
                memory += CompactionPlugin.tokens(section);
            }
        }
        parts.put(ContextUse.SKILLS, skills);
        parts.put(ContextUse.MEMORY, memory);
        parts.put(ContextUse.STATE, CompactionPlugin.tokens(view.tail()));
        long page = 0;
        for (Conversation.LatestPage latest = view.latest(); latest != null; latest = latest.base()) {
            if (latest.page() != null) {
                page += CompactionPlugin.tokens(Conversation.render(latest.page()));
            }
        }
        parts.put(ContextUse.PAGE, page);
        List<AgentRun.Turn> turns = view.turns();
        long summary = 0;
        long messages = 0;
        for (int i = 0; i < turns.size(); i++) {
            AgentRun.Turn turn = turns.get(i);
            long size = CompactionPlugin.tokens(turn);
            if (i == 0 && AgentRun.Turn.NOTE.equals(turn.role()) && turn.text() != null
                    && turn.text().startsWith(CompactionPlugin.ANCHOR)) {
                summary += size;
            } else {
                messages += size;
            }
        }
        parts.put(ContextUse.SUMMARY, summary);
        parts.put(ContextUse.MESSAGES, messages);
        estimate = parts;
    }

    /**
     * 这次调用的上下文占用：{@code tokens} 是服务商报的真实输入 token，各类别的估算按比例放缩到它（四舍五入的零头
     * 补在最大的一项上）；估算为 0 的类别不列。还没量过时只有总数。
     */
    public ContextUse use(long tokens, int window) {
        Map<String, Long> parts = estimate;
        long total = parts.values().stream().mapToLong(Long::longValue).sum();
        if (total <= 0 || tokens <= 0) {
            return new ContextUse(tokens, window);
        }
        List<ContextUse.Part> out = new ArrayList<>();
        long assigned = 0;
        int largest = -1;
        long largestSize = -1;
        for (Map.Entry<String, Long> entry : parts.entrySet()) {
            if (entry.getValue() <= 0) {
                continue;
            }
            long scaled = Math.round((double) entry.getValue() * tokens / total);
            out.add(new ContextUse.Part(entry.getKey(), scaled));
            assigned += scaled;
            if (entry.getValue() > largestSize) {
                largestSize = entry.getValue();
                largest = out.size() - 1;
            }
        }
        if (largest >= 0 && assigned != tokens) {
            ContextUse.Part big = out.get(largest);
            out.set(largest, new ContextUse.Part(big.key(), Math.max(0, big.tokens() + tokens - assigned)));
        }
        return new ContextUse(tokens, window, out);
    }

    /** 按一级标题（行首 {@code # }）切开上下文；没有标题的开头算一节。 */
    static List<String> sections(String context) {
        List<String> out = new ArrayList<>();
        if (context == null || context.isEmpty()) {
            return out;
        }
        int start = 0;
        int at = context.indexOf("\n# ");
        while (at >= 0) {
            out.add(context.substring(start, at + 1).strip());
            start = at + 1;
            at = context.indexOf("\n# ", start);
        }
        out.add(context.substring(start).strip());
        return out;
    }
}
