package jobapply.workflow;

import java.time.Clock;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import jobapply.domain.Job;
import jobapply.domain.Phase;
import jobapply.harness.policies.BrowserToolPolicy;
import jobapply.persistence.JobLedger;
import jobapply.persistence.JobRepository;
import jobapply.persistence.StorageLayout;
import jobapply.tools.BrowserSession;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * 查状态（C026，C030 Case C）：单个（工作台按钮、看板上「重查」）和批量（看板按钮）。每一份都是一个 {@code portal-check}
 * Subagent（{@link JobThreadService#portalCheck}）：只读查官网、用 {@code record_portal_check} 记建议，对话存在
 * {@code subruns/}，不进工作台的对话；查完 Subagent 关掉自己的页。这里只管排队、并发（同时 N 个、同一个网站 M 个，数和
 * 投递段的设置一样、分开数）、这一批的数字，以及要用户处理的门户（要登录、没找到状态页、出错）：整批查完后在用户的
 * Chrome 里一次开好（C026-fix），看板上一条一个入口，点了切到那页，登录后可以单独重查。
 * <p>
 * 运行态和 {@link JobThreadService} 同一种 {@link RunTable}（排队的、在查的、停止都在记录上）；进度变化推
 * {@link RuntimeEvents#STATUS_CHECKS} 事件，界面不轮询（P-003 C）。
 * <p>
 * 锁：先拿本对象，再（在 {@link JobThreadService} 的方法里）拿线程服务的锁；子运行在自己的线程上跑，不拿本对象。
 */
public final class StatusCheckBatch {

    private static final Logger log = LoggerFactory.getLogger(StatusCheckBatch.class);

    /** 运行表里的两类：批量里的（算进这一批的数字和上限）、单个起的（工作台按钮、看板「重查」，不算）。 */
    static final String BATCH = "batch";
    static final String SINGLE = "single";

    /**
     * 批量查状态的进度（C026）：排队的、在查的、查完的（按顺序），这一批一共几个，查完的里面查到 / 要手动登录 / 没找到状态页
     * 各几个，没放进来的和原因；{@code opened}：整批查完后给用户在 Chrome 里开的页（C026-fix）。一批查完后数字留着，
     * 下一次 {@link #checkMany} 时清零。{@code attention}：要用户处理的门户（跨批留着，查到了、或者不能再查了时去掉）。
     */
    public record StatusChecks(List<String> queued, List<String> running, List<String> done, int total, int found,
                               int needsLogin, int notFound, List<Skipped> skipped, List<String> opened,
                               List<Attention> attention) {

        public record Skipped(String jobId, String reason) {
        }
    }

    /**
     * 一份要用户处理的查状态（P-003 C）：{@code result} 是 {@code needs_login} / {@code not_found} / {@code failed}；
     * {@code url} 是 Agent 停下的那页（没有时是投递网址），看板上点入口时切到它；{@code reason} 是出错的原因。
     */
    public record Attention(String jobId, String project, String company, String title, String result, String url,
                            String reason) {
    }

    /** {@link RuntimeEvents#STATUS_CHECKS} 事件的内容：发生了什么、哪一份（整批的事为 null）、结果、此刻的完整进度。 */
    public record Update(String kind, String jobId, String result, StatusChecks checks) {
    }

    private final StorageLayout layout;
    private final Clock clock;
    private final BrowserSession browser;
    private final JobThreadService threads;
    private final JobRepository jobs;
    /** 排队的、在查的（批量的和单个的）：每份一条记录，{@code payload} 是开始查之前 portal_check 的 checked_at。 */
    private final RunTable<String> runs = new RunTable<>("status-check");
    private final List<String> checkDone = new ArrayList<>();
    private final List<StatusChecks.Skipped> checkSkipped = new ArrayList<>();
    private int checkTotal;
    private int checkFound;
    private int checkNeedsLogin;
    private int checkNotFound;
    /** 这一批里要登录、没找到状态页的：Job id → 整批查完后给用户开的网址（C026-fix）。 */
    private final Map<String, String> checkToOpen = new LinkedHashMap<>();
    private final List<String> checkOpened = new ArrayList<>();
    private final Map<String, Attention> attention = new LinkedHashMap<>();

    public StatusCheckBatch(StorageLayout layout, Clock clock, BrowserSession browser, JobThreadService threads) {
        this.layout = layout;
        this.clock = clock;
        this.browser = browser;
        this.threads = threads;
        this.jobs = new JobRepository(layout);
    }

    /**
     * 查一次这份申请在官网上的状态（工作台按钮、看板上的「重查」）：起一个 {@code portal-check} 子运行，在后台跑。
     * 还没投递、已经结束时 409；已经在查或在排队时什么都不做。
     */
    public synchronized void check(String jobId) {
        Job job = threads.job(jobId);
        String problem = uncheckable(job);
        if (problem != null) {
            throw new ApplicationException.Conflict("Job " + jobId + " " + problem + "，不能查状态");
        }
        threads.checkReady(job);
        if (runs.has(jobId)) {
            // 已经在批量查状态里排着（轮到时就查）或者正在查
            return;
        }
        launch(runs.add(jobId, SINGLE, null, RunTable.State.RUNNING, checkedAt(job)), job);
        threads.events().changed(null, jobId);
        publish("started", jobId, null);
    }

    /**
     * 批量查状态（看板按钮，只查看板当前筛出来的）：按顺序排队，同时在查的不超过 N，同一个网站上不超过 M
     * （{@link JobThreadService#concurrency()}，和投递段分开数）。不存在、没投递、已结束、已经在排或在查的跳过并写明原因。
     * 上一批还没查完时接在后面；查完了就从零开始一批。
     */
    public synchronized StatusChecks checkMany(List<String> jobIds) {
        if (!batchActive()) {
            checkDone.clear();
            checkSkipped.clear();
            checkTotal = 0;
            checkFound = 0;
            checkNeedsLogin = 0;
            checkNotFound = 0;
            checkToOpen.clear();
            checkOpened.clear();
        }
        for (String jobId : jobIds == null ? List.<String>of() : jobIds.stream().distinct().toList()) {
            String reason = queueProblem(jobId);
            if (reason != null) {
                checkSkipped.add(new StatusChecks.Skipped(jobId, reason));
                continue;
            }
            runs.add(jobId, BATCH, site(jobId), RunTable.State.QUEUED, null);
            checkTotal++;
            threads.events().changed(null, jobId);
        }
        dispatchChecks();
        publish("started", null, null);
        return checks();
    }

    /**
     * 停下查状态（C006-fix，Dashboard 按 Project 停；工作台停单个）：其中排队的不查了，在查的（批量的、单个起的）
     * 请它停下，别的照常。{@code jobIds} 为 null 或空时停下整批（单个起的不动）。
     */
    public synchronized StatusChecks stopChecks(List<String> jobIds) {
        Set<String> only = jobIds == null || jobIds.isEmpty() ? null : new HashSet<>(jobIds);
        for (RunTable.Run<String> run : runs.all()) {
            if (only == null ? !BATCH.equals(run.lane) : !only.contains(run.id)) {
                continue;
            }
            if (run.running()) {
                run.requestStop();
            } else {
                runs.remove(run.id);
                checkTotal--;
                threads.events().changed(null, run.id);
            }
        }
        publish("stopped", null, null);
        if (!batchActive()) {
            publish("finished", null, null);
        }
        return checks();
    }

    /** 批量查状态现在的进度。 */
    public synchronized StatusChecks checks() {
        List<String> queued = new ArrayList<>();
        List<String> running = new ArrayList<>();
        for (RunTable.Run<String> run : runs.all()) {
            if (BATCH.equals(run.lane)) {
                (run.running() ? running : queued).add(run.id);
            }
        }
        return new StatusChecks(queued, running, List.copyOf(checkDone), checkTotal, checkFound, checkNeedsLogin,
                checkNotFound, List.copyOf(checkSkipped), List.copyOf(checkOpened), List.copyOf(attention.values()));
    }

    /** 这个 Job 的查状态：{@code queued} / {@code running}；没在查时为 null。 */
    public synchronized String checkingOf(String jobId) {
        RunTable.Run<String> run = runs.get(jobId);
        return run == null ? null : run.running() ? "running" : "queued";
    }

    /**
     * 看板上点了要用户处理的那一份（P-003 C）：把用户的 Chrome 切到它的门户页（整批查完后开好的那页；关掉了就再开一页），
     * 不另起浏览器。返回切到的网址。不在要处理的列表里时 404。
     */
    public String show(String jobId) {
        Attention target;
        synchronized (this) {
            target = attention.get(jobId);
        }
        if (target == null || target.url() == null) {
            throw new ApplicationException.NotFound("Job " + jobId + " 没有要你处理的查状态门户");
        }
        if (threads.fetch() != null) {
            threads.fetch().checkUrl(target.url());
        }
        return browser.showForUser(target.url());
    }

    /** 核准这份申请等着的官网状态建议：按建议改阶段 / 记一轮。没有建议时由台账报错。 */
    public void approve(String jobId) {
        Job job = threads.job(jobId);
        ledger().approveProposal(job.project(), jobId, threads.sessionOf(job));
    }

    /** 驳回这份申请等着的官网状态建议：阶段不变。 */
    public void reject(String jobId) {
        Job job = threads.job(jobId);
        ledger().rejectProposal(job.project(), jobId, threads.sessionOf(job));
    }

    private JobLedger ledger() {
        return new JobLedger(layout, clock, threads.events()::changed);
    }

    /** 不能查状态的原因；能查时为 null。 */
    private static String uncheckable(Job job) {
        if (!JobThreadService.followupOpen(job)) {
            return "还没有投递（" + job.status().label() + "）";
        }
        if (job.status().phase() == Phase.CLOSED) {
            return "已经结束（" + job.status().label() + "）";
        }
        return null;
    }

    /** 这一批还有排队或在查的。在 this 上调用。 */
    private boolean batchActive() {
        return runs.all().stream().anyMatch(run -> BATCH.equals(run.lane));
    }

    /** 放不进批量查状态的原因；能放时为 null。 */
    private String queueProblem(String jobId) {
        RunTable.Run<String> live = runs.get(jobId);
        if (live != null) {
            return live.running() ? "正在查" : "已经在排队";
        }
        Optional<Job> found;
        try {
            found = find(jobId);
        } catch (RuntimeException e) {
            return "读不出：" + JobThreadService.rootMessage(e);
        }
        if (found.isEmpty()) {
            return "Job 不存在";
        }
        String problem = uncheckable(found.get());
        if (problem != null) {
            return problem;
        }
        try {
            threads.sessionOf(found.get());
        } catch (RuntimeException e) {
            return JobThreadService.rootMessage(e);
        }
        return null;
    }

    /**
     * 按顺序放排队的出去查，直到到了同时 N 个；同一个网站已经有 M 个在查的先跳过，等前面的查完（{@link RunTable#dispatch}，
     * 和投递段同一套）。开始不了的记进没查成的，空出的位置接着放下一个。在 this 上调用。
     */
    private void dispatchChecks() {
        JobThreadService.Concurrency limits = threads.concurrency();
        boolean again = true;
        while (again) {
            again = false;
            for (RunTable.Run<String> run : runs.dispatch(BATCH, limits.workers(), limits.perSite(), queued -> true)) {
                try {
                    Job job = threads.job(run.id);
                    String problem = uncheckable(job);
                    if (problem != null) {
                        throw new ApplicationException.Conflict(problem);
                    }
                    run.payload = checkedAt(job);
                    launch(run, job);
                } catch (RuntimeException e) {
                    runs.finish(run);
                    checkDone.add(run.id);
                    checkSkipped.add(new StatusChecks.Skipped(run.id, JobThreadService.rootMessage(e)));
                    log.warn("Job {} 没能开始查状态：{}", run.id, JobThreadService.rootMessage(e));
                    again = true;
                }
                threads.events().changed(null, run.id);
            }
        }
    }

    /** 在运行线程上跑一次 {@code portal-check} 子运行，跑完调 {@link #checked}。 */
    private void launch(RunTable.Run<String> run, Job job) {
        runs.start(() -> {
            boolean crashed = false;
            try {
                threads.portalCheck(job, run::stopRequested);
            } catch (RuntimeException e) {
                crashed = true;
                failed(run, job, JobThreadService.rootMessage(e));
            } finally {
                checked(run, crashed);
            }
        });
    }

    /**
     * 查状态在子运行开始前就出错：记成要用户处理的（看板上显示原因）；批量里的再记进这一批没查成的，单个的写进后续段状态的
     * error（工作台显示）。
     */
    private void failed(RunTable.Run<String> run, Job job, String message) {
        log.warn("Job {} 查状态出错：{}", job.id(), message);
        synchronized (this) {
            attention.put(job.id(), attentionOf(job, "failed", job.posting().url(), "查状态出错：" + message));
            if (BATCH.equals(run.lane)) {
                checkSkipped.add(new StatusChecks.Skipped(job.id(), "查状态出错：" + message));
                return;
            }
        }
        try {
            threads.noteCheckFailed(job, message);
        } catch (RuntimeException e) {
            log.warn("Job {} 查状态的错误没有写进后续段状态：{}", job.id(), JobThreadService.rootMessage(e));
        }
    }

    /**
     * 一次查状态跑完：这次记下了结果时更新要用户处理的列表（查到了去掉；要登录、没找到状态页记下）；是批量里的再记进这一批的
     * 数字，放下一个出去；整批查完时把要登录、没找到状态页的门户在用户的 Chrome 里开好。
     */
    synchronized void checked(RunTable.Run<String> run, boolean crashed) {
        String jobId = run.id;
        runs.finish(run);
        boolean batch = BATCH.equals(run.lane);
        String result = null;
        try {
            Job now = threads.job(jobId);
            String at = checkedAt(now);
            if (at != null && !at.equals(run.payload) && now.extra().get("portal_check") instanceof Map<?, ?> check) {
                result = String.valueOf(check.get("result"));
                String url = check.get("url") == null || String.valueOf(check.get("url")).isBlank()
                        ? now.posting().url() : String.valueOf(check.get("url"));
                switch (result) {
                    case "found" -> {
                        attention.remove(jobId);
                        if (batch) {
                            checkFound++;
                        }
                    }
                    case "needs_login", "not_found" -> {
                        attention.put(jobId, attentionOf(now, result, url, null));
                        if (batch) {
                            if ("needs_login".equals(result)) {
                                checkNeedsLogin++;
                            } else {
                                checkNotFound++;
                            }
                            if (url != null && !url.isBlank()) {
                                checkToOpen.put(jobId, url);
                            }
                        }
                    }
                    default -> {
                    }
                }
            } else if (crashed) {
                result = "failed";
            } else if (run.stopRequested()) {
                result = "stopped";
            }
            if (uncheckable(now) != null) {
                // 已经结束（或者不再能查）：不用再处理
                attention.remove(jobId);
            }
        } catch (RuntimeException e) {
            log.warn("Job {} 查状态的结果没读出来：{}", jobId, JobThreadService.rootMessage(e));
        }
        if (batch) {
            checkDone.add(jobId);
            dispatchChecks();
        }
        publish("checked", jobId, result);
        if (batch && !batchActive()) {
            publish("finished", null, null);
            if (!checkToOpen.isEmpty()) {
                openForUser(List.copyOf(checkToOpen.values()));
                checkToOpen.clear();
            }
        }
        threads.events().changed(null, jobId);
    }

    private static Attention attentionOf(Job job, String result, String url, String reason) {
        return new Attention(job.id(), job.project(), job.posting().company(), job.posting().title(), result, url,
                reason);
    }

    /** 推一次进度（{@link RuntimeEvents#STATUS_CHECKS}）。在 this 上调用。 */
    private void publish(String kind, String jobId, String result) {
        threads.events().statusChecks(new Update(kind, jobId, result, checks()));
    }

    /**
     * 整批查完（C026-fix）：要登录、没找到状态页的门户在用户的 Chrome 里一次开好，一个网站一页，已经开着的不再开。
     * 这些页属于用户，不记在任何运行名下。另起一个线程开，不占着 this；开好后推 {@code opened}。
     */
    private void openForUser(List<String> urls) {
        runs.start(() -> {
            List<String> safe = new ArrayList<>();
            for (String url : urls) {
                try {
                    if (threads.fetch() != null) {
                        threads.fetch().checkUrl(url);
                    }
                    safe.add(url);
                } catch (RuntimeException e) {
                    log.warn("不给用户开这页 {}：{}", url, JobThreadService.rootMessage(e));
                }
            }
            try {
                List<String> opened = browser.openForUser(safe);
                synchronized (this) {
                    checkOpened.addAll(opened);
                    publish("opened", null, null);
                }
            } catch (RuntimeException e) {
                log.warn("查状态结束后没能给用户开页：{}", JobThreadService.rootMessage(e));
            }
            threads.events().changed(null, null);
        });
    }

    private static String checkedAt(Job job) {
        return job.extra().get("portal_check") instanceof Map<?, ?> check && check.get("checked_at") != null
                ? String.valueOf(check.get("checked_at")) : null;
    }

    /** 这个 Job 投递网址所在的网站（{@link BrowserToolPolicy#siteOf}）；读不出时为 null（不限这个网站）。 */
    private String site(String jobId) {
        try {
            return find(jobId).map(job -> BrowserToolPolicy.siteOf(job.posting().url())).orElse(null);
        } catch (RuntimeException e) {
            return null;
        }
    }

    private Optional<Job> find(String jobId) {
        for (String project : layout.projectIds()) {
            if (jobs.exists(project, jobId)) {
                return Optional.of(jobs.load(project, jobId));
            }
        }
        return Optional.empty();
    }
}
