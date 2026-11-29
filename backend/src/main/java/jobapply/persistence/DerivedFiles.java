package jobapply.persistence;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Job 写入以后的派生文件（P-003 D）：{@code session.md} 的 tags / jobs、每个 Project 的 {@code tracker/*}、全局的
 * {@code jobs-index.md} / {@code exports/applications.csv} 和复盘汇总。以前在 {@link StorageLock#WRITES} 锁里同步
 * 全库重读三遍；现在写入方只登记「哪个 Project / Session 变了」，这里在一个后台线程上去抖（{@link #DELAY_MS}）合并后
 * 重新生成：读和渲染在锁外，只有最后写文件时进锁，并且先确认 Project / Session 还在（删进回收站的不会被重新建出来）。
 * <p>
 * 只有这一个线程写台账（初始化和新建 Project 时的空台账除外），所以不会有旧内容盖掉新内容；渲染期间又有写入时，
 * 那次写入会再登记一次，下一轮补上。失败只记日志，不影响已经写好的 {@code job.md} / 事件。
 */
final class DerivedFiles {

    private static final Logger log = LoggerFactory.getLogger(DerivedFiles.class);
    static final long DELAY_MS = 300;

    private static final ScheduledExecutorService EXECUTOR = Executors.newSingleThreadScheduledExecutor(task -> {
        Thread thread = new Thread(task, "ledger-derived-files");
        thread.setDaemon(true);
        return thread;
    });

    /** 每个 storage 根目录等着重新生成的内容；有内容时已经排了一次。 */
    private static final Map<Path, Pending> PENDING = new HashMap<>();

    private DerivedFiles() {
    }

    /** 等着重新生成的：哪些 Project 的台账、哪些 Session（及写完后通知谁）、要不要写全局。 */
    private static final class Pending {
        final StorageLayout layout;
        Clock clock;
        final Set<String> projects = new LinkedHashSet<>();
        final Map<String, Map<String, JobLedger.Listener>> sessions = new LinkedHashMap<>();
        boolean global;

        Pending(StorageLayout layout, Clock clock) {
            this.layout = layout;
            this.clock = clock;
        }
    }

    /**
     * 登记一次 Job 写入：这个 Project 的台账、全局台账，以及 {@code sessionId}（不为 null 时）的 tags / jobs。
     * {@code session.md} 变了以后用 {@code listener} 再通知一次（{@code job} 为 null），左侧栏跟着刷新。
     */
    static void jobChanged(StorageLayout layout, Clock clock, String projectId, String sessionId,
                           JobLedger.Listener listener) {
        request(layout, clock, pending -> {
            pending.projects.add(projectId);
            pending.global = true;
            if (sessionId != null) {
                pending.sessions.computeIfAbsent(projectId, key -> new LinkedHashMap<>())
                        .putIfAbsent(sessionId, listener == null ? JobLedger.Listener.NONE : listener);
            }
        });
    }

    /** 登记重新生成一个 Project 的台账和全局台账（{@code projectId} 为 null 时只写全局）。 */
    static void projectChanged(StorageLayout layout, Clock clock, String projectId) {
        request(layout, clock, pending -> {
            if (projectId != null) {
                pending.projects.add(projectId);
            }
            pending.global = true;
        });
    }

    /** 马上把所有登记了的生成完，等它写好再返回（测试与需要立即读台账的地方用）。 */
    static void flush() {
        try {
            EXECUTOR.submit(DerivedFiles::runAll).get();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } catch (ExecutionException e) {
            log.warn("生成台账失败：{}", e.getCause() == null ? e : e.getCause().toString());
        }
    }

    private interface Change {
        void apply(Pending pending);
    }

    private static void request(StorageLayout layout, Clock clock, Change change) {
        Path root = layout.root();
        synchronized (PENDING) {
            Pending pending = PENDING.get(root);
            boolean schedule = pending == null;
            if (pending == null) {
                pending = new Pending(layout, clock);
                PENDING.put(root, pending);
            }
            pending.clock = clock;
            change.apply(pending);
            if (schedule) {
                EXECUTOR.schedule(() -> run(root), DELAY_MS, TimeUnit.MILLISECONDS);
            }
        }
    }

    private static void runAll() {
        List<Path> roots;
        synchronized (PENDING) {
            roots = List.copyOf(PENDING.keySet());
        }
        roots.forEach(DerivedFiles::run);
    }

    private static void run(Path root) {
        Pending pending;
        synchronized (PENDING) {
            pending = PENDING.remove(root);
        }
        if (pending == null) {
            return;
        }
        StorageLayout layout = pending.layout;
        SessionRepository sessions = new SessionRepository(layout, pending.clock);
        TrackerWriter tracker = new TrackerWriter(layout, pending.clock);
        pending.sessions.forEach((projectId, bySession) -> bySession.forEach((sessionId, listener) -> {
            try {
                if (sessions.refreshDerived(projectId, sessionId)) {
                    listener.changed(sessionId, null);
                }
            } catch (RuntimeException e) {
                log.warn("更新 Session {}/{} 的 tags 失败：{}", projectId, sessionId, e.toString());
            }
        }));
        for (String projectId : pending.projects) {
            try {
                if (!Files.exists(layout.projectFile(projectId))) {
                    continue;
                }
                Map<Path, String> files = tracker.renderProject(projectId);
                synchronized (StorageLock.WRITES) {
                    if (Files.exists(layout.projectFile(projectId))) {
                        TrackerWriter.write(files);
                    }
                }
            } catch (RuntimeException e) {
                log.warn("生成 Project {} 的台账失败：{}", projectId, e.toString());
            }
        }
        if (pending.global) {
            try {
                Map<Path, String> files = tracker.renderGlobal();
                synchronized (StorageLock.WRITES) {
                    TrackerWriter.write(files);
                }
                // 题库与公司汇总在 review/ 下，只有这个线程写
                tracker.writeReviews();
            } catch (RuntimeException e) {
                log.warn("生成全局台账失败：{}", e.toString());
            }
        }
    }
}
