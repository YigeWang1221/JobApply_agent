package jobapply.tools;

import java.awt.Color;
import java.awt.Font;
import java.awt.RenderingHints;
import java.awt.geom.Point2D;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.BooleanSupplier;
import javax.imageio.ImageIO;
import javax.imageio.stream.MemoryCacheImageInputStream;
import javax.imageio.stream.MemoryCacheImageOutputStream;
import jobapply.harness.policies.BrowserToolPolicy;
import jobapply.harness.policies.ToolNotAllowedException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** 每个目标页持有自己的观察。只留本次文档的命中检查句柄和坐标映射，截图随工具结果交回一次。 */
final class ChromeVision {

    private static final String OBSERVE = ChromeInput.script("visual.js") + "("
            + JsonMapper.builder().build().writeValueAsString(BrowserToolPolicy.visualWords()) + ")";
    private static final String SECRET_MASK_GROUP = "jobapply-secret-masks";
    /** 采样拿不到图时退回的固定等待。 */
    private static final long STABILIZE_MS = 220;
    private static final long STEP_PAUSE_MS = 60;
    /*
     * 稳态采帧间隔与上限、重排检查的邻域半径与比例、「几乎没变」的邻域半径与噪声块数等阈值都在 VisionTuning
     * （settings/computer-use.yaml，每次动作读一次）；判断时排除 FrameWindow 标出的活动区。
     */
    private static final Set<String> POINTER = Set.of("move", "click", "double_click", "drag", "scroll");
    private static final Set<String> MOUSE_WRITES = Set.of("click", "double_click", "drag", "scroll");
    private static final Set<String> PATCHED = Set.of("click", "double_click", "drag");
    private static final Set<String> STEP_PAUSED = Set.of("click", "double_click", "key", "scroll");
    private static final int OVERVIEW_MAX_DOC_HEIGHT = 12_000;
    private static final int OVERVIEW_MAX_WIDTH = 640;
    private static final int OVERVIEW_MAX_HEIGHT = 2_400;
    private static final int RULER_WIDTH = 56;
    private static final String NODE_RECTS = """
            function() {
              const out = [];
              const push = r => {
                if (r && r.width > 0 && r.height > 0 && r.right > 0 && r.bottom > 0 && r.left < innerWidth && r.top < innerHeight) {
                  out.push([r.left, r.top, r.right, r.bottom]);
                }
              };
              if (this.nodeType === 3) {
                const range = document.createRange();
                range.selectNodeContents(this);
                for (const r of range.getClientRects()) push(r);
              } else if (this.nodeType === 1 && this !== document.documentElement && this !== document.body) {
                const style = getComputedStyle(this);
                if (style.display !== 'none' && style.visibility !== 'hidden') {
                  push(this.getBoundingClientRect());
                }
              }
              return out;
            }""";
    private static final String FULL_NODE_RECTS = """
            function() {
              const out = [];
              const sx = scrollX, sy = scrollY;
              const push = r => {
                if (r && r.width > 0 && r.height > 0) {
                  out.push([r.left + sx, r.top + sy, r.right + sx, r.bottom + sy]);
                }
              };
              if (this.nodeType === 3) {
                const range = document.createRange();
                range.selectNodeContents(this);
                for (const r of range.getClientRects()) push(r);
              } else if (this.nodeType === 1 && this !== document.documentElement && this !== document.body) {
                const style = getComputedStyle(this);
                if (style.display !== 'none' && style.visibility !== 'hidden') {
                  push(this.getBoundingClientRect());
                }
              }
              return out;
            }""";

    private final CdpSession session;
    private final ChromeInput input;
    private View previous;
    private BrowserSession.Receipt receipt;
    /** 本页最近几张灰度采样（滑动窗口），标出动画、轮播、光标等活动区。 */
    private final FrameWindow window = new FrameWindow();
    /** 上一张交付画面的 dHash，以及最近一次交付时与它的位差（没有上一张时为 -1）。 */
    private long[] lastHash;
    private int lastHashDiff = -1;

    ChromeVision(CdpSession session, ChromeInput input) {
        this.session = session;
        this.input = input;
    }

    /**
     * 交给模型的一张画面。{@code gray} 是同一视口未遮蔽前的半 CSS 分辨率灰度图，只在内存里用来做目标邻域比对和动作效果判断；
     * {@code readyAt} 是画面渲染完的时间（{@link System#nanoTime()}）。
     */
    private record View(String target, String frame, String handle, int x, int y, int width, int height,
                        int imageWidth, int imageHeight, int viewWidth, int viewHeight, FrameDiff.Gray gray,
                        long readyAt) {
        Point2D.Double point(Map<String, Object> args, boolean end) {
            int px = ((Number) args.get(end ? "toX" : "x")).intValue();
            int py = ((Number) args.get(end ? "toY" : "y")).intValue();
            if (px < 0 || py < 0 || px >= imageWidth || py >= imageHeight) {
                throw new ToolNotAllowedException("坐标超出这次观察的图像范围");
            }
            // 图像坐标转回主视口 CSS 像素。页面滚动量不参与视口坐标换算。
            return new Point2D.Double(x + px * (double) width / imageWidth, y + py * (double) height / imageHeight);
        }

        View ready(long at) {
            return new View(target, frame, handle, x, y, width, height, imageWidth, imageHeight, viewWidth, viewHeight,
                    gray, at);
        }
    }

