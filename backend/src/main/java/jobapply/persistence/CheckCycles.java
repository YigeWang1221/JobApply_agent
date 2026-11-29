package jobapply.persistence;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import jobapply.domain.CheckSchedule;
import jobapply.domain.HiringRound;
import jobapply.domain.Job;

/**
 * 查看周期（C007 / C026，{@link JobLedger} 的方法簇）：多少天提醒一次去看投递状态（Project 的 {@code preferences.md}
 * → 全局 {@code settings/checks.yaml} → {@link JobLedger#DEFAULT_CHECK_DAYS}），改间隔以后重排没有固定日期的申请。
 */
final class CheckCycles {

    private static final String CHECK_DAYS_KEY = "check_every_days";

    private final LedgerCore core;
    private final CheckSettingsFile checkSettings;

    CheckCycles(LedgerCore core) {
        this.core = core;
        this.checkSettings = new CheckSettingsFile(core.layout);
    }

    int checkEveryDays(String projectId) {
        return projectCheckDays(projectId).orElseGet(() -> globalCheckDays().orElse(JobLedger.DEFAULT_CHECK_DAYS));
    }

    /** 从今天算的下一次查看日期。 */
    String nextFromToday(String projectId) {
        return LocalDate.now(core.clock).plusDays(checkEveryDays(projectId)).toString();
    }

    Optional<Integer> globalCheckDays() {
        return checkSettings.read();
    }

    void setGlobalCheckDays(int days) {
        core.write(() -> {
            CheckSettingsFile.require(days);
            checkSettings.write(days);
            for (String projectId : core.layout.projectIds()) {
                rescheduleLocked(projectId);
            }
            return null;
        });
    }

    Optional<Integer> projectCheckDays(String projectId) {
        Path file = core.layout.preferences(projectId);
        if (!Files.exists(file)) {
            return Optional.empty();
        }
        Object value = FrontmatterFile.read(file).frontmatter().get(CHECK_DAYS_KEY);
        try {
            int days = value == null ? 0 : Integer.parseInt(value.toString().strip());
            return CheckSettingsFile.valid(days) ? Optional.of(days) : Optional.empty();
        } catch (NumberFormatException e) {
            return Optional.empty();
        }
    }

    void setProjectCheckDays(String projectId, Integer days) {
        core.write(() -> {
            if (!core.projects.exists(projectId)) {
                throw new IllegalArgumentException("Project 不存在：" + projectId);
            }
            if (days != null) {
                CheckSettingsFile.require(days);
            }
            Path file = core.layout.preferences(projectId);
            boolean exists = Files.exists(file);
            if (exists || days != null) {
                FrontmatterFile.Document doc = exists ? FrontmatterFile.read(file)
                        : new FrontmatterFile.Document(Map.of(), "");
                Map<String, Object> frontmatter = new LinkedHashMap<>(doc.frontmatter());
                if (days == null) {
                    frontmatter.remove(CHECK_DAYS_KEY);
                } else {
                    frontmatter.put(CHECK_DAYS_KEY, days);
                }
                FrontmatterFile.write(file, new FrontmatterFile.Document(frontmatter, doc.body()));
                StorageWrites.changed(file);
            }
            rescheduleLocked(projectId);
            return null;
        });
    }

    /**
     * 按现在的间隔重排一个 Project 里已投递、没结束、没有固定日期（{@code next_check_pinned}）的申请：
     * {@code next_check_at = (last_checked_at ?? applied_at) 那天 + 间隔}。只写变了的；每个变了的 Job 登记台账并通知一次。
     */
    private void rescheduleLocked(String projectId) {
        int days = checkEveryDays(projectId);
        for (Job job : core.jobs.list(projectId)) {
            CheckSchedule schedule = job.schedule();
            if (!JobLedger.alreadyApplied(job.status()) || schedule.pinned()) {
                continue;
            }
            LocalDate base = HiringRound.day(schedule.lastCheckedAt());
            if (base == null) {
                base = HiringRound.day(schedule.appliedAt());
            }
            if (base == null) {
                continue;
            }
            String next = base.plusDays(days).toString();
            if (next.equals(schedule.nextCheckAt())) {
                continue;
            }
            core.jobs.update(job.with(schedule.withNextDate(next)));
            core.jobRescheduled(projectId, job.id());
        }
    }
}
