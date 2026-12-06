package jobapply.harness.runtime;

import java.util.List;
import jobapply.domain.AgentRun;
import jobapply.domain.ContextUse;

/**
 * 循环跑的时候告诉调用方现在在做什么（C006-agent：界面上的「正在做什么」和按步推送）。 Session 对话和投递段共用。
 * 这里不能抛异常：观察的一方出错不影响循环。
 */
public interface LoopObserver {

    LoopObserver NONE = new LoopObserver() {
    };

    /** 马上要调模型。 */
    default void thinking() {
    }

    /**
     * 模型的流式增量（P002-T03）：正文 / 思考边到边，或者重试时之前的作废。只给界面看，不落盘；
     * 整段收完后照旧走 {@link #replied} 或运行结束。
     */
    default void delta(ModelCaller.Delta delta) {
    }

    /** 模型回了一条（文字、思考、工具调用都可能有）。 */
    default void replied(AgentRun.Turn assistant) {
    }

    /** 马上要执行这个工具。 */
    default void tool(AgentRun.ToolCall call) {
    }

    /** 用户插的话加进了对话（C010）。 */
    default void heard(List<AgentRun.Turn> said) {
    }

    /** 这个工具执行完了（结果带状态和用时）。 */
    default void done(AgentRun.ToolCall call, AgentRun.ToolResult result) {
    }

    /**
     * 调了一次模型，服务商报了这次发出的上下文 token（P-004 上下文占用；口径同 {@code CompactionPlugin}：统一后的
     * promptTokens，含缓存命中）、主模型的上下文窗口和按类别的明细（T04）。只有会自动压缩的 Mode（Session、投递段）才报。
     */
    default void context(ContextUse use) {
    }

    /** 其余照旧交给这个观察者，只把 {@link #context} 换成 {@code listener}（P-004）。 */
    default LoopObserver withContext(ContextListener listener) {
        LoopObserver base = this;
        return new LoopObserver() {
            @Override
            public void thinking() {
                base.thinking();
            }

            @Override
            public void delta(ModelCaller.Delta delta) {
                base.delta(delta);
            }

            @Override
            public void replied(AgentRun.Turn assistant) {
                base.replied(assistant);
            }

            @Override
            public void tool(AgentRun.ToolCall call) {
                base.tool(call);
            }

            @Override
            public void heard(List<AgentRun.Turn> said) {
                base.heard(said);
            }

            @Override
            public void done(AgentRun.ToolCall call, AgentRun.ToolResult result) {
                base.done(call, result);
            }

            @Override
            public void context(ContextUse use) {
                listener.used(use);
            }
        };
    }

    /** 收上下文占用的一方（{@link #withContext}）。 */
    @FunctionalInterface
    interface ContextListener {
        void used(ContextUse use);
    }
}