    /** 一次写调用的进度，最后变成回执。 */
    private static final class Progress {
        final int total;
        int done;
        int stoppedAt;
        String status = "succeeded";
        String reason;
        String why;
        long startedAt;
        long inputEndedAt;
        boolean settles;
        boolean typed;
        FrameDiff.Gray before;
        Point2D.Double lastPoint;
        final VisionTuning tuning = VisionTuning.current();
        /** 本次实测值，写进 timing 日志；没算过为 -1。 */
        double reflow = -1;
        int effectBlocks = -1;
        int effectPatch = -1;
        int activeBlocks = -1;
        int hashDiff = -1;
        long settleMs = -1;
        int settleSamples = -1;

        Progress(int total) {
            this.total = total;
        }

        String vision() {
            return "reflow=" + (reflow < 0 ? "-" : String.format(java.util.Locale.ROOT, "%.2f", reflow))
                    + " effect_blocks=" + num(effectBlocks) + " effect_patch=" + num(effectPatch)
                    + " active_blocks=" + num(activeBlocks) + " hash_diff=" + num(hashDiff)
                    + " settle_ms=" + num(settleMs) + " settle_samples=" + num(settleSamples);
        }

        private static String num(long value) {
            return value < 0 ? "-" : String.valueOf(value);
        }

        void halt(int step, String status, String reason, String why) {
            this.stoppedAt = step;
            this.status = status;
            this.reason = reason;
            this.why = why;
        }

        String text(boolean noFrame, String blocker) {
            StringBuilder text = new StringBuilder("回执：status=").append(status);
            if (reason != null) {
                text.append(" reason=").append(reason);
            }
            text.append("，已执行 ").append(done).append('/').append(total).append(" 步");
            if (!"succeeded".equals(status)) {
                text.append("，第 ").append(stoppedAt).append(" 步").append("failed".equals(status) ? "停止" : "未执行")
                        .append("（").append(why).append("）");
                if (total > stoppedAt) {
                    text.append("，后面 ").append(total - stoppedAt).append(" 步也未执行");
                }
            }
            text.append("。");
            if ("stale_context".equals(reason)) {
                text.append("已执行的步骤不要重做，按新画面重新定位剩下的操作。");
            }
            if (noFrame) {
                text.append(blocker == null ? "暂无新图。" : blockerText(blocker) + "，暂无新图。");
            }
            return text.toString();
        }
    }

    /** 取走上一次写动作的回执（只观察、概览时为 null）。 */
    BrowserSession.Receipt takeReceipt() {
        BrowserSession.Receipt taken = receipt;
        receipt = null;
        return taken;
    }

    BrowserSession.Frame perform(Map<String, Object> args, BooleanSupplier stop) {
        return perform(args, stop, Map.of());
    }

    BrowserSession.Frame perform(Map<String, Object> args, BooleanSupplier stop, Map<String, String> secrets) {
        receipt = null;
        String action = (String) args.get("action");
        if ("overview".equals(action)) {
            invalidate();
            if (stop.getAsBoolean() || blocker() != null) return null;
            return captureOverview(secrets, stop);
        }
        View ref = previous;
        if (ref == null) {
            // frame 代次重置（新页、换页后第一次观察）：旧窗口的活动区不再适用。
            window.clear();
        }
        if ("observe".equals(action)) {
            invalidate();
            if (stop.getAsBoolean() || blocker() != null) return null;
            return capture(args.get("crop"), true, ref, secrets, stop);
        }
        if ("scroll_to".equals(action)) {
            invalidate();
            if (stop.getAsBoolean()) throw interrupted();
            if (blocker() != null) throw stale();
            Progress run = new Progress(1);
            run.startedAt = System.nanoTime();
            window.input();
            scrollTo(args);
            run.inputEndedAt = System.nanoTime();
            run.done = 1;
            run.settles = true;
            return finish(run, ref, args, secrets, stop);
        }
        List<?> steps = "batch".equals(action) ? (List<?>) args.get("actions") : List.of(args);
        Progress run = new Progress(steps.size());
        try {
            if (stop.getAsBoolean()) throw interrupted();
            if (ref == null || !ref.target().equals(session.targetId()) || !ref.frame().equals(args.get("frame"))) {
                run.halt(1, "skipped", "stale_context", "画面依据已失效");
            } else {
                execute(steps, run, stop);
            }
        } finally {
            invalidate();
        }
        return finish(run, ref, args, secrets, stop);
    }

