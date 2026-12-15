package jobapply.api;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import jobapply.domain.Actor;
import jobapply.domain.AgentRun;
import jobapply.domain.CheckSchedule;
import jobapply.domain.Job;
import jobapply.domain.JobBucket;
import jobapply.domain.JobEvent;
import jobapply.domain.JobStatus;
import jobapply.domain.LeadNotes;
import jobapply.domain.LeadStatus;
import jobapply.domain.Phase;
import jobapply.domain.PortalState;
import jobapply.domain.PrepState;
import jobapply.domain.ProjectSpec;
import jobapply.domain.ResumeChoice;
import jobapply.domain.SessionRecord;
import jobapply.domain.SubRun;
import jobapply.domain.Timestamps;
import jobapply.persistence.AttachmentStore;
import jobapply.persistence.JobLedger;
import jobapply.persistence.SessionCompactions;
import jobapply.persistence.SessionRepository;
import jobapply.workflow.ApplicationException;
import jobapply.workflow.JobThreadService;
import jobapply.workflow.ApplicationStatus;
import jobapply.workflow.RuntimeEvents;
import jobapply.workflow.SessionRunner;
import org.springframework.core.io.FileSystemResource;
import org.springframework.core.io.Resource;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import tools.jackson.core.JacksonException;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

/**
 * 界面上的只读视图（C005-ui「后端要补的只读接口」）：Job、Session、Project 的摘要，以及把一段对话
 * （{@link AgentRun.Turn}）折叠成消息流——工具结果并进前一条 Agent 消息，系统说明和页面不显示。
 * {@code steps}（C006-agent）按时间给出思考和每次工具调用的参数、结果（截到 {@link #RESULT_TEXT} 字）、状态和时间
 * （P-003 D 起只出这一份，旧的 {@code tools} 摘要已删）。对话里本来就不存快照全文。
 */
final class Views {

    static final int RESULT_TEXT = 4_000;
    private static final Set<Phase> APPLIED = EnumSet.of(Phase.APPLIED, Phase.SCREENING, Phase.ASSESSMENT,
            Phase.INTERVIEW, Phase.OFFER);
    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final TypeReference<Map<String, Object>> MAP = new TypeReference<>() {
    };

    record JobView(String id, String project, String company, String title, List<String> city, String type,
                   String url, String site, String source, String discoveredIn, String leadStatus, String skipReason,
                   String phase, String prepState, String label, String verified, String officialUrl, String note,
                   String application, String appliedAt, String lastCheckedAt, String nextCheckAt,
                   boolean pageLooksSubmitted, List<PhaseEvent> events, boolean due, String bucket,
                   boolean canStart, Map<String, Object> resumeChoice, List<RoundView> rounds, String outcomeReason,
                   String closedAt, boolean canReopen, String followup, PortalState.Check portalCheck,
                   PortalState.Proposal proposal, String checking) {
    }

    /**
     * 一轮（C014-A）。{@code result} 已经按今天算过 unknown（用户未同步）；{@code review} 表示写过复盘
     * （正文用 {@code GET /api/jobs/{id}/rounds/{seq}/review} 读）；{@code topics} 是复盘里每道题的主题。
     */
    record RoundView(int seq, String name, String type, String scheduledAt, String happenedAt, String format,
                     String interviewerRole, String result, boolean review, int questionCount, List<String> topics) {
    }

    static List<RoundView> rounds(Job job, LocalDate today) {
        return job.rounds().list().stream().map(r -> new RoundView(r.seq(), r.name(), r.type(), r.scheduledAt(),
                r.happenedAt(), r.format(), r.interviewerRole(), r.effectiveResult(today), r.review() != null,
                r.questionCount(), r.topics())).toList();
    }

    /**
     * Dashboard 时间线和漏斗用的阶段变化（C006-fix-ui）：只有转为申请、阶段变化、结束三类。
     *
     * @param to 变化后的标签，形如 {@code applied}、{@code prep:selected}、{@code closed:rejected}
     */
    record PhaseEvent(String at, String type, String to) {
    }

