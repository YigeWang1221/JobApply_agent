package jobapply.api;

import java.util.List;
import java.util.Map;
import jobapply.config.ChatGptAuth;
import jobapply.config.ConnectionTester;
import jobapply.config.ModelSettingsService;
import jobapply.persistence.ModelSettingsFile.Assignment;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 设置页「模型」：提供方、Key、模型列表、测试连接、用途分配。任何返回里都没有 Key 本身，只有 {@code keySet} 和末四位。
 * 写接口仍然要求 {@code Content-Type: application/json}（没有请求体的 POST 也一样，前端发 {@code {}}）。
 */
@RestController
@RequestMapping("/api/settings/models")
public class ModelSettingsController {

    public record ProviderRequest(String preset, String format, String baseUrl, List<String> models) {
    }

    public record KeyRequest(String key) {
    }

    public record HeadersRequest(List<ModelSettingsService.HeaderInput> headers) {
    }

    public record TestRequest(String model) {
    }

    /** 分配输入：{@code contextWindow} 为 null 时沿用已有覆盖值，0 表示显式清空回退模型默认。 */
    public record AssignmentInput(String provider, String model, Boolean showThinking, String thinking,
                                  Integer contextWindow) {
    }

    public record AssignmentsRequest(AssignmentInput main, AssignmentInput auxiliary, AssignmentInput crossCheck) {
    }

    private final ModelSettingsService settings;

    public ModelSettingsController(ModelSettingsService settings) {
        this.settings = settings;
    }

    @GetMapping
    public ModelSettingsService.View view() {
        return settings.view();
    }

    @PutMapping(path = "/providers/{id}", consumes = MediaType.APPLICATION_JSON_VALUE)
    public ModelSettingsService.ProviderView upsert(@PathVariable String id, @RequestBody ProviderRequest request) {
        return settings.upsertProvider(id, request.preset(), request.format(), request.baseUrl(), request.models());
    }

    @DeleteMapping("/providers/{id}")
    public ResponseEntity<Void> delete(@PathVariable String id) {
        settings.deleteProvider(id);
        return ResponseEntity.noContent().build();
    }

    @PutMapping(path = "/providers/{id}/key", consumes = MediaType.APPLICATION_JSON_VALUE)
    public Map<String, String> key(@PathVariable String id, @RequestBody KeyRequest request) {
        return Map.of("keyLast4", settings.setKey(id, request.key()));
    }

    @PutMapping(path = "/providers/{id}/headers", consumes = MediaType.APPLICATION_JSON_VALUE)
    public ModelSettingsService.ProviderView headers(@PathVariable String id, @RequestBody HeadersRequest request) {
        return settings.setHeaders(id, request.headers());
    }

    /** {@code models} 是 id 列表；ChatGPT 套餐另带 {@code labels}（slug → 显示名，C028）。 */
    @PostMapping("/providers/{id}/catalog")
    public Map<String, Object> catalog(@PathVariable String id) {
        ModelSettingsService.Catalog catalog = settings.catalog(id);
        return catalog.labels().isEmpty() ? Map.of("models", catalog.models())
                : Map.of("models", catalog.models(), "labels", catalog.labels());
    }

    /** C028：开始「用 ChatGPT 登录」，返回授权 URL；本机回调监听 5 分钟。再点一次会作废上一次。 */
    @PostMapping(path = "/providers/{id}/chatgpt/signin", consumes = MediaType.APPLICATION_JSON_VALUE)
    public Map<String, String> chatGptSignIn(@PathVariable String id) {
        return Map.of("authorizeUrl", settings.chatGptSignIn(id));
    }

    /** C028：登录状态，{@code state} 是 idle / pending / signed_in / error。 */
    @GetMapping("/providers/{id}/chatgpt/status")
    public ChatGptAuth.Status chatGptStatus(@PathVariable String id) {
        return settings.chatGptStatus(id);
    }

    /** C028：退出 ChatGPT（吊销尽力而为，令牌文件一定删），返回提供方视图。 */
    @DeleteMapping("/providers/{id}/chatgpt/signin")
    public ModelSettingsService.ProviderView chatGptSignOut(@PathVariable String id) {
        return settings.chatGptSignOut(id);
    }

    @PostMapping(path = "/providers/{id}/test", consumes = MediaType.APPLICATION_JSON_VALUE)
    public ConnectionTester.Result test(@PathVariable String id, @RequestBody TestRequest request) {
        return settings.test(id, request.model());
    }

    @PutMapping(path = "/assignments", consumes = MediaType.APPLICATION_JSON_VALUE)
    public Map<String, Assignment> assign(@RequestBody AssignmentsRequest request) {
        return settings.assign(blankToUpdate(request.main()), blankToUpdate(request.auxiliary()),
                blankToUpdate(request.crossCheck()));
    }

    private static ModelSettingsService.AssignmentUpdate blankToUpdate(AssignmentInput input) {
        if (input == null || input.provider() == null || input.provider().isBlank()) {
            return null;
        }
        if (input.model() == null || input.model().isBlank()) {
            throw new IllegalArgumentException("分配里缺少 model");
        }
        Integer window = input.contextWindow();
        if (window != null && window < 0) {
            throw new IllegalArgumentException("上下文窗口不能为负数");
        }
        boolean clearWindow = window != null && window == 0;
        Assignment assignment = new Assignment(input.provider(), input.model(), input.showThinking(), input.thinking(),
                clearWindow ? null : window);
        return new ModelSettingsService.AssignmentUpdate(assignment, clearWindow);
    }
}