    /**
     * 顺序执行每一步，每步照常过提交与敏感检查。坐标动作前先核对用户介入和目标邻域：页面重排、用户介入或命中控件变了，
     * 剩下依赖旧坐标的步骤一律跳过（{@code skipped / stale_context}）。第一步就被拒绝、出错或停止时照旧抛出。
     */
    private void execute(List<?> steps, Progress run, BooleanSupplier stop) {
        for (int i = 0; i < steps.size(); i++) {
            int no = i + 1;
            if (stop.getAsBoolean()) {
                if (run.done == 0) throw interrupted();
                run.halt(no, "interrupted", "stopped", "已停止");
                return;
            }
            String blocker = blocker();
            if (blocker != null) {
                run.halt(no, "skipped", blocker, blockerText(blocker));
                return;
            }
            @SuppressWarnings("unchecked")
            Map<String, Object> step = (Map<String, Object>) steps.get(i);
            String sub = (String) step.get("action");
            try {
                if ("wait".equals(sub)) {
                    pause(((Number) step.get("ms")).longValue(), stop);
                } else {
                    Point2D.Double point = POINTER.contains(sub) ? previous.point(step, false) : new Point2D.Double();
                    if (PATCHED.contains(sub)) {
                        VisionTuning t = run.tuning;
                        FrameDiff.Gray now = sample(previous.viewWidth(), previous.viewHeight());
                        if (run.before == null) run.before = now;
                        window.add(now, t);
                        if (now != null && previous.gray() != null) {
                            boolean[] active = window.active(t);
                            run.activeBlocks = FrameWindow.count(active);
                            double ratio = FrameDiff.around(previous.gray(), now, point.x, point.y, t.reflowRadius(),
                                    t.blockDiff(), active).ratio();
                            run.reflow = Math.max(run.reflow, ratio);
                            if (ratio >= t.reflowRatio()) {
                                run.halt(no, "skipped", "stale_context", "目标附近的画面和依据画面不一样了，页面可能重排");
                                return;
                            }
                        }
                    }
                    String verdict = check(sub, point, stop);
                    if ("rejected".equals(verdict)) throw new ToolNotAllowedException("命中提交或敏感目标，请交给用户");
                    if ("user".equals(verdict)) {
                        run.halt(no, "skipped", "stale_context", "用户在页面上有操作");
                        return;
                    }
                    if (!"ok".equals(verdict)) {
                        run.halt(no, "skipped", "stale_context", "命中位置的页面或控件已变化");
                        return;
                    }
                    if (run.startedAt == 0) run.startedAt = System.nanoTime();
                    window.input();
                    try {
                        if ("type".equals(sub) || "key".equals(sub)) {
                            keyboard(sub, step);
                            run.typed = true;
                        } else {
                            mouse(sub, step, point, stop);
                        }
                    } finally {
                        idle();
                        run.inputEndedAt = System.nanoTime();
                    }
                    if (MOUSE_WRITES.contains(sub)) run.lastPoint = point;
                    if (!"move".equals(sub)) run.settles = true;
                }
                run.done++;
                if (no < steps.size() && STEP_PAUSED.contains(sub)) {
                    pause(STEP_PAUSE_MS, stop);
                }
            } catch (ToolNotAllowedException | BrowserException.ToolFailed e) {
                if (run.done == 0) throw e;
                if (stop.getAsBoolean()) {
                    run.halt(no, "interrupted", "stopped", "已停止");
                } else {
                    run.halt(no, "failed", e instanceof ToolNotAllowedException ? "rejected" : "error", e.getMessage());
                }
                return;
            }
        }
    }

    /** 动作做完：等画面稳定再取新图（取不到也照样交回执），判断动作有没有可见效果，记下同源时钟的时间点。 */
    private BrowserSession.Frame finish(Progress run, View ref, Map<String, Object> args, Map<String, String> secrets,
                                        BooleanSupplier stop) {
        BrowserSession.Frame frame = null;
        if (!stop.getAsBoolean() && blocker() == null) {
            if (run.done > 0 && run.settles) {
                settle(ref, run, stop);
            }
            if (!stop.getAsBoolean() && blocker() == null) {
                frame = capture(args.get("crop"), false, ref, secrets, stop);
                // 滚动、导航和展开控件时，第一张截图可能正好跨越重绘。只再取一次图，不重放输入。
                if (frame == null && !stop.getAsBoolean() && blocker() == null) {
                    frame = capture(args.get("crop"), false, ref, secrets, stop);
                }
            }
        }
        long newFrameAt = frame == null || previous == null ? 0 : previous.readyAt();
        if (frame != null) run.hashDiff = lastHashDiff;
        FrameDiff.Gray before = run.before != null ? run.before : ref == null ? null : ref.gray();
        boolean effectSeen = frame != null && previous != null && before != null && previous.gray() != null;
        if (effectSeen) {
            measureEffect(run, before, previous.gray());
        }
        // 目标邻域（排除活动区）一块都没变，整个视口也只有零星几块变化。
        boolean noChange = effectSeen && "succeeded".equals(run.status) && run.done > 0
                && run.lastPoint != null && !run.typed
                && run.effectPatch == 0 && run.effectBlocks <= run.tuning.effectNoiseBlocks();
        receipt = new BrowserSession.Receipt(run.status, run.reason, run.done, run.total,
                run.text(frame == null, blocker()), noChange,
                new BrowserSession.Timing(session.targetId(), ref == null ? null : ref.frame(),
                        ref == null ? 0 : ref.readyAt(), run.startedAt, run.inputEndedAt, newFrameAt, run.vision()));
        return frame;
    }