    private static final Set<JobEvent.Type> PHASE_EVENTS = EnumSet.of(JobEvent.Type.CONVERTED,
            JobEvent.Type.PHASE_CHANGED, JobEvent.Type.CLOSED);

    /** 候选阶段的「不投」（C024-fix）：Dashboard 的 Failures 显示它是哪天记的。 */
    private static final String SKIPPED_LEAD = "lead:skipped";

    private static boolean dashboardEvent(JobEvent e) {
        return PHASE_EVENTS.contains(e.type())
                || e.type() == JobEvent.Type.LEAD_STATUS_CHANGED && SKIPPED_LEAD.equals(e.to());
    }

    /**
     * 左侧栏三级列表里的一项（C021）：这个 Session 下已经打开的工作台。
     *
     * @param application 申请线程的状态（{@code running} / {@code ready} / …）；没有申请线程时为 null
     * @param bucket      {@link JobBucket} 的分组（{@code preparing} / {@code waiting} / {@code ready} / …）
     * @param label       阶段的机器值（{@code applied}、{@code prep:needs_input}、{@code closed:apply_failed}），前端转成中文
     * @param followup    后续段的运行状态（{@code running} / {@code idle} / {@code interrupted}，C024-fix）；没有后续段时为 null
     */
    record WorkspaceSummary(String id, String company, String title, String application, String bucket, String label,
                            String followup) {
    }

    /**
     * @param status     {@code running} / {@code idle} / {@code interrupted}
     * @param workspaces 这个 Session 下已经打开的工作台（C021 左侧栏三级列表）
     */
    record SessionSummary(String id, String project, String title, String createdAt, List<String> tags,
                          List<String> jobs, String handoff, String status, List<WorkspaceSummary> workspaces) {
    }

    /** @param dueChecks 「该查看了」的申请个数（C007） */
    record Counts(int leads, int shortlisted, int preparing, int waiting, int ready, int applied, int dueChecks) {
    }

    record ProjectSummary(String id, String title, String status, List<SessionSummary> sessions, Counts counts) {
    }

    /**
     * 过程里的一步。
     *
     * @param kind      {@code thinking}（供应商真的给出的思考，{@code text}）或 {@code tool}
     * @param args      工具参数（JSON 对象原样）
     * @param result    工具结果，截到 {@link #RESULT_TEXT} 字；还没有结果时为 null
     * @param status    {@code running} / {@code done} / {@code failed} / {@code rejected}
     * @param startedAt 开始时间；旧记录里没有时为 null
     */
    record ProcessStep(String kind, String text, String name, String summary, Map<String, Object> args,
                       String result, String status, String startedAt, String endedAt) {
    }

    /** 现在在做什么：{@code kind} 是 {@code thinking} 或 {@code tool}。 */
    record Activity(String kind, String name, String summary, String since) {
    }

    /**
     * 一条消息。{@code role} 是 {@code user} 或 {@code assistant}；用户的消息 {@code steps} 为空，
     * Agent 的消息 {@code attachments} 为空。{@code kind}（C006-fix-final-reply）：模型的消息为 null；
     * {@code report} 是申请线程回报（通知卡，不并进上一轮）；{@code status} 是一次运行的结束说明
     * （都取自 {@link AgentRun.Turn#kind}）。
     */
    record ChatMessage(String role, String text, List<ProcessStep> steps, String at, List<ChatAttachment> attachments,
                       String kind) {

        /** 上下文压缩断点（P-002）：{@code text} 是摘要，放在断点处；界面是一条可折叠的分隔条，上面的原文照常显示。 */
        static final String COMPACTION = "compaction";

        ChatMessage(String role, String text, List<ProcessStep> steps, String at, List<ChatAttachment> attachments) {
            this(role, text, steps, at, attachments, null);
        }
    }

    /**
     * 一次 Subagent 运行（C030）：{@link SubRun} 的字段（不出界面不读的 {@code depth}）；{@code messages} 是它的步骤
     * （列表和事件里为 null，读单个时才带）。
     */
    record SubRunView(String id, String mode, String parentRunId, String project, String session,
                      String job, String task, String status, String startedAt, String endedAt, String result,
                      List<ChatMessage> messages) {
    }

