package jobapply.memory;

import java.util.Optional;

/**
 * 「卡住了」的信号（P-006 T04）：从一次浏览器工具结果的状态和文字里认出模型正在踩坑。蒸馏（{@link OperationTrails}
 * 认高摩擦片段）和救援检索（{@code OperationExperiencePlugin}）用同一处判断。
 * <p>
 * <b>字段名集中在这里</b>，工具回执的写法变了只改这一处：
 * <ul>
 *   <li>{@code failed} / {@code rejected}：工具结果状态（{@link jobapply.domain.AgentRun.ToolResult}）；</li>
 *   <li>{@code stale_context}：T02 重排检查，回执里带 {@code stale_context}（{@code status: skipped} +
 *       {@code reason: stale_context}）；</li>
 *   <li>{@code no_visible_change}：T03 无效操作标记，回执里带 {@code noVisibleChange: true}（或那句「画面无明显变化」）；</li>
 *   <li>{@code loop}：以「提醒：」开头、含「连续」或「打转」的一行——{@code LoopDetector} 的文本判重提醒和 T03 的视觉打转
 *       提醒（{@code LoopReminderPlugin} 追加在结果末尾）。</li>
 * </ul>
 */
public final class StuckSignal {

    public static final String FAILED = "failed";
    public static final String STALE_CONTEXT = "stale_context";
    public static final String NO_VISIBLE_CHANGE = "no_visible_change";
    public static final String LOOP = "loop";

    private StuckSignal() {
    }

    /** 这次结果里的卡壳信号；没有时为空。{@code status} 是工具结果状态（done / failed / rejected）。 */
    public static Optional<String> of(String status, String text) {
        String body = text == null ? "" : text;
        if (body.contains("stale_context")) {
            return Optional.of(STALE_CONTEXT);
        }
        if (body.contains("noVisibleChange") || body.contains("画面无明显变化")) {
            return Optional.of(NO_VISIBLE_CHANGE);
        }
        if (body.lines().map(String::strip)
                .anyMatch(line -> line.startsWith("提醒：") && (line.contains("连续") || line.contains("打转")))) {
            return Optional.of(LOOP);
        }
        if ("failed".equals(status) || "rejected".equals(status)) {
            return Optional.of(FAILED);
        }
        return Optional.empty();
    }
}
