package jobapply.api;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import jobapply.tools.BrowserException;
import jobapply.workflow.StatusCheckBatch;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

/**
 * 看板的批量查状态和核准列表（C026）：开始 / 停下 / 读进度（打开页面、事件流重连时读一次；之后跟着 {@code GET /api/events}
 * 的 {@code statusChecks} 事件，P-003 C 不再轮询），核准或驳回官网状态建议。要用户处理的门户（要登录、没找到状态页、出错）
 * 用 {@code POST /api/status-checks/{jobId}/show} 把用户的 Chrome 切到那页；登录后重查走工作台同一个单个查状态接口。
 * 每个 Job 的变化照常走 {@code GET /api/events}。批量核准 / 驳回一个一个做，失败的写进 {@code failed}，不让整批失败。
 */
@RestController
public class StatusCheckController {

    public record JobIds(List<String> jobIds) {
    }

    public record Failed(String jobId, String reason) {
    }

    /** 批量核准 / 驳回的结果：做成的和没做成的（带原因）。 */
    public record Resolved(List<String> done, List<Failed> failed) {
    }

    private final StatusCheckBatch runner;

    public StatusCheckController(StatusCheckBatch runner) {
        this.runner = runner;
    }

    @GetMapping("/api/status-checks")
    public StatusCheckBatch.StatusChecks checks() {
        return runner.checks();
    }

    @PostMapping(path = "/api/status-checks", consumes = MediaType.APPLICATION_JSON_VALUE)
    public StatusCheckBatch.StatusChecks start(@RequestBody JobIds request) {
        return runner.checkMany(ids(request));
    }

    /** 不带 body（或 {@code jobIds} 为空）停下整批；带 {@code jobIds} 只停这些（C006-fix）。 */
    @PostMapping("/api/status-checks/stop")
    public StatusCheckBatch.StatusChecks stop(@RequestBody(required = false) JobIds request) {
        return runner.stopChecks(ids(request));
    }

    /** 把用户的 Chrome 切到这份要处理的门户页（没开着就新开一页）。不在要处理的列表里时 404，浏览器断开时 503。 */
    @PostMapping("/api/status-checks/{jobId}/show")
    public Map<String, String> show(@PathVariable String jobId) {
        return Map.of("url", runner.show(jobId));
    }

    @PostMapping(path = "/api/status-proposals/approve", consumes = MediaType.APPLICATION_JSON_VALUE)
    public Resolved approve(@RequestBody JobIds request) {
        return each(ids(request), runner::approve);
    }

    @PostMapping(path = "/api/status-proposals/reject", consumes = MediaType.APPLICATION_JSON_VALUE)
    public Resolved reject(@RequestBody JobIds request) {
        return each(ids(request), runner::reject);
    }

    /** 切页时浏览器断开、卡住或者切不过去：503，原话交给界面（先点页面顶部的「重新连接」）。 */
    @ExceptionHandler(BrowserException.class)
    ResponseEntity<Map<String, String>> browser(BrowserException e) {
        return ApiErrors.error(HttpStatus.SERVICE_UNAVAILABLE, "没能切到那页：" + e.getMessage());
    }

    private static List<String> ids(JobIds request) {
        return request == null || request.jobIds() == null ? List.of() : request.jobIds().stream().distinct().toList();
    }

    private static Resolved each(List<String> jobIds, Consumer<String> action) {
        List<String> done = new ArrayList<>();
        List<Failed> failed = new ArrayList<>();
        for (String jobId : jobIds) {
            try {
                action.accept(jobId);
                done.add(jobId);
            } catch (RuntimeException e) {
                String reason = e.getMessage();
                failed.add(new Failed(jobId, reason == null || reason.isBlank() ? e.getClass().getSimpleName() : reason));
            }
        }
        return new Resolved(done, failed);
    }
}
