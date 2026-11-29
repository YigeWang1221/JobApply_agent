package jobapply.persistence;

import java.nio.file.Path;
import java.time.Clock;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import jobapply.domain.Actor;
import jobapply.domain.ApplicationStateMachine;
import jobapply.domain.CheckSchedule;
import jobapply.domain.Closure;
import jobapply.domain.Evidence;
import jobapply.domain.Job;
import jobapply.domain.JobEvent;
import jobapply.domain.JobPosting;
import jobapply.domain.JobStatus;
import jobapply.domain.LeadNotes;
import jobapply.domain.Outcome;
import jobapply.domain.Phase;
import jobapply.domain.PrepState;
import jobapply.domain.ResumeChoice;
import jobapply.domain.Transition;

/**
 * Job 写操作的唯一入口。一次调用是一个工作单元：校验参数并构造事件 → 状态机校验 → 写 job.md → 追加事件 →
 * 登记派生文件（{@code session.md} 标签与台账由 {@link DerivedFiles} 出锁后去抖异步生成，P-003 D）。
 * 所有校验都在第一次写文件之前完成，校验失败时什么都不写。进程里所有实例的写操作都在 {@link StorageLock} 这一把锁里串行。
 * <p>
 * 本类自己是核心状态变更（入池、状态跳转、准备推进、调研备注、记为已投递、反馈、投递失败 / 不投了、撤销）；其余方法簇
 * 拆在同包的类里，这里只转发：查看周期 {@link CheckCycles}、官网核查与提案 {@link PortalLedger}、简历选择
 * {@link ResumeLedger}、轮次与复盘 {@link RoundLedger}；共用部分在 {@link LedgerCore}。
 */
public final class JobLedger {

    /** 投递以后默认多少天提醒一次去看状态（3–5 天取中间，C007）。 */
    public static final int DEFAULT_CHECK_DAYS = 4;

    private final LedgerCore core;
    private final CheckCycles cycles;
    private final RoundLedger rounds;
    private final PortalLedger portal;
    private final ResumeLedger resumes;

    /** 每次写完（文件都写好以后）收到是哪个 Session、哪个 Job（C006-fix：事件日志的 {@code changed}）。 */
    public interface Listener {
        Listener NONE = (session, job) -> {
        };

        void changed(String session, String job);
    }

    /**
     * 官网上看到的状态变化建议（C026）：只是建议，用户核准（{@link #approveProposal}）以后才改阶段。{@code round} 的键是
     * name、type、result（都可以为空）；三项都为空时是「没有变化」。
     */
    public record Proposal(Phase phase, Outcome outcome, Map<String, String> round) {

        public boolean empty() {
            return phase == null && outcome == null && (round == null || round.values().stream()
                    .allMatch(v -> v == null || v.isBlank()));
        }
    }

    /**
     * 后续 Agent 查一次官网的结果（C026）。{@code result}：{@code found}（查到了）/ {@code needs_login}（要用户自己登录）/
     * {@code not_found}（没找到状态页）。{@code stage} 是官网自己的说法，{@code quote} 是页面上的一小段原文。
     */
    public record PortalCheck(String result, String stage, String quote, String url, Proposal proposal) {
    }

    public JobLedger(StorageLayout layout, Clock clock) {
        this(layout, clock, Listener.NONE);
    }

    public JobLedger(StorageLayout layout, Clock clock, Listener listener) {
        this.core = new LedgerCore(layout, clock, listener);
        this.cycles = new CheckCycles(core);
        this.rounds = new RoundLedger(core, cycles);
        this.portal = new PortalLedger(core, cycles, rounds,
                (projectId, jobId, sessionId, phase, outcome, note) ->
                        recordStatusLocked(projectId, jobId, sessionId, phase, outcome, note, null));
        this.resumes = new ResumeLedger(core);
    }

    /**
     * 等派生文件（{@code session.md} 标签、台账）生成完（P-003 D：平时出锁后去抖异步生成）。测试和需要马上读台账的地方用。
     */
    public static void awaitDerivedFiles() {
        DerivedFiles.flush();
    }

    // ---- 核心状态变更 ----