    static SubRunView subRun(SubRun run, boolean withSteps) {
        return new SubRunView(run.id(), run.mode(), run.parentRunId(), run.project(), run.session(),
                run.job(), run.task(), run.status(), run.startedAt(), run.endedAt(), run.result(),
                withSteps ? messages(run.turns(), null, null) : null);
    }

    /** 用户消息附的文件（C006 附件）；{@code url} 读原文件。 */
    record ChatAttachment(String id, String name, String contentType, boolean image, String url) {
    }

    /** 上传附件的返回。 */
    record UploadedAttachment(String id, String name, long size, String contentType, boolean image) {
    }

    static UploadedAttachment uploaded(AttachmentStore.Stored stored) {
        return new UploadedAttachment(stored.id(), stored.name(), stored.size(), stored.contentType(), stored.image());
    }

    /**
     * 原样返回附件（缩略图、点开看）。{@code sandbox} 让 HTML、SVG 这类附件在本机页面里不能执行脚本。
     */
    static ResponseEntity<Resource> attachmentFile(AttachmentStore store, String id) {
        AttachmentStore.Stored stored = store.find(id)
                .orElseThrow(() -> new ApplicationException.NotFound("没有这个附件：" + id));
        return ResponseEntity.ok()
                .contentType(MediaType.parseMediaType(stored.contentType()))
                .header(HttpHeaders.CONTENT_DISPOSITION,
                        ContentDisposition.inline().filename(stored.name(), StandardCharsets.UTF_8).build().toString())
                .header("X-Content-Type-Options", "nosniff")
                .header("Content-Security-Policy", "sandbox")
                .body(new FileSystemResource(stored.path()));
    }

    private Views() {
    }

    /**
     * {@code nextCheckAt} 是日期（{@code yyyy-MM-dd}），到了这一天就「该查看了」（C007）。{@code pageLooksSubmitted}：
     * 申请 Agent 结束时模型判断页面已经像投递成功了（{@link AgentRun#pageShowsSubmitted()}）。{@code events} 为 null（没读事件日志）。
     * 下面三个只在这里算（C006-fix 第 6 节），前端和 {@code list_jobs} 都读同一个判断：{@code due}「该查看了」
     * （{@link Job#checkDue}，按服务器的 {@code today}）；{@code bucket} 分组（{@link JobBucket}）；{@code canStart}
     * 可以开始申请线程：还没有申请线程、状态允许（{@link jobapply.domain.JobStatus#canStartApplication}）、有岗位链接。
     */
    static JobView job(Job job, JobThreadService applications, LocalDate today) {
        return job(job, applications, null, today, null, null);
    }

    /**
     * 带阶段变化的 JobView（Project 主页、全局页的列表用）；{@code history} 是这个 Job 的全部事件（另带候选「不投」那一条）。
     * {@code followup} 是后续段的运行状态（C024-fix，{@link jobapply.workflow.JobThreadService#followupStatusOf}），不知道时为 null。
     * {@code checking} 是查官网状态在排队还是在跑（C026，{@code queued} / {@code running}），不在查时为 null。
     */
    static JobView job(Job job, JobThreadService applications, List<JobEvent> history, LocalDate today,
                       String followup, String checking) {
        List<PhaseEvent> events = history == null ? null : history.stream()
                .filter(Views::dashboardEvent)
                .map(e -> new PhaseEvent(e.at(), e.type().value(), e.to()))
                .toList();
        Optional<ApplicationStatus> status = applications.statusIfAny(job.id());
        String application = status.map(ApplicationStatus::status).orElse(null);
        // 模型 finish 时判断的（page_shows_submitted，存在 AgentRun 里）；没有 lastPage 的旧记录已由迁移补上
        boolean looksSubmitted = applications.run(job.id()).map(AgentRun::pageShowsSubmitted).orElse(false);
        LeadNotes notes = job.leadNotes();
        CheckSchedule schedule = job.schedule();
        PortalState portal = job.portal();
        ResumeChoice resume = job.resumeChoice();
        boolean closed = job.status().phase() == Phase.CLOSED;
        return new JobView(job.id(), job.project(), job.posting().company(), job.posting().title(),
                job.posting().city(), job.posting().type(), job.posting().url(), job.posting().site(),
                job.posting().source(), job.discoveredIn(), job.status().leadStatus().value(),
                job.status().skipReason(), job.status().phase() == null ? null : job.status().phase().value(),
                job.status().prepState() == null ? null : job.status().prepState().value(), job.status().label(),
                notes.verified(), notes.officialUrl(), notes.note(),
                application, schedule.appliedAt(), schedule.lastCheckedAt(),
                schedule.nextCheckAt(), looksSubmitted, events, job.checkDue(today),
                JobBucket.of(job.status(), application).value(),
                application == null && job.status().canStartApplication()
                        && job.posting().url() != null && !job.posting().url().isBlank(),
                // C008 简历排名：job.md 里 resume_choice 原样给前端（asset、file、ranking、suggestions、at，或 skipped）
                resume == null ? null : resume.toMap(),
                rounds(job, today),
                // C024：结束的原因（用户写的原话）、时间，能不能撤销（用户记的投递失败 / 不投了）
                closed ? job.closure().outcomeReason() : null,
                closed ? job.closure().closedAt() : null,
                JobLedger.canReopen(job), followup,
                // C026：最近一次查官网、等核准的建议、在不在查
                portal.check(), portal.proposal(), checking);
    }

