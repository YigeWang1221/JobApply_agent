package jobapply.tools;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.assertj.core.api.Assertions.assertThat;

import java.io.BufferedReader;
import java.io.IOException;
import java.net.StandardProtocolFamily;
import java.net.UnixDomainSocketAddress;
import java.nio.channels.Channels;
import java.nio.channels.ServerSocketChannel;
import java.nio.channels.SocketChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.FutureTask;
import java.util.concurrent.atomic.AtomicBoolean;
import jobapply.domain.AgentRun;
import jobapply.persistence.EnvFile;
import jobapply.persistence.PersonalEnv;
import jobapply.persistence.StorageLayout;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.condition.EnabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.databind.json.JsonMapper;

/** 本机桌面工具的底线保障：取消回执、精准敏感拦截、保留普通历史、frame 顺序与套接字配置。只连临时套接字，不启动应用。 */
@EnabledOnOs(OS.MAC)
class DesktopToolsTest {

    @Test
    @Timeout(10)
    void receivesPartialInputOnOriginalConnectionAfterCancel(@TempDir Path dir) throws Exception {
        AtomicBoolean stop = new AtomicBoolean();
        try (var shell = ServerSocketChannel.open(StandardProtocolFamily.UNIX).bind(null)) {
            Path path = ((UnixDomainSocketAddress) shell.getLocalAddress()).getPath();
            try {
                DesktopTools desktop = new DesktopTools(new StorageLayout(dir), stop::get, path.toString());
                var respond = new FutureTask<Void>(() -> {
                    Object run;
                    try (var socket = shell.accept()) {
                        var open = read(socket);
                        run = open.get("run");
                        reply(socket, Map.of("id", open.get("id"), "status", "done", "text", "已观察 frame=f1",
                                "frame", "f1", "image", "AQID", "inspection", ""));
                    }
                    try (var socket = shell.accept()) {
                        var type = read(socket);
                        assertThat(type).containsEntry("text", "三条建议").containsEntry("run", run);
                        stop.set(true);
                        try (var cancel = shell.accept()) {
                            assertThat(read(cancel)).containsEntry("action", "cancel").containsEntry("id", type.get("id"));
                        }
                        reply(socket, Map.of("id", type.get("id"), "status", "partial", "text", "已送出 2 个字符。"));
                    }
                    return null;
                });
                Thread.startVirtualThread(respond);
                var open = new AgentRun.ToolCall("a", "desktop", """
                        {"action":"open","app":"例子"}""");
                ToolOutcome observation = desktop.run(new ToolInput(open));
                assertThat(observation.image()).containsExactly(1, 2, 3);
                var type = new AgentRun.ToolCall("b", "desktop", """
                        {"action":"type","frame":"f1","text":"三条建议"}""");
                assertThat(desktop.forHistory(type).arguments()).contains("三条建议");
                ToolOutcome partial = desktop.run(new ToolInput(type));
                respond.get();
                assertThat(partial.ending()).isInstanceOf(Ending.Waiting.class);
                assertThat(partial.result().text()).startsWith("部分完成").contains("2 个字符");
            } finally {
                Files.deleteIfExists(path);
            }
        }
    }