    public Job addLead(String projectId, String sessionId, Actor actor, JobPosting posting, String jdSnapshot) {
        return core.write(() -> {
            LedgerCore.require(actor, "actor");
            LedgerCore.require(posting, "posting");
            core.requireProjectAndLiveSession(projectId, sessionId);
            String key = posting.dedupeKey();
            for (Job existing : core.jobs.list(projectId)) {
                if (existing.posting().dedupeKey().equals(key)) {
                    throw new DuplicateLeadException(existing.id());
                }
            }
            String id = IdSequence.next(LocalDate.now(core.clock) + "-", core.jobs.allJobIds());
            Map<String, Object> extra = new LinkedHashMap<>();
            extra.put("tags", List.of("jobapply/job"));
            Job job = new Job(id, projectId, sessionId, posting, JobStatus.newLead(), extra);
            JobEvent event = core.event(sessionId, actor, JobEvent.Type.LEAD_CREATED, null, job.status(), null, null);

            core.jobs.create(job, jdSnapshot);
            core.appendEvent(job, event);
            core.afterChange(projectId, sessionId, id);
            return job;
        });
    }

    public Job transition(String projectId, String jobId, String sessionId, Actor actor, Transition transition) {
        return core.write(() -> {
            LedgerCore.require(actor, "actor");
            LedgerCore.require(transition, "transition");
            core.requireProjectAndSession(projectId, sessionId);
            Job current = core.jobs.load(projectId, jobId);
            JobStatus nextStatus = ApplicationStateMachine.next(current.status(), transition, actor);
            Job next = current.withStatus(nextStatus);
            if (transition instanceof Transition.Close close) {
                next = next.with(next.closure().closed(close.reason(), core.now()));
            }
            JobEvent event = core.event(sessionId, actor, eventType(transition), current.status(), nextStatus,
                    reason(transition), evidence(transition));

            core.jobs.update(next);
            core.appendEvent(next, event);
            core.afterChange(projectId, sessionId, jobId);
            return next;
        });
    }

    /**
     * Agent 的进度推进 {@code prep_state}（C006-fix 第 3 节）：读状态、判断、写在同一把锁里，不会和用户同时说的事实
     * 打架。状态已经由用户定下（{@link #userDecided}）或已经是目标时什么都不写，原样返回。
     */
    public Job advancePrep(String projectId, String jobId, String sessionId, Actor actor, PrepState target,
            String reason) {
        return core.write(() -> {
            Job current = core.jobs.load(projectId, jobId);
            if (userDecided(current.status(), actor) || current.status().prepState() == target) {
                return current;
            }
            return transition(projectId, jobId, sessionId, actor, new Transition.ChangePrepState(target, reason));
        });
    }

    /**
     * 状态已经由用户定下：结束了、已投递，或者先放着（paused）。
     * {@code actor} 是用户时（回复、重新开始）先放着的不算，用户自己可以接着做。
     */
    public static boolean userDecided(JobStatus status, Actor actor) {
        if (status.phase() != Phase.PREP) {
            return true;
        }
        return status.prepState() == PrepState.PAUSED && actor != Actor.USER;
    }

    /**
     * 记下调研结果（核验、官方链接、备注）：{@code changes} 里不为 null 的字段覆盖 job.md 里的，然后登记台账。
     * 不改状态，不写事件。
     */
    public Job annotate(String projectId, String jobId, String sessionId, LeadNotes changes) {
        return core.write(() -> {
            LedgerCore.require(changes, "changes");
            core.requireProjectAndSession(projectId, sessionId);
            Job current = core.jobs.load(projectId, jobId);
            Job next = current.with(current.leadNotes().merge(changes));
            core.jobs.update(next);
            core.afterChange(projectId, sessionId, jobId);
            return next;
        });
    }

