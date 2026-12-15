package jobapply.api;

import jobapply.config.SettingsException;
import jobapply.persistence.ComputerUseSettingsFile;
import jobapply.persistence.StorageLayout;
import jobapply.tools.BrowserSession;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** 设置 → 通用 → 投递时使用 Computer Use。选择驱动与保存开关在同一次切换中完成。 */
@RestController
@RequestMapping("/api/settings/computer-use")
public class ComputerUseSettingsController {

    public record Setting(Boolean enabled) {
    }

    private final BrowserSession browser;
    private final ComputerUseSettingsFile file;

    public ComputerUseSettingsController(BrowserSession browser, StorageLayout layout) {
        this.browser = browser;
        this.file = new ComputerUseSettingsFile(layout);
    }

    @GetMapping
    public Setting view() {
        return new Setting(browser.computerUseEnabled());
    }

    @PutMapping(consumes = MediaType.APPLICATION_JSON_VALUE)
    public Setting save(@RequestBody Setting request) {
        if (request.enabled() == null) {
            throw new IllegalArgumentException("需要布尔值 enabled");
        }
        if (!browser.switchComputerUse(request.enabled(), () -> file.write(request.enabled()))) {
            throw new SettingsException.Conflict("投递或浏览器操作正在进行，请先停止或等它完成后再切换。");
        }
        return request;
    }
}
