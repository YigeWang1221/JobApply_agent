package jobapply.tools;

import java.util.Map;
import java.util.Objects;
import java.util.function.Supplier;

/**
 * Computer Use 本地像素判断的可调参数（P-006 第一部分修补）。值来自 {@code settings/computer-use.yaml}，缺省或非法时用默认值；
 * 每次动作取一次 {@link #current()}，用户改完保存后下一次动作就生效。
 *
 * @param windowFrames      每个标签页内存里保留的最近灰度采样张数（滑动窗口），≤1 时不判活动区
 * @param activeChanges     窗口里同一块至少在这么多对相邻采样之间变过，才算「活动区」（动画、轮播、光标、hover）
 * @param reflowRatio       点击前目标邻域（排除活动区）变化块占比达到这个值，判为重排并跳过点击
 * @param reflowRadius      重排检查的目标邻域半径（CSS 像素）
 * @param effectRadius      判「画面无明显变化」时看的目标邻域半径（CSS 像素）
 * @param effectNoiseBlocks 判「画面无明显变化」时整屏（排除活动区）允许的零星变化块数
 * @param blockDiff         一块（8×8 CSS 像素）平均灰度差超过这个值才算变了
 * @param steadyBlocks      稳态判定的最少容忍变化块数（实际门槛还参考总块数的 0.25% 与窗口里的正常抖动）
 * @param settleStepMs      稳态采帧的采样间隔（毫秒）
 * @param settleMaxMs       稳态采帧最长等待（毫秒）
 * @param sameHashBits      两张画面 dHash（256 位）相差不超过这么多位算「同一画面」，视觉打转用
 */
public record VisionTuning(int windowFrames, int activeChanges, double reflowRatio, int reflowRadius,
                           int effectRadius, int effectNoiseBlocks, int blockDiff, int steadyBlocks,
                           int settleStepMs, int settleMaxMs, int sameHashBits) {

    /** 未配置时的默认值（与 T01–T03 的写死值一致，另加窗口 8 张、活动区 2 次）。 */
    public static final VisionTuning DEFAULTS = new VisionTuning(8, 2, 0.4, 24, 32, 3, 16, 3, 30, 1_200, 12);

    private static volatile Supplier<VisionTuning> source = () -> DEFAULTS;

    /** 应用启动时接上配置文件；测试不接时一直是默认值。 */
    public static void use(Supplier<VisionTuning> supplier) {
        source = Objects.requireNonNull(supplier);
    }

    /** 本次动作用的参数；读取出错时退回默认值，不影响投递。 */
    public static VisionTuning current() {
        try {
            VisionTuning tuning = source.get();
            return tuning == null ? DEFAULTS : tuning;
        } catch (RuntimeException e) {
            return DEFAULTS;
        }
    }

    /** 从 yaml 读出的映射取值：每个键缺省、类型不对或越界时单独退回默认值。 */
    public static VisionTuning from(Map<?, ?> map) {
        VisionTuning d = DEFAULTS;
        return new VisionTuning(
                integer(map, "window_frames", d.windowFrames, 1, 64),
                integer(map, "active_changes", d.activeChanges, 1, 63),
                decimal(map, "reflow_ratio", d.reflowRatio, 0.01, 1.01),
                integer(map, "reflow_radius", d.reflowRadius, 4, 400),
                integer(map, "effect_radius", d.effectRadius, 4, 400),
                integer(map, "effect_noise_blocks", d.effectNoiseBlocks, 0, 10_000),
                integer(map, "block_diff", d.blockDiff, 1, 255),
                integer(map, "steady_blocks", d.steadyBlocks, 0, 10_000),
                integer(map, "settle_step_ms", d.settleStepMs, 10, 1_000),
                integer(map, "settle_max_ms", d.settleMaxMs, 0, 10_000),
                integer(map, "same_hash_bits", d.sameHashBits, 0, 128));
    }

    private static int integer(Map<?, ?> map, String key, int fallback, int min, int max) {
        return map.get(key) instanceof Number n && n.doubleValue() == Math.rint(n.doubleValue())
                && n.doubleValue() >= min && n.doubleValue() <= max ? n.intValue() : fallback;
    }

    private static double decimal(Map<?, ?> map, String key, double fallback, double min, double max) {
        return map.get(key) instanceof Number n && n.doubleValue() >= min && n.doubleValue() <= max
                ? n.doubleValue() : fallback;
    }
}
