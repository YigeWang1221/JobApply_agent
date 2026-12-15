package jobapply.workflow;

import java.time.Clock;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.Consumer;
import java.util.function.IntSupplier;
import java.util.function.Supplier;
import jobapply.domain.AgentRun;
import jobapply.domain.SessionRecord;
import jobapply.agents.AgentLauncher;
import jobapply.agents.Modes;
import jobapply.harness.runtime.LoopEnd;
import jobapply.harness.runtime.LoopObserver;
import jobapply.harness.runtime.RunControl;
import jobapply.tools.AgentServices;
import jobapply.tools.Ending;
import jobapply.tools.ResearchTools;
import jobapply.persistence.AttachmentStore;
import jobapply.persistence.ProjectRepository;
import jobapply.persistence.SessionRepository;
import jobapply.persistence.StorageLayout;
import jobapply.persistence.Trash;
import jobapply.tools.BrowserSession;
import jobapply.tools.WebFetch;
import jobapply.tools.WebSearch;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.chat.model.ChatModel;

/**
 * Session 对话的入口（C005）：新建 Session（空白对话，C005-fix 开场）、发消息、重新生成、停止、查状态。每条消息在后台跑一次
 * 统一 Session Mode（用户开启本机操作时按插件挂载桌面工具与指引），对话一条一条写进 {@code transcript.jsonl}。在跑的 Session 在内存里；上一次运行的状态和错误
 * 记在 {@code session.md}（C006-agent），应用重启时还在跑的那次显示为「中断」。现在在做什么在 {@link #events()} 里。
 * 同一个 Session 同一时间只跑一次；不同 Session 可以同时跑（浏览器按使用者切换标签页）。
 * <p>
 * 运行态（P-003 C）和 {@link JobThreadService} 同一种 {@link RunTable}：在跑的 Session 一条记录，停止、删除时挪走、
 * 插话、跑的时候到的申请线程回报都在这条记录上，由本对象的锁保护。
 */
public final class SessionRunner implements AutoCloseable {

    /** 一条消息最多这么多字符。 */
    public static final int MAX_TEXT = 4000;
    private static final DateTimeFormatter TITLE = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm");
    /** 没写标题时的标题开头；第一条用户消息到了以后换成消息的前 {@link #TITLE_LENGTH} 个字。 */
    static final String UNTITLED = "新对话 · ";
    static final int TITLE_LENGTH = 30;
    static final String INTERRUPTED_ERROR = "应用重启了，上一次运行被中断。回复后接着做。";
    /**
     * 重新生成时追加的说明（C006-fix 第 4 节）。只说发生了什么，不替模型判断哪些生效了：结果原文在上面，
     * 有副作用的工具都可重放（重复调用返回已有的结果）。
     */
    static final String REGENERATE = "系统：用户要求重新生成上一次的回答。上面保留了上一次已经执行的调用和结果"
            + "（成功还是失败看结果原文）；有副作用的工具重复调用是安全的，会返回已有的结果。请重新回答用户最后一条消息。";
    private static final Logger log = LoggerFactory.getLogger(SessionRunner.class);

    /** 一个 Session 现在的状态。{@code error} 是上一次运行的错误；没有时为 null。 */
    public record Status(String status, String error) {

        public static final String RUNNING = "running";
        public static final String IDLE = "idle";
        /** 应用重启时这个 Session 还在跑。 */
        public static final String INTERRUPTED = "interrupted";
    }

    private final StorageLayout layout;
    private final Clock clock;
    private final BrowserSession browser;
    /** 起 Agent 运行的唯一入口（P-003）。 */
    private final AgentLauncher launcher;
    private final JobThreadService applications;
    private final ProjectRepository projects;
    private final SessionRepository sessions;
    /**
     * 在跑的 Session：停止、删除时还在跑（C013，{@code deleteWhenDone}：停下时挪进回收站）、运行中插的话（C010）、
     * 跑的时候到的申请线程回报（{@code notes}：跑完再写进对话，不插进正在进行的工具调用中间）。只在本对象的锁里增删查。
     */
    private final RunTable<Void> runs = new RunTable<>("session-agent");
    /** 交给用户后保留待发消息，空列表也代表已暂停。只保存已经结束的桌面运行，继续时交还给新运行。 */
    private final Map<String, List<AgentRun.Turn>> pausedQueues = new HashMap<>();
    private final Trash trash;
    private final RuntimeEvents events;

