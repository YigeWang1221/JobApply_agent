package jobapply.api;

import java.util.List;
import jobapply.domain.Job;
import jobapply.workflow.JobThreadService;
import jobapply.workflow.StatusCheckBatch;
import org.springframework.core.io.Resource;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

/**
 * 工作台的后续段（C022）：读对话和状态、发消息（后台跑，返回 202）、查状态（C026）、附件、停止。推送和投递段同一条
 * {@code GET /api/events?job=<id>}。还没投递时发消息 409。
 */
@RestController
@RequestMapping("/api/jobs/{id}/followup")
public class FollowupController {

    /**
     * @param open     这个申请已经离开 prep，有后续段
     * @param status   {@code running} / {@code idle} / {@code interrupted}
     * @param error    上一次运行的错误；没有时为 null
     * @param messages 后续段的对话（不含投递段）
     * @param activity 现在在做什么；没在跑时为 null
     * @param inserted 运行中插了、Agent 还没看到的消息原文（C010）
     * @param queued   运行中排队、等这次运行结束后发出的消息原文（P-004）
     */
    public record FollowupView(boolean open, String status, String error, List<Views.ChatMessage> messages,
                               Views.Activity activity, List<String> inserted, List<String> queued) {
    }

    private final JobThreadService runner;
    private final StatusCheckBatch checks;

    public FollowupController(JobThreadService runner, StatusCheckBatch checks) {
        this.runner = runner;
        this.checks = checks;
    }

    @GetMapping
    public FollowupView get(@PathVariable String id) {
        return view(runner, id);
    }

    @PostMapping(path = "/messages", consumes = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<FollowupView> send(@PathVariable String id,
                                             @RequestBody SessionController.MessageRequest request) {
        // 和投递段的回复是同一个 Job 线程：交给哪一段只看 job.md 的 phase（C030）
        runner.reply(id, new JobThreadService.Reply(null, request == null ? null : request.text(), null, null,
                request == null ? null : request.attachments(), request != null && request.queued()));
        return ResponseEntity.status(HttpStatus.ACCEPTED).body(view(runner, id));
    }

    /** 取消第 {@code index} 条排队的消息（P-004）；已经发出了时什么都不做。 */
    @DeleteMapping("/queued/{index}")
    public FollowupView unqueue(@PathVariable String id, @PathVariable int index) {
        runner.unqueue(id, index);
        return view(runner, id);
    }

    /** 上传一个附件，按 phase 存进这一段的附件目录（后续段 {@code followup/attachments/}，两段的附件互相读得到）；发消息时带上返回的 {@code id}。 */
    @PostMapping(path = "/attachments", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public ResponseEntity<Views.UploadedAttachment> attach(@PathVariable String id,
                                                           @RequestParam("file") MultipartFile file) {
        Views.UploadedAttachment uploaded = Views.uploaded(
                runner.attachments(id).save(file.getOriginalFilename(), SessionController.bytes(file)));
        runner.events().changed(null, id);
        return ResponseEntity.status(HttpStatus.CREATED).body(uploaded);
    }

    @GetMapping("/attachments/{attachmentId}")
    public ResponseEntity<Resource> attachment(@PathVariable String id, @PathVariable String attachmentId) {
        return Views.attachmentFile(runner.attachments(id), attachmentId);
    }

    /** 查一次官网上的状态（C026）：起一个 portal-check Subagent 后台跑（不进工作台对话），返回 202。没投递 / 已结束时 409。 */
    @PostMapping("/check")
    public ResponseEntity<FollowupView> check(@PathVariable String id) {
        checks.check(id);
        return ResponseEntity.status(HttpStatus.ACCEPTED).body(view(runner, id));
    }

    @PostMapping("/stop")
    public FollowupView stop(@PathVariable String id) {
        runner.job(id);
        runner.stop(id);
        return view(runner, id);
    }

    static FollowupView view(JobThreadService runner, String jobId) {
        Job job = runner.job(jobId);
        JobThreadService.FollowupStatus status = runner.followupStatus(jobId);
        return new FollowupView(JobThreadService.followupOpen(job), status.status(), status.error(),
                Views.timed(runner.followupTurns(jobId), runner.events().followupInFlight(jobId),
                        "/api/jobs/" + jobId + "/followup/attachments"),
                Views.activity(runner.events().followupActivity(jobId)),
                runner.followupInserted(jobId).stream().map(SessionController::insertedText).toList(),
                runner.followupQueued(jobId).stream().map(SessionController::insertedText).toList());
    }
}