    /**
     * 已投递、没结束、{@code next_check_at} 到了今天（含）的申请（C007）：就是 {@link JobView#due}（建视图时按同一个
     * {@code today} 算好的，{@link Job#checkDue}）；{@code today} 只为调用处不变而保留。
     */
    static boolean checkDue(JobView job, LocalDate today) {
        return job.due();
    }

    /** 单个 Session（新建 Session、改标题返回的都是它）：没有工作台列表，左侧栏从 {@code GET /api/projects} 读。 */
    static SessionSummary session(SessionRecord s, SessionRunner runner) {
        return session(s, runner, List.of());
    }

    /** 带已打开工作台的 Session（左侧栏三级列表用，C021）。 */
    static SessionSummary session(SessionRecord s, SessionRunner runner, List<WorkspaceSummary> workspaces) {
        return new SessionSummary(s.id(), s.project(), s.title(), s.createdAt(), s.tags(), s.jobs(), s.handoff(),
                runner.status(s).status(), workspaces == null ? List.of() : List.copyOf(workspaces));
    }

    static Activity activity(RuntimeEvents.Activity activity) {
        if (activity == null) {
            return null;
        }
        if (activity.call() == null) {
            return new Activity(activity.kind(), null, null, activity.since());
        }
        return new Activity(activity.kind(), activity.call().name(),
                summary(activity.call().name(), args(activity.call().arguments())), activity.since());
    }

    /** 一次执行完的工具调用（推送用；和消息流里的那一步一样）。 */
    static ProcessStep step(AgentRun.ToolCall call, AgentRun.ToolResult result) {
        Map<String, Object> args = args(call.arguments());
        return withResult(new ProcessStep("tool", null, call.name(), summary(call.name(), args), args, null,
                "running", null, null), result);
    }

    static ProcessStep thinking(String text) {
        return new ProcessStep("thinking", text, null, null, null, null, AgentRun.ToolResult.DONE, null, null);
    }

    /** 申请线程停下来等用户的状态（计数「在等你」）。 */
    private static final Set<String> AGENT_WAITS_FOR_USER = Set.of(AgentRun.WAITING_USER, AgentRun.FAILED,
            AgentRun.INTERRUPTED);

    /** 准备中、状态还没有被用户定下（{@link JobLedger#userDecided}）。 */
    private static boolean agentsTurn(JobView job) {
        if (!Phase.PREP.value().equals(job.phase()) || job.prepState() == null) {
            return false;
        }
        JobStatus status = new JobStatus(LeadStatus.CONVERTED, null, Phase.PREP, PrepState.of(job.prepState()), null,
                null);
        return !JobLedger.userDecided(status, Actor.AGENT);
    }