    /** 事件日志和 {@code applications} 共用；申请线程的回报写进发起它的 Session（{@link #report}）。 */
    public SessionRunner(StorageLayout layout, Clock clock, BrowserSession browser, Supplier<ChatModel> mainModel,
                         WebSearch search, WebFetch fetch, JobThreadService applications) {
        this(layout, clock, browser, mainModel, null, search, fetch, applications);
    }

    /**
     * @param contextWindow 主模型的上下文窗口（P-002 上下文压缩，{@code models.yaml} 可覆盖）；为 null 时按模型名取默认值
     */
    public SessionRunner(StorageLayout layout, Clock clock, BrowserSession browser, Supplier<ChatModel> mainModel,
                         IntSupplier contextWindow, WebSearch search, WebFetch fetch,
                         JobThreadService applications) {
        this.layout = layout;
        this.clock = clock;
        this.browser = browser;
        this.applications = applications;
        this.projects = new ProjectRepository(layout, clock);
        this.sessions = new SessionRepository(layout, clock);
        this.trash = new Trash(layout, clock);
        this.events = applications.events();
        applications.reportTo(this::report);
        this.launcher = new AgentLauncher(mainModel, contextWindow, new AgentServices(layout, clock, browser, fetch,
                search, null, events::changed, applicationTools(), null, null, events::subrun));
    }

    /**
     * 申请线程一次运行结束的回报（C006-fix 第 2 节）：在发起它的 Session 的对话里记一条回报 note（{@link AgentRun.Turn#report}），
     * 发 {@code changed}。不唤醒模型；用户下一句话时Session 对话 看得到。Session 正在跑时等它跑完再写。
     */
    synchronized void report(String projectId, String sessionId, String jobId, String text) {
        if (projectId == null || sessionId == null || !sessions.exists(projectId, sessionId)) {
            return;
        }
        AgentRun.Turn note = AgentRun.Turn.report(text);
        RunTable.Run<Void> live = runs.get(sessionId);
        if (live != null) {
            live.notes.add(note);
            return;
        }
        sessions.appendTurn(projectId, sessionId, note);
        events.changed(sessionId, jobId);
    }

    /**
     * 出错停下：对话末尾写一句原因（C006-fix-final-reply），刷新、换一轮后历史里还看得出这一轮是出错停的。写不进只记日志。
     * 后续段（{@link JobThreadService} 的后续段）也用。
     */
    static void noteCrash(String error, Consumer<AgentRun.Turn> append) {
        noteCrash(error, append, false);
    }

    private static void noteCrash(String error, Consumer<AgentRun.Turn> append, boolean desktop) {
        try {
            String next = desktop ? " 可补充要求或点「继续操作」，我会先重新查看当前窗口。"
                    : " 可以点「重试」，或者再说一遍要做什么。";
            append.accept(AgentRun.Turn.status("出错停下了：" + error + next));
        } catch (RuntimeException e) {
            log.warn("出错说明没有写进对话：{}", rootMessage(e));
        }
    }

    /**
     * 新建 Session：空白对话，不调模型（C005-fix 开场）。用户发第一条消息时 Agent 才开始跑；项目状态看 Project 主页。
     * {@code title} 为空时用「新对话 · 日期 时间」。
     */
    public synchronized SessionRecord create(String projectId, String title) {
        if (!projects.exists(projectId)) {
            throw new ApplicationException.NotFound("Project 不存在：" + projectId);
        }
        String name = title == null || title.isBlank() ? UNTITLED + LocalDateTime.now(clock).format(TITLE)
                : title.strip();
        SessionRecord session = sessions.create(projectId, name);
        events.changed(session.id(), null);
        return session;
    }

    /** 发一条消息，在后台跑。正在跑时插进这次运行（C010），Agent 下一步看到。 */
    public synchronized void send(String sessionId, String text) {
        send(sessionId, text, null);
    }

    /** 发一条消息，带上用户附的文件（{@link #attachments(String)} 里的编号，C006 附件）。只有附件时文字可以为空。 */
    public synchronized void send(String sessionId, String text, List<String> attachmentIds) {
        send(sessionId, text, attachmentIds, false);
    }

