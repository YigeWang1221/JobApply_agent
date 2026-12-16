package jobapply.api;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.time.Clock;
import java.time.LocalDate;
import java.util.List;
import java.util.Locale;
import jobapply.domain.AgentRun;
import jobapply.domain.ContextUse;
import jobapply.domain.SessionRecord;
import jobapply.persistence.JobRepository;
import jobapply.persistence.SessionCompactions;
import jobapply.persistence.SessionRepository;
import jobapply.persistence.StorageLayout;
import jobapply.tools.DesktopTools;
import jobapply.workflow.ApplicationException;
import jobapply.workflow.JobThreadService;
import jobapply.workflow.SessionRunner;
import org.springframework.core.io.Resource;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

/**
 * Session 对话（C005）：读对话和状态、发消息（后台跑，返回 202）、重新生成最后一条回复、停止、推送在 {@code GET /api/events?session=<id>}（{@link EventController}）。
 * 运行中可以插话或排队。重新生成仅适用于空闲的调研对话。
 */
@RestController
@RequestMapping("/api/sessions/{id}")
public class SessionController {

    /**
     * @param status   {@code running} / {@code idle} / {@code interrupted}（应用重启时还在跑）
     * @param error    上一次运行的错误；没有时为 null
     * @param messages 对话（{@code steps} 带参数、结果、状态和时间）
     * @param jobs     这个 Session 涉及的 Job
     * @param activity 现在在做什么；没在跑时为 null
     * @param inserted 运行中插了、Agent 还没看到的消息原文（C010）
     * @param queued   运行中排队、等这次运行结束后发出的消息原文（P-004）
     * @param context  当前上下文占用（P-004）：最近一次模型调用的输入 token 与窗口；还没调过模型时为 null
     * @param desktop 用户最近一条消息是否选择了本机操作（P-005）
     * @param desktopAvailable 当前后端是否连接了 macOS 外壳
     * @param desktopPaused 正在停止或已交还控制，排队消息等待继续
     */
    public record SessionView(Views.SessionSummary session, String status, String error,
                              List<Views.ChatMessage> messages, List<Views.JobView> jobs, Views.Activity activity,
                              List<String> inserted, List<String> queued, ContextUse context,
                              boolean desktop, boolean desktopAvailable, boolean desktopPaused) {
    }

    /**
     * @param attachments 先上传的附件编号（C006 附件）；有附件时 {@code text} 可以为空
     * @param queue       运行中时 true 为排队（P-004，这次运行结束后发出），false / 不写为插话（C010）
     * @param desktop     true 为本机操作（P-005），false / 不写为调研
     */
    public record MessageRequest(String text, List<String> attachments, Boolean queue, Boolean desktop) {

        boolean queued() {
            return Boolean.TRUE.equals(queue);
        }
    }

    public record RenameRequest(String title) {
    }

    /** @param status {@code deleted}（已挪进回收站）或 {@code deleting}（还在跑，停下后挪走） */
    public record DeleteResponse(String id, String status) {
    }

    private final StorageLayout layout;
    private final Clock clock;
    private final SessionRunner runner;
    private final JobThreadService applications;

    public SessionController(StorageLayout layout, Clock clock, SessionRunner runner, JobThreadService applications) {
        this.layout = layout;
        this.clock = clock;
        this.runner = runner;
        this.applications = applications;
    }

    @GetMapping
    public SessionView get(@PathVariable String id) {
        return view(layout, clock, runner, applications, id);
    }