    /**
     * 用户确认已经在浏览器里提交了（C007）：准备中的任何状态（停在提交前、先放着、等回答……）直接进 applied
     * （C030 起不再经过 user_submitting）。证据是用户的确认（{@code user-reported}）。记下 {@code applied_at}，下一次查看
     * 定在 {@link #checkEveryDays} 天后。还在候选池（new / shortlisted、没开始申请就自己投了）的先转为申请。几步都先过
     * 状态机，再写文件。
     * <p>
     * 可重放（C006-fix 第 4 节）：已经投递过的（applied 及以后）原样返回，不写文件、不记事件，{@code applied_at}
     * 还是第一次记下的。
     *
     * @param note 用户的原话；为空时记「用户确认已提交」
     */
    public Job markSubmitted(String projectId, String jobId, String sessionId, String note) {
        return core.write(() -> {
            core.requireProjectAndSession(projectId, sessionId);
            Job current = core.jobs.load(projectId, jobId);
            if (alreadyApplied(current.status())) {
                return current;
            }
            String now = core.now();
            String said = note == null || note.isBlank() ? "用户确认已提交" : note.strip();
            List<JobEvent> events = new ArrayList<>();
            JobStatus status = current.status();
            if (status.phase() == null) {
                JobStatus converted = ApplicationStateMachine.next(status, new Transition.Convert(), Actor.USER);
                events.add(core.event(sessionId, Actor.USER, JobEvent.Type.CONVERTED, status, converted, said, null));
                status = converted;
            }
            Evidence evidence = new Evidence(Evidence.USER_REPORTED, said, null, now, now);
            JobStatus applied = ApplicationStateMachine.next(status, new Transition.MarkApplied(evidence), Actor.USER);
            events.add(core.event(sessionId, Actor.USER, JobEvent.Type.PHASE_CHANGED, status, applied, said, evidence));
            CheckSchedule schedule = current.schedule().withApplied(now)
                    .withNext(cycles.nextFromToday(projectId), false);
            Job next = current.withStatus(applied).with(schedule);

            core.jobs.update(next);
            events.forEach(e -> core.appendEvent(next, e));
            core.afterChange(projectId, sessionId, jobId);
            return next;
        });
    }

    /** 已经投递、还没结束：applied 或之后的阶段（screening …… offer）。 */
    public static boolean alreadyApplied(JobStatus status) {
        return Phase.AFTER_APPLIED.contains(status.phase());
    }

    /**
     * 用户反馈了一个已投递申请的状态（C007）。{@code phase}、{@code outcome} 都为空时只是看过了、没有变化；
     * 有变化时走状态机（结束用 {@code outcome}）。更新 {@code last_checked_at}，{@code next_check_at} 推到
     * {@code nextCheckInDays} 天后（为空时用 {@link #checkEveryDays}）；申请结束时清空。原话进事件的 {@code reason}，
     * {@code actor} 是 user（结果来源是用户）。
     * <p>
     * 用户说的事实优先（C006-fix 第 3 节）：还在准备中的申请也可以直接结束（岗位下线 {@code posting_closed}、不投了
     * {@code not_submitted}，其它结果按状态机）。可重放（第 4 节）：已经以同一个 {@code outcome} 结束的、已经在这个
     * {@code phase} 且上一条事件就是同一句话的，原样返回，不写文件、不记事件。只是看过了（没有 phase / outcome）每次都记。
     */
    public Job recordStatus(String projectId, String jobId, String sessionId, Phase phase, Outcome outcome,
            String note, Integer nextCheckInDays) {
        return core.write(() -> recordStatusLocked(projectId, jobId, sessionId, phase, outcome, note, nextCheckInDays));
    }

