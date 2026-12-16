package jobapply.tools;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.WebSocket;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicInteger;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * 直连用户 Chrome 的浏览器端点。全局一条 WebSocket，按请求 id 匹配应答，按 sessionId 分发标签页事件。
 * 只串行写帧，各页可以并行等结果。断线只通知调用方，绝不重发输入或关闭 Chrome。
 */
final class CdpConnection implements ChromeDriver, WebSocket.Listener {

    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final String CONNECT_ERROR = "无法连接当前 Chrome。请在 chrome://inspect/#remote-debugging"
            + " 开启远程调试，核对端口并在 Chrome 中允许这次连接。";
    private static final String DISCONNECTED = "Chrome 连接已断开，请重新连接后观察页面。";

    private record Pending(String session, CompletableFuture<JsonNode> response) {}

    private final HttpClient client = HttpClient.newBuilder().proxy(HttpClient.Builder.NO_PROXY).build();
    private final WebSocket socket;
    private final Duration timeout;
    private final AtomicInteger nextId = new AtomicInteger();
    private final Map<Integer, Pending> pending = new ConcurrentHashMap<>();
    private final Map<String, CdpSession> sessions = new ConcurrentHashMap<>();
    private StringBuilder fragments = new StringBuilder();
    private volatile boolean closed;

    CdpConnection(BrowserLaunch launch) {
        timeout = launch.callTimeout();
        try {
            // 用户允许之前握手可能一直等待。直接用浏览器端点，不读 Chrome 资料目录。
            socket = client.newWebSocketBuilder().connectTimeout(launch.connectTimeout())
                    .buildAsync(URI.create(launch.endpoint()), this)
                    .get(launch.connectTimeout().toMillis(), TimeUnit.MILLISECONDS);
        } catch (InterruptedException e) {
            client.shutdownNow();
            Thread.currentThread().interrupt();
            throw new BrowserException.Disconnected("连接 Chrome 时已中断。");
        } catch (ExecutionException | TimeoutException | RuntimeException e) {
            client.shutdownNow();
            throw new BrowserException.Disconnected(CONNECT_ERROR);
        }
    }

    @Override
    public List<Tab> tabs() {
        List<Tab> tabs = new ArrayList<>();
        for (JsonNode info : call(null, "Target.getTargets", Map.of()).path("targetInfos")) {
            if ("page".equals(info.path("type").asString("")) && info.path("subtype").asString("").isEmpty()) {
                tabs.add(new Tab(info.path("targetId").asString(), info.path("url").asString(""),
                        info.path("title").asString(""), info.path("openerId").asString(null)));
            }
        }
        return tabs;
    }

    @Override
    public String create(String url) {
        return call(null, "Target.createTarget", Map.of("url", url, "background", true)).path("targetId").asString();
    }

    @Override
    public void activate(String targetId) {
        call(null, "Target.activateTarget", Map.of("targetId", targetId));
    }

    @Override
    public void closeTab(String targetId) {
        call(null, "Target.closeTarget", Map.of("targetId", targetId));
    }

    @Override
    public ChromePage attach(String targetId) {
        return new ChromeComputer(attachSession(targetId));
    }

    CdpSession attachSession(String targetId) {
        String id = call(null, "Target.attachToTarget", Map.of("targetId", targetId, "flatten", true))
                .path("sessionId").asString();
        CdpSession session = new CdpSession(this, id, targetId);
        sessions.put(id, session);
        try {
            session.call("Page.enable", Map.of());
            session.call("Page.setInterceptFileChooserDialog", Map.of("enabled", true));
            session.call("Emulation.setFocusEmulationEnabled", Map.of("enabled", true));
            return session;
        } catch (RuntimeException e) {
            session.close();
            throw e;
        }
    }

    void detach(String id) {
        if (sessions.remove(id) != null && alive()) {
            try {
                call(null, "Target.detachFromTarget", Map.of("sessionId", id));
            } catch (BrowserSession.TabLost ignored) {
                // 用户已经关页，Chrome 同时撤销了该会话。
            }
        }
    }

