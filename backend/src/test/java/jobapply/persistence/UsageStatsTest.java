package jobapply.persistence;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.YearMonth;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** 用量账本按月落盘与 all / 30d / 7d 聚合（P-002 T01）。时钟在 America/New_York，今天是 2026-10-22。 */
class UsageStatsTest {

    @TempDir
    Path root;

    private TestClock clock;
    private UsageLog log;

    @BeforeEach
    void setUp() {
        clock = TestClock.at("2026-10-22T14:00:00Z");
        log = new UsageLog(new StorageLayout(root), clock);
        // 今天 10 点（本地）两次：同一个 Session、两个模型
        log.append(entry("2026-10-22T10:00:00-04:00", "gpt-5", "s1", null, 1000, 200, 600));
        log.append(entry("2026-10-22T10:30:00-04:00", "claude-sonnet", "s1", null, 3000, 100, 2000));
        // 5 天前 21 点：另一个 Job
        log.append(entry("2026-10-17T21:00:00-04:00", "gpt-5", null, "j1", 500, 50, 0));
        // 20 天前
        log.append(entry("2026-10-02T09:00:00-04:00", "gpt-5", "s2", null, 400, 40, 100));
        // 上个月（另一个文件）
        log.append(entry("2026-09-01T09:00:00-04:00", "deepseek", "s3", null, 100, 10, 0));
    }

    private static UsageLog.Entry entry(String ts, String model, String session, String job, long in, long out,
                                        long cached) {
        return new UsageLog.Entry(ts, "openai", model, "session", session, job, in, out, cached, 0);
    }

    @Test
    void appendsOneFilePerMonthAndReadsFromAMonth() {
        assertThat(Files.exists(root.resolve("usage/2026-10.jsonl"))).isTrue();
        assertThat(Files.exists(root.resolve("usage/2026-09.jsonl"))).isTrue();
        assertThat(log.read(null)).hasSize(5);
        assertThat(log.read(YearMonth.of(2026, 10))).hasSize(4);
        UsageLog.Entry first = log.read(YearMonth.of(2026, 9)).getFirst();
        assertThat(first.model()).isEqualTo("deepseek");
        assertThat(first.input()).isEqualTo(100);
    }

    @Test
    void allRangeAggregatesTotalsDaysAndModels() {
        UsageStats.Report report = UsageStats.report(log, UsageStats.Range.ALL, clock);

        assertThat(report.range()).isEqualTo("all");
        assertThat(report.from()).isEqualTo("2026-09-01");
        assertThat(report.to()).isEqualTo("2026-10-22");
        UsageStats.Totals totals = report.totals();
        assertThat(totals.messages()).isEqualTo(5);
        assertThat(totals.sessions()).isEqualTo(4); // s1、j1、s2、s3
        assertThat(totals.input()).isEqualTo(5000);
        assertThat(totals.output()).isEqualTo(400);
        assertThat(totals.total()).isEqualTo(5400);
        assertThat(totals.cacheRead()).isEqualTo(2700);
        assertThat(totals.cacheHitRate()).isEqualTo(2700.0 / 5000);
        assertThat(totals.activeDays()).isEqualTo(4);
        assertThat(totals.peakHour()).isEqualTo(9); // 9 点和 10 点各两次，取较早的
        assertThat(totals.topModel()).isEqualTo("claude-sonnet");

        assertThat(report.days()).extracting(UsageStats.Day::date)
                .containsExactly("2026-09-01", "2026-10-02", "2026-10-17", "2026-10-22");
        UsageStats.Day today = report.days().getLast();
        assertThat(today.messages()).isEqualTo(2);
        assertThat(today.models()).containsEntry("gpt-5", 1200L).containsEntry("claude-sonnet", 3100L);

        assertThat(report.models()).extracting(UsageStats.ModelRow::model)
                .containsExactly("claude-sonnet", "gpt-5", "deepseek");
        UsageStats.ModelRow gpt = report.models().get(1);
        assertThat(gpt.input()).isEqualTo(1900);
        assertThat(gpt.output()).isEqualTo(290);
        assertThat(gpt.cacheHitRate()).isEqualTo(700.0 / 1900);
        assertThat(gpt.share()).isEqualTo(2190.0 / 5400);
    }

    @Test
    void thirtyDayRangeDropsOlderEntries() {
        UsageStats.Report report = UsageStats.report(log, UsageStats.Range.D30, clock);

        assertThat(report.from()).isEqualTo("2026-09-23");
        assertThat(report.totals().messages()).isEqualTo(4);
        assertThat(report.totals().sessions()).isEqualTo(3);
        assertThat(report.models()).extracting(UsageStats.ModelRow::model).doesNotContain("deepseek");
    }

    @Test
    void sevenDayRangeKeepsOnlyTheLastWeek() {
        UsageStats.Report report = UsageStats.report(log, UsageStats.Range.D7, clock);

        assertThat(report.from()).isEqualTo("2026-10-16");
        assertThat(report.totals().messages()).isEqualTo(3);
        assertThat(report.totals().activeDays()).isEqualTo(2);
        assertThat(report.totals().cacheHitRate()).isEqualTo(2600.0 / 4500);
        assertThat(report.days()).extracting(UsageStats.Day::date).containsExactly("2026-10-17", "2026-10-22");
    }

    @Test
    void emptyLogGivesZerosAndNulls() {
        UsageStats.Report report = UsageStats.report(new UsageLog(new StorageLayout(root.resolve("empty")), clock),
                UsageStats.Range.ALL, clock);

        assertThat(report.from()).isNull();
        assertThat(report.totals().messages()).isZero();
        assertThat(report.totals().cacheHitRate()).isNull();
        assertThat(report.totals().peakHour()).isNull();
        assertThat(report.totals().topModel()).isNull();
        assertThat(report.days()).isEmpty();
    }

    @Test
    void rangeCodesAndNoPriceFields() {
        assertThat(UsageStats.Range.of("7d")).isEqualTo(UsageStats.Range.D7);
        assertThat(UsageStats.Range.of(null)).isEqualTo(UsageStats.Range.ALL);
        assertThatThrownBy(() -> UsageStats.Range.of("90d")).isInstanceOf(IllegalArgumentException.class);
        List<Class<?>> views = List.of(UsageStats.Report.class, UsageStats.Totals.class, UsageStats.Day.class,
                UsageStats.ModelRow.class, UsageLog.Entry.class);
        for (Class<?> view : views) {
            assertThat(Arrays.stream(view.getRecordComponents()).map(c -> c.getName().toLowerCase(Locale.ROOT)))
                    .noneMatch(name -> name.contains("cost") || name.contains("price") || name.contains("usd"));
        }
    }
}