    /** 动作前后两张灰度图排除活动区后的整屏变化块数与目标邻域变化块数。 */
    private void measureEffect(Progress run, FrameDiff.Gray before, FrameDiff.Gray after) {
        VisionTuning t = run.tuning;
        boolean[] active = window.active(t);
        run.activeBlocks = FrameWindow.count(active);
        run.effectBlocks = FrameDiff.compare(before, after, t.blockDiff(), active).changed();
        if (run.lastPoint != null) {
            run.effectPatch = FrameDiff.around(before, after, run.lastPoint.x, run.lastPoint.y, t.effectRadius(),
                    t.blockDiff(), active).changed();
        }
    }

    /**
     * 短窗连续采帧：两张内存采样（排除活动区）基本不变就提前交帧，动画、展开中延后到稳定或上限。采不到图时退回固定等待。
     * 只把最后一张放进滑动窗口，中间那些含动作过渡效果，不拿来判活动区。
     */
    private void settle(View ref, Progress run, BooleanSupplier stop) {
        VisionTuning t = run.tuning;
        int vw = ref == null ? 0 : ref.viewWidth(), vh = ref == null ? 0 : ref.viewHeight();
        long begin = System.nanoTime();
        long deadline = begin + t.settleMaxMs() * 1_000_000L;
        boolean[] active = window.active(t);
        int jitter = window.jitter(active);
        pause(t.settleStepMs(), stop);
        FrameDiff.Gray last = sample(vw, vh);
        if (last == null) {
            pause(STABILIZE_MS - t.settleStepMs(), stop);
            run.settleSamples = 0;
            run.settleMs = (System.nanoTime() - begin) / 1_000_000;
            return;
        }
        int samples = 1;
        while (!stop.getAsBoolean() && System.nanoTime() < deadline) {
            pause(t.settleStepMs(), stop);
            FrameDiff.Gray next = sample(vw, vh);
            if (next == null) break;
            samples++;
            boolean steady = FrameWindow.steady(last, next, t, active, jitter);
            last = next;
            if (steady) break;
        }
        window.add(last, t);
        run.settleSamples = samples;
        run.settleMs = (System.nanoTime() - begin) / 1_000_000;
    }

    /** 只在内存里比较用的低质量整视口截图，转成灰度后立即丢掉原图，不遮蔽也从不交给模型。 */
    private FrameDiff.Gray sample(int vw, int vh) {
        if (vw <= 0 || vh <= 0 || blocker() != null) return null;
        try {
            String data = session.call("Page.captureScreenshot", Map.of("format", "jpeg", "quality", 70,
                    "fromSurface", true, "captureBeyondViewport", false)).path("data").asString("");
            if (data.isBlank()) return null;
            BufferedImage raw = ImageIO.read(new MemoryCacheImageInputStream(
                    new ByteArrayInputStream(Base64.getDecoder().decode(data))));
            return raw == null || raw.getWidth() <= 0 || raw.getHeight() <= 0 ? null : FrameDiff.gray(raw, vw, vh);
        } catch (IOException | IllegalArgumentException | BrowserException.ToolFailed | BrowserException.Stalled e) {
            return null;
        }
    }

    /** 挡住画面的浏览器层：{@code dialog_open}、{@code file_chooser_open}，没有时为 null。 */
    private String blocker() {
        if (session.dialogOpen()) return "dialog_open";
        if (session.fileChooser() != null) return "file_chooser_open";
        return null;
    }

    private static String blockerText(String blocker) {
        return "dialog_open".equals(blocker) ? "页面弹出了对话框" : "页面打开了文件选择框";
    }

    private void scrollTo(Map<String, Object> args) {
        String expr;
        if (args.containsKey("scrollY")) {
            int y = ((Number) args.get("scrollY")).intValue();
            expr = "window.scrollTo({top: " + y + ", behavior: 'instant'}); Math.round(scrollY)";
        } else {
            double ratio = ((Number) args.get("ratio")).doubleValue();
            expr = "(() => { const max = Math.max(0, Math.max(document.documentElement.scrollHeight, document.body.scrollHeight) - innerHeight); "
                    + "window.scrollTo({top: Math.round(max * " + ratio + "), behavior: 'instant'}); return Math.round(scrollY); })()";
        }
        JsonNode reply = session.call("Runtime.evaluate", Map.of("expression", expr, "returnByValue", true));
        if (reply.has("exceptionDetails")) {
            throw new BrowserException.ToolFailed("滚动页面失败，请重试");
        }
    }

    private static void pause(long millis, BooleanSupplier stop) {
        long left = millis;
        while (left > 0 && !stop.getAsBoolean()) {
            try {
                Thread.sleep(Math.min(left, 50));
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw interrupted();
            }
            left -= 50;
        }
    }

