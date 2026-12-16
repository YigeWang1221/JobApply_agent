package jobapply.api;

import jobapply.persistence.CompactionSettingsFile;
import jobapply.persistence.StorageLayout;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 自动压缩阈值（P-004 T04，上下文面板里的下拉）：全局，存在 {@code settings/compaction.yaml}；{@code CompactionPlugin}
 * 每次调模型前读，改了下一次调模型就按新阈值判断。
 */
@RestController
@RequestMapping("/api/settings/compaction")
public class CompactionSettingsController {

    public record ThresholdRequest(Double threshold) {
    }

    /** @param threshold 当前阈值（窗口的比例）；{@code defaultThreshold} 默认值 0.8 */
    public record View(double threshold, double defaultThreshold) {
    }

    private final CompactionSettingsFile file;

    public CompactionSettingsController(StorageLayout layout) {
        this.file = new CompactionSettingsFile(layout);
    }

    @GetMapping
    public View view() {
        return new View(file.threshold(), CompactionSettingsFile.DEFAULT);
    }

    @PutMapping(consumes = MediaType.APPLICATION_JSON_VALUE)
    public View save(@RequestBody ThresholdRequest request) {
        if (request == null || request.threshold() == null) {
            throw new IllegalArgumentException("需要 threshold");
        }
        file.write(request.threshold());
        return view();
    }
}