    @Test
    @Timeout(10)
    void allowsOrdinaryWritingWithCommonClassCWordsAndMissingInspection(@TempDir Path dir) throws Exception {
        try (var shell = ServerSocketChannel.open(StandardProtocolFamily.UNIX).bind(null)) {
            Path path = ((UnixDomainSocketAddress) shell.getLocalAddress()).getPath();
            try {
                DesktopTools desktop = new DesktopTools(new StorageLayout(dir), () -> false, path.toString());
                var respond = new FutureTask<Void>(() -> {
                    try (var socket = shell.accept()) {
                        var open = read(socket);
                        // 故意不返回 inspection 字段，且正文包含常见词“健康 / salary / 声明 / race”
                        reply(socket, Map.of("id", open.get("id"), "status", "done",
                                "text", "已观察文本编辑（健康管理与 salary 声明草稿）",
                                "ax", "[r1] AXTextArea: 健康管理平台与 salary 方案声明\n讨论 race condition 与文档结构",
                                "frame", "f1", "image", "AQID"));
                    }
                    try (var socket = shell.accept()) {
                        var type = read(socket);
                        assertThat(type).containsEntry("text", "健康管理平台的 salary 讨论与公开声明");
                        reply(socket, Map.of("id", type.get("id"), "status", "done",
                                "text", "已输入普通文稿", "frame", "f2", "image", "BAUG"));
                    }
                    return null;
                });
                Thread.startVirtualThread(respond);

                var open = new AgentRun.ToolCall("o1", "desktop", """
                        {"action":"open","app":"TextEdit"}""");
                ToolOutcome observation = desktop.run(new ToolInput(open));
                assertThat(observation.ending()).isNull();
                assertThat(observation.result().status()).isEqualTo(AgentRun.ToolResult.DONE);
                assertThat(observation.result().text()).contains("健康管理平台与 salary 方案声明");
                assertThat(observation.image()).containsExactly(1, 2, 3);

                var type = new AgentRun.ToolCall("t1", "desktop", """
                        {"action":"type","frame":"f1","text":"健康管理平台的 salary 讨论与公开声明"}""");
                assertThat(desktop.forHistory(type).arguments()).contains("健康管理平台的 salary 讨论与公开声明");
                ToolOutcome typed = desktop.run(new ToolInput(type));
                respond.get();
                assertThat(typed.ending()).isNull();
                assertThat(typed.result().status()).isEqualTo(AgentRun.ToolResult.DONE);
                assertThat(typed.image()).containsExactly(4, 5, 6);
            } finally {
                Files.deleteIfExists(path);
            }
        }
    }