    void invalidate() {
        if (previous != null) {
            String handle = previous.handle();
            previous = null;
            release(handle);
        }
    }

    private void release(String handle) {
        if (session.dialogOpen()) return;
        try {
            // 先摘掉这份观察挂在页面上的用户介入监听，再释放句柄。
            session.call("Runtime.callFunctionOn", Map.of("objectId", handle,
                    "functionDeclaration", "function(){this.dispose()}", "returnByValue", true));
            session.call("Runtime.releaseObject", Map.of("objectId", handle));
        } catch (BrowserException.ToolFailed ignored) {
            // 跳转销毁整个执行上下文时，旧文档的对象也已失效。
        }
    }

    private JsonNode invoke(String handle, String function, boolean byValue, Object... args) {
        JsonNode result = session.call("Runtime.callFunctionOn", Map.of("objectId", handle,
                "functionDeclaration", function, "returnByValue", byValue,
                "arguments", Arrays.stream(args).map(arg -> Map.of("value", arg)).toList()));
        if (result.has("exceptionDetails")) throw stale();
        return result.path("result");
    }

    private BrowserSession.Frame capture(Object crop, boolean observe, View refView, Map<String, String> secrets,
                                         BooleanSupplier stop) {
        String handle = null;
        try {
            JsonNode state = session.call("Runtime.evaluate", Map.of("expression", OBSERVE, "returnByValue", false));
            handle = state.path("result").path("objectId").asString(null);
            if (handle == null || state.has("exceptionDetails")) return null;
            JsonNode view = invoke(handle, "function(){return this.prepare()}", true).path("value");
            int vw = view.path("width").asInt(0), vh = view.path("height").asInt(0);
            if (vw <= 0 || vh <= 0 || !view.path("masks").isArray() || stop.getAsBoolean()) return null;
            int scrollY = view.path("scrollY").asInt(0);
            int scrollHeight = view.path("scrollHeight").asInt(0);
            int x = 0, y = 0, width = vw, height = vh;
            boolean hasCrop = crop instanceof Map<?, ?>;
            if (crop instanceof Map<?, ?> box) {
                int cx = ((Number) box.get("x")).intValue();
                int cy = ((Number) box.get("y")).intValue();
                int cw = ((Number) box.get("width")).intValue();
                int ch = ((Number) box.get("height")).intValue();
                if (refView != null && refView.target().equals(session.targetId())) {
                    double left = refView.x() + cx * (double) refView.width() / refView.imageWidth();
                    double top = refView.y() + cy * (double) refView.height() / refView.imageHeight();
                    double right = refView.x() + (cx + cw) * (double) refView.width() / refView.imageWidth();
                    double bottom = refView.y() + (cy + ch) * (double) refView.height() / refView.imageHeight();
                    int x1 = Math.clamp((long) Math.floor(left), 0, vw);
                    int y1 = Math.clamp((long) Math.floor(top), 0, vh);
                    int x2 = Math.clamp((long) Math.ceil(right), 0, vw);
                    int y2 = Math.clamp((long) Math.ceil(bottom), 0, vh);
                    x = x1;
                    y = y1;
                    width = x2 - x1;
                    height = y2 - y1;
                    if (width <= 0 || height <= 0) {
                        if (!observe) return null;
                        throw new ToolNotAllowedException("crop 超出当前视口范围");
                    }
                } else {
                    int x1 = Math.clamp(cx, 0, vw);
                    int y1 = Math.clamp(cy, 0, vh);
                    int x2 = Math.clamp((long) cx + cw, 0, vw);
                    int y2 = Math.clamp((long) cy + ch, 0, vh);
                    if (cx < 0 || cy < 0 || cw <= 0 || ch <= 0 || x2 <= x1 || y2 <= y1) {
                        // 已经执行过动作时，后续画面裁剪失败不能被报告成拒绝执行。
                        if (!observe) return null;
                        throw new ToolNotAllowedException("crop 超出当前视口，请按视口 CSS 像素提供区域");
                    }
                    x = x1;
                    y = y1;
                    width = x2 - x1;
                    height = y2 - y1;
                }
            }
            List<double[]> masks = new ArrayList<>();
            appendBoxes(view.path("masks"), masks);
            masks.addAll(secretMasks(secrets, false));
            if (stop.getAsBoolean()) return null;
            // 只抓当前可见视口，避免 CDP 裁剪时改变页面布局。
            String data = session.call("Page.captureScreenshot", Map.of("format", "png", "fromSurface", true,
                    "captureBeyondViewport", false)).path("data").asString("");
            if (data.isBlank() || stop.getAsBoolean()) {
                return null;
            }
            BufferedImage raw = ImageIO.read(new MemoryCacheImageInputStream(
                    new ByteArrayInputStream(Base64.getDecoder().decode(data))));
            if (raw == null || raw.getWidth() <= 0 || raw.getHeight() <= 0) return null;
            double sx = (double) raw.getWidth() / vw, sy = (double) raw.getHeight() / vh;
            double scale = hasCrop
                    ? Math.min(Math.min(sx, sy), 1600.0 / Math.max(width, height))
                    : Math.min(1.0, 1600.0 / Math.max(vw, vh));
            int w = Math.max(1, (int) Math.round(width * scale)), h = Math.max(1, (int) Math.round(height * scale));
            // 灰度图要在遮蔽前从原图取：遮蔽块会让目标邻域比对误判。它只留在内存里的这份观察上。
            FrameDiff.Gray gray = FrameDiff.gray(raw, vw, vh);
            View next = new View(session.targetId(), UUID.randomUUID().toString().substring(0, 12), handle,
                    x, y, width, height, w, h, vw, vh, gray, 0);
            byte[] jpeg = render(raw, next, sx, sy, masks);
            if (jpeg == null || stop.getAsBoolean()) return null;
            previous = next.ready(System.nanoTime());
            window.add(gray, VisionTuning.current());
            long[] hash = FrameDiff.dHash(gray);
            lastHashDiff = lastHash == null ? -1 : FrameDiff.distance(lastHash, hash);
            lastHash = hash;
            String note = scrollHeight > vh ? "当前纵向位置 y=" + scrollY + "/" + scrollHeight + "。" : null;
            return new BrowserSession.Frame(next.frame(), w, h, jpeg, note, hash);
        } catch (IOException | IllegalArgumentException | BrowserException.ToolFailed | BrowserException.Stalled e) {
            // 页面正在跳转、未绘制的后台页或图像无法解码等情况下静默降级为仅返回结构化观察，异常中可能包含图像数据。
            return null;
        } finally {
            if (previous == null && handle != null) release(handle);
        }
    }

