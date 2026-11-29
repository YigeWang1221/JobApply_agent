package jobapply.persistence;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.OffsetDateTime;
import java.time.YearMonth;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;
import jobapply.domain.Timestamps;

/**
 * 模型用量账本（P-002 用量面板）：每次调模型一行，按月追加到 {@code storage/usage/YYYY-MM.jsonl}。
 * 只记 Token 数、模型、接口格式、Mode 和 Session / Job，不记对话内容，也不记价格。
 * <p>
 * 输入 Token（{@code input}）统一是「这次请求发给模型的全部输入」，已经含缓存命中的部分（{@code cache_read}）；
 * Anthropic 格式的原始 {@code input_tokens} 不含缓存，由 {@code UsagePlugin} 换算后再交进来。
 */
public final class UsageLog {

    /**
     * 一次模型调用的用量。
     *
     * @param ts         调用结束的时间（带时区偏移的 ISO 字符串）
     * @param provider   接口格式：openai / anthropic / chatgpt
     * @param model      模型名
     * @param mode       哪个 Mode 跑的（session、apply、followup……）
     * @param session    Session id；没有时为 null
     * @param job        Job id；没有时为 null
     * @param input      输入 Token（含缓存命中）
     * @param output     输出 Token
     * @param cacheRead  缓存命中的输入 Token
     * @param cacheWrite 写入缓存的输入 Token（只有 Anthropic 报；别的为 0）
     */
    public record Entry(String ts, String provider, String model, String mode, String session, String job,
                        long input, long output, long cacheRead, long cacheWrite) {

        Map<String, Object> toRecord() {
            Map<String, Object> record = new LinkedHashMap<>();
            record.put("ts", ts);
            record.put("provider", provider);
            record.put("model", model);
            record.put("mode", mode);
            record.put("session", session);
            record.put("job", job);
            record.put("input", input);
            record.put("output", output);
            record.put("cache_read", cacheRead);
            record.put("cache_write", cacheWrite);
            return record;
        }

        static Entry fromRecord(Map<String, Object> record) {
            return new Entry(text(record, "ts"), text(record, "provider"), text(record, "model"),
                    text(record, "mode"), text(record, "session"), text(record, "job"), number(record, "input"),
                    number(record, "output"), number(record, "cache_read"), number(record, "cache_write"));
        }

        /** 调用时间。 */
        public OffsetDateTime time() {
            return OffsetDateTime.parse(ts);
        }

        private static String text(Map<String, Object> record, String key) {
            Object value = record.get(key);
            return value == null ? null : value.toString();
        }

        private static long number(Map<String, Object> record, String key) {
            return record.get(key) instanceof Number n ? n.longValue() : 0;
        }
    }

    private final StorageLayout layout;
    private final Clock clock;
    private final EventLog lines = new EventLog();

    public UsageLog(StorageLayout layout, Clock clock) {
        this.layout = layout;
        this.clock = clock;
    }

    /** 当前时刻，写 {@link Entry#ts()} 用。 */
    public String now() {
        return Timestamps.now(clock);
    }

    /** 追加一行到它所在月份的文件。多个运行同时写时按类加锁，保证一行不被拆开。 */
    public void append(Entry entry) {
        Path file = file(YearMonth.from(entry.time()));
        synchronized (UsageLog.class) {
            lines.append(file, entry.toRecord());
        }
    }

    /**
     * 读出某个月份起（含）的全部记录，按文件名（月份）顺序。
     *
     * @param from 从哪个月开始；null = 全部
     */
    public List<Entry> read(YearMonth from) {
        Path dir = layout.usageDir();
        if (!Files.isDirectory(dir)) {
            return List.of();
        }
        List<Path> files;
        try (Stream<Path> listed = Files.list(dir)) {
            files = listed.filter(p -> p.getFileName().toString().matches("\\d{4}-\\d{2}\\.jsonl"))
                    .filter(p -> from == null || !month(p).isBefore(from))
                    .sorted()
                    .toList();
        } catch (IOException e) {
            throw new UncheckedIOException("读不了用量目录 " + dir, e);
        }
        List<Entry> entries = new ArrayList<>();
        for (Path file : files) {
            lines.read(file).forEach(record -> entries.add(Entry.fromRecord(record)));
        }
        return entries;
    }

    Path file(YearMonth month) {
        return layout.usageDir().resolve(month + ".jsonl");
    }

    private static YearMonth month(Path file) {
        String name = file.getFileName().toString();
        return YearMonth.parse(name.substring(0, name.length() - ".jsonl".length()));
    }
}
