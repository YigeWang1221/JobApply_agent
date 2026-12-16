package jobapply.tools;

import java.util.ArrayDeque;

/**
 * 每个标签页最近 N 张灰度采样的滑动窗口（P-006 第一部分修补），只在 JVM 内存，不落盘。
 * <p>
 * 相邻两张之间没有系统输入时，它们的差异只可能来自页面自己的动画、轮播、光标闪烁、hover 效果（或真人操作）；
 * 同一块在窗口里至少 {@code active_changes} 对这样的相邻采样之间都变过，就标为「活动区」。重排检查、「画面无明显变化」
 * 和稳态判定都排除活动区，稳态门槛另参考窗口里的正常抖动水平。
 * <p>
 * 系统发输入前调 {@link #input()}：跨过输入的那一对差异含动作效果，不计入活动区。视口尺寸变了或相邻两张大半屏都变了
 * （导航、换页、大幅滚动）时清空，只留新的一张；frame 代次重置时由调用方 {@link #clear()}。
 */
final class FrameWindow {

    /** 一张采样，以及它和上一张之间每块是否变化（跨过系统输入或窗口第一张时为 null）。 */
    private record Entry(FrameDiff.Gray gray, boolean[] changed) {
    }

    private final ArrayDeque<Entry> entries = new ArrayDeque<>();
    private boolean broken;

    void add(FrameDiff.Gray gray, VisionTuning tuning) {
        if (gray == null) return;
        Entry last = entries.peekLast();
        if (last != null && last.gray() == gray) return;
        boolean[] changed = last == null ? null : FrameDiff.changed(last.gray(), gray, tuning.blockDiff());
        if (last != null && (changed == null || count(changed) * 2 >= changed.length)) {
            entries.clear();
            changed = null;
        }
        entries.addLast(new Entry(gray, broken ? null : changed));
        broken = false;
        while (entries.size() > Math.max(1, tuning.windowFrames())) {
            entries.removeFirst();
        }
    }

    /** 系统马上要发输入：下一张采样和上一张之间的变化含动作效果，不算页面自己的动。 */
    void input() {
        broken = true;
    }

    void clear() {
        entries.clear();
        broken = false;
    }

    /** 活动区掩码（按 {@link FrameDiff} 全屏网格下标）；窗口里没有活动区时为 null。 */
    boolean[] active(VisionTuning tuning) {
        if (tuning.windowFrames() <= 1) return null;
        int[] counts = null;
        boolean first = true;
        for (Entry entry : entries) {
            // 窗口第一张和它前面（已移出窗口）那张的差异不算，保证只看窗口里的 N 张。
            if (first || entry.changed() == null) {
                first = false;
                continue;
            }
            if (counts == null) counts = new int[entry.changed().length];
            if (counts.length != entry.changed().length) continue;
            for (int i = 0; i < counts.length; i++) {
                if (entry.changed()[i]) counts[i]++;
            }
        }
        if (counts == null) return null;
        boolean[] active = new boolean[counts.length];
        boolean any = false;
        for (int i = 0; i < counts.length; i++) {
            active[i] = counts[i] >= tuning.activeChanges();
            any |= active[i];
        }
        return any ? active : null;
    }

    /** 窗口里相邻采样（无系统输入）之间、排除活动区后的变化块数的中位数：页面平时的抖动水平。 */
    int jitter(boolean[] active) {
        int[] counts = entries.stream().skip(1).filter(e -> e.changed() != null).mapToInt(e -> {
            int n = 0;
            for (int i = 0; i < e.changed().length; i++) {
                if (e.changed()[i] && (active == null || active.length != e.changed().length || !active[i])) n++;
            }
            return n;
        }).sorted().toArray();
        return counts.length == 0 ? 0 : counts[counts.length / 2];
    }

    /**
     * 两张相邻采样基本静止：排除活动区后的变化块不超过 max(steady_blocks, 总块数的 0.25%, 窗口抖动)；
     * 抖动最多按总块数的 5% 算，免得真人操作把门槛抬太高。
     */
    static boolean steady(FrameDiff.Gray a, FrameDiff.Gray b, VisionTuning tuning, boolean[] active, int jitter) {
        FrameDiff.Change change = FrameDiff.compare(a, b, tuning.blockDiff(), active);
        int limit = Math.max(Math.max(tuning.steadyBlocks(), change.total() / 400), Math.min(jitter, change.total() / 20));
        return change.changed() <= limit;
    }

    static int count(boolean[] mask) {
        if (mask == null) return 0;
        int n = 0;
        for (boolean b : mask) {
            if (b) n++;
        }
        return n;
    }
}
