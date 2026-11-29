package jobapply.domain;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 结束的记录（C024）：{@code outcome_reason}（用户原话，可为空）、{@code closed_at}、{@code reopen_to}（用户记的
 * 「投递失败 / 不投了」之前的状态，撤销时回到它）。
 */
public record Closure(String outcomeReason, String closedAt, String reopenTo) implements JobExtra {

    public static final String OUTCOME_REASON = "outcome_reason";
    public static final String CLOSED_AT = "closed_at";
    public static final String REOPEN_TO = "reopen_to";

    public static final Closure NONE = new Closure(null, null, null);

    static Closure of(Map<String, Object> extra) {
        return new Closure(JobExtra.text(extra, OUTCOME_REASON), JobExtra.text(extra, CLOSED_AT),
                JobExtra.text(extra, REOPEN_TO));
    }

    /** 结束时记下原因（空白时不写原因）和时间；{@code reopen_to} 不变。 */
    public Closure closed(String reason, String at) {
        return new Closure(reason == null || reason.isBlank() ? null : reason.strip(), at, reopenTo);
    }

    public Closure withReopenTo(String label) {
        return new Closure(outcomeReason, closedAt, label);
    }

    @Override
    public Map<String, Object> toExtra() {
        Map<String, Object> map = new LinkedHashMap<>();
        map.put(OUTCOME_REASON, outcomeReason);
        map.put(CLOSED_AT, closedAt);
        map.put(REOPEN_TO, reopenTo);
        return map;
    }
}
