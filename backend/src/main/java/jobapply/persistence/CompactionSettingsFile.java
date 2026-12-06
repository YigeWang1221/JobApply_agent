package jobapply.persistence;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;
import org.yaml.snakeyaml.error.YAMLException;

/**
 * {@code storage/settings/compaction.yaml}：上下文面板里改过的自动压缩阈值（P-004 T04，全局，对所有模型生效），
 * 窗口的比例，例如 0.8。没有这个文件时用 {@link #DEFAULT}。不含密钥。原子写入。
 */
public final class CompactionSettingsFile {

    /** 默认阈值，同 {@code CompactionPlugin.TRIGGER}。 */
    public static final double DEFAULT = 0.8;
    /** 允许的范围（含两端）。 */
    public static final double MIN = 0.3;
    public static final double MAX = 0.95;

    private final Path file;

    public CompactionSettingsFile(StorageLayout layout) {
        this.file = layout.compactionYaml();
    }

    /** 当前阈值；没有文件时为 {@link #DEFAULT}。内容不对时抛 {@link StorageFormatException}。 */
    public double threshold() {
        if (!Files.exists(file)) {
            return DEFAULT;
        }
        Object loaded;
        try {
            loaded = FrontmatterFile.yaml().load(AtomicFiles.read(file));
        } catch (YAMLException e) {
            throw new StorageFormatException(file.toString(), "不是合法的 YAML：" + e.getMessage());
        }
        if (!(loaded instanceof Map<?, ?> map) || !(map.get("threshold") instanceof Number value)
                || value.doubleValue() < MIN || value.doubleValue() > MAX) {
            throw new StorageFormatException(file.toString(), "需要 " + MIN + "–" + MAX + " 之间的数字 threshold");
        }
        return value.doubleValue();
    }

    /** 写入阈值；不在 {@link #MIN}–{@link #MAX} 里时抛 {@link IllegalArgumentException}。 */
    public void write(double threshold) {
        if (!(threshold >= MIN && threshold <= MAX)) {
            throw new IllegalArgumentException("自动压缩阈值要在 " + Math.round(MIN * 100) + "%–" + Math.round(MAX * 100) + "% 之间");
        }
        Map<String, Object> root = new LinkedHashMap<>();
        root.put("threshold", threshold);
        AtomicFiles.write(file, "# 自动压缩阈值（上下文窗口的比例，上下文面板写入）。删掉这个文件就回到默认 0.8\n"
                + FrontmatterFile.yaml().dump(root));
    }
}
