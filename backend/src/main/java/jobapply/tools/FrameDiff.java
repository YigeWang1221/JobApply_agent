package jobapply.tools;

import java.awt.image.BufferedImage;

/**
 * 内存帧的轻量像素比较（P-006 T02/T03）：半 CSS 分辨率灰度图、按 8×8 CSS 像素分块的块差，以及 256 位 dHash 感知指纹。
 * 灰度图与指纹只在 JVM 内存里，跟着当前观察走，不落盘、不进日志、不发给模型。
 */
final class FrameDiff {

    /** 灰度图相对 CSS 像素的比例。 */
    static final double SCALE = 0.5;
    /** 块边长（灰度像素，等于 8 CSS 像素）。 */
    private static final int BLOCK = 4;
    /** 块内平均绝对差超过这个灰度级才算这一块变了（容忍 JPEG 噪声与抗锯齿）。 */
    private static final int BLOCK_DIFF = 16;
    /** dHash 两张图相差不超过这么多位算「同一画面」（256 位）。 */
    static final int SAME_HASH_BITS = 12;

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

    /** 整个视口的块差。尺寸不同（视口变了）时按全部变化算。 */
    static Change compare(Gray a, Gray b) {
        return compare(a, b, 0, 0, a.width(), a.height());
    }

    /** CSS 坐标 {@code (x, y)} 周围 {@code radius} CSS 像素邻域的块差。 */
    static Change around(Gray a, Gray b, double x, double y, int radius) {
        int cx = (int) Math.round(x * SCALE), cy = (int) Math.round(y * SCALE), r = (int) Math.round(radius * SCALE);
        return compare(a, b, cx - r, cy - r, cx + r, cy + r);
    }

    /** 画面基本静止：变化块不超过 max(3, 总块数的 0.25%)，小转圈、光标闪烁不算动。 */
    static boolean steady(Gray a, Gray b) {
        Change change = compare(a, b);
        return change.changed() <= Math.max(3, change.total() / 400);
    }

    private static Change compare(Gray a, Gray b, int x0, int y0, int x1, int y1) {
        int left = Math.max(0, x0), top = Math.max(0, y0);
        int right = Math.min(a.width(), x1), bottom = Math.min(a.height(), y1);
        int total = Math.max(1, ((right - left + BLOCK - 1) / BLOCK) * ((bottom - top + BLOCK - 1) / BLOCK));
        if (a.width() != b.width() || a.height() != b.height()) {
            return new Change(total, total);
        }
        if (right <= left || bottom <= top) {
            return new Change(0, 0);
        }
        int changed = 0;
        for (int by = top; by < bottom; by += BLOCK) {
            for (int bx = left; bx < right; bx += BLOCK) {
                int diff = 0, n = 0;
                for (int y = by; y < Math.min(by + BLOCK, bottom); y++) {
                    for (int x = bx; x < Math.min(bx + BLOCK, right); x++) {
                        diff += Math.abs(a.at(x, y) - b.at(x, y));
                        n++;
                    }
                }
                if (n > 0 && diff / n > BLOCK_DIFF) {
                    changed++;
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