    @Test
    @Timeout(10)
    void blocksRealSecretsAndRedactsThemInHistory(@TempDir Path dir) throws Exception {
        StorageLayout layout = new StorageLayout(dir);
        new PersonalEnv(layout).set("REAL_ID", "PENV-SECRET-987654");
        new EnvFile(layout.envFile()).set("OPENAI_API_KEY", "ENV-SECRET-ABCDEF123456");

        try (var shell = ServerSocketChannel.open(StandardProtocolFamily.UNIX).bind(null)) {
            Path path = ((UnixDomainSocketAddress) shell.getLocalAddress()).getPath();
            try {
                DesktopTools desktop = new DesktopTools(layout, () -> false, path.toString());

                // forHistory 兜底脱敏 personal.env 与 .env 真值
                var withPersonal = new AgentRun.ToolCall("h1", "desktop", """
                        {"action":"type","frame":"f1","text":"记录 PENV-SECRET-987654"}""");
                assertThat(desktop.forHistory(withPersonal).arguments())
                        .doesNotContain("PENV-SECRET-987654")
                        .contains("{REAL_ID}");
                var withEnv = new AgentRun.ToolCall("h2", "desktop", """
                        {"action":"type","frame":"f1","text":"密钥 ENV-SECRET-ABCDEF123456"}""");
                assertThat(desktop.forHistory(withEnv).arguments())
                        .doesNotContain("ENV-SECRET-ABCDEF123456")
                        .contains("{OPENAI_API_KEY}");

                List<Map<String, Object>> sensitiveObservations = List.of(
                        Map.of("status", "done", "text", "已观察", "frame", "f2", "image", "AQID",
                                "ax", "[r1] AXTextArea: PENV-SECRET-987654"),
                        Map.of("status", "done", "text", "已观察", "frame", "f3", "image", "AQID",
                                "ax", "[r1] AXTextArea: ENV-SECRET-ABCDEF123456"),
                        Map.of("status", "done", "text", "已观察", "frame", "f4", "image", "AQID",
                                "inspection", "token sk-proj-1234567890abcdef"),
                        Map.of("status", "done", "text", "已观察", "frame", "f5", "image", "AQID",
                                "ax", "身份证：110101199001011234"));
                var respond = new FutureTask<Void>(() -> {
                    try (var socket = shell.accept()) {
                        var open = read(socket);
                        reply(socket, Map.of("id", open.get("id"), "status", "done",
                                "text", "已观察空白文稿", "frame", "f1", "image", "AQID"));
                    }
                    for (Map<String, Object> body : sensitiveObservations) {
                        try (var socket = shell.accept()) {
                            var req = read(socket);
                            var out = new LinkedHashMap<>(body);
                            out.put("id", req.get("id"));
                            reply(socket, out);
                        }
                    }
                    return null;
                });
                Thread.startVirtualThread(respond);

                ToolOutcome opened = desktop.run(new ToolInput(new AgentRun.ToolCall("o1", "desktop", """
                        {"action":"open","app":"TextEdit"}""")));
                assertThat(opened.result().status()).isEqualTo(AgentRun.ToolResult.DONE);

                // 五类真实敏感输入均被拒绝，且不会发往套接字
                List<String> blockedInputs = List.of(
                        "PENV-SECRET-987654",
                        "ENV-SECRET-ABCDEF123456",
                        "sk-proj-1234567890abcdef",
                        "身份证：110101199001011234",
                        "请填 {ID_NUMBER}");
                for (int i = 0; i < blockedInputs.size(); i++) {
                    String payload = JsonMapper.builder().build().writeValueAsString(
                            Map.of("action", "type", "frame", "f1", "text", blockedInputs.get(i)));
                    ToolOutcome rejected = desktop.run(new ToolInput(new AgentRun.ToolCall("b" + i, "desktop", payload)));
                    assertThat(rejected.result().status()).isEqualTo(AgentRun.ToolResult.REJECTED);
                    assertThat(rejected.ending()).isNull();
                }

                // 观察到四类真实敏感内容均隐藏图片并暂停
                for (int i = 0; i < sensitiveObservations.size(); i++) {
                    ToolOutcome hidden = desktop.run(new ToolInput(new AgentRun.ToolCall("s" + i, "desktop", """
                            {"action":"observe","app":"TextEdit"}""")));
                    assertThat(hidden.ending()).isInstanceOf(Ending.Waiting.class);
                    assertThat(hidden.image()).isNull();
                    assertThat(hidden.result().text())
                            .contains("已隐藏本次观察")
                            .doesNotContain("PENV-SECRET-987654")
                            .doesNotContain("ENV-SECRET-ABCDEF123456")
                            .doesNotContain("sk-proj-1234567890abcdef")
                            .doesNotContain("110101199001011234");
                }
                respond.get();
            } finally {
                Files.deleteIfExists(path);
            }
        }
    }

