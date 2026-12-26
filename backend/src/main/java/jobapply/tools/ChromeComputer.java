package jobapply.tools;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.function.BooleanSupplier;
import jobapply.harness.policies.BrowserToolPolicy;

/** Chrome 页内的 Computer Use。每一页独立保存视觉观察，不会因标签页换序而换目标。 */
final class ChromeComputer implements ChromePage {

    private final CdpSession session;
    private final ChromeInput input;
    private final ChromeVision vision;
    private boolean opening = true;

    ChromeComputer(CdpSession session) {
        this.session = session;
        this.input = new ChromeInput(session);
        this.vision = new ChromeVision(session, input);
    }

    @Override
    public PageSnapshot snapshot() {
        waitReady(() -> false);
        return ChromeView.snapshot(session);
    }

    @Override
    public BrowserSession.Frame visual(Map<String, Object> args, BooleanSupplier stopped) {
        return visual(args, stopped, Map.of());
    }

    @Override
    public BrowserSession.Frame visual(Map<String, Object> args, BooleanSupplier stopped, Map<String, String> secrets) {
        waitReady(stopped);
        return vision.perform(args, stopped, secrets);
    }

    @Override
    public BrowserSession.Receipt takeReceipt() {
        return vision.takeReceipt();
    }

    private void waitReady(BooleanSupplier stop) {
        if (!opening || session.dialogOpen()) {
            return;
        }
        // Target.createTarget 和 Page.navigate 在新文档加载前即可返回。避免把中间的空页交给模型。
        long until = System.nanoTime() + Duration.ofSeconds(8).toNanos();
        while (!session.dialogOpen() && !stop.getAsBoolean() && System.nanoTime() < until) {
            try {
                var ready = session.call("Runtime.evaluate", Map.of(
                        "expression", "location.href !== 'about:blank' && document.readyState !== 'loading'",
                        "returnByValue", true));
                if (!ready.has("exceptionDetails") && ready.path("result").path("value").asBoolean(true)) {
                    break;
                }
            } catch (BrowserException.ToolFailed navigation) {
                // 正在换文档时，旧执行上下文会消失。到时由实际的 AX 读取或视觉观察报告错误。
            }
            pause(100);
        }
        if (!stop.getAsBoolean()) {
            opening = false;
        }
    }

    @Override
    public boolean act(String tool, Map<String, Object> args, BooleanSupplier stop) {
        switch (tool) {
            case BrowserToolPolicy.SNAPSHOT -> { return false; }
            case BrowserToolPolicy.WAIT_FOR -> waitFor(args, stop);
            case BrowserToolPolicy.NAVIGATE -> {
                vision.invalidate();
                var result = session.call("Page.navigate", Map.of("url", args.get("url")));
                if (result.hasNonNull("errorText")) {
                    throw new BrowserException.ToolFailed("Chrome 打开页面失败，请检查网址和网络");
                }
                opening = true;
            }
            default -> {
                vision.invalidate();
                return input.act(tool, args, stop);
            }
        }
        return false;
    }

    private void waitFor(Map<String, Object> args, BooleanSupplier stop) {
        if (args.get("time") instanceof Number seconds) {
            long millis = (long) (seconds.doubleValue() * 1000);
            while (millis > 0 && !stop.getAsBoolean()) {
                pause(Math.min(millis, 100));
                millis -= 100;
            }
        }
        String text = ToolInput.text(args.get("text"));
        String gone = ToolInput.text(args.get("textGone"));
        if (stop.getAsBoolean() || text == null && gone == null) {
            return;
        }
        long until = System.nanoTime() + Duration.ofSeconds(10).toNanos();
        do {
            String seen = snapshot().visibleText();
            if ((text == null || seen.contains(text)) && (gone == null || !seen.contains(gone))) {
                return;
            }
            pause(150);
        } while (!stop.getAsBoolean() && System.nanoTime() < until);
        if (stop.getAsBoolean()) {
            return;
        }
        throw new BrowserException.ToolFailed("等待页面文字变化超时，请重新观察");
    }

    private static void pause(long millis) {
        try {
            Thread.sleep(millis);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new BrowserException.ToolFailed("页面等待已中断");
        }
    }

    @Override
    public Map<String, Map<String, Object>> inspect(List<String> refs) {
        return input.inspect(refs);
    }

    @Override
    public String find(Map<String, Object> args) {
        return ChromeView.find(snapshot(), args);
    }

    @Override
    public void close() {
        try {
            vision.invalidate();
        } finally {
            session.close();
        }
    }
}
