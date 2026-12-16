package jobapply.api;

import java.util.ArrayList;
import java.util.List;
import jobapply.persistence.StorageLayout;
import jobapply.persistence.WebSearchSettingsFile;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 设置浮窗「Web Search」（P-004 T05）：选提供方、填 / 清各家 key。提供方存 {@code settings/web-search.yaml}，key 存
 * {@code settings/.env}；只回「填了没有」，不回显 key。{@code WebSearch} 每次搜索前读，改了马上生效。
 */
@RestController
@RequestMapping("/api/settings/web-search")
public class WebSearchSettingsController {

    public record ProviderRequest(String provider) {
    }

    public record KeyRequest(String key) {
    }

    /**
     * @param id     提供方
     * @param keySet 有可用的 key（{@code .env} 或进程环境变量）
     * @param stored key 在 {@code .env} 里（设置页能清掉）；只在环境变量里时为 false
     * @param env    {@code .env} 里的变量名
     */
    public record KeyState(String id, boolean keySet, boolean stored, String env) {
    }

    /** @param provider 当前选择；{@code providers} 可选值；{@code keys} 能填 key 的各家状态 */
    public record View(String provider, List<String> providers, List<KeyState> keys) {
    }

    private final WebSearchSettingsFile file;

    public WebSearchSettingsController(StorageLayout layout) {
        this.file = new WebSearchSettingsFile(layout);
    }

    @GetMapping
    public View view() {
        List<KeyState> keys = new ArrayList<>();
        WebSearchSettingsFile.KEY_NAMES.forEach((id, env) ->
                keys.add(new KeyState(id, file.key(id).isPresent(), file.storedKey(id), env)));
        return new View(file.provider(), WebSearchSettingsFile.PROVIDERS, keys);
    }

    @PutMapping(consumes = MediaType.APPLICATION_JSON_VALUE)
    public View save(@RequestBody ProviderRequest request) {
        if (request == null || request.provider() == null) {
            throw new IllegalArgumentException("需要 provider");
        }
        file.writeProvider(request.provider());
        return view();
    }

    @PutMapping(path = "/keys/{id}", consumes = MediaType.APPLICATION_JSON_VALUE)
    public View setKey(@PathVariable String id, @RequestBody KeyRequest request) {
        file.setKey(id, request == null ? null : request.key());
        return view();
    }

    @DeleteMapping("/keys/{id}")
    public View removeKey(@PathVariable String id) {
        file.removeKey(id);
        return view();
    }
}