    @Test
    @Timeout(10)
    void requiresLatestFrameAndPausesOnUnknownReceipt(@TempDir Path dir) throws Exception {
        try (var shell = ServerSocketChannel.open(StandardProtocolFamily.UNIX).bind(null)) {
            Path path = ((UnixDomainSocketAddress) shell.getLocalAddress()).getPath();
            try {
                DesktopTools desktop = new DesktopTools(new StorageLayout(dir), () -> false, path.toString());

                // 未先观察时拒绝动作
                ToolOutcome beforeOpen = desktop.run(new ToolInput(new AgentRun.ToolCall("t0", "desktop", """
                        {"action":"type","frame":"f1","text":"你好"}""")));
                assertThat(beforeOpen.result().status()).isEqualTo(AgentRun.ToolResult.REJECTED);
                assertThat(beforeOpen.result().text()).contains("frame");

                var respond = new FutureTask<Void>(() -> {
                    try (var socket = shell.accept()) {
                        var open = read(socket);
                        reply(socket, Map.of("id", open.get("id"), "status", "done",
                                "text", "已观察", "frame", "f1", "image", "AQID"));
                    }
                    // 第二次连接读完请求后直接断开，模拟回执丢失
                    try (var socket = shell.accept()) {
                        read(socket);
                    }
                    return null;
                });
                Thread.startVirtualThread(respond);

                ToolOutcome opened = desktop.run(new ToolInput(new AgentRun.ToolCall("o1", "desktop", """
                        {"action":"open","app":"TextEdit"}""")));
                assertThat(opened.result().status()).isEqualTo(AgentRun.ToolResult.DONE);

                // 旧 frame 被拒绝
                ToolOutcome stale = desktop.run(new ToolInput(new AgentRun.ToolCall("t1", "desktop", """
                        {"action":"type","frame":"old","text":"你好"}""")));
                assertThat(stale.result().status()).isEqualTo(AgentRun.ToolResult.REJECTED);

                // 未知回执触发暂停，并清空旧 frame
                ToolOutcome unknown = desktop.run(new ToolInput(new AgentRun.ToolCall("t2", "desktop", """
                        {"action":"type","frame":"f1","text":"你好"}""")));
                respond.get();
                assertThat(unknown.ending()).isInstanceOf(Ending.Waiting.class);
                assertThat(unknown.result().text()).startsWith("结果未知");

                ToolOutcome reuseAfterUnknown = desktop.run(new ToolInput(new AgentRun.ToolCall("t3", "desktop", """
                        {"action":"type","frame":"f1","text":"你好"}""")));
                assertThat(reuseAfterUnknown.result().status()).isEqualTo(AgentRun.ToolResult.REJECTED);
            } finally {
                Files.deleteIfExists(path);
            }
        }
    }

    @Test
    @Timeout(10)
    void readsSocketPathFromSystemPropertyAndExposesUpdatedDefinition(@TempDir Path dir) throws Exception {
        String previous = System.getProperty("jobapply.desktop.socket");
        try (var shell = ServerSocketChannel.open(StandardProtocolFamily.UNIX).bind(null)) {
            Path path = ((UnixDomainSocketAddress) shell.getLocalAddress()).getPath();
            try {
                System.setProperty("jobapply.desktop.socket", path.toString());
                assertThat(DesktopTools.socketPath()).isEqualTo(path.toString());
                assertThat(DesktopTools.available()).isTrue();

                DesktopTools desktop = new DesktopTools(new StorageLayout(dir), () -> false);
                assertThat(desktop.definition().inputSchema())
                        .contains("裁剪区域，使用当前画面的图像像素坐标（原点在左上角）")
                        .contains("Cmd+N/A/C/X/V/Z/S/F/W/O")
                        .contains("Opt+Backspace")
                        .contains("Return/Space");

                var respond = new FutureTask<Void>(() -> {
                    try (var socket = shell.accept()) {
                        var open = read(socket);
                        reply(socket, Map.of("id", open.get("id"), "status", "done",
                                "text", "已通过系统属性连接", "frame", "f1"));
                    }
                    return null;
                });
                Thread.startVirtualThread(respond);

                ToolOutcome outcome = desktop.run(new ToolInput(new AgentRun.ToolCall("p1", "desktop", """
                        {"action":"open","app":"TextEdit"}""")));
                respond.get();
                assertThat(outcome.result().status()).isEqualTo(AgentRun.ToolResult.DONE);
                assertThat(outcome.result().text()).contains("已通过系统属性连接");
            } finally {
                if (previous == null) {
                    System.clearProperty("jobapply.desktop.socket");
                } else {
                    System.setProperty("jobapply.desktop.socket", previous);
                }
                Files.deleteIfExists(path);
            }
        }
    }

    private static Map<String, Object> read(SocketChannel socket) throws IOException {
        return ToolInput.parse(new BufferedReader(Channels.newReader(socket, UTF_8)).readLine());
    }

    private static void reply(SocketChannel socket, Map<String, Object> reply) throws IOException {
        var data = UTF_8.encode(JsonMapper.builder().build().writeValueAsString(reply) + "\n");
        while (data.hasRemaining()) {
            socket.write(data);
        }
    }
}