    /** 全页脱敏缩略概览（左侧带 CSS scrollY 标尺），不产生可点击 frame，引导模型用 scroll_to 跳转。 */
    private BrowserSession.Frame captureOverview(Map<String, String> secrets, BooleanSupplier stop) {
        String handle = null;
        try {
            JsonNode state = session.call("Runtime.evaluate", Map.of("expression", OBSERVE, "returnByValue", false));
            handle = state.path("result").path("objectId").asString(null);
            if (handle == null || state.has("exceptionDetails")) return null;
            JsonNode full = invoke(handle, "function(){return this.prepareFull()}", true).path("value");
            int docW = full.path("width").asInt(0), docH = full.path("height").asInt(0);
            int viewW = full.path("viewWidth").asInt(docW), viewH = full.path("viewHeight").asInt(docH);
            int scrollY = full.path("scrollY").asInt(0);
            if (docW <= 0 || docH <= 0 || !full.path("masks").isArray() || stop.getAsBoolean()) return null;
            int capW = Math.max(1, Math.min(docW, Math.max(viewW, 1920)));
            int capH = Math.max(1, Math.min(docH, OVERVIEW_MAX_DOC_HEIGHT));
            List<double[]> masks = new ArrayList<>();
            appendBoxes(full.path("masks"), masks);
            masks.addAll(secretMasks(secrets, true));
            if (stop.getAsBoolean()) return null;
            String data = session.call("Page.captureScreenshot", Map.of(
                    "format", "png", "fromSurface", true, "captureBeyondViewport", true,
                    "clip", Map.of("x", 0, "y", 0, "width", capW, "height", capH, "scale", 1)))
                    .path("data").asString("");
            if (data.isBlank() || stop.getAsBoolean()) return null;
            BufferedImage raw = ImageIO.read(new MemoryCacheImageInputStream(
                    new ByteArrayInputStream(Base64.getDecoder().decode(data))));
            if (raw == null || raw.getWidth() <= 0 || raw.getHeight() <= 0) return null;
            double sx = (double) raw.getWidth() / capW, sy = (double) raw.getHeight() / capH;
            double scale = Math.min(1.0, Math.min((double) OVERVIEW_MAX_WIDTH / capW, (double) OVERVIEW_MAX_HEIGHT / capH));
            int imgW = Math.max(1, (int) Math.round(capW * scale));
            int imgH = Math.max(1, (int) Math.round(capH * scale));
            byte[] jpeg = renderOverview(raw, imgW, imgH, sx, sy, capH, viewH, scrollY, masks);
            if (jpeg == null || stop.getAsBoolean()) return null;
            String note = "文档总高 " + docH + "px（视口高 " + viewH + "px，当前 y=" + scrollY
                    + (docH > capH ? "，已截取前 " + capH + "px" : "")
                    + "）。左侧标尺为 CSS scrollY，请用 action=scroll_to 跳到目标位置后再看高清图操作。";
            return new BrowserSession.Frame(null, imgW + RULER_WIDTH, imgH, jpeg, note, null);
        } catch (IOException | IllegalArgumentException | BrowserException.ToolFailed | BrowserException.Stalled e) {
            return null;
        } finally {
            if (handle != null) release(handle);
        }
    }