    private Job recordStatusLocked(String projectId, String jobId, String sessionId, Phase phase, Outcome outcome,
            String note, Integer nextCheckInDays) {
        core.requireProjectAndSession(projectId, sessionId);
        if (nextCheckInDays != null && (nextCheckInDays < 1 || nextCheckInDays > 90)) {
            throw new IllegalArgumentException("next_check_in_days 要在 1 到 90 之间");
        }
        Job current = core.jobs.load(projectId, jobId);
        JobStatus status = current.status();
        String said = note == null || note.isBlank() ? null : note.strip();
        if (outcome != null && status.phase() == Phase.CLOSED && status.outcome() == outcome) {
            return current;
        }
        if (outcome == null && phase != null && phase == status.phase()) {
            List<JobEvent> past = core.events(projectId, jobId);
            JobEvent last = past.isEmpty() ? null : past.getLast();
            if (last != null && status.label().equals(last.to()) && Objects.equals(said, last.reason())) {
                return current;
            }
        }
        boolean closingPrep = status.phase() == Phase.PREP && outcome != null;
        if (!closingPrep && (status.phase() == null || status.phase() == Phase.PREP || status.phase() == Phase.CLOSED)) {
            throw new IllegalArgumentException("只有已投递、还没结束的申请才能记反馈（准备中的只能直接结束：outcome 写 "
                    + "posting_closed 或 not_submitted），" + jobId + " 现在是 " + status.label());
        }
        JobStatus nextStatus = status;
        JobEvent.Type type = JobEvent.Type.STATUS_CHECKED;
        if (outcome != null) {
            nextStatus = ApplicationStateMachine.next(status, new Transition.Close(outcome, said), Actor.USER);
            type = JobEvent.Type.CLOSED;
        } else if (phase != null && phase != status.phase()) {
            nextStatus = ApplicationStateMachine.next(status, new Transition.ChangePhase(phase), Actor.USER);
            type = JobEvent.Type.PHASE_CHANGED;
        }
        Job next = current.withStatus(nextStatus);
        if (outcome != null) {
            next = next.with(next.closure().closed(said, core.now()));
        }
        boolean closed = nextStatus.phase() == Phase.CLOSED;
        // 用户给了天数的不跟着间隔改（C026 改间隔时重排会跳过它）
        String nextCheck = closed ? null : LocalDate.now(core.clock)
                .plusDays(nextCheckInDays != null ? nextCheckInDays : checkEveryDays(projectId)).toString();
        next = next.with(next.schedule().withChecked(core.now()).withNext(nextCheck, nextCheckInDays != null));
        JobEvent event = core.event(sessionId, Actor.USER, type, status, nextStatus, said, null);

        core.jobs.update(next);
        core.appendEvent(next, event);
        core.afterChange(projectId, sessionId, jobId);
        return next;
    }

    /**
     * 用户记下「投递失败 / 不投了」（C024）：任何还没结束的阶段都可以（候选 new / shortlisted 先转为申请），原因必填，
     * 写进 job.md 的 {@code outcome_reason}，{@code closed_at} 记时间，{@code reopen_to} 记下记之前的状态（撤销时回到它），
     * 不再提醒查看。几步都先过状态机，再写文件。已经以同一个结果结束的原样返回（可重放）。
     *
     * @param outcome {@link Outcome#APPLY_FAILED} 或 {@link Outcome#GAVE_UP}
     * @param reason  用户写的原因（原话）
     */
    public Job recordOutcome(String projectId, String jobId, String sessionId, Outcome outcome, String reason) {
        return core.write(() -> {
            LedgerCore.require(outcome, "outcome");
            if (!outcome.userMarked()) {
                throw new IllegalArgumentException("这里只记 apply_failed（投递失败）或 gave_up（不投了）");
            }
            if (reason == null || reason.isBlank()) {
                throw new IllegalArgumentException("要写原因（手动写一句就行）");
            }
            core.requireProjectAndSession(projectId, sessionId);
            Job current = core.jobs.load(projectId, jobId);
            JobStatus status = current.status();
            if (status.phase() == Phase.CLOSED && status.outcome() == outcome) {
                return current;
            }
            String said = reason.strip();
            String before = status.label();
            List<JobEvent> events = new ArrayList<>();
            if (status.phase() == null) {
                JobStatus converted = ApplicationStateMachine.next(status, new Transition.Convert(), Actor.USER);
                events.add(core.event(sessionId, Actor.USER, JobEvent.Type.CONVERTED, status, converted, said, null));
                status = converted;
            }
            JobStatus closed = ApplicationStateMachine.next(status, new Transition.Close(outcome, said), Actor.USER);
            events.add(core.event(sessionId, Actor.USER, JobEvent.Type.CLOSED, status, closed, said, null));
            Job next = current.withStatus(closed)
                    .with(current.closure().closed(said, core.now()).withReopenTo(before))
                    .with(current.schedule().withNextDate(null));

            core.jobs.update(next);
            events.forEach(e -> core.appendEvent(next, e));
            core.afterChange(projectId, sessionId, jobId);
            return next;
        });
    }