    JsonNode call(String session, String method, Map<String, Object> params) {
        int id = nextId.incrementAndGet();
        var request = JSON.createObjectNode().put("id", id).put("method", method);
        request.set("params", JSON.valueToTree(params));
        if (session != null) {
            request.put("sessionId", session);
        }
        String text = JSON.writeValueAsString(request);
        var response = new CompletableFuture<JsonNode>();
        pending.put(id, new Pending(session, response));
        try {
            synchronized (socket) {
                if (!alive()) {
                    throw new BrowserException.Disconnected(DISCONNECTED);
                }
                if (session != null && !sessions.containsKey(session)) {
                    throw new BrowserSession.TabLost(BrowserSession.LOST);
                }
                try {
                    socket.sendText(text, true).get(timeout.toMillis(), TimeUnit.MILLISECONDS);
                } catch (TimeoutException e) {
                    // 写帧卡住时无法保证后续命令还能发出。仅等页面回包超时则不影响其他页。
                    close();
                    throw new BrowserException.Disconnected(DISCONNECTED);
                }
            }
            JsonNode reply = response.get(timeout.toMillis(), TimeUnit.MILLISECONDS);
            if (reply.has("error")) {
                // 协议错误可能回显页面内容、输入值或路径，不能把原文写进事件或报告。
                JsonNode error = reply.path("error");
                int code = error.path("code").asInt(0);
                String reason = error.path("message").asString("");
                if (code == -32001 || reason.startsWith("No target with given id")
                        || reason.startsWith("No session with given id")) {
                    throw new BrowserSession.TabLost(BrowserSession.LOST);
                }
                String detail = reason.replaceAll("\\s+", " ").strip();
                if (detail.length() > 160) {
                    detail = detail.substring(0, 160) + "…";
                }
                String suffix = detail.isEmpty() ? "" : "：" + detail;
                throw new BrowserException.ToolFailed("Chrome 未完成 " + method + "（错误码 " + code + suffix + "），请先重新观察。");
            }
            return reply.path("result");
        } catch (TimeoutException e) {
            throw new BrowserException.Stalled("Chrome 未及时回应 " + method + "，结果未知，请先重新观察。", e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new BrowserException.ToolFailed("Chrome 操作已中断，结果未知，请先重新观察。");
        } catch (ExecutionException e) {
            if (e.getCause() instanceof BrowserSession.TabLost lost) {
                throw lost;
            }
            close();
            throw new BrowserException.Disconnected(DISCONNECTED);
        } finally {
            pending.remove(id);
        }
    }

    @Override
    public CompletionStage<?> onText(WebSocket ws, CharSequence data, boolean last) {
        fragments.append(data);
        if (last) {
            String message = fragments.toString();
            fragments = new StringBuilder();
            receive(JSON.readTree(message));
        }
        ws.request(1);
        return null;
    }

    private void receive(JsonNode message) {
        String sessionId = message.path("sessionId").asString(null);
        if (message.has("id")) {
            Pending request = pending.get(message.path("id").asInt());
            if (request != null && (sessionId == null || sessionId.equals(request.session()))) {
                request.response().complete(message);
            }
            return;
        }
        String method = message.path("method").asString("");
        JsonNode params = message.path("params");
        if ("Target.detachedFromTarget".equals(method)) {
            String id = params.path("sessionId").asString();
            sessions.remove(id);
            pending.values().stream().filter(p -> id.equals(p.session()))
                    .forEach(p -> p.response().completeExceptionally(new BrowserSession.TabLost(BrowserSession.LOST)));
        } else if (sessionId != null) {
            CdpSession page = sessions.get(sessionId);
            if (page != null) {
                page.event(method, params);
            }
        }
    }

    @Override
    public boolean alive() {
        return !closed && !socket.isInputClosed() && !socket.isOutputClosed();
    }

    @Override
    public CompletionStage<?> onClose(WebSocket ws, int statusCode, String reason) {
        disconnected();
        return null;
    }

    @Override
    public void onError(WebSocket ws, Throwable error) {
        disconnected();
    }

    private void disconnected() {
        closed = true;
        sessions.clear();
        pending.values().forEach(p -> p.response().completeExceptionally(new BrowserException.Disconnected(DISCONNECTED)));
    }

    @Override
    public void close() {
        disconnected();
        try {
            if (!socket.isOutputClosed()) {
                socket.sendClose(WebSocket.NORMAL_CLOSURE, "").get(Math.min(1000, timeout.toMillis()), TimeUnit.MILLISECONDS);
            }
        } catch (InterruptedException e) {
            socket.abort();
            Thread.currentThread().interrupt();
        } catch (ExecutionException | TimeoutException e) {
            socket.abort();
        } finally {
            client.shutdownNow();
        }
    }
}