    private static byte[] renderOverview(BufferedImage raw, int imgW, int imgH, double sx, double sy,
                                         int capH, int viewH, int scrollY, List<double[]> masks) throws IOException {
        paintMasks(raw, sx, sy, masks);
        BufferedImage out = new BufferedImage(imgW + RULER_WIDTH, imgH, BufferedImage.TYPE_INT_RGB);
        var g = out.createGraphics();
        try {
            g.setColor(new Color(0xf1f3f5));
            g.fillRect(0, 0, RULER_WIDTH, imgH);
            // 高亮当前视口在整页中的纵向位置
            int vTop = Math.clamp((long) Math.round((double) scrollY * imgH / capH), 0, imgH);
            int vHeight = Math.max(4, (int) Math.round((double) viewH * imgH / capH));
            g.setColor(new Color(0xd0e2ff));
            g.fillRect(0, vTop, RULER_WIDTH - 1, Math.min(vHeight, imgH - vTop));
            g.setColor(new Color(0x9aa0a6));
            g.drawLine(RULER_WIDTH - 1, 0, RULER_WIDTH - 1, imgH);
            g.setFont(new Font(Font.SANS_SERIF, Font.PLAIN, 10));
            int step = Math.max(200, ((Math.max(viewH, 400) + 99) / 100) * 100);
            for (int cssY = 0; cssY < capH; cssY += step) {
                int py = (int) Math.round((double) cssY * imgH / capH);
                g.setColor(new Color(0x5f6368));
                g.drawLine(RULER_WIDTH - 8, py, RULER_WIDTH - 1, py);
                g.drawString(String.valueOf(cssY), 4, Math.min(imgH - 2, py + 11));
            }
            g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
            g.drawImage(raw, RULER_WIDTH, 0, RULER_WIDTH + imgW, imgH, 0, 0, raw.getWidth(), raw.getHeight(), null);
        } finally {
            g.dispose();
        }
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        try (var stream = new MemoryCacheImageOutputStream(output)) {
            if (!ImageIO.write(out, "jpeg", stream)) return null;
        }
        return output.toByteArray();
    }

    /** 在 Java 内存中比对已知敏感值，仅把命中的 backendDOMNodeId 传给页面换取矩形，明文永不离开 JVM。 */
    private List<double[]> secretMasks(Map<String, String> secrets, boolean fullPage) {
        if (secrets == null || secrets.isEmpty()) {
            return List.of();
        }
        List<String> values = secrets.values().stream()
                .filter(v -> v != null && v.strip().length() >= 3)
                .map(String::strip)
                .distinct()
                .toList();
        if (values.isEmpty()) {
            return List.of();
        }
        JsonNode nodes = session.call("Accessibility.getFullAXTree", Map.of()).path("nodes");
        if (!nodes.isArray() || nodes.isEmpty()) {
            return List.of();
        }
        Set<Integer> matched = new LinkedHashSet<>();
        for (JsonNode node : nodes) {
            int backendId = node.path("backendDOMNodeId").asInt(0);
            if (backendId <= 0) continue;
            String role = node.path("role").path("value").asString("");
            if ("RootWebArea".equals(role) || "WebArea".equals(role)) continue;
            String value = node.path("value").path("value").asString("");
            String name = node.path("name").path("value").asString("");
            if (containsAny(value, values) || containsAny(name, values)) {
                matched.add(backendId);
            }
        }
        if (matched.isEmpty()) {
            return List.of();
        }
        List<double[]> rects = new ArrayList<>();
        try {
            for (int backendId : matched) {
                try {
                    String objectId = session.call("DOM.resolveNode", Map.of(
                            "backendNodeId", backendId, "objectGroup", SECRET_MASK_GROUP))
                            .path("object").path("objectId").asString(null);
                    if (objectId == null) continue;
                    JsonNode reply = session.call("Runtime.callFunctionOn", Map.of(
                            "objectId", objectId, "functionDeclaration", fullPage ? FULL_NODE_RECTS : NODE_RECTS,
                            "returnByValue", true));
                    if (reply.has("exceptionDetails")) continue;
                    appendBoxes(reply.path("result").path("value"), rects);
                } catch (BrowserException.ToolFailed ignored) {
                    // 瞬态节点已销毁时忽略该节点，不影响其余遮蔽。
                }
            }
        } finally {
            if (!session.dialogOpen()) {
                try {
                    session.call("Runtime.releaseObjectGroup", Map.of("objectGroup", SECRET_MASK_GROUP));
                } catch (BrowserException.ToolFailed ignored) {
                    // 跳转销毁执行上下文时对象组已自动释放。
                }
            }
        }
        return rects;
    }

    private static boolean containsAny(String text, List<String> values) {
        if (text == null || text.isEmpty()) return false;
        for (String value : values) {
            if (text.contains(value)) return true;
        }
        return false;
    }

    private static void appendBoxes(JsonNode array, List<double[]> out) {
        if (!array.isArray()) return;
        for (JsonNode box : array) {
            if (box.isArray() && box.size() == 4) {
                out.add(new double[]{
                        box.get(0).asDouble(), box.get(1).asDouble(),
                        box.get(2).asDouble(), box.get(3).asDouble()
                });
            }
        }
    }