    /**
     * 撤销用户记的「投递失败 / 不投了」（C024）：回到 {@code reopen_to} 记下的状态，清掉 {@code outcome_reason}、
     * {@code closed_at}、{@code reopen_to}；回到投递后的阶段时重新排下一次查看。记一条 {@code reopened} 事件。
     */
    public Job reopen(String projectId, String jobId, String sessionId) {
        return core.write(() -> {
            core.requireProjectAndSession(projectId, sessionId);
            Job current = core.jobs.load(projectId, jobId);
            JobStatus status = current.status();
            Closure closure = current.closure();
            if (status.phase() != Phase.CLOSED || !status.outcome().userMarked() || closure.reopenTo() == null) {
                throw new IllegalArgumentException("只有在工作台里记的「投递失败 / 不投了」能撤销，" + jobId + " 现在是 "
                        + status.label());
            }
            String was = closure.outcomeReason();
            String said = "撤销「" + status.outcome().userLabel() + "」" + (was == null ? "" : "（原因：" + was + "）");
            JobStatus reopened = ApplicationStateMachine.next(status, new Transition.Reopen(closure.reopenTo(), said),
                    Actor.USER);
            Job next = current.withStatus(reopened).with(Closure.NONE);
            if (alreadyApplied(reopened)) {
                next = next.with(next.schedule().withNext(cycles.nextFromToday(projectId), false));
            }
            JobEvent event = core.event(sessionId, Actor.USER, JobEvent.Type.REOPENED, status, reopened, said, null);

            core.jobs.update(next);
            core.appendEvent(next, event);
            core.afterChange(projectId, sessionId, jobId);
            return next;
        });
    }

    /** 能不能撤销（C024）：用户记的「投递失败 / 不投了」，并且记下了之前的状态。 */
    public static boolean canReopen(Job job) {
        Outcome outcome = job.status().outcome();
        return outcome != null && outcome.userMarked() && job.closure().reopenTo() != null;
    }

    /** 记下结果后写给 Session 的系统通知（C024）。 */
    public static String outcomeNote(Job job) {
        return name(job) + "：记为" + job.status().outcome().userLabel() + "。原因：" + job.closure().outcomeReason()
                + "（在工作台里可以撤销）";
    }

    /** 撤销后写给 Session 的系统通知（C024）。 */
    public static String reopenNote(Job job, Outcome was) {
        return name(job) + "：撤销了「" + was.userLabel() + "」，回到 " + job.status().label() + "。";
    }

    private static String name(Job job) {
        return job.posting().company() + " · " + job.posting().title() + "（" + job.id() + "）";
    }

    public List<JobEvent> events(String projectId, String jobId) {
        return core.events(projectId, jobId);
    }

    // ---- 查看周期（CheckCycles） ----

    /**
     * 多少天提醒一次去看投递状态（C026）：Project 的 {@code preferences.md} frontmatter 里的 {@code check_every_days}
     * → 全局 {@code settings/checks.yaml} → {@link #DEFAULT_CHECK_DAYS}。写错的当没有。
     */
    public int checkEveryDays(String projectId) {
        return cycles.checkEveryDays(projectId);
    }

    /** 全局的查看间隔（{@code settings/checks.yaml}）；没设过时为空。 */
    public Optional<Integer> globalCheckDays() {
        return cycles.globalCheckDays();
    }

    /** 改全局的查看间隔，然后按新间隔重排所有 Project 里没有固定日期的申请。 */
    public void setGlobalCheckDays(int days) {
        cycles.setGlobalCheckDays(days);
    }

    /** 这个 Project 自己设的查看间隔（{@code preferences.md} 的 {@code check_every_days}）；没设或写错时为空。 */
    public Optional<Integer> projectCheckDays(String projectId) {
        return cycles.projectCheckDays(projectId);
    }

    /**
     * 改这个 Project 的查看间隔（C026）：写进或删掉 {@code preferences.md} frontmatter 的 {@code check_every_days}
     * （没有文件时新建，正文不动），{@code days} 为 null 时回到全局。然后按新间隔重排这个 Project 的申请。
     */
    public void setProjectCheckDays(String projectId, Integer days) {
        cycles.setProjectCheckDays(projectId, days);
    }

    // ---- 官网核查与提案（PortalLedger） ----

    /**
     * 记下一次查官网（C026）：只对已投递、没结束的申请。写 {@code portal_check}；查到了（found）时更新
     * {@code last_checked_at}，{@code next_check_at} 推到 {@link #checkEveryDays} 天后（固定日期的不动），建议和现在不一样
     * 时写进 {@code status_proposal} 等用户核准，没有变化时清掉旧建议。要登录、没找到时旧建议和查看日期都不动。
     * 不改阶段。事件记一条 {@code status_checked}（actor agent）。
     */
    public Job recordPortalCheck(String projectId, String jobId, String sessionId, PortalCheck check) {
        return portal.recordPortalCheck(projectId, jobId, sessionId, check);
    }