    @PostMapping(path = "/messages", consumes = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<SessionView> send(@PathVariable String id, @RequestBody MessageRequest request) {
        boolean desktop = request != null && Boolean.TRUE.equals(request.desktop());
        if (desktop && !DesktopTools.available()) {
            throw new ApplicationException.Conflict("请在 macOS 版 JobApply 中使用本机操作。");
        }
        runner.send(id, request == null ? null : request.text(), request == null ? null : request.attachments(),
                request != null && request.queued(), desktop);
        return ResponseEntity.status(HttpStatus.ACCEPTED).body(view(layout, clock, runner, applications, id));
    }

    /** 取消第 {@code index} 条排队的消息（P-004）；已经发出了时什么都不做。 */
    @DeleteMapping("/queued/{index}")
    public SessionView unqueue(@PathVariable String id, @PathVariable int index) {
        runner.unqueue(id, index);
        return view(layout, clock, runner, applications, id);
    }

    /** 上传一个附件（C006 附件），存进这个 Session；发消息时带上返回的 {@code id}。 */
    @PostMapping(path = "/attachments", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public ResponseEntity<Views.UploadedAttachment> attach(@PathVariable String id,
                                                           @RequestParam("file") MultipartFile file) {
        Views.UploadedAttachment uploaded = Views.uploaded(runner.attachments(id).save(file.getOriginalFilename(),
                bytes(file)));
        runner.events().changed(id, null);
        return ResponseEntity.status(HttpStatus.CREATED).body(uploaded);
    }

    @GetMapping("/attachments/{attachmentId}")
    public ResponseEntity<Resource> attachment(@PathVariable String id, @PathVariable String attachmentId) {
        return Views.attachmentFile(runner.attachments(id), attachmentId);
    }

    static byte[] bytes(MultipartFile file) {
        try {
            return file.getBytes();
        } catch (IOException e) {
            throw new UncheckedIOException("读取上传文件失败", e);
        }
    }

    @PatchMapping(consumes = MediaType.APPLICATION_JSON_VALUE)
    public SessionView rename(@PathVariable String id, @RequestBody RenameRequest request) {
        runner.rename(id, request == null ? null : request.title());
        return view(layout, clock, runner, applications, id);
    }

    @PostMapping("/regenerate")
    public ResponseEntity<SessionView> regenerate(@PathVariable String id) {
        runner.regenerate(id);
        return ResponseEntity.status(HttpStatus.ACCEPTED).body(view(layout, clock, runner, applications, id));
    }

    @PostMapping("/stop")
    public SessionView stop(@PathVariable String id) {
        runner.stop(id);
        return view(layout, clock, runner, applications, id);
    }

    /**
     * 删除这个 Session（C013）：挪进 {@code storage/.trash/}，Job 留在 Project 里。还在跑时请它停下，停下后挪走（202）。
     */
    @DeleteMapping
    public ResponseEntity<DeleteResponse> delete(@PathVariable String id) {
        SessionRunner.Deletion result = runner.delete(id);
        return ResponseEntity.status(result == SessionRunner.Deletion.DELETED ? HttpStatus.OK : HttpStatus.ACCEPTED)
                .body(new DeleteResponse(id, result.name().toLowerCase(Locale.ROOT)));
    }

    static SessionView view(StorageLayout layout, Clock clock, SessionRunner runner, JobThreadService applications,
                            String sessionId) {
        String project = runner.project(sessionId);
        SessionRepository sessions = new SessionRepository(layout, clock);
        JobRepository jobs = new JobRepository(layout);
        SessionRecord session = sessions.load(project, sessionId);
        SessionRunner.Status status = runner.status(session);
        LocalDate today = LocalDate.now(clock);
        List<Views.JobView> touched = session.jobs().stream().filter(job -> jobs.exists(project, job))
                .map(job -> Views.job(jobs.load(project, job), applications, today)).toList();
        List<SessionRepository.TimedTurn> turns = sessions.readTurns(project, sessionId);
        return new SessionView(Views.session(session, runner), status.status(), status.error(),
                Views.timed(turns, runner.events().sessionInFlight(sessionId),
                        "/api/sessions/" + sessionId + "/attachments",
                        new SessionCompactions(layout, project, sessionId).read()), touched,
                Views.activity(runner.events().sessionActivity(sessionId)),
                runner.inserted(sessionId).stream().map(SessionController::insertedText).toList(),
                runner.queued(sessionId).stream().map(SessionController::insertedText).toList(),
                sessions.context(project, sessionId).orElse(null), SessionRunner.desktop(turns),
                DesktopTools.available(), runner.desktopPaused(sessionId));
    }

    /** 插话的原文；只有附件时写附件名。 */
    static String insertedText(AgentRun.Turn turn) {
        if (turn.text() != null && !turn.text().isBlank()) {
            return turn.text();
        }
        return turn.attachments().stream().map(AgentRun.Attachment::name)
                .collect(java.util.stream.Collectors.joining("、", "（附件：", "）"));
    }
}
