package jobapply.tools;

import static java.nio.charset.StandardCharsets.UTF_8;

import java.io.BufferedReader;
import java.io.IOException;
import java.net.UnixDomainSocketAddress;
import java.nio.ByteBuffer;
import java.nio.channels.Channels;
import java.nio.channels.SocketChannel;
import java.time.Duration;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.BooleanSupplier;
import tools.jackson.databind.json.JsonMapper;

/** 与启动本进程的 macOS 外壳（或开发态桥接进程）通信。每次只发一个请求，原连接一直保留到拿到动作回执。 */
final class DesktopConnection {

    static final Duration DEFAULT_TIMEOUT = Duration.ofSeconds(30);
    private static final Duration POLL_INTERVAL = Duration.ofMillis(50);
    private static final Duration CANCEL_WAIT = Duration.ofSeconds(5);
    private static final JsonMapper JSON = JsonMapper.builder().build();

    private final UnixDomainSocketAddress address;
    private final Duration timeout;

    DesktopConnection(String path) {
        this(path, DEFAULT_TIMEOUT);
    }

    DesktopConnection(String path, Duration timeout) {
        if (timeout == null || timeout.isNegative() || timeout.isZero()) {
            throw new IllegalArgumentException("桌面操作超时时间必须为正数");
        }
        this.address = UnixDomainSocketAddress.of(path);
        this.timeout = timeout;
    }

    Map<String, Object> exchange(Map<String, Object> request, BooleanSupplier stop)
            throws IOException, InterruptedException {
        String id = UUID.randomUUID().toString();
        request.put("id", id);
        if (stop.getAsBoolean()) {
            return Map.of("status", "skipped", "text", "已停止。");
        }
        long deadlineNanos = System.nanoTime() + timeout.toNanos();
        try (SocketChannel socket = SocketChannel.open(address)) {
            if (stop.getAsBoolean()) {
                return Map.of("status", "skipped", "text", "已停止。");
            }
            write(socket, request);
            FutureTask<String> read = new FutureTask<>(() ->
                    new BufferedReader(Channels.newReader(socket, UTF_8)).readLine());
            Thread reader = Thread.startVirtualThread(read);
            try {
                while (true) {
                    long remainingNanos = deadlineNanos - System.nanoTime();
                    if (remainingNanos <= 0) {
                        sendCancelBestEffort(id);
                        throw new IOException("桌面操作超时");
                    }
                    long waitNanos = Math.min(POLL_INTERVAL.toNanos(), remainingNanos);
                    try {
                        return response(id, read.get(waitNanos, TimeUnit.NANOSECONDS));
                    } catch (TimeoutException waiting) {
                        if (stop.getAsBoolean()) {
                            // 等外壳松开鼠标、按键并报告实际已发出的部分。连接断开也会触发外壳取消。
                            return cancelAndWait(id, read);
                        }
                    }
                }
            } catch (InterruptedException e) {
                sendCancelBestEffort(id);
                throw e;
            } finally {
                read.cancel(true);
                reader.interrupt();
            }
        } catch (ExecutionException e) {
            throw new IOException("未能读取桌面操作回执", e.getCause());
        }
    }

    private Map<String, Object> cancelAndWait(String id, FutureTask<String> read)
            throws IOException, InterruptedException, ExecutionException {
        try (SocketChannel cancel = SocketChannel.open(address)) {
            write(cancel, Map.of("action", "cancel", "id", id));
            return response(id, read.get(CANCEL_WAIT.toMillis(), TimeUnit.MILLISECONDS));
        } catch (TimeoutException unconfirmed) {
            throw new IOException("没有收到停止回执");
        }
    }

    private void sendCancelBestEffort(String id) {
        try (SocketChannel cancel = SocketChannel.open(address)) {
            write(cancel, Map.of("action", "cancel", "id", id));
        } catch (IOException ignored) {
            // 桥接端可能已断开；外层关闭原连接同样会触发桥接端取消。
        }
    }

    private static void write(SocketChannel socket, Map<String, Object> request) throws IOException {
        ByteBuffer bytes = UTF_8.encode(JSON.writeValueAsString(request) + "\n");
        while (bytes.hasRemaining()) {
            socket.write(bytes);
        }
    }

    private static Map<String, Object> response(String id, String line) throws IOException {
        if (line == null) {
            throw new IOException("桌面通道已关闭，未收到操作回执");
        }
        Map<String, Object> result = ToolInput.parse(line);
        if (!id.equals(result.get("id"))) {
            throw new IOException("桌面操作回执不匹配");
        }
        return result;
    }
}