    /**
     * 发一条消息。正在跑时 {@code queue} 为 false 是插话（C010，Agent 下一步看到）；为 true 是排队（P-004）：这次运行里
     * 模型看不到，运行结束后作为新消息接着跑。没在跑时两者一样，直接开始一次运行。
     */
    public synchronized void send(String sessionId, String text, List<String> attachmentIds, boolean queue) {
        send(sessionId, text, attachmentIds, queue, false);
    }

    /** 只有用户在 Session 显式选择桌面时才启用原生工具。插话与排队只发给当前模式。 */
    public synchronized void send(String sessionId, String text, List<String> attachmentIds, boolean queue,
                                  boolean desktop) {
        String projectId = project(sessionId);
        requireNotDeleting(sessionId);
        RunTable.Run<Void> live = runs.get(sessionId);
        if (live != null && desktop != Modes.DESKTOP.equals(live.lane)) {
            throw new ApplicationException.Conflict("运行中不能切换调研和本机操作，请先停止。");
        }
        if (!desktop && !pausedQueues.getOrDefault(sessionId, List.of()).isEmpty()) {
            throw new ApplicationException.Conflict("还有本机操作在排队，请先继续或取消排队。");
        }
        String message = text == null ? "" : text.strip();
        AttachmentStore store = attachments(sessionId);
        List<AgentRun.Attachment> attached = (attachmentIds == null ? List.<String>of() : attachmentIds).stream()
                .distinct().map(id -> store.require(id).attachment(null)).toList();
        if (message.isEmpty() && attached.isEmpty()) {
            throw new ApplicationException.BadRequest("消息不能为空");
        }
        if (message.length() > MAX_TEXT) {
            throw new ApplicationException.BadRequest("消息不能超过 " + MAX_TEXT + " 个字符");
        }
        boolean first = inserted(sessionId).isEmpty() && queued(sessionId).isEmpty() && sessions.readTurns(projectId, sessionId).stream()
                .noneMatch(timed -> AgentRun.Turn.USER.equals(timed.turn().role()));
        if (first && sessions.load(projectId, sessionId).title().startsWith(UNTITLED)) {
            sessions.rename(projectId, sessionId, title(message.isEmpty() ? attached.getFirst().name() : message));
            events.changed(sessionId, null);
        }
        AgentRun.Turn turn = desktop
                ? new AgentRun.Turn(AgentRun.Turn.USER, message, null, null, null, attached, Modes.DESKTOP)
                : AgentRun.Turn.user(message, attached);
        if (live != null) {
            // 运行中插话（C010）：不拒绝、不打断正在执行的工具；循环下一次调模型之前取走。
            // 排队（P-004）：循环不取，这次运行结束后接着跑
            if (queue) {
                live.enqueue(turn);
            } else {
                live.say(turn);
            }
            events.changed(sessionId, null);
            return;
        }
        if (desktop && queue && pausedQueues.containsKey(sessionId)) {
            pausedQueues.get(sessionId).add(turn);
            events.changed(sessionId, null);
            return;
        }
        sessions.appendTurn(projectId, sessionId, turn);
        submit(projectId, sessionId, desktop ? Modes.DESKTOP : Modes.SESSION);
    }

    /** 用最后一条用户消息上的模式标记，重启后也不会把桌面输入当成可重放的调研工具。 */
    public static boolean desktop(List<SessionRepository.TimedTurn> turns) {
        for (SessionRepository.TimedTurn timed : turns.reversed()) {
            if (AgentRun.Turn.USER.equals(timed.turn().role())) {
                return Modes.DESKTOP.equals(timed.turn().kind());
            }
        }
        return false;
    }

    public synchronized boolean desktopPaused(String sessionId) {
        RunTable.Run<Void> live = runs.get(sessionId);
        return pausedQueues.containsKey(sessionId)
                || live != null && Modes.DESKTOP.equals(live.lane) && live.stopRequested();
    }

    /** 运行中插了、Agent 还没看到的消息（C010）。 */
    public synchronized List<AgentRun.Turn> inserted(String sessionId) {
        RunTable.Run<Void> live = runs.get(sessionId);
        return live == null ? List.of() : live.peek();
    }

    /** 运行中排队、等这次运行结束后发出的消息（P-004）。 */
    public synchronized List<AgentRun.Turn> queued(String sessionId) {
        RunTable.Run<Void> live = runs.get(sessionId);
        return live == null ? List.copyOf(pausedQueues.getOrDefault(sessionId, List.of())) : live.queued();
    }

