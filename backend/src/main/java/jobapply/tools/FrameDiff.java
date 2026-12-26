package jobapply.tools;

import java.awt.image.BufferedImage;

/**
 * 内存帧的轻量像素比较（P-006 T02/T03）：半 CSS 分辨率灰度图、按 8×8 CSS 像素分块（全屏网格对齐）的块差，以及 256 位 dHash 感知指纹。
 * 灰度图与指纹只在 JVM 内存里，跟着当前观察走，不落盘、不进日志、不发给模型。
 */
final class FrameDiff {

    /** 灰度图相对 CSS 像素的比例。 */
    static final double SCALE = 0.5;
    /** 块边长（灰度像素，等于 8 CSS 像素）。 */
    private static final int BLOCK = 4;
    /* 块差灰度门槛、dHash 同画面位数等可调参数见 VisionTuning（settings/computer-use.yaml）。 */

    private FrameDiff() {
    }

    /** 一张灰度缩略图：{@code width × height}，每像素一字节。 */
    record Gray(int width, int height, byte[] pixels) {
        int at(int x, int y) {
            return pixels[y * width + x] & 0xff;
        }
    }

    /** 一次比较：变了的块数与参与比较的块数。 */
    record Change(int changed, int total) {
        boolean none() {
            return changed == 0;
        }

        double ratio() {
            return total == 0 ? 0 : (double) changed / total;
        }
    }

    /** 把整张视口截图按区域平均缩成半 CSS 分辨率灰度图（{@code cssWidth × cssHeight} 是视口 CSS 尺寸）。 */
    static Gray gray(BufferedImage raw, int cssWidth, int cssHeight) {
        int w = Math.max(1, (int) Math.round(cssWidth * SCALE));
        int h = Math.max(1, (int) Math.round(cssHeight * SCALE));
        int rw = raw.getWidth(), rh = raw.getHeight();
        int[] sum = new int[w * h];
        int[] count = new int[w * h];
        int[] columns = new int[rw];
        for (int x = 0; x < rw; x++) {
            columns[x] = Math.min(w - 1, (int) ((long) x * w / rw));
        }
        int[] row = new int[rw];
        for (int y = 0; y < rh; y++) {
            int base = Math.min(h - 1, (int) ((long) y * h / rh)) * w;
            raw.getRGB(0, y, rw, 1, row, 0, rw);
            for (int x = 0; x < rw; x++) {
                int p = row[x];
                int lum = (((p >> 16) & 0xff) * 299 + ((p >> 8) & 0xff) * 587 + (p & 0xff) * 114) / 1000;
                sum[base + columns[x]] += lum;
                count[base + columns[x]]++;
            }
        }
        byte[] pixels = new byte[w * h];
        for (int i = 0; i < pixels.length; i++) {
            pixels[i] = (byte) (count[i] == 0 ? 0 : sum[i] / count[i]);
        }
        return new Gray(w, h, pixels);
    }

    /** 全屏分块网格的列数。 */
    static int columns(Gray g) {
        return (g.width() + BLOCK - 1) / BLOCK;
    }

    /** 全屏分块网格的块数（{@code skip} / {@link #changed} 掩码的长度）。 */
    static int blocks(Gray g) {
        return columns(g) * ((g.height() + BLOCK - 1) / BLOCK);
    }

    /** 整个视口的块差，{@code skip} 里为真的块（活动区）不参与。尺寸不同（视口变了）时按全部变化算。 */
    static Change compare(Gray a, Gray b, int blockDiff, boolean[] skip) {
        return compare(a, b, 0, 0, a.width(), a.height(), blockDiff, skip, null);
    }

