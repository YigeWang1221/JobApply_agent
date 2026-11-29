package jobapply.persistence;

import java.nio.file.Path;
import java.time.Clock;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Supplier;
import jobapply.domain.Actor;
import jobapply.domain.Evidence;
import jobapply.domain.Job;
import jobapply.domain.JobEvent;
import jobapply.domain.JobStatus;
import jobapply.domain.Timestamps;

/**
 * {@link JobLedger} 各方法簇共用的部分（P-003 D 拆分）：仓库、校验、事件、写锁和通知。一次写操作是一个工作单元：
 * 在 {@link StorageLock#WRITES} 里校验 → 写 {@code job.md} → 追加事件 → 登记派生文件（{@link DerivedFiles} 出锁后
 * 去抖异步生成 {@code session.md} 标签和台账）；最外层出锁时按顺序通知 {@link JobLedger.Listener}。
 */
final class LedgerCore {

    final StorageLayout layout;
    final Clock clock;
    final JobRepository jobs;
    final ProjectRepository projects;
    final SessionRepository sessions;
    private final EventLog eventLog = new EventLog();
    private final JobLedger.Listener listener;
    /** 这个线程在锁里写完、还没通知的变化（{@link #publish}）。 */
    private final ThreadLocal<List<Change>> pending = ThreadLocal.withInitial(ArrayList::new);

    LedgerCore(StorageLayout layout, Clock clock, JobLedger.Listener listener) {
        this.layout = layout;
        this.clock = clock;
        this.listener = listener == null ? JobLedger.Listener.NONE : listener;
        this.jobs = new JobRepository(layout);
        this.projects = new ProjectRepository(layout, clock);
        this.sessions = new SessionRepository(layout, clock);
    }

    /** 在写锁里做 {@code body}，最外层出锁后通知。 */
    <T> T write(Supplier<T> body) {
        try {
            synchronized (StorageLock.WRITES) {
                return body.get();
            }
        } finally {
            publish();
        }
    }

    String now() {
        return Timestamps.now(clock);
    }

    List<JobEvent> events(String projectId, String jobId) {
        return eventLog.readJobEvents(layout.jobEvents(projectId, jobId));
    }

    /**
     * 已有 Job 的写入：Session 删除过（在回收站里，C013）也接受，事件照样记原来的 Session。新建候选
     * （{@link JobLedger#addLead}）要求 Session 还在（{@link #requireProjectAndLiveSession}）。
     */
    void requireProjectAndSession(String projectId, String sessionId) {
        if (!projects.exists(projectId)) {
            throw new IllegalArgumentException("Project 不存在：" + projectId);
        }
        if (!sessions.existsOrDeleted(projectId, sessionId)) {
            throw new IllegalArgumentException("Session 不存在：" + projectId + "/" + sessionId);
        }
    }

    void requireProjectAndLiveSession(String projectId, String sessionId) {
        requireProjectAndSession(projectId, sessionId);
        if (!sessions.exists(projectId, sessionId)) {
            throw new IllegalArgumentException("Session 已删除：" + projectId + "/" + sessionId);
        }
    }

    JobEvent event(String sessionId, Actor actor, JobEvent.Type type, JobStatus from, JobStatus to, String reason,
                   Evidence evidence) {
        return new JobEvent(now(), sessionId, actor, type, from == null ? null : from.label(), to.label(), reason,
                evidence);
    }

    Path appendEvent(Job job, JobEvent event) {
        Path file = layout.jobEvents(job.project(), job.id());
        eventLog.appendJobEvent(file, event);
        return file;
    }

    static void require(Object value, String name) {
        if (value == null) {
            throw new IllegalArgumentException(name + " 不能为空");
        }
    }

    /** 写完一个 Job：登记派生文件（异步），出锁后通知 {@code (session, job)}。 */
    void afterChange(String projectId, String sessionId, String jobId) {
        DerivedFiles.jobChanged(layout, clock, projectId, sessionId, listener);
        pending.get().add(new Change(sessionId, jobId));
    }

    /** 系统自己改了一个 Job（重排查看日期，没有 Session）：登记这个 Project 的台账，出锁后通知。 */
    void jobRescheduled(String projectId, String jobId) {
        DerivedFiles.projectChanged(layout, clock, projectId);
        pending.get().add(new Change(null, jobId));
    }

    /**
     * 出了 {@link StorageLock#WRITES} 以后才通知（C006-fix-2 回归第 4 条）：锁里只记下，最外层的调用出锁时按顺序发，
     * 慢的订阅者不会挡住别的写入。还在锁里（嵌套调用）时什么都不做。
     */
    private void publish() {
        if (Thread.holdsLock(StorageLock.WRITES)) {
            return;
        }
        List<Change> changes = pending.get();
        if (changes.isEmpty()) {
            return;
        }
        List<Change> sending = List.copyOf(changes);
        changes.clear();
        sending.forEach(change -> listener.changed(change.session(), change.job()));
    }

    private record Change(String session, String job) {
    }
}
