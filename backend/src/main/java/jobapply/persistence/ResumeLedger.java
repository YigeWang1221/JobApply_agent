package jobapply.persistence;

import jobapply.domain.Actor;
import jobapply.domain.Job;
import jobapply.domain.JobEvent;
import jobapply.domain.ResumeChoice;

/** 简历选择（C008，{@link JobLedger} 的方法簇）。 */
final class ResumeLedger {

    private final LedgerCore core;

    ResumeLedger(LedgerCore core) {
        this.core = core;
    }

    /**
     * 记下这个岗位的简历排名：{@code choice} 整个写进 job.md 的 {@code resume_choice}（覆盖上一次），事件日志记一条
     * {@code resume_chosen}（from / to 都是当前状态），{@code reason} 是一句摘要。不改状态。
     */
    Job chooseResume(String projectId, String jobId, String sessionId, ResumeChoice choice, String reason) {
        return core.write(() -> {
            LedgerCore.require(choice, "choice");
            core.requireProjectAndSession(projectId, sessionId);
            Job next = core.jobs.load(projectId, jobId).with(choice);
            core.jobs.update(next);
            core.appendEvent(next, core.event(sessionId, Actor.AGENT, JobEvent.Type.RESUME_CHOSEN, next.status(),
                    next.status(), reason, null));
            core.afterChange(projectId, sessionId, jobId);
            return next;
        });
    }
}