    private static void paintMasks(BufferedImage raw, double sx, double sy, List<double[]> masks) {
        var painter = raw.createGraphics();
        try {
            painter.setColor(new Color(0xb9bec5));
            for (double[] box : masks) {
                int left = (int) Math.floor(box[0] * sx) - 2;
                int top = (int) Math.floor(box[1] * sy) - 2;
                int right = (int) Math.ceil(box[2] * sx) + 2;
                int bottom = (int) Math.ceil(box[3] * sy) + 2;
                if (right > left && bottom > top) {
                    painter.fillRect(left, top, right - left, bottom - top);
                }
            }
        } finally {
            painter.dispose();
        }
    }

    /** 在原始像素上先遮蔽，再裁剪缩放。显式指定内存流，避免 ImageIO 默认的磁盘缓存。 */
    private static byte[] render(BufferedImage raw, View view, double sx, double sy, List<double[]> masks) throws IOException {
        paintMasks(raw, sx, sy, masks);
        BufferedImage image = new BufferedImage(view.imageWidth(), view.imageHeight(), BufferedImage.TYPE_INT_RGB);
        var g = image.createGraphics();
        try {
            g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
            g.drawImage(raw, 0, 0, image.getWidth(), image.getHeight(),
                    (int) Math.round(view.x() * sx), (int) Math.round(view.y() * sy),
                    (int) Math.round((view.x() + view.width()) * sx), (int) Math.round((view.y() + view.height()) * sy), null);
        } finally {
            g.dispose();
        }
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        try (var stream = new MemoryCacheImageOutputStream(output)) {
            if (!ImageIO.write(image, "jpeg", stream)) return null;
        }
        return output.toByteArray();
    }

    private void keyboard(String action, Map<String, Object> args) {
        if ("type".equals(action)) input.type((String) args.get("text"));
        else input.key((String) args.get("key"));
    }

    /** 起点 {@code start} 已经过 {@link #check} 的提交与敏感检查。 */
    private void mouse(String action, Map<String, Object> args, Point2D.Double start, BooleanSupplier stop) {
        boolean drag = "drag".equals(action);
        Point2D.Double end = drag ? previous.point(args, true) : start;
        if ("move".equals(action)) {
            move(start, false);
            return;
        }
        if ("scroll".equals(action)) {
            move(start, false);
            session.call("Input.dispatchMouseEvent", Map.of("type", "mouseWheel", "x", start.x, "y", start.y,
                    "deltaX", args.getOrDefault("deltaX", 0), "deltaY", args.getOrDefault("deltaY", 0)));
            return;
        }
        move(start, false);
        int clicks = "double_click".equals(action) ? 2 : 1;
        for (int count = 1; count <= clicks; count++) {
            Point2D.Double releaseAt = start;
            button(start, count, true);
            try {
                if (drag) {
                    for (int i = 1; i <= 12; i++) {
                        if (stop.getAsBoolean()) throw interrupted();
                        releaseAt = new Point2D.Double(start.x + i * (end.x - start.x) / 12,
                                start.y + i * (end.y - start.y) / 12);
                        move(releaseAt, true);
                    }
                }
            } finally {
                button(releaseAt, count, false);
            }
        }
    }

    private void move(Point2D.Double p, boolean held) {
        session.call("Input.dispatchMouseEvent", Map.of("type", "mouseMoved", "x", p.x, "y", p.y,
                "button", held ? "left" : "none", "buttons", held ? 1 : 0));
    }

    private void button(Point2D.Double p, int count, boolean down) {
        session.call("Input.dispatchMouseEvent", Map.of("type", down ? "mousePressed" : "mouseReleased",
                "x", p.x, "y", p.y, "button", "left", "buttons", down ? 1 : 0, "clickCount", count));
    }

    /**
     * 每步执行前在依据画面的页面函数里检查一次：{@code ok}（随即标记接下来的输入是系统发的）、{@code rejected}（提交或敏感目标）、
     * {@code user}（观察之后用户在页面上点按、按键或滚动过）、{@code stale}（换了文档或命中处没有控件）。
     */
    private String check(String action, Point2D.Double point, BooleanSupplier stop) {
        if (stop.getAsBoolean()) throw interrupted();
        String status;
        try {
            status = invoke(previous.handle(), "function(a,x,y){return this.check(a,x,y)}", true, action, point.x, point.y)
                    .path("value").asString("");
        } catch (BrowserException.ToolFailed e) {
            return "stale";
        }
        if (stop.getAsBoolean()) {
            idle();
            throw interrupted();
        }
        return status;
    }

    /** 系统这一步的输入发完了，之后再有真人输入就算用户介入。页面已跳走时忽略。 */
    private void idle() {
        try {
            invoke(previous.handle(), "function(){this.idle()}", true);
        } catch (BrowserException.ToolFailed ignored) {
            // 跳转销毁了旧文档，监听也随之消失。
        }
    }

    private static BrowserException.ToolFailed interrupted() {
        return new BrowserException.ToolFailed("已停止操作，继续前请重新观察当前页面");
    }

    private static BrowserException.ToolFailed stale() {
        return new BrowserException.ToolFailed("当前页或命中控件已变化，请先重新观察再决定下一步");
    }
}
