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
    private static final long STABILIZE_MS = 220;
    private static final long STEP_PAUSE_MS = 60;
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

    ChromeVision(CdpSession session, ChromeInput input) {
        this.session = session;
        this.input = input;
    }

    private record View(String target, String frame, String handle, int x, int y, int width, int height,
                        int imageWidth, int imageHeight) {
        Point2D.Double point(Map<String, Object> args, boolean end) {
            int px = ((Number) args.get(end ? "toX" : "x")).intValue();
            int py = ((Number) args.get(end ? "toY" : "y")).intValue();
            if (px < 0 || py < 0 || px >= imageWidth || py >= imageHeight) {
                throw new ToolNotAllowedException("坐标超出这次观察的图像范围");
            }
            // 图像坐标转回主视口 CSS 像素。页面滚动量不参与视口坐标换算。
            return new Point2D.Double(x + px * (double) width / imageWidth, y + py * (double) height / imageHeight);
        }
    }

    BrowserSession.Frame perform(Map<String, Object> args, BooleanSupplier stop) {
        return perform(args, stop, Map.of());
    }

    BrowserSession.Frame perform(Map<String, Object> args, BooleanSupplier stop, Map<String, String> secrets) {
        String action = (String) args.get("action");
        if ("overview".equals(action)) {
            invalidate();
            if (stop.getAsBoolean() || session.dialogOpen() || session.fileChooser() != null) return null;
            return captureOverview(secrets, stop);
        }
        if ("scroll_to".equals(action)) {
            invalidate();
            if (stop.getAsBoolean()) throw interrupted();
            if (session.dialogOpen() || session.fileChooser() != null) throw stale();
            scrollTo(args);
            pause(STABILIZE_MS, stop);
            if (stop.getAsBoolean() || session.dialogOpen() || session.fileChooser() != null) return null;
            return capture(args.get("crop"), false, null, secrets, stop, null);
        }
        boolean observe = "observe".equals(action);
        View refView = previous;
        String actionNote = null;
        try {
            if (!observe) {
                if (stop.getAsBoolean()) throw interrupted();
                if (previous == null || !previous.target().equals(session.targetId())
                        || !previous.frame().equals(args.get("frame")) || session.dialogOpen() || session.fileChooser() != null) {
                    throw stale();
                }
                if ("batch".equals(action)) {
                    actionNote = batch(args, stop);
                } else if ("type".equals(action) || "key".equals(action)) {
                    keyboard(action, args, stop);
                } else {
                    mouse(action, args, stop);
                }
            }
        } finally {
            invalidate();
        }
        if (stop.getAsBoolean() || session.dialogOpen() || session.fileChooser() != null) return null;
        if (!observe && !"move".equals(action)) {
            pause(STABILIZE_MS, stop);
            if (stop.getAsBoolean() || session.dialogOpen() || session.fileChooser() != null) return null;
        }
        BrowserSession.Frame frame = capture(args.get("crop"), observe, refView, secrets, stop, actionNote);
        // 滚动、导航和展开控件时，第一张截图可能正好跨越重绘。只再取一次图，不重放输入。
        if (frame == null && !observe && !stop.getAsBoolean() && !session.dialogOpen() && session.fileChooser() == null) {
            frame = capture(args.get("crop"), false, refView, secrets, stop, actionNote);
        }
        return frame;
    }

    private String batch(Map<String, Object> args, BooleanSupplier stop) {
        List<?> steps = (List<?>) args.get("actions");
        int total = steps.size();
        int done = 0;
        for (int i = 0; i < total; i++) {
            if (stop.getAsBoolean()) {
                if (done == 0) throw interrupted();
                return "已执行 " + done + "/" + total + " 步（已停止）。";
            }
            if (session.dialogOpen() || session.fileChooser() != null) {
                if (done == 0) throw stale();
                return "已执行 " + done + "/" + total + " 步（页面弹出对话框或文件选择框）。";
            }
            @SuppressWarnings("unchecked")
            Map<String, Object> step = (Map<String, Object>) steps.get(i);
            String sub = (String) step.get("action");
            try {
                if ("wait".equals(sub)) {
                    pause(((Number) step.get("ms")).longValue(), stop);
                } else if ("type".equals(sub) || "key".equals(sub)) {
                    keyboard(sub, step, stop);
                } else {
                    mouse(sub, step, stop);
                }
                done++;
                if (i + 1 < total && Set.of("click", "double_click", "key", "scroll").contains(sub)) {
                    pause(STEP_PAUSE_MS, stop);
                }
            } catch (ToolNotAllowedException | BrowserException.ToolFailed e) {
                if (done == 0) {
                    throw e;
                }
                return "已执行 " + done + "/" + total + " 步，第 " + (i + 1) + " 步停止：" + e.getMessage() + "。";
            }
        }
        return "已顺序执行 " + done + "/" + total + " 步。";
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
                                         BooleanSupplier stop, String actionNote) {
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
            View next = new View(session.targetId(), UUID.randomUUID().toString().substring(0, 12), handle,
                    x, y, width, height, w, h);
            byte[] jpeg = render(raw, next, sx, sy, masks);
            if (jpeg == null || stop.getAsBoolean()) return null;
            previous = next;
            String scrollNote = scrollHeight > vh ? "当前纵向位置 y=" + scrollY + "/" + scrollHeight + "。" : "";
            String note = (actionNote == null ? "" : actionNote + (scrollNote.isEmpty() ? "" : " ")) + scrollNote;
            return new BrowserSession.Frame(next.frame(), w, h, jpeg, note.isBlank() ? null : note);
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
            return new BrowserSession.Frame(null, imgW + RULER_WIDTH, imgH, jpeg, note);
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

    private void keyboard(String action, Map<String, Object> args, BooleanSupplier stop) {
        check(action, new Point2D.Double(), stop);
        if ("type".equals(action)) input.type((String) args.get("text"));
        else input.key((String) args.get("key"));
    }

    private void mouse(String action, Map<String, Object> args, BooleanSupplier stop) {
        Point2D.Double start = previous.point(args, false);
        boolean drag = "drag".equals(action);
        Point2D.Double end = drag ? previous.point(args, true) : start;
        if ("move".equals(action)) {
            if (stop.getAsBoolean()) throw interrupted();
            move(start, false);
            return;
        }
        if ("scroll".equals(action)) {
            if (stop.getAsBoolean()) throw interrupted();
            move(start, false);
            session.call("Input.dispatchMouseEvent", Map.of("type", "mouseWheel", "x", start.x, "y", start.y,
                    "deltaX", args.getOrDefault("deltaX", 0), "deltaY", args.getOrDefault("deltaY", 0)));
            return;
        }
        // click / double_click / drag：只在按下前对起点做一次提交与敏感字段检查。
        check(action, start, stop);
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

    private void check(String action, Point2D.Double point, BooleanSupplier stop) {
        if (stop.getAsBoolean()) throw interrupted();
        if (session.dialogOpen() || session.fileChooser() != null) throw stale();
        String status = invoke(previous.handle(), "function(a,x,y){return this.check(a,x,y)}", true, action, point.x, point.y)
                .path("value").asString("");
        if (stop.getAsBoolean()) throw interrupted();
        if ("rejected".equals(status)) throw new ToolNotAllowedException("命中提交或敏感目标，请交给用户");
        if (!"ok".equals(status)) throw stale();
    }

    private static BrowserException.ToolFailed interrupted() {
        return new BrowserException.ToolFailed("已停止操作，继续前请重新观察当前页面");
    }

    private static BrowserException.ToolFailed stale() {
        return new BrowserException.ToolFailed("当前页或命中控件已变化，请先重新观察再决定下一步");
    }
}
