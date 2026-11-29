package jobapply.persistence;

import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * Session 的上下文压缩断点（P-002）：{@code sessions/<session-id>/compactions.jsonl}，一行一次压缩，只追加。
 * 压缩只改发给模型的那份上下文：{@code transcript.jsonl} 的原文一行都不改、不删，界面照样能往上翻看完整历史。
 */
public final class SessionCompactions {

    /**
     * 一次压缩。
     *
     * @param at      什么时候压缩的
     * @param from    从 {@code transcript.jsonl} 的第几条对话（从 0 数）起保留原文；之前的都由 {@code summary} 代替
     * @param upTo    压缩时对话一共有几条
     * @param summary 结构化摘要（已经并入了上一次压缩的摘要）
     * @param reason  {@link #THRESHOLD}（到了窗口的 80%）或 {@link #OVERFLOW}（服务商报上下文超长）
     * @param tokens  压缩前估算的上下文 token 数
     * @param window  当时的上下文窗口
     */
    public record Record(String at, int from, int upTo, String summary, String reason, long tokens, int window) {
    }

    public static final String THRESHOLD = "threshold";
    public static final String OVERFLOW = "overflow";

    private final EventLog log = new EventLog();
    private final Path file;

    public SessionCompactions(StorageLayout layout, String projectId, String sessionId) {
        this.file = layout.sessionCompactions(projectId, sessionId);
    }

    public void append(Record record) {
        Map<String, Object> line = new LinkedHashMap<>();
        line.put("at", record.at());
        line.put("from", record.from());
        line.put("up_to", record.upTo());
        line.put("summary", record.summary());
        line.put("reason", record.reason());
        line.put("tokens", record.tokens());
        line.put("window", record.window());
        synchronized (StorageLock.WRITES) {
            log.append(file, line);
        }
    }

    /** 全部压缩，按发生的顺序；没有时为空。 */
    public List<Record> read() {
        return log.read(file).stream().map(line -> new Record(string(line.get("at")), number(line.get("from")),
                number(line.get("up_to")), string(line.get("summary")), string(line.get("reason")),
                line.get("tokens") instanceof Number n ? n.longValue() : 0L, number(line.get("window")))).toList();
    }

    /** 最近一次压缩（发给模型时用它）。 */
    public Optional<Record> latest() {
        List<Record> all = read();
        return all.isEmpty() ? Optional.empty() : Optional.of(all.getLast());
    }

    private static String string(Object value) {
        return value == null ? null : String.valueOf(value);
    }

    private static int number(Object value) {
        return value instanceof Number n ? n.intValue() : 0;
    }
}
