package jobapply.harness.plugins;

import java.util.List;
import jobapply.domain.AgentRun;
import jobapply.harness.runtime.Loop;
import jobapply.harness.runtime.LoopEnd;
import jobapply.harness.runtime.LoopEvent;

/**
 * 一次运行怎么收尾（P-003 合一：原来的对话收尾插件、子任务上限说明插件和申请状态插件里的那一份）。所有 Mode 都用它：
 * <ul>
 *   <li>到了工具调用上限：加一条系统说明（Mode 的 {@code limit-note}，{@code {calls}} 换成次数），循环接着让模型总结；</li>
 *   <li>结束时按 {@link Style}：对话类 Mode 把模型的文字写成给用户的回复、停下时回 {@link #STOPPED}、到了上限时在总结
 *       后面补「回复继续」（{@link #summarized}）；子任务什么都不补（结果由 {@code SubagentExecutor} 交回父运行）；
 *       申请 Mode 的结束由 {@link ApplicationStatePlugin} 写进它自己的申请状态（同样用 {@link #STOPPED}、
 *       {@link #summarized}）。</li>
 * </ul>
 * {@code ask_user} 只结束运行，它的 message 已经在模型的工具调用里。
 */
public final class EndingPlugin implements Plugin {

    /** 怎么收尾。 */
    public enum Style {
        /** 对话类 Mode（Session、后续段）：结束时给用户一条回复。 */
        REPLY,
        /** 子任务：交回父运行，不和用户说话。 */
        HAND_BACK,
        /** 申请 Mode：结束写进申请状态（{@link ApplicationStatePlugin}），这里只管上限说明。 */
        STATE
    }

    public static final String STOPPED = "已按你的要求停下。回复后接着做。";
    /** 到了工具调用上限时，给用户的回复末尾加上这句（C018）。 */
    public static final String RAISE_LIMIT = "（上限可以在 设置 → 模型 →「工具调用上限」里调大，或者设为不限。）";

    private final String limitNote;
    private final Style style;

    /** @param limitNote 到了上限时的系统说明，{@code {calls}} 换成已经用掉的次数 */
    public EndingPlugin(String limitNote, Style style) {
        this.limitNote = limitNote == null ? "" : limitNote;
        this.style = style;
    }

    @Override
    public void on(LoopEvent event, Loop loop) {
        if (event instanceof LoopEvent.LimitReached limit) {
            loop.add(AgentRun.Turn.note(limitNote.replace("{calls}", String.valueOf(limit.calls()))));
        } else if (event instanceof LoopEvent.Finished finished && style == Style.REPLY) {
            replied(finished.end(), loop);
        }
    }

    private static void replied(LoopEnd end, Loop loop) {
        switch (end) {
            case LoopEnd.Answered answered -> loop.reply(AgentRun.Turn.assistant(
                    answered.text() == null || answered.text().isBlank() ? "（没有想好怎么回答，请再说一遍要做什么。）"
                            : answered.text().strip(), List.of(), answered.thinking()));
            case LoopEnd.Stopped stopped -> loop.add(AgentRun.Turn.assistant(STOPPED, List.of()));
            case LoopEnd.Summarized summary -> loop.reply(AgentRun.Turn.assistant(summarized(summary.text()),
                    List.of(), summary.thinking()));
            case LoopEnd.Ended ended -> {
            }
        }
    }

    /** 到了上限时给用户的话：模型的总结（空的时候说一句做了很多步），后面补「回复继续」和怎么调上限。 */
    public static String summarized(String summary) {
        return (summary == null || summary.isEmpty() ? "这一次做了很多步，到了上限。" : summary)
                + "\n\n回复「继续」我接着做。" + RAISE_LIMIT;
    }
}
