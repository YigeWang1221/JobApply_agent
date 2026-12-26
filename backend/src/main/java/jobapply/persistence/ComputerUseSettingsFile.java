package jobapply.persistence;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import jobapply.tools.VisionTuning;
import org.yaml.snakeyaml.error.YAMLException;

/**
 * 投递时使用 Computer Use 的授权开关（未设置时沿用 Playwright MCP），以及本地像素判断的可调参数（P-006 第一部分修补，
 * 键名见 {@link VisionTuning#from}）。文件不含密钥。
 */
public final class ComputerUseSettingsFile {

    private static final Pattern ENABLED_LINE = Pattern.compile("(?m)^enabled\\s*:.*$");
    /** 新建文件时写的调参说明：全部注释掉，取消注释并改数值即可生效。 */
    private static final String TUNING_TEMPLATE = """
            # 以下为 Computer Use 本地像素判断参数，去掉行首 # 并修改数值后，下一次动作即生效（不用重启）。
            # window_frames: 8          # 每个标签页内存里保留的最近灰度采样张数（滑动窗口），1 表示不判活动区
            # active_changes: 2         # 窗口里同一块至少变过这么多次才算活动区（动画/轮播/光标/hover），判断时排除
            # reflow_ratio: 0.4         # 点击前目标邻域变化块占比 >= 这个值判为重排并跳过点击；调大更不容易误判，>1 等于关闭
            # reflow_radius: 24         # 重排检查的目标邻域半径（CSS 像素）
            # effect_radius: 32         # 判「画面无明显变化」时看的目标邻域半径（CSS 像素）
            # effect_noise_blocks: 3    # 判「画面无明显变化」时整屏允许的零星变化块数
            # block_diff: 16            # 一块（8x8 CSS 像素）平均灰度差超过这个值才算变了；调大更能容忍噪声
            # steady_blocks: 3          # 稳态判定最少容忍的变化块数
            # settle_step_ms: 30        # 稳态采帧间隔（毫秒）
            # settle_max_ms: 1200       # 稳态采帧最长等待（毫秒）
            # same_hash_bits: 12        # 两张画面 dHash 相差 <= 这么多位（共 256 位）算同一画面，视觉打转用
            """;

    private final Path file;
    private FileTime tunedAt;
    private VisionTuning tuning = VisionTuning.DEFAULTS;

    public ComputerUseSettingsFile(StorageLayout layout) {
        this.file = layout.computerUseYaml();
    }

    public boolean enabled() {
        if (!Files.exists(file)) {
            return false;
        }
        Object loaded;
        try {
            loaded = FrontmatterFile.yaml().load(AtomicFiles.read(file));
        } catch (YAMLException e) {
            throw new StorageFormatException(file.toString(), "不是合法的 YAML", e);
        }
        if (!(loaded instanceof Map<?, ?> map) || !(map.get("enabled") instanceof Boolean enabled)) {
            throw new StorageFormatException(file.toString(), "需要布尔值 enabled");
        }
        return enabled;
    }

    /**
     * 当前调参值，按文件修改时间缓存：文件没变就不重读。文件不存在、YAML 不合法时用默认值；单个键非法时只那个键用默认值。
     */
    public synchronized VisionTuning tuning() {
        FileTime modified;
        try {
            modified = Files.getLastModifiedTime(file);
        } catch (IOException e) {
            tunedAt = null;
            tuning = VisionTuning.DEFAULTS;
            return tuning;
        }
        if (modified.equals(tunedAt)) {
            return tuning;
        }
        VisionTuning next = VisionTuning.DEFAULTS;
        try {
            if (FrontmatterFile.yaml().load(AtomicFiles.read(file)) instanceof Map<?, ?> map) {
                next = VisionTuning.from(map);
            }
        } catch (RuntimeException e) {
            // 用户正在编辑、YAML 暂时不合法：用默认值，保存好以后下一次动作再读。
        }
        tunedAt = modified;
        tuning = next;
        return tuning;
    }

    /** 只改 {@code enabled} 这一行，保留用户写的调参键和注释；文件不存在时写开关和注释掉的调参说明。 */
    public void write(boolean enabled) {
        String line = "enabled: " + enabled;
        String text = Files.exists(file) ? AtomicFiles.read(file) : "";
        Matcher matcher = ENABLED_LINE.matcher(text);
        String next;
        if (matcher.find()) {
            next = matcher.replaceFirst(line);
        } else if (parse(text) instanceof Map<?, ?> map && !map.isEmpty()) {
            // 手写成别的 YAML 写法（如 {a: 1}）时按映射合并重写，键值都保留，注释会丢。
            Map<Object, Object> merged = new LinkedHashMap<>();
            merged.put("enabled", enabled);
            map.forEach((k, v) -> merged.putIfAbsent(k, v));
            next = FrontmatterFile.yaml().dump(merged);
        } else {
            next = line + "\n" + TUNING_TEMPLATE;
        }
        AtomicFiles.write(file, next);
    }

    private static Object parse(String text) {
        try {
            return text.isBlank() ? null : FrontmatterFile.yaml().load(text);
        } catch (YAMLException e) {
            return null;
        }
    }
}
