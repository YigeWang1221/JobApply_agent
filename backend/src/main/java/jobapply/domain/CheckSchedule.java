package jobapply.domain;

import java.time.DateTimeException;
import java.time.LocalDate;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 投递以后的查看节奏（C007 / C026）：{@code applied_at}、{@code last_checked_at}、{@code next_check_at}（日期）、
 * {@code next_check_pinned}（用户给了天数或从还没到的那一轮算的，改间隔时不重排）。
 */
public record CheckSchedule(String appliedAt, String lastCheckedAt, String nextCheckAt, boolean pinned)
        implements JobExtra {

    public static final String APPLIED_AT = "applied_at";
    public static final String LAST_CHECKED_AT = "last_checked_at";
    public static final String NEXT_CHECK_AT = "next_check_at";
    public static final String PINNED = "next_check_pinned";

    static CheckSchedule of(Map<String, Object> extra) {
        Object pinned = extra.get(PINNED);
        return new CheckSchedule(JobExtra.text(extra, APPLIED_AT), JobExtra.text(extra, LAST_CHECKED_AT),
                JobExtra.text(extra, NEXT_CHECK_AT),
                Boolean.TRUE.equals(pinned) || "true".equalsIgnoreCase(String.valueOf(pinned)));
    }

    public CheckSchedule withApplied(String at) {
        return new CheckSchedule(at, lastCheckedAt, nextCheckAt, pinned);
    }

    public CheckSchedule withChecked(String at) {
        return new CheckSchedule(appliedAt, at, nextCheckAt, pinned);
    }

    /** 下一次查看的日期和是否固定；{@code next} 为 null 时不再提醒（固定也清掉）。 */
    public CheckSchedule withNext(String next, boolean pin) {
        return new CheckSchedule(appliedAt, lastCheckedAt, next, next != null && pin);
    }

    /** 只改日期，固定标记不变。 */
    public CheckSchedule withNextDate(String next) {
        return new CheckSchedule(appliedAt, lastCheckedAt, next, pinned);
    }

    /** {@code next_check_at} 的日期到了 {@code today}（含）。 */
    public boolean nextDue(LocalDate today) {
        if (nextCheckAt == null) {
            return false;
        }
        String next = nextCheckAt.strip();
        try {
            return next.length() >= 10 && !LocalDate.parse(next.substring(0, 10)).isAfter(today);
        } catch (DateTimeException e) {
            return false;
        }
    }

    @Override
    public Map<String, Object> toExtra() {
        Map<String, Object> map = new LinkedHashMap<>();
        map.put(APPLIED_AT, appliedAt);
        map.put(LAST_CHECKED_AT, lastCheckedAt);
        map.put(NEXT_CHECK_AT, nextCheckAt);
        // 没有下一次查看时不留固定标记（没记过的 Job 不新增这个键）
        map.put(PINNED, pinned || nextCheckAt != null ? pinned : null);
        return map;
    }
}