    /**
     * 已打开的工作台按 Session 分组（C021 左侧栏三级列表）：只收已经开始投递的 Job（有申请线程，或已经是
     * {@code converted}）；先按 Session 的 {@code jobs} / {@code 发现于} 认领，关联的旧 Session 已经删掉时归到最新
     * Session，已打开的工作台不会从左侧栏消失。一个 Job 只进一个 Session。
     */
    static Map<String, List<WorkspaceSummary>> workspaces(List<SessionRecord> sessions, List<JobView> jobs) {
        Map<String, List<WorkspaceSummary>> grouped = new LinkedHashMap<>();
        for (SessionRecord session : sessions) {
            grouped.put(session.id(), new ArrayList<>());
        }
        if (sessions.isEmpty()) {
            return grouped;
        }
        for (JobView job : jobs) {
            // 还没开始投递的候选池岗位不进左侧三级栏
            if (job.application() == null && !"converted".equals(job.leadStatus())) {
                continue;
            }
            SessionRecord owner = sessions.stream()
                    .filter(s -> s.jobs().contains(job.id()) || s.id().equals(job.discoveredIn()))
                    .findFirst()
                    .orElse(sessions.getFirst());
            grouped.get(owner.id()).add(new WorkspaceSummary(job.id(), job.company(), job.title(),
                    job.application(), job.bucket(), job.label(), job.followup()));
        }
        return grouped;
    }

    static ProjectSummary project(ProjectSpec spec, List<SessionRecord> sessions, List<JobView> jobs,
                                  SessionRunner runner, LocalDate today) {
        int dueChecks = (int) jobs.stream().filter(job -> checkDue(job, today)).count();
        int leads = 0;
        int shortlisted = 0;
        int preparing = 0;
        int waiting = 0;
        int ready = 0;
        int applied = 0;
        for (JobView job : jobs) {
            if ("new".equals(job.leadStatus()) || "shortlisted".equals(job.leadStatus())) {
                leads++;
            }
            if ("shortlisted".equals(job.leadStatus())) {
                shortlisted++;
            }
            if (Phase.PREP.value().equals(job.phase())) {
                preparing++;
            }
            // Agent 的进度都读申请线程的状态（从 AgentRun 和内存推出来，含中断，C006-fix-2 第 3 条）；
            // 用户已经定了的（你在提交、先放着……）不算在等你、停在提交前
            if (job.application() != null && agentsTurn(job)) {
                if (AGENT_WAITS_FOR_USER.contains(job.application())) {
                    waiting++;
                }
                if (AgentRun.READY.equals(job.application())) {
                    ready++;
                }
            }
            if (job.phase() != null && APPLIED.contains(Phase.of(job.phase()))) {
                applied++;
            }
        }
        Map<String, List<WorkspaceSummary>> workspaces = workspaces(sessions, jobs);
        return new ProjectSummary(spec.id(), spec.title(), spec.status(),
                sessions.stream().map(s -> session(s, runner, workspaces.get(s.id()))).toList(),
                new Counts(leads, shortlisted, preparing, waiting, ready, applied, dueChecks));
    }

    /**
     * 申请线程的对话（没有时间）。{@code live} 是这一轮还没存盘的回复和结果，没有时为 null。
     * {@code attachmentUrl} 是读附件的路径前缀（后面接附件编号）。
     */
    static List<ChatMessage> messages(List<AgentRun.Turn> turns, RuntimeEvents.InFlight live, String attachmentUrl) {
        return messages(turns, live, attachmentUrl, List.of());
    }

    /**
     * 同上；{@code compactions} 是投递工作台的上下文压缩断点（P-002-fix），在 {@code from} 那条之前插压缩分隔条。
     */
    static List<ChatMessage> messages(List<AgentRun.Turn> turns, RuntimeEvents.InFlight live, String attachmentUrl,
                                      List<SessionCompactions.Record> compactions) {
        return timed(turns.stream().map(turn -> new SessionRepository.TimedTurn(null, turn)).toList(), live,
                attachmentUrl, compactions);
    }