    /** 取消第 {@code index} 条排队的消息（P-004）；已经发出了（这次运行已经结束）时什么都不做。 */
    public synchronized void unqueue(String sessionId, int index) {
        project(sessionId);
        RunTable.Run<Void> live = runs.get(sessionId);
        if (live != null && live.unqueue(index)) {
            events.changed(sessionId, null);
        } else if (live == null) {
            List<AgentRun.Turn> held = pausedQueues.get(sessionId);
            if (held != null && index >= 0 && index < held.size()) {
                held.remove(index);
                events.changed(sessionId, null);
            }
        }
    }

    /** 这个 Session 的附件（C006 附件）；没有这个 Session 时 404。 */
    public AttachmentStore attachments(String sessionId) {
        String projectId = project(sessionId);
        return new AttachmentStore(layout.sessionAttachmentsDir(projectId, sessionId));
    }

    /**
     * 重新生成最后一条回复（C006-fix 第 4 节）。不撤销：去掉上一次回答的文字（连同 {@code ask_user}），已经执行的
     * 工具调用和结果原样留在对话里，追加一句 {@link #REGENERATE}，然后重新跑。有副作用的工具都可重放，模型重复调用
     * 得到「已经是这样了」的回执；上一次失败的，模型从结果原文里看得到，可以重试。
     * 正在跑、或者最后一条用户消息之后还没有回复时 409。
     */
    public synchronized void regenerate(String sessionId) {
        String projectId = project(sessionId);
        requireNotDeleting(sessionId);
        if (runs.has(sessionId)) {
            throw new ApplicationException.Conflict("Agent 还在回复，等它说完（或者先停止）再重新生成");
        }
        List<SessionRepository.TimedTurn> turns = sessions.readTurns(projectId, sessionId);
        if (desktop(turns)) {
            throw new ApplicationException.Conflict("桌面操作不能直接重放。请发送新消息，先重新观察当前窗口再继续。");
        }
        int start = 0;
        for (int i = 0; i < turns.size(); i++) {
            if (AgentRun.Turn.USER.equals(turns.get(i).turn().role())) {
                start = i + 1;
            }
        }
        boolean replied = turns.subList(start, turns.size()).stream()
                .anyMatch(timed -> AgentRun.Turn.ASSISTANT.equals(timed.turn().role()));
        if (!replied) {
            throw new ApplicationException.Conflict("没有可以重新生成的回复");
        }
        List<SessionRepository.TimedTurn> reply = turns.subList(start, turns.size());
        // 有结果的调用才留下（没有结果的是中断的，发给模型会出错）
        Set<String> answered = new HashSet<>();
        reply.forEach(timed -> timed.turn().results().forEach(result -> answered.add(result.id())));
        List<SessionRepository.TimedTurn> kept = new ArrayList<>(turns.subList(0, start));
        Set<String> calls = new HashSet<>();
        for (SessionRepository.TimedTurn timed : reply) {
            AgentRun.Turn turn = timed.turn();
            switch (turn.role()) {
                case AgentRun.Turn.ASSISTANT -> {
                    List<AgentRun.ToolCall> executed = turn.calls().stream()
                            .filter(call -> !"ask_user".equals(call.name()) && answered.contains(call.id())).toList();
                    executed.forEach(call -> calls.add(call.id()));
                    if (!executed.isEmpty()) {
                        kept.add(new SessionRepository.TimedTurn(timed.at(),
                                AgentRun.Turn.assistant(null, executed)));
                    }
                }
                case AgentRun.Turn.TOOL -> {
                    List<AgentRun.ToolResult> results = turn.results().stream()
                            .filter(result -> calls.contains(result.id())).toList();
                    if (!results.isEmpty()) {
                        kept.add(new SessionRepository.TimedTurn(timed.at(), AgentRun.Turn.tool(results)));
                    }
                }
                default -> kept.add(timed);
            }
        }
        sessions.rewriteTurns(projectId, sessionId, kept);
        sessions.appendTurn(projectId, sessionId, AgentRun.Turn.note(REGENERATE));
        submit(projectId, sessionId, Modes.SESSION);
    }

