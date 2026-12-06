package jobapply.api;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import jobapply.workflow.ApplicationException;
import jobapply.workflow.JobThreadService;
import jobapply.workflow.ApplicationStatus;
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
 * 申请线程（agent-runtime.md 7.1）：开始、查询状态、回复、停止、读填写报告。写接口立即返回 202，Agent 在后台运行；
 * 用 GET 查询结果。线程正在运行、或者浏览器被别的 Job 占着时 409；回复的内容不对（例如回答了 C 级问题、
 * 文件数和上传位置对不上）时 400。
 */
@RestController
@RequestMapping("/api/jobs/{jobId}")
public class ApplicationController {

    public record StartRequest(String project, String session) {
    }

    /**
     * @param text    写给 Agent 的话（例如「登录好了」、要改什么）
     * @param answers 问题编号 → 回答
     * @param files   每个上传位置一个原件键，顺序同状态里的 {@code fileSlots}；跳过的选填位置写空字符串
     * @param attachments 先上传的附件编号（C006 附件）；有附件时 {@code text} 可以为空
     * @param queue   运行中时 true 为排队（P-004，这次运行结束后发出），false / 不写为插话（C010）
     */
    public record ReplyRequest(String session, String text, Map<String, String> answers, List<String> files,
                               List<String> attachments, Boolean queue) {
    }

    public record DiscardRequest(Boolean deleteJob) {
    }

    static final MediaType MARKDOWN = new MediaType("text", "markdown", StandardCharsets.UTF_8);

    private final JobThreadService runner;

    public ApplicationController(JobThreadService runner) {
        this.runner = runner;
    }

    @PostMapping(path = "/application", consumes = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<ApplicationStatus> start(@PathVariable String jobId, @RequestBody StartRequest request) {
        require(request.project(), "project");
        require(request.session(), "session");
        return ResponseEntity.status(HttpStatus.ACCEPTED)
                .body(runner.start(jobId, request.project(), request.session()));
    }

    @GetMapping("/application")
    public ApplicationStatus status(@PathVariable String jobId) {
        return runner.status(jobId);
    }

    @PostMapping(path = "/application/reply", consumes = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<ApplicationStatus> reply(@PathVariable String jobId, @RequestBody ReplyRequest request) {
        require(request.session(), "session");
        // 回复交给这个 Job 的线程：投递段还是后续段只看 job.md 的 phase（C030）；返回投递段的状态，没有投递段时 404
        runner.status(jobId);
        runner.reply(jobId, new JobThreadService.Reply(
                request.session(), request.text(), request.answers(), request.files(), request.attachments(),
                Boolean.TRUE.equals(request.queue())));
        return ResponseEntity.status(HttpStatus.ACCEPTED).body(runner.status(jobId));
    }

    /** 取消第 {@code index} 条排队的消息（P-004）；已经发出了时什么都不做。 */
    @DeleteMapping("/application/queued/{index}")
    public ApplicationStatus unqueue(@PathVariable String jobId, @PathVariable int index) {
        runner.status(jobId);
        runner.unqueue(jobId, index);
        return runner.status(jobId);
    }

    /** 上传一个附件（C006 附件），按 phase 存进这一段的附件目录（投递段 {@code uploads/<job-id>/attachments/}）；回复时带上返回的 {@code id}。Job 不存在时 404。 */
    @PostMapping(path = "/application/attachments", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public ResponseEntity<Views.UploadedAttachment> attach(@PathVariable String jobId,
                                                           @RequestParam("file") MultipartFile file) {
        Views.UploadedAttachment uploaded = Views.uploaded(
                runner.attachments(jobId).save(file.getOriginalFilename(), SessionController.bytes(file)));
        runner.events().changed(null, jobId);
        return ResponseEntity.status(HttpStatus.CREATED).body(uploaded);
    }

    @GetMapping("/application/attachments/{attachmentId}")
    public ResponseEntity<Resource> attachment(@PathVariable String jobId, @PathVariable String attachmentId) {
        return Views.attachmentFile(runner.attachments(jobId), attachmentId);
    }

    @PostMapping("/application/stop")
    public ApplicationStatus stop(@PathVariable String jobId) {
        runner.status(jobId);
        runner.stop(jobId);
        return runner.status(jobId);
    }

    /** 填写报告的 Markdown（草稿或定稿）；没有申请线程、还没有报告时 404。 */
    @GetMapping("/application/report")
    public ResponseEntity<String> report(@PathVariable String jobId) {
        String report = runner.report(jobId)
                .orElseThrow(() -> new ApplicationException.NotFound("Job " + jobId + " 还没有填写报告"));
        return ResponseEntity.ok().contentType(MARKDOWN).body(report);
    }

    @DeleteMapping("/workspace")
    public JobThreadService.Discarded discardWorkspace(
            @PathVariable String jobId,
            @RequestBody(required = false) DiscardRequest request) {
        boolean deleteJob = request != null && Boolean.TRUE.equals(request.deleteJob());
        return runner.discard(jobId, deleteJob);
    }

    private static void require(String value, String name) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException("缺少 " + name);
        }
    }
}