    /**
     * 用户核准官网状态建议（C026）：按用户自己说的走已有的路（actor user）：有轮次时记一轮（{@code result_source=portal}），
     * 有结果时结束，否则改阶段。然后清掉 {@code status_proposal}，{@code portal_stage} 记下官网的说法。
     */
    public Job approveProposal(String projectId, String jobId, String sessionId) {
        return portal.approveProposal(projectId, jobId, sessionId);
    }

    /** 用户驳回官网状态建议（C026）：清掉 {@code status_proposal}，不改阶段；事件记一条 {@code status_checked}（actor user）。 */
    public Job rejectProposal(String projectId, String jobId, String sessionId) {
        return portal.rejectProposal(projectId, jobId, sessionId);
    }

    // ---- 简历选择（ResumeLedger） ----

    /**
     * 记下这个岗位的简历排名（C008）：{@code choice} 整个写进 job.md 的 {@code resume_choice}（覆盖上一次），
     * 事件日志记一条 {@code resume_chosen}（from / to 都是当前状态），{@code reason} 是一句摘要。不改状态。
     */
    public Job chooseResume(String projectId, String jobId, String sessionId, ResumeChoice choice, String reason) {
        return resumes.chooseResume(projectId, jobId, sessionId, choice, reason);
    }

    // ---- 轮次与复盘（RoundLedger） ----

    /**
     * 记下或更新一轮（C014-A，tracking.md「轮次」）。{@code fields} 用 job.md 里的键（name、type、scheduled_at、
     * happened_at、format、interviewer_role、result、result_source），为 null 的不改。{@code seq} 已有时只覆盖给了的字段
     * （例如只给 result），没有时新加一轮；{@code seq} 为空时加在最后。
     * <p>
     * 阶段由轮次推出（{@link jobapply.domain.HiringRound#phaseOf}）：最新一轮 failed 时以 rejected 结束；已经在 offer 的不退回；
     * 已经结束的只改轮次、不改状态。结果从 pending 变了时记 {@code result_at}，之前已经算作 unknown 的在事件里写明。
     * {@code next_event} 是最近一个还没到的 pending 轮次。来源是用户（actor user）。和现在一样时什么都不写（可重放）。
     */
    public Job recordRound(String projectId, String jobId, String sessionId, Integer seq, Map<String, String> fields,
            String note) {
        return core.write(() -> rounds.recordRoundLocked(projectId, jobId, sessionId, seq, fields, note));
    }

    /**
     * 写第 {@code seq} 轮的复盘（C014-A）：{@code rounds/<seq>-<type>.md}，再写一次就整个换掉（这一轮的类型改过时，
     * 旧类型的那个文件删掉）。轮次摘要里记下复盘文件、题数和主题，事件记一条 {@code review_saved}，然后和别的台账一起
     * 重新生成题库和按公司汇总。这一轮要先用 {@link #recordRound} 记下。返回写好的复盘文件。
     */
    public Path saveReview(String projectId, String jobId, String sessionId, int seq, RoundReviews.Review review) {
        return rounds.saveReview(projectId, jobId, sessionId, seq, review);
    }

    private static JobEvent.Type eventType(Transition transition) {
        return switch (transition) {
            case Transition.MarkLead mark -> JobEvent.Type.LEAD_STATUS_CHANGED;
            case Transition.Convert convert -> JobEvent.Type.CONVERTED;
            case Transition.ChangePrepState change -> JobEvent.Type.PREP_STATE_CHANGED;
            case Transition.MarkApplied applied -> JobEvent.Type.PHASE_CHANGED;
            case Transition.ChangePhase change -> JobEvent.Type.PHASE_CHANGED;
            case Transition.Close close -> JobEvent.Type.CLOSED;
            case Transition.Reopen reopen -> JobEvent.Type.REOPENED;
        };
    }

    private static String reason(Transition transition) {
        return switch (transition) {
            case Transition.MarkLead mark -> mark.reason();
            case Transition.ChangePrepState change -> change.reason();
            case Transition.Close close -> close.reason();
            case Transition.Reopen reopen -> reopen.reason();
            default -> null;
        };
    }

    private static Evidence evidence(Transition transition) {
        return transition instanceof Transition.MarkApplied applied ? applied.evidence() : null;
    }
}