    /** 调研在本次工具调用之后停下。桌面输入也在动作中检查停止，交还控制后等用户明确继续。 */
    public synchronized void stop(String sessionId) {
        project(sessionId);
        RunTable.Run<Void> live = runs.get(sessionId);
        if (live != null) {
            live.requestStop();
            if (Modes.DESKTOP.equals(live.lane)) {
                // 停止前的插话留在对话里，只有停止后明确发送的新指示才可以恢复输入。
                live.notes.addAll(live.take());
                events.changed(sessionId, null);
            }
        }
    }

    /** 删除结果（C013）：{@code deleted} 已经挪进回收站；{@code deleting} 还在跑，已经请它停下，停下后挪走。 */
    public enum Deletion { DELETED, DELETING }

    /**
     * 删除 Session（C013）：整个目录挪进回收站，Job 留在 Project 里（事件里的 Session 是历史）。还在跑时不拒绝：
     * 请它停下（在当前这一次工具调用之后），停下时再挪走，用户不用先按停止、再回来删一次。
     * 这个 Session 发起的申请线程不受影响，照常属于各自的 Job；回报找不到 Session 时不写。
     */
    public synchronized Deletion delete(String sessionId) {
        String projectId = project(sessionId);
        RunTable.Run<Void> live = runs.get(sessionId);
        if (live != null) {
            live.deleteWhenDone = true;
            live.requestStop();
            live.drain();
            events.changed(sessionId, null);
            return Deletion.DELETING;
        }
        trash.moveSession(projectId, sessionId);
        forget(sessionId);
        events.changed(sessionId, null);
        return Deletion.DELETED;
    }

    /**
     * 删除 Project（C013）：它的 Session 有在跑的、或者它的 Job 有申请在跑 / 排队时 409（说是哪几个）；别的 Project
     * 继承它时也 409。否则整个 Project 连同它的 Job 的运行记录、上传暂存挪进回收站，全局台账重新生成。
     * 拿着本对象和申请线程的锁做，检查和挪走之间不会有新的运行开始。
     */
    public synchronized void deleteProject(String projectId) {
        if (!projects.exists(projectId)) {
            throw new ApplicationException.NotFound("Project 不存在：" + projectId);
        }
        List<String> children = layout.projectIds().stream().filter(id -> !id.equals(projectId))
                .filter(projects::exists).filter(id -> projects.load(id).parentIds().contains(projectId)).toList();
        if (!children.isEmpty()) {
            throw new ApplicationException.Conflict("这些 Project 继承它：" + String.join("、", children) + "，先删掉它们");
        }
        List<String> busy = layout.sessionIds(projectId).stream()
                .filter(runs::has).toList();
        if (!busy.isEmpty()) {
            throw new ApplicationException.Conflict("还有对话在运行：" + String.join("、", busy) + "。先停止，再删除");
        }
        List<String> sessionIds = layout.sessionIds(projectId);
        List<String> jobIds = layout.jobIds(projectId);
        applications.whileIdle(jobIds, () -> trash.moveProject(projectId));
        sessionIds.forEach(this::forget);
        // 删掉的 Job 停在提交前留着的页也关掉（C011-fix 2026-10-24）
        jobIds.forEach(applications::closeTabs);
        events.changed(null, null);
    }

    /** 删掉的 Session 在浏览器里剩下的东西（运行态跟着运行记录走，收尾时已经移出）。 */
    private void forget(String sessionId) {
        pausedQueues.remove(sessionId);
        browser.release(sessionId);
    }

    private void requireNotDeleting(String sessionId) {
        RunTable.Run<Void> live = runs.get(sessionId);
        if (live != null && live.deleteWhenDone) {
            throw new ApplicationException.Conflict("这个对话正在删除（等 Agent 停下就挪进回收站）");
        }
    }

    public synchronized Status status(String sessionId) {
        return status(sessions.load(project(sessionId), sessionId));
    }

    /** 在跑的在内存里；不在跑、但 {@code session.md} 记着在跑的，是应用重启前被中断的。 */
    public synchronized Status status(SessionRecord session) {
        if (runs.has(session.id())) {
            return new Status(Status.RUNNING, null);
        }
        if (Status.RUNNING.equals(session.lastStatus())) {
            // 记录写着在跑，这个进程里却没有：应用重启前被中断了
            return new Status(Status.INTERRUPTED, INTERRUPTED_ERROR);
        }
        return new Status(Status.INTERRUPTED.equals(session.lastStatus()) ? Status.INTERRUPTED : Status.IDLE,
                session.lastError());
    }

