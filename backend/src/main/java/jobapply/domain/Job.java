package jobapply.domain;

import java.time.LocalDate;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 一个岗位：候选 → 申请 → 结束。对应 {@code job.md} 的 frontmatter。
 * {@code extra} 是 frontmatter 里除状态和岗位信息以外的全部键，写回时原样保留；核心键（查看节奏、结束记录、查官网、
 * 调研备注、简历选择、轮次）经 {@link JobExtra} 的强类型对象读写（P-003 D），评分、材料、手工加的键等仍按原样读。
 */
public record Job(
        String id,
        String project,
        String discoveredIn,
        JobPosting posting,
        JobStatus status,
        Map<String, Object> extra) {

    public Job {
        extra = Collections.unmodifiableMap(new LinkedHashMap<>(extra == null ? Map.of() : extra));
    }

    public Job withStatus(JobStatus next) {
        return new Job(id, project, discoveredIn, posting, next, extra);
    }

    /** 覆盖 {@code extra} 里的几个键（值为 null 时写成空值）。 */
    public Job withExtra(Map<String, Object> changes) {
        Map<String, Object> next = new LinkedHashMap<>(extra);
        next.putAll(changes);
        return new Job(id, project, discoveredIn, posting, status, next);
    }

    /** 没建模的键（手工键等）的文字；核心键用下面的强类型访问。 */
    public String extraString(String key) {
        Object value = extra.get(key);
        return value == null ? null : value.toString();
    }

    /**
     * 写回一组核心键（{@link JobExtra}）：值为 null 的键原来有时写成空值、原来没有时不新增，其余键原样保留。
     */
    public Job with(JobExtra part) {
        Map<String, Object> changes = new LinkedHashMap<>();
        part.toExtra().forEach((key, value) -> {
            if (value != null || extra.containsKey(key)) {
                changes.put(key, value);
            }
        });
        return withExtra(changes);
    }

    public CheckSchedule schedule() {
        return CheckSchedule.of(extra);
    }

    public Closure closure() {
        return Closure.of(extra);
    }

    public PortalState portal() {
        return PortalState.of(extra);
    }

    public LeadNotes leadNotes() {
        return LeadNotes.of(extra);
    }

    /** 简历选择；没记过时为 null。 */
    public ResumeChoice resumeChoice() {
        return ResumeChoice.of(extra);
    }

    public Rounds rounds() {
        return Rounds.of(this, extra);
    }

    /** 「该查看了」（C007）：投递以后、没结束，{@code next_check_at} 的日期到了 {@code today}（含）。 */
    public boolean checkDue(LocalDate today) {
        return JobBucket.AFTER_APPLIED.contains(status.phase()) && schedule().nextDue(today);
    }
}
