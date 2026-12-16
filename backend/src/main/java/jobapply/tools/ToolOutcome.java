package jobapply.tools;

import com.fasterxml.jackson.annotation.JsonIgnore;
import java.util.ArrayList;
import java.util.List;
import jobapply.domain.AgentRun;
import jobapply.persistence.RunLog;

/**
 * 一次工具调用的结果，以及循环和插件要知道的事。
 *
 * @param result   放回对话的结果（状态在产生结果的地方定下）
 * @param page     调用之后的页面；没有时为 null（只有最新的一份原样发给模型，见 {@code PageElisionPlugin}）
 * @param ending   结束这一次运行（这一轮的结果放进对话之后）；不结束时为 null
 * @param pageGone 浏览器断开了，不再有最新的页面
 * @param action   一次浏览器操作，给打转提醒比较用（{@code LoopReminderPlugin}）；不是时为 null
 * @param fills    填写的结果，由申请状态插件自动记进申请状态和报告（{@code ApplicationStatePlugin}）
 * @param image    工具已遮蔽的 JPEG，仅供下一次模型请求，绝不放进 {@code result} 或序列化
 */
public record ToolOutcome(AgentRun.ToolResult result, PageSnapshot page, Ending ending, boolean pageGone,
                          BrowserAction action, List<FillEvent> fills, @JsonIgnore byte[] image) {

    public ToolOutcome(AgentRun.ToolResult result, PageSnapshot page, Ending ending, boolean pageGone,
                       BrowserAction action, List<FillEvent> fills) {
        this(result, page, ending, pageGone, action, fills, null);
    }

    public ToolOutcome {
        fills = fills == null ? List.of() : List.copyOf(fills);
    }

    /**
     * 一次浏览器操作（打转提醒：同一元素连续失败、相同操作相同结果、页面一直不变）。
     *
     * @param tool     工具名；为 null 时这不是一次操作，只带来比较的起点 {@code baseline}
     * @param target   操作的元素（ref）；没有时为 null
     * @param action   操作的参数（交给当前浏览器驱动的参数）
     * @param write    是否是写操作
     * @param failed   是否失败（工具报错、参数不对、被拒绝）
     * @param observed 成功时是遮掉 C 级值以后的页面，失败时是错误说明
     * @param baseline 系统在这次操作之前刚取的页面（遮值后），作为比较「有没有变化」的起点；没有时为 null
     * @param repeated 提醒时记进过程日志的那一条；不记时为 null
     * @param visual   {@code computer_use} 写动作的视觉信号（回执状态、无效操作、画面指纹）；其余工具为 null
     */
    public record BrowserAction(String tool, String target, String action, boolean write, boolean failed,
                                String observed, String baseline, RunLog.Entry repeated, VisualSignal visual) {

        public BrowserAction(String tool, String target, String action, boolean write, boolean failed,
                             String observed, String baseline, RunLog.Entry repeated) {
            this(tool, target, action, write, failed, observed, baseline, repeated, null);
        }
    }

    /**
     * {@code computer_use} 一次写动作的可观察信号（P-006 T01–T03），插件可按字段识别，不用解析结果文字。
     *
     * @param status          回执状态：{@code succeeded} / {@code skipped} / {@code interrupted} / {@code failed}
     * @param reason          原因：{@code stale_context}、{@code dialog_open}、{@code file_chooser_open}、{@code stopped}、
     *                        {@code rejected}、{@code error}；succeeded 时为 null
     * @param done            已执行步数
     * @param total           总步数
     * @param noVisibleChange 坐标动作后画面几乎无变化（结果文字里同时附 {@link BrowserSession#NO_VISIBLE_CHANGE}）
     * @param frameHash       动作后新画面的 256 位 dHash（只在内存，不序列化）；没有新图时为 null
     */
    public record VisualSignal(String status, String reason, int done, int total, boolean noVisibleChange,
                               @JsonIgnore long[] frameHash) {

        /** 是否是因画面依据失效（网页重排、用户介入、命中控件变了）而跳过。 */
        public boolean staleContext() {
            return "skipped".equals(status) && "stale_context".equals(reason);
        }

        /** 两张画面的指纹是否可以看成同一画面（汉明距离不超过 256 位里的 same_hash_bits 位，默认 12）。 */
        public static boolean sameScreen(long[] a, long[] b) {
            return a != null && b != null && FrameDiff.distance(a, b) <= VisionTuning.current().sameHashBits();
        }
    }

    public static ToolOutcome done(AgentRun.ToolCall call, String text) {
        return of(call, text, AgentRun.ToolResult.DONE);
    }

    public static ToolOutcome failed(AgentRun.ToolCall call, String text) {
        return of(call, text, AgentRun.ToolResult.FAILED);
    }

    public static ToolOutcome rejected(AgentRun.ToolCall call, String text) {
        return of(call, text, AgentRun.ToolResult.REJECTED);
    }

    public static ToolOutcome of(AgentRun.ToolCall call, String text, String status) {
        return new ToolOutcome(new AgentRun.ToolResult(call.id(), call.name(), text, status), null, null, false, null,
                List.of());
    }

    public ToolOutcome withPage(PageSnapshot after) {
        return new ToolOutcome(result, after, ending, pageGone, action, fills, image);
    }

    public ToolOutcome withImage(byte[] jpeg) {
        return new ToolOutcome(result, page, ending, pageGone, action, fills, jpeg);
    }

    public ToolOutcome ending(Ending end) {
        return new ToolOutcome(result, page, end, pageGone, action, fills, image);
    }

    public ToolOutcome withoutPage() {
        return new ToolOutcome(result, null, ending, true, action, fills, image);
    }

    public ToolOutcome observed(BrowserAction browserAction) {
        return new ToolOutcome(result, page, ending, pageGone, browserAction, fills, image);
    }

    public ToolOutcome filled(List<FillEvent> events) {
        List<FillEvent> all = new ArrayList<>(fills);
        all.addAll(events);
        return new ToolOutcome(result, page, ending, pageGone, action, all, image);
    }

    /** 同一个结果，文字换成 {@code text}（插件在后面追加提醒时用）。 */
    public ToolOutcome withText(String text) {
        AgentRun.ToolResult r = new AgentRun.ToolResult(result.id(), result.name(), text, result.status(),
                result.startedAt(), result.ms());
        return new ToolOutcome(r, page, ending, pageGone, action, fills, image);
    }
}
