package jobapply.harness.plugins;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.Iterator;
import java.util.Objects;
import java.util.Optional;
import jobapply.config.HarnessProperties;
import jobapply.tools.ToolOutcome;

/**
 * 重复操作的提醒（agent-runtime.md 7.1）：不看总量，看是否在重复。命中时返回一句话，附在工具结果里告诉模型
 * 「这是第 N 次」，由模型换办法或问用户；不强制停。
 * <ul>
 *   <li>同一个元素连续失败 N 次（默认 3）；</li>
 *   <li>相同操作得到相同结果连续 N 次（默认 3）；</li>
 *   <li>页面连续 N 次写操作没有变化（默认 6）；</li>
 *   <li>视觉打转（P-006 T03）：{@code computer_use} 写动作后的画面指纹（dHash）回到 t-2 / t-3 的样子、且不同于 t-1，
 *       连续两次。坐标每次微调一点时文本判重会失效，画面指纹不会。</li>
 * </ul>
 * 比较用的结果必须是遮掉 C 级值以后的快照（{@link jobapply.harness.policies.SnapshotRedactor}）。
 * 状态只在一次运行的内存里，用户回复后重新计数。由 {@link LoopReminderPlugin} 用（只在 {@code toolAfter} 里追加提醒）。
 */
public final class LoopDetector {

    /** 视觉打转的规则名：提醒文字以「提醒：画面在来回打转（visual_loop）」开头，过程日志 {@code loop_detected} 行的 {@code decision}。 */
    public static final String VISUAL_LOOP = "visual_loop";
    /** 画面回到旧状态连续几次算视觉打转。 */
    private static final int VISUAL_REVISITS = 2;
    /** 只看最近几张画面（t-1、t-2、t-3）。 */
    private static final int VISUAL_WINDOW = 3;

    /** 一条提醒：规则名（{@code repeat} 或 {@link #VISUAL_LOOP}）与给模型的话。 */
    public record Reminder(String rule, String text) {
    }

    private final HarnessProperties limits;
    private final Deque<long[]> screens = new ArrayDeque<>();
    private int revisits;
    private String failingElement;
    private int failures;
    private String lastSignature;
    private int repeats;
    private String lastPage;
    private int unchanged;

    public LoopDetector(HarnessProperties limits) {
        this.limits = limits;
    }

    /** 记下一次操作，返回给模型的提醒；没有在重复时为空。 */
    public Optional<Reminder> record(ToolOutcome.BrowserAction action) {
        Optional<String> visual = visual(action);
        String element = action.target() == null ? action.tool() : action.target();
        if (action.failed()) {
            failures = element.equals(failingElement) ? failures + 1 : 1;
            failingElement = element;
        } else if (element.equals(failingElement)) {
            failingElement = null;
            failures = 0;
        }

        String signature = action.tool() + "\u0000" + action.action() + "\u0000" + action.failed() + "\u0000"
                + action.observed();
        repeats = signature.equals(lastSignature) ? repeats + 1 : 1;
        lastSignature = signature;

        if (action.write()) {
            boolean changed = !action.failed() && lastPage != null && !Objects.equals(lastPage, action.observed());
            unchanged = changed ? 0 : unchanged + 1;
        }
        if (!action.failed()) {
            if (lastPage != null && !Objects.equals(lastPage, action.observed())) {
                unchanged = 0;
            }
            lastPage = action.observed();
        }

        if (visual.isPresent()) {
            return Optional.of(new Reminder(VISUAL_LOOP, visual.get()));
        }
        return repeat().map(text -> new Reminder("repeat", text));
    }

    private Optional<String> repeat() {
        if (failures >= limits.sameElementFailures()) {
            return Optional.of("提醒：同一个元素已经连续失败 " + failures + " 次。换一个办法（先读相关的 skill、看错误提示、"
                    + "换操作方式），还不行就用 ask_user 请用户帮忙。");
        }
        if (repeats >= limits.sameResultRepeats()) {
            return Optional.of("提醒：同样的操作已经连续 " + repeats + " 次得到同样的结果，再做一次也不会变。换一个办法，"
                    + "或者用 ask_user。");
        }
        if (unchanged >= limits.unchangedActions()) {
            return Optional.of("提醒：已经连续 " + unchanged + " 次写操作页面都没有变化。先确认操作的是不是对的元素，"
                    + "或者用 ask_user。");
        }
        return Optional.empty();
    }

    /** 视觉打转：只看带新画面指纹的 {@code computer_use} 写动作，画面指纹只在这份内存里。 */
    private Optional<String> visual(ToolOutcome.BrowserAction action) {
        ToolOutcome.VisualSignal signal = action.visual();
        if (!action.write() || signal == null || signal.frameHash() == null) {
            return Optional.empty();
        }
        long[] now = signal.frameHash();
        boolean back = false;
        Iterator<long[]> older = screens.iterator();
        if (older.hasNext() && !ToolOutcome.VisualSignal.sameScreen(now, older.next())) {
            while (older.hasNext() && !back) {
                back = ToolOutcome.VisualSignal.sameScreen(now, older.next());
            }
        }
        screens.addFirst(now);
        while (screens.size() > VISUAL_WINDOW) {
            screens.removeLast();
        }
        revisits = back ? revisits + 1 : 0;
        if (revisits < VISUAL_REVISITS) {
            return Optional.empty();
        }
        revisits = 0;
        return Optional.of("提醒：画面在来回打转（" + VISUAL_LOOP + "），最近几次操作后又回到了两三步之前的样子，坐标微调没有带来新进展。"
                + "先换个办法（用 crop 放大看清目标、换控件位置或操作方式、读相关的 skill），还不行就用 ask_user。");
    }

    /** 记下系统自己取到的页面（一轮开始时的快照），作为比较「有没有变化」的起点。 */
    public void startAt(String page) {
        lastPage = page;
    }
}