    /** 正在跑的 Session（换数据位置时要先等它们结束，C017）。 */
    public synchronized List<String> activeSessions() {
        return runs.ids();
    }

    /** 事件日志：每个 Session 现在在做什么、推送（C006-fix）。 */
    public RuntimeEvents events() {
        return events;
    }

    /** 用户改对话名。运行中也可以改：只动 session.md 的标题，不碰对话。 */
    public void rename(String sessionId, String title) {
        sessions.rename(project(sessionId), sessionId, SessionRepository.checkTitle(title));
        events.changed(sessionId, null);
    }

    /** Session 所在的 Project（Session id 全局唯一）。没有这个 Session 时 404。 */
    public String project(String sessionId) {
        return findProject(sessionId)
                .orElseThrow(() -> new ApplicationException.NotFound("Session 不存在：" + sessionId));
    }

    public Optional<String> findProject(String sessionId) {
        for (String projectId : layout.projectIds()) {
            if (sessionId != null && sessions.exists(projectId, sessionId)) {
                return Optional.of(projectId);
            }
        }
        return Optional.empty();
    }

    @Override
    public void close() {
        runs.close();
    }

    /** 开始一次运行（调用方持有锁，这个 Session 不在跑）。 */
    private void submit(String projectId, String sessionId, String lane) {
        sessions.writeStatus(projectId, sessionId, Status.RUNNING, null);
        RunTable.Run<Void> live = runs.add(sessionId, lane, null, RunTable.State.RUNNING, null);
        List<AgentRun.Turn> held = pausedQueues.remove(sessionId);
        if (held != null) {
            held.forEach(live::enqueue);
        }
        events.started(sessionId, null, Status.RUNNING);
        runs.start(() -> work(projectId, live));
    }

    /** 跑一次 Session Mode，收尾：写状态、删除时挪进回收站、补上跑的时候到的回报、有没看到的插话就接着跑。 */
    private void work(String projectId, RunTable.Run<Void> live) {
        String sessionId = live.id;
        String error = null;
        boolean desktop = Modes.DESKTOP.equals(live.lane);
        boolean pause = false;
        try {
            List<AgentRun.Turn> history = sessions.readTurns(projectId, sessionId).stream()
                    .map(SessionRepository.TimedTurn::turn).toList();
            // 上下文占用（P-004）：每次调模型后记进 session.md 并发一次 changed，界面上输入框旁的指示马上跟着刷新
            //（不等工具做完；交给子任务这种长工具期间也是最新的）
            LoopObserver observer = events.observer(sessionId, null).withContext(use -> {
                try {
                    sessions.writeContext(projectId, sessionId, use);
                    events.changed(sessionId, null);
                } catch (RuntimeException e) {
                    log.warn("Session {} 的上下文占用没有记下：{}", sessionId, rootMessage(e));
                }
            });
            RunControl control = new RunControl(live::stopRequested, desktop ? live::takeWhileRunning : live::take,
                    observer, applications.toolCallLimits()::perMessage);
            Consumer<AgentRun.Turn> append = turn -> sessions.appendTurn(projectId, sessionId, turn);
            if (desktop) {
                LoopEnd end = launcher.desktop(projectId, sessionId, history, control, append);
                pause = !(end instanceof LoopEnd.Answered);
                if (end instanceof LoopEnd.Ended(Ending.Waiting waiting)) {
                    append.accept(AgentRun.Turn.status(waiting.message()));
                }
            } else {
                launcher.session(projectId, sessionId, history, control, append);
            }
        } catch (RuntimeException e) {
            error = rootMessage(e);
            log.warn("Session {} 的运行出错：{}", sessionId, error);
            noteCrash(error, turn -> sessions.appendTurn(projectId, sessionId, turn), desktop);
        }
        // 这次做完：关掉本次对话开的页和 MCP 会话，下一次要用时再开（C011-fix 2026-10-24）
        if (browser != null) {
            browser.leave(sessionId, BrowserSession.Leave.CLOSE_ALL);
        }
        synchronized (this) {
            boolean again = false;
            try {
                sessions.writeStatus(projectId, sessionId, Status.IDLE, error);
            } catch (RuntimeException e) {
                log.warn("Session {} 的状态没有写进 session.md：{}", sessionId, rootMessage(e));
            }
            runs.finish(live);
            if (live.deleteWhenDone) {
                // 删除时还在跑（C013）：现在停下了，挪进回收站，不再写回报、不再接着跑
                try {
                    trash.moveSession(projectId, sessionId);
                } catch (RuntimeException e) {
                    log.warn("Session {} 停下后没有挪进回收站：{}", sessionId, rootMessage(e));
                }
                forget(sessionId);
            } else {
                // 用户接管、工具请求人工处理、出错或停止时，不让排队消息自动抢回桌面。
                if (desktop && (pause || error != null || live.stopRequested())) {
                    if (!live.stopRequested()) {
                        live.notes.addAll(live.take());
                    }
                    pausedQueues.put(sessionId, new ArrayList<>(live.queued()));
                }
                // 跑的时候到的申请线程回报、桌面交接前未读的插话，现在接在对话后面
                for (AgentRun.Turn note : live.notes) {
                    try {
                        sessions.appendTurn(projectId, sessionId, note);
                    } catch (RuntimeException e) {
                        log.warn("Session {} 没有记下收尾消息：{}", sessionId, rootMessage(e));
                    }
                }
                // 跑完时还没被看到的插话（最后一步正好到的、或者「打断并发送」）：写进对话，接着跑一次，不丢（C010）
                again = resumeWithInserted(projectId, live);
            }
            // 「停止并接管」后可能马上继续，旧运行必须在新运行开始前清掉自己的活动。
            if (!again) {
                events.finished(sessionId, null, Status.IDLE);
            }
        }
        events.changed(sessionId, null);
    }

