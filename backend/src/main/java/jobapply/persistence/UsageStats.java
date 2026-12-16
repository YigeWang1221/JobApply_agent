package jobapply.persistence;

import java.time.Clock;
import java.time.LocalDate;
import java.time.YearMonth;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

/**
 * 用量聚合（P-002 设置页「用量」）：把 {@link UsageLog} 的记录按时间范围汇总成总览、按日和按模型三块。
 * 只有 Token 数和缓存命中率，没有任何价格字段。日期和小时按 {@link Clock} 的时区算（本机时区）。
 */
public final class UsageStats {

    /** 时间范围：全部 / 最近 30 天 / 最近 7 天（都含今天）。 */
    public enum Range {
        ALL("all", 0), D30("30d", 30), D7("7d", 7);

        private final String code;
        private final int days;

        Range(String code, int days) {
            this.code = code;
            this.days = days;
        }

        public String code() {
            return code;
        }

        /** 第一天（含）；全部时为 null。 */
        LocalDate start(LocalDate today) {
            return days == 0 ? null : today.minusDays(days - 1L);
        }

        public static Range of(String code) {
            if (code == null || code.isBlank()) {
                return ALL;
            }
            for (Range range : values()) {
                if (range.code.equals(code)) {
                    return range;
                }
            }
            throw new IllegalArgumentException("range 只能是 all、30d 或 7d：" + code);
        }
    }

    /**
     * 总览。
     *
     * @param sessions     有多少个不同的 Session（没有 Session 时按 Job 算）
     * @param messages     模型回复次数（每次调模型算一条）
     * @param cacheHitRate 缓存命中的输入 Token / 全部输入 Token；没有输入时为 null
     * @param activeDays   有调用的天数
     * @param peakHour     调用最多的小时（0–23）；没有调用时为 null
     * @param topModel     Token 总量最多的模型；没有调用时为 null
     */
    public record Totals(long sessions, long messages, long input, long output, long cacheRead, long cacheWrite,
                         long total, Double cacheHitRate, long activeDays, Integer peakHour, String topModel) {
    }

    /**
     * 一天：调用次数、Token 总量，以及每个模型的 Token 总量（堆叠柱状图用）。
     * {@code input} / {@code cacheRead} / {@code cacheHitRate} 是 P-004 为热力图悬浮提示追加的字段（追加在末尾，旧字段不变）；
     * 当天没有输入时 {@code cacheHitRate} 为 null。
     */
    public record Day(String date, long messages, long tokens, Map<String, Long> models, long input, long cacheRead,
                      Double cacheHitRate) {
    }

    /** 一个模型：{@code share} 是它的 Token 总量占全部的比例（0–1）。 */
    public record ModelRow(String model, String provider, long messages, long input, long output, long cacheRead,
                           long total, Double cacheHitRate, double share) {
    }

    /**
     * 汇总结果。
     *
     * @param from  第一天（含）；全部时为有记录的第一天，没有记录时为 null
     * @param to    今天
     * @param days  有调用的日子，按日期升序（没调用的日子不列，前端补零）
     * @param models 按 Token 总量降序
     */
    public record Report(String range, String from, String to, Totals totals, List<Day> days,
                         List<ModelRow> models) {
    }

    private UsageStats() {
    }

    /** 从账本读出这个范围里的记录并汇总。 */
    public static Report report(UsageLog log, Range range, Clock clock) {
        LocalDate today = LocalDate.now(clock);
        LocalDate start = range.start(today);
        return of(log.read(start == null ? null : YearMonth.from(start)), range, clock);
    }

    /** 汇总给定的记录（只取范围内、不晚于今天的）。 */
    public static Report of(List<UsageLog.Entry> entries, Range range, Clock clock) {
        ZoneId zone = clock.getZone();
        LocalDate today = LocalDate.now(clock);
        LocalDate start = range.start(today);

        Set<String> sessions = new HashSet<>();
        long[] hours = new long[24];
        long messages = 0;
        long input = 0;
        long output = 0;
        long cacheRead = 0;
        long cacheWrite = 0;
        LocalDate first = null;
        TreeMap<LocalDate, DayAcc> days = new TreeMap<>();
        Map<String, ModelAcc> models = new LinkedHashMap<>();
        for (UsageLog.Entry entry : entries) {
            ZonedDateTime at = entry.time().atZoneSameInstant(zone);
            LocalDate date = at.toLocalDate();
            if ((start != null && date.isBefore(start)) || date.isAfter(today)) {
                continue;
            }
            String session = entry.session() != null ? entry.session() : entry.job();
            if (session != null) {
                sessions.add(session);
            }
            hours[at.getHour()]++;
            messages++;
            input += entry.input();
            output += entry.output();
            cacheRead += entry.cacheRead();
            cacheWrite += entry.cacheWrite();
            first = first == null || date.isBefore(first) ? date : first;
            long tokens = entry.input() + entry.output();
            String model = entry.model() == null || entry.model().isBlank() ? "未知模型" : entry.model();
            DayAcc day = days.computeIfAbsent(date, d -> new DayAcc());
            day.messages++;
            day.tokens += tokens;
            day.input += entry.input();
            day.cacheRead += entry.cacheRead();
            day.models.merge(model, tokens, Long::sum);
            ModelAcc acc = models.computeIfAbsent(model, m -> new ModelAcc(entry.provider()));
            acc.messages++;
            acc.input += entry.input();
            acc.output += entry.output();
            acc.cacheRead += entry.cacheRead();
        }

        long total = input + output;
        List<ModelRow> rows = new ArrayList<>();
        models.forEach((name, acc) -> rows.add(new ModelRow(name, acc.provider, acc.messages, acc.input, acc.output,
                acc.cacheRead, acc.input + acc.output, rate(acc.cacheRead, acc.input),
                total == 0 ? 0 : (double) (acc.input + acc.output) / total)));
        rows.sort(Comparator.comparingLong(ModelRow::total).reversed().thenComparing(ModelRow::model));

        Integer peak = null;
        for (int h = 0; h < 24; h++) {
            if (hours[h] > 0 && (peak == null || hours[h] > hours[peak])) {
                peak = h;
            }
        }
        List<Day> dayRows = new ArrayList<>();
        days.forEach((date, acc) -> dayRows.add(new Day(date.toString(), acc.messages, acc.tokens, acc.models,
                acc.input, acc.cacheRead, rate(acc.cacheRead, acc.input))));

        Totals totals = new Totals(sessions.size(), messages, input, output, cacheRead, cacheWrite, total,
                rate(cacheRead, input), days.size(), peak, rows.isEmpty() ? null : rows.getFirst().model());
        LocalDate from = start != null ? start : first;
        return new Report(range.code(), from == null ? null : from.toString(), today.toString(), totals, dayRows,
                rows);
    }

    private static Double rate(long cached, long input) {
        return input == 0 ? null : (double) cached / input;
    }

    private static final class DayAcc {
        long messages;
        long tokens;
        long input;
        long cacheRead;
        final Map<String, Long> models = new LinkedHashMap<>();
    }

    private static final class ModelAcc {
        final String provider;
        long messages;
        long input;
        long output;
        long cacheRead;

        ModelAcc(String provider) {
            this.provider = provider;
        }
    }
}