    /**
     * 把对话折叠成消息流。{@code live}（这一轮还没写进对话的回复和已经执行完的结果）补在后面：回复已经在对话里时只补结果。
     */
    static List<ChatMessage> timed(List<SessionRepository.TimedTurn> turns, RuntimeEvents.InFlight live,
                                   String attachmentUrl) {
        return timed(turns, live, attachmentUrl, List.of());
    }

    /**
     * 同上；{@code compactions} 是 Session 的上下文压缩断点（P-002），在它的 {@code from} 那条对话之前插一条
     * {@link ChatMessage#COMPACTION}。原文一条不少。
     */
    static List<ChatMessage> timed(List<SessionRepository.TimedTurn> turns, RuntimeEvents.InFlight live,
                                   String attachmentUrl, List<SessionCompactions.Record> compactions) {
        List<SessionRepository.TimedTurn> all = new ArrayList<>(turns);
        Map<String, AgentRun.ToolResult> liveResults = Map.of();
        if (live != null) {
            liveResults = live.results();
            String first = live.assistant().calls().getFirst().id();
            boolean stored = turns.stream().anyMatch(timed -> timed.turn().calls().stream()
                    .anyMatch(call -> first.equals(call.id())));
            if (!stored) {
                all.add(new SessionRepository.TimedTurn(null, live.assistant()));
            }
        }
        List<ChatMessage> out = new ArrayList<>();
        // 当前这条 Agent 消息：工具调用 id → 在 steps 里的位置
        Map<String, Integer> openSteps = new LinkedHashMap<>();
        List<ProcessStep> steps = null;
        for (int i = 0; i < all.size(); i++) {
            SessionRepository.TimedTurn timed = all.get(i);
            AgentRun.Turn turn = timed.turn();
            for (SessionCompactions.Record compaction : compactions) {
                if (compaction.from() == i && i < turns.size()) {
                    out.add(new ChatMessage(AgentRun.Turn.ASSISTANT, compaction.summary(), List.of(),
                            compaction.at(), List.of(), ChatMessage.COMPACTION));
                    steps = null;
                }
            }
            switch (turn.role()) {
                case AgentRun.Turn.USER -> {
                    out.add(new ChatMessage(AgentRun.Turn.USER, turn.text(), List.of(), timed.at(),
                            turn.attachments().stream().map(a -> new ChatAttachment(a.id(), a.name(),
                                    a.contentType(), AttachmentStore.isImage(a.contentType()),
                                    attachmentUrl + "/" + a.id())).toList()));
                    steps = null;
                }
                case AgentRun.Turn.ASSISTANT -> {
                    steps = new ArrayList<>();
                    openSteps.clear();
                    if (turn.thinking() != null && !turn.thinking().isBlank()) {
                        steps.add(thinking(turn.thinking().strip()));
                    }
                    StringBuilder text = new StringBuilder(turn.text() == null ? "" : turn.text().strip());
                    for (AgentRun.ToolCall call : turn.calls()) {
                        Map<String, Object> args = args(call.arguments());
                        if ("ask_user".equals(call.name()) && args.get("message") instanceof String message) {
                            text.append(text.isEmpty() ? "" : "\n\n").append(message.strip());
                        }
                        // finish 的 summary 是模型写给用户的结果：显示在对话里（C006-fix-final-reply），不只在右栏
                        if ("finish".equals(call.name()) && args.get("summary") instanceof String summary
                                && !summary.isBlank()) {
                            text.append(text.isEmpty() ? "" : "\n\n").append(summary.strip());
                        }
                        openSteps.put(call.id(), steps.size());
                        ProcessStep step = new ProcessStep("tool", null, call.name(), summary(call.name(), args), args,
                                null, "running", null, null);
                        AgentRun.ToolResult pending = liveResults.get(call.id());
                        steps.add(pending == null ? step : withResult(step, pending));
                    }
                    out.add(new ChatMessage(AgentRun.Turn.ASSISTANT, text.isEmpty() ? null : text.toString(),
                            steps, timed.at(), List.of()));
                }
                case AgentRun.Turn.TOOL -> {
                    if (steps == null) {
                        continue;
                    }
                    for (AgentRun.ToolResult result : turn.results()) {
                        Integer stepAt = openSteps.get(result.id());
                        if (stepAt != null) {
                            steps.set(stepAt, withResult(steps.get(stepAt), result));
                        }
                    }
                }
                case AgentRun.Turn.NOTE -> {
                    // 申请线程的回报（C006-fix 第 2 节）是一张通知卡，结束说明是这一轮末尾的状态行（C006-fix-final-reply）；
                    // 别的 note（kind 为空）只给模型看
                    if (turn.kind() != null) {
                        out.add(new ChatMessage(AgentRun.Turn.ASSISTANT, turn.shownText(), List.of(), timed.at(),
                                List.of(), turn.kind()));
                        steps = null;
                    }
                }
                default -> {
                    // page：只给模型看
                }
            }
        }
        return out;
    }