    /** 有没被看到的插话时写进对话、再开始一次运行。调用方持有锁。写不进去时记日志，不再跑。 */
    private boolean resumeWithInserted(String projectId, RunTable.Run<Void> ended) {
        String sessionId = ended.id;
        // 桌面暂停时只处理用户停止后新发的指示，排队消息留到恢复运行结束后。
        List<AgentRun.Turn> said = pausedQueues.containsKey(sessionId) ? ended.take() : ended.drain();
        if (said.isEmpty()) {
            return false;
        }
        try {
            said.forEach(turn -> sessions.appendTurn(projectId, sessionId, turn));
            submit(projectId, sessionId, ended.lane);
            return true;
        } catch (RuntimeException e) {
            log.warn("Session {} 没有接着处理运行中插的话：{}", sessionId, rootMessage(e));
            return false;
        }
    }

    /** Session 对话的 {@code start_application} 和申请线程的状态。 */
    private ResearchTools.Applications applicationTools() {
        return new ResearchTools.Applications() {
            @Override
            public String start(String job, String project, String session) {
                // 可重放（C006-fix 第 4 节）：已经有申请线程时不重新开始（会丢掉填了一半的申请），返回回执
                if (applications.run(job).isPresent()) {
                    return "已经在申请了：" + job + " 已经有申请线程（" + applications.status(job).status()
                            + "），没有重新开始，填了一半的也还在。之后在申请工作台里继续；要从头重来请用户在工作台里操作。";
                }
                ApplicationStatus status = applications.start(job, project, session);
                if (AgentRun.QUEUED.equals(status.status())) {
                    // 排队（C011）：同时在跑的申请满了、或者同一个网站上的申请已经够多，排上了就是开始了，不用再调用
                    return "已经排上队：" + job + "。同时在跑的申请已经满了（或者同一个网站上的申请够多了），轮到它时自动开始，"
                            + "不用再调用 start_application。"
                            + "之后在申请工作台里看进度。";
                }
                return "已经开始申请 " + job + "（申请线程：" + status.status() + "）。之后在申请工作台里进行。";
            }

            @Override
            public String status(String job) {
                return applications.statusIfAny(job).map(ApplicationStatus::status).orElse(null);
            }
        };
    }

    /** 第一条用户消息的前 {@link #TITLE_LENGTH} 个字（换行换成空格）。 */
    static String title(String message) {
        String flat = message.strip().replaceAll("\\s+", " ");
        return flat.codePointCount(0, flat.length()) <= TITLE_LENGTH ? flat
                : flat.substring(0, flat.offsetByCodePoints(0, TITLE_LENGTH));
    }

    private static String rootMessage(Throwable error) {
        Throwable root = error;
        while (root.getCause() != null && root.getCause() != root) {
            root = root.getCause();
        }
        String message = root.getMessage();
        return message == null || message.isBlank() ? root.getClass().getSimpleName() : message;
    }
}