    /** CSS 坐标 {@code (x, y)} 周围 {@code radius} CSS 像素邻域的块差，{@code skip} 里为真的块不参与。 */
    static Change around(Gray a, Gray b, double x, double y, int radius, int blockDiff, boolean[] skip) {
        int cx = (int) Math.round(x * SCALE), cy = (int) Math.round(y * SCALE), r = (int) Math.round(radius * SCALE);
        return compare(a, b, cx - r, cy - r, cx + r, cy + r, blockDiff, skip, null);
    }

    /** 全屏每一块变没变（按网格下标）；尺寸不同时为 null。滑动窗口用它累计活动区。 */
    static boolean[] changed(Gray a, Gray b, int blockDiff) {
        if (a.width() != b.width() || a.height() != b.height()) return null;
        boolean[] out = new boolean[blocks(a)];
        compare(a, b, 0, 0, a.width(), a.height(), blockDiff, null, out);
        return out;
    }

    /** 区域内按全屏网格对齐的块逐块比较；跳过的块不计入总数。{@code out} 非空时记下每块是否变化。 */
    private static Change compare(Gray a, Gray b, int x0, int y0, int x1, int y1, int blockDiff, boolean[] skip,
                                  boolean[] out) {
        int left = Math.max(0, x0), top = Math.max(0, y0);
        int right = Math.min(a.width(), x1), bottom = Math.min(a.height(), y1);
        if (right <= left || bottom <= top) {
            return new Change(0, 0);
        }
        int columns = columns(a);
        boolean[] mask = skip != null && skip.length == blocks(a) ? skip : null;
        int fromX = left / BLOCK * BLOCK, fromY = top / BLOCK * BLOCK;
        if (a.width() != b.width() || a.height() != b.height()) {
            int total = ((right - fromX + BLOCK - 1) / BLOCK) * ((bottom - fromY + BLOCK - 1) / BLOCK);
            return new Change(total, total);
        }
        int changed = 0, total = 0;
        for (int by = fromY; by < bottom; by += BLOCK) {
            for (int bx = fromX; bx < right; bx += BLOCK) {
                int index = (by / BLOCK) * columns + bx / BLOCK;
                if (mask != null && mask[index]) continue;
                int diff = 0, n = 0;
                for (int y = Math.max(by, top); y < Math.min(by + BLOCK, bottom); y++) {
                    for (int x = Math.max(bx, left); x < Math.min(bx + BLOCK, right); x++) {
                        diff += Math.abs(a.at(x, y) - b.at(x, y));
                        n++;
                    }
                }
                total++;
                if (n > 0 && diff / n > blockDiff) {
                    changed++;
                    if (out != null) out[index] = true;
                }
            }
        }
        return new Change(changed, total);
    }

    /** 256 位差值哈希：缩成 17×16 的区域平均图，每行相邻两格比较亮度。 */
    static long[] dHash(Gray g) {
        int cols = 17, rows = 16;
        long[] sum = new long[cols * rows];
        int[] count = new int[cols * rows];
        for (int y = 0; y < g.height(); y++) {
            int ry = Math.min(rows - 1, y * rows / g.height());
            for (int x = 0; x < g.width(); x++) {
                int cx = Math.min(cols - 1, x * cols / g.width());
                sum[ry * cols + cx] += g.at(x, y);
                count[ry * cols + cx]++;
            }
        }
        long[] bits = new long[4];
        int bit = 0;
        for (int r = 0; r < rows; r++) {
            for (int c = 0; c < cols - 1; c++, bit++) {
                long left = sum[r * cols + c] * Math.max(1, count[r * cols + c + 1]);
                long right = sum[r * cols + c + 1] * Math.max(1, count[r * cols + c]);
                if (left < right) {
                    bits[bit / 64] |= 1L << (bit % 64);
                }
            }
        }
        return bits;
    }

    /** 两个 dHash 相差的位数。 */
    static int distance(long[] a, long[] b) {
        int d = 0;
        for (int i = 0; i < Math.min(a.length, b.length); i++) {
            d += Long.bitCount(a[i] ^ b[i]);
        }
        return d;
    }
}
