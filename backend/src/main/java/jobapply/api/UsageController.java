package jobapply.api;

import java.time.Clock;
import jobapply.persistence.StorageLayout;
import jobapply.persistence.UsageLog;
import jobapply.persistence.UsageStats;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 设置页「用量」（P-002）：{@code GET /api/usage?range=all|30d|7d} 汇总 {@code storage/usage/*.jsonl}——总览 KPI、
 * 按日（热力图、堆叠柱状图）和按模型（明细列表）。只有 Token 数和缓存命中率，不计价。range 不对时 400。
 */
@RestController
public class UsageController {

    private final UsageLog log;
    private final Clock clock;

    public UsageController(StorageLayout layout, Clock clock) {
        this.log = new UsageLog(layout, clock);
        this.clock = clock;
    }

    @GetMapping("/api/usage")
    public UsageStats.Report usage(@RequestParam(defaultValue = "all") String range) {
        return UsageStats.report(log, UsageStats.Range.of(range), clock);
    }
}