    private static ProcessStep withResult(ProcessStep step, AgentRun.ToolResult result) {
        String text = result.text() == null ? "" : result.text();
        if (text.length() > RESULT_TEXT) {
            text = text.substring(0, RESULT_TEXT) + "…（结果太长，只显示开头）";
        }
        return new ProcessStep(step.kind(), null, step.name(), step.summary(), step.args(), text, result.status(),
                result.startedAt(), endedAt(result));
    }

    private static String endedAt(AgentRun.ToolResult result) {
        if (result.startedAt() == null || result.ms() == null) {
            return null;
        }
        try {
            return Timestamps.format(OffsetDateTime.parse(result.startedAt()).plus(Duration.ofMillis(result.ms())));
        } catch (DateTimeParseException e) {
            return null;
        }
    }

    /** 工具调用的一句说明：取最能说明它在做什么的参数（不取填进表里的值）。 */
    static String summary(String tool, Map<String, Object> args) {
        String value = switch (tool) {
            case "web_search" -> string(args.get("query"));
            case "web_fetch", "browser_navigate" -> string(args.get("url"));
            case "add_lead" -> join(string(args.get("company")), string(args.get("title")));
            case "update_lead" -> join(string(args.get("job")), string(args.get("status")), string(args.get("verified")));
            case "start_application", "mark_submitted" -> string(args.get("job"));
            case "record_status" -> join(string(args.get("job")), string(args.get("phase")), string(args.get("outcome")));
            case "list_jobs" -> args.get("status") == null ? "全部" : string(args.get("status"));
            case "read_resume" -> args.get("file") != null ? "文件 " + args.get("file") : string(args.get("key"));
            case "choose_resume" -> join(string(args.get("job")), string(args.get("asset")), string(args.get("attachment")));
            case "read_skill" -> string(args.get("name"));
            case "run_skill_script" -> join(string(args.get("skill")), string(args.get("script")));
            case "ask_user" -> "交给用户";
            case "update_plan" -> "更新计划";
            case "update_state" -> args.get("stage") instanceof String stage && !stage.isBlank() ? "更新申请状态：" + stage.strip()
                    : "更新申请状态";
            case "finish" -> "停在提交前";
            case "browser_fill_form" -> args.get("fields") instanceof List<?> list ? "填写 " + list.size() + " 个字段" : null;
            case "browser_file_upload" -> "上传文件";
            case "browser_click", "browser_type", "browser_select_option", "browser_set_date" -> {
                String label = string(args.get("name"));
                yield label != null ? label : string(args.get("element"));
            }
            case "browser_find" -> string(args.get("text"));
            case "browser_press_key" -> string(args.get("key"));
            case "desktop", "computer_use" -> string(args.get("action"));
            default -> null;
        };
        return value == null ? "" : value;
    }

    private static Map<String, Object> args(String json) {
        if (json == null || json.isBlank()) {
            return Map.of();
        }
        try {
            Map<String, Object> parsed = JSON.readValue(json, MAP);
            return parsed == null ? Map.of() : parsed;
        } catch (JacksonException e) {
            return Map.of();
        }
    }

    private static String string(Object value) {
        return value instanceof String text && !text.isBlank() ? text.strip() : null;
    }

    private static String join(String... parts) {
        List<String> kept = new ArrayList<>();
        for (String part : parts) {
            if (part != null) {
                kept.add(part);
            }
        }
        return kept.isEmpty() ? null : String.join(" · ", kept);
    }
}
