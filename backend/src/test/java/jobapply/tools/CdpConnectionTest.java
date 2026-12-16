package jobapply.tools;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import jakarta.servlet.http.HttpServlet;
import jakarta.websocket.OnMessage;
import jakarta.websocket.Session;
import jakarta.websocket.server.ServerEndpoint;
import java.awt.Color;
import java.awt.image.BufferedImage;
import java.awt.image.DataBufferByte;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Arrays;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.Executors;
import javax.imageio.ImageIO;
import jobapply.harness.policies.BrowserToolPolicy;
import org.apache.catalina.startup.Tomcat;
import org.apache.tomcat.websocket.server.WsSci;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/** 两个岗位共用连接时，截图、输入和上传事件串页会改错申请。只连本机临时端口。 */
class CdpConnectionTest {

    private static final JsonMapper JSON = JsonMapper.builder().build();

    @FunctionalInterface
    private interface LaunchAction {
        void run(BrowserLaunch launch) throws Exception;
    }

    private static void withServer(Path base, LaunchAction action) throws Exception {
        Tomcat server = new Tomcat();
        server.setBaseDir(base.toString());
        server.setPort(0);
        server.getConnector().setProperty("address", "127.0.0.1");
        var context = server.addContext("", null);
        Tomcat.addServlet(context, "default", new HttpServlet() {});
        context.addServletMappingDecoded("/", "default");
        context.addServletContainerInitializer(new WsSci(), Set.of(Peer.class));
        try {
            server.start();
            String url = "ws://127.0.0.1:" + server.getConnector().getLocalPort() + "/devtools/browser";
            action.run(new BrowserLaunch(url, Duration.ofSeconds(3), Duration.ofSeconds(5)));
        } finally {
            server.stop();
            server.destroy();
        }
    }

    @Test
    @Timeout(15)
    void routesInterleavedRepliesVisualClicksAndFileChooserBySession(@TempDir Path base) throws Exception {
        withServer(base, launch -> {
            var connection = new CdpConnection(launch);
            try (connection; var pool = Executors.newVirtualThreadPerTaskExecutor()) {
                CdpSession a = connection.attachSession("A");
                CdpSession b = connection.attachSession("B");
                assertThat(a.targetId()).isEqualTo("A");
                var first = pool.submit(() -> a.call("Page.captureScreenshot", Map.of()));
                assertThat(b.call("Page.captureScreenshot", Map.of()).path("data").asString()).isEqualTo("Qg==");
                assertThat(first.get().path("data").asString()).isEqualTo("QQ==");
                a.call("Input.dispatchMouseEvent", Map.of("type", "mouseReleased", "button", "left", "x", 12, "y", 34));
                assertThat(a.fileChooser()).isEqualTo(42);
                assertThat(b.fileChooser()).isNull();
                verifyVisualClick(connection);
                a.close();
                assertThatThrownBy(() -> a.call("Page.enable", Map.of())).isInstanceOf(BrowserSession.TabLost.class);
                b.call("Page.enable", Map.of());
                connection.closeTab("B");
                assertThatThrownBy(() -> b.call("Page.enable", Map.of())).isInstanceOf(BrowserSession.TabLost.class);
            }
            assertThatThrownBy(connection::tabs).isInstanceOf(BrowserException.Disconnected.class);
        });
    }

    @Test
    void chromeViewKeepsNormalQueryParamsAndHidesCredentialParams() {
        JsonNode info = JSON.readTree("""
                {"url":"https://user:pass@jobs.example.com/apply?job_code=123&key=abc&access_token=tok-999&api_key=ak-888#step=2",
                 "title":"岗位申请"}""");

        PageSnapshot snapshot = ChromeView.page(info, null, "");

        assertThat(snapshot.url()).isEqualTo(
                "https://jobs.example.com/apply?job_code=123&key=abc&access_token=[已隐藏]&api_key=[已隐藏]#step=2");
    }

    @Test
    @Timeout(15)
    void chromeSessionVisualReplacesPersonalEnvSecretAndMasksNodeRegionWithoutDroppingFrame(@TempDir Path base)
            throws Exception {
        String secret = "110101199001011234";
        withServer(base, launch -> {
            try (var session = new ChromeSession(launch, () -> Map.of("ID_NUMBER", secret))) {
                PageSnapshot opened = session.open("https://jobs.example.com/apply/1", "job-1");
                assertThat(opened.snapshot()).contains("{ID_NUMBER}").doesNotContain(secret);

                var policy = BrowserToolPolicy.Context.model(SnapshotIndex.of(opened),
                        List.of("https://jobs.example.com/apply/1"), null);
                var seen = session.visual("job-1", Map.of("action", "observe"), policy, () -> false);

                assertThat(seen.page().snapshot())
                        .contains("{ID_NUMBER}")
                        .doesNotContain(secret)
                        .contains("上海");
                assertThat(seen.frame()).isNotNull();

                BufferedImage image = ImageIO.read(new ByteArrayInputStream(seen.frame().jpeg()));
                assertThat(image).isNotNull();
                Color maskedPixel = new Color(image.getRGB(4, 4));
                assertThat(maskedPixel.getRed()).isBetween(165, 215);
                assertThat(maskedPixel.getGreen()).isBetween(170, 220);
                assertThat(maskedPixel.getBlue()).isBetween(175, 225);

                Color clearPixel = new Color(image.getRGB(28, 16));
                assertThat(clearPixel.getRed()).isGreaterThanOrEqualTo(240);
                assertThat(clearPixel.getGreen()).isGreaterThanOrEqualTo(240);
                assertThat(clearPixel.getBlue()).isGreaterThanOrEqualTo(240);

                // CDP 报错经 ChromeSession 传出时保留错误详情并脱敏 personal.env 真值
                assertThatThrownBy(() -> session.act("job-1", BrowserToolPolicy.NAVIGATE,
                        Map.of("url", "https://jobs.example.com/error"), policy, () -> false))
                        .isInstanceOf(BrowserException.ToolFailed.class)
                        .hasMessageContaining("-32000")
                        .hasMessageContaining("Navigation blocked for {ID_NUMBER}")
                        .hasMessageNotContaining(secret);
            }
        });
    }

    @Test
    @Timeout(15)
    void cdpErrorPreservesSanitizedMessageInsteadOfSwallowing(@TempDir Path base) throws Exception {
        withServer(base, launch -> {
            try (var connection = new CdpConnection(launch); CdpSession a = connection.attachSession("A")) {
                assertThatThrownBy(() -> a.call("DOM.focus", Map.of("backendNodeId", 999)))
                        .isInstanceOf(BrowserException.ToolFailed.class)
                        .hasMessageContaining("DOM.focus")
                        .hasMessageContaining("-32000")
                        .hasMessageContaining("Element is not focusable in frame");
            }
        });
    }

    private static void verifyVisualClick(CdpConnection connection) throws IOException {
        Peer.visual.clear();
        try (ChromePage page = connection.attach("C")) {
            var before = page.visual(Map.of("action", "observe", "crop",
                    Map.of("x", 4, "y", 3, "width", 16, "height", 10)), () -> false);
            assertThat(before.width()).isEqualTo(32);
            assertThat(before.height()).isEqualTo(20);
            // 视口倍率为 2，裁剪图上的 (12,8) 应落到标签页的 (10,7)。
            Map<String, Object> click = Map.of("action", "click", "frame", before.id(), "x", 12, "y", 8);
            var after = page.visual(click, () -> false);
            assertThat(after.id()).isNotEqualTo(before.id());
            assertThat(ImageIO.read(new ByteArrayInputStream(before.jpeg())).getRGB(0, 0)).isEqualTo(0xff000000);
            assertThat(ImageIO.read(new ByteArrayInputStream(after.jpeg())).getRGB(0, 0)).isEqualTo(0xffffffff);
            assertThat(page.takeReceipt()).extracting(BrowserSession.Receipt::status, BrowserSession.Receipt::done)
                    .containsExactly("succeeded", 1);
            // 旧画面的坐标不能重放：不发输入，回执为 skipped / stale_context
            page.visual(click, () -> false);
            assertThat(page.takeReceipt()).extracting(BrowserSession.Receipt::status, BrowserSession.Receipt::reason,
                    BrowserSession.Receipt::done).containsExactly("skipped", "stale_context", 0);
            // 稳态采帧与目标邻域比对用内存 jpeg 采样（不交给模型），这里只核对交付画面与键鼠输入
            assertThat(Peer.visual.stream().filter(line -> !line.endsWith(" jpeg")).limit(5).toList())
                    .containsExactly("session-C png", "session-C mouseMoved 10.0 7.0",
                    "session-C mousePressed 10.0 7.0", "session-C mouseReleased 10.0 7.0", "session-C png");
            assertThat(Peer.visual.stream().filter(line -> line.contains("mouse")).count()).isEqualTo(3);
        }
    }

    @ServerEndpoint("/devtools/browser")
    public static class Peer {
        private static final JsonMapper JSON = JsonMapper.builder().build();
        private static final ConcurrentLinkedQueue<String> visual = new ConcurrentLinkedQueue<>();
        private JsonNode waiting;
        private boolean clicked;

        // Runtime.evaluate 携带完整的观察脚本，超过 Tomcat 默认的 8 KiB。
        @OnMessage(maxMessageSize = 65536)
        public void handle(Session socket, String message) throws IOException {
            JsonNode request = JSON.readTree(message);
            String session = request.path("sessionId").asString("");
            String method = request.path("method").asString();
            var params = request.path("params");
            var reply = JSON.createObjectNode().put("id", request.path("id").asInt());
            if (!session.isEmpty()) reply.put("sessionId", session);
            var result = reply.putObject("result");
            if ("Page.captureScreenshot".equals(method)) {
                visual.add(session + " " + params.path("format").asString(""));
            } else if ("Input.dispatchMouseEvent".equals(method)) {
                visual.add(session + " " + params.path("type").asString() + " "
                        + params.path("x").asDouble() + " " + params.path("y").asDouble());
            }
            if ("DOM.focus".equals(method)) {
                reply.remove("result");
                reply.putObject("error").put("code", -32000).put("message", "Element is not focusable\n  in frame");
            } else if ("session-C".equals(session)) {
                visualReply(method, params, result);
            } else if ("session-S".equals(session)) {
                secretVisualReply(method, params, reply, result);
            } else if ("Target.getTargets".equals(method)) {
                result.putArray("targetInfos").addObject()
                        .put("targetId", "S")
                        .put("type", "page")
                        .put("url", "https://jobs.example.com/apply/1")
                        .put("title", "申请表");
            } else if ("Target.createTarget".equals(method)) {
                result.put("targetId", "S");
            } else if ("Target.getTargetInfo".equals(method)) {
                result.putObject("targetInfo")
                        .put("targetId", params.path("targetId").asString("S"))
                        .put("url", "https://jobs.example.com/apply/1")
                        .put("title", "申请表");
            } else if ("Page.captureScreenshot".equals(method)) {
                // 两个标签页的截图倒序回复，每张图片拆成两帧。
                if (waiting == null) {
                    waiting = request;
                    return;
                }
                screenshot(socket, request);
                screenshot(socket, waiting);
                waiting = null;
                return;
            } else if ("Input.dispatchMouseEvent".equals(method)) {
                socket.getBasicRemote().sendText(JSON.writeValueAsString(Map.of("method", "Page.fileChooserOpened",
                        "sessionId", session, "params", Map.of("backendNodeId", 42, "mode", "selectSingle"))));
            } else if ("Target.closeTarget".equals(method)) {
                String id = "session-" + params.path("targetId").asString();
                socket.getBasicRemote().sendText(JSON.writeValueAsString(Map.of("method", "Target.detachedFromTarget",
                        "params", Map.of("sessionId", id))));
            } else if ("Target.attachToTarget".equals(method) && params.path("flatten").asBoolean()) {
                result.put("sessionId", "session-" + params.path("targetId").asString());
            }
            socket.getBasicRemote().sendText(JSON.writeValueAsString(reply));
        }

        private void visualReply(String method, JsonNode params, ObjectNode result) throws IOException {
            switch (method) {
                case "Runtime.evaluate" -> result.putObject("result").put("objectId", "view");
                case "Runtime.callFunctionOn" -> {
                    String function = params.path("functionDeclaration").asString();
                    var remote = result.putObject("result");
                    if (function.contains("this.prepare(")) {
                        remote.putObject("value").put("width", 32).put("height", 20).putArray("masks");
                    } else if (function.contains("this.valid(")) {
                        remote.put("value", true);
                    } else if (function.contains("this.check(")) {
                        remote.put("value", "ok");
                    }
                }
                case "Page.captureScreenshot" -> {
                    var image = new BufferedImage(64, 40, BufferedImage.TYPE_BYTE_GRAY);
                    if (clicked) Arrays.fill(((DataBufferByte) image.getRaster().getDataBuffer()).getData(), (byte) 255);
                    var bytes = new ByteArrayOutputStream();
                    ImageIO.write(image, "png", bytes);
                    result.put("data", Base64.getEncoder().encodeToString(bytes.toByteArray()));
                }
                case "Input.dispatchMouseEvent" -> clicked = "mouseReleased".equals(params.path("type").asString());
            }
        }

        private void secretVisualReply(String method, JsonNode params, ObjectNode reply, ObjectNode result)
                throws IOException {
            switch (method) {
                case "Runtime.evaluate" -> {
                    var remote = result.putObject("result");
                    if (params.path("returnByValue").asBoolean(false)) {
                        remote.put("value", true);
                    } else {
                        remote.put("objectId", "view");
                    }
                }
                case "Accessibility.getFullAXTree" -> {
                    var nodes = result.putArray("nodes");
                    var root = nodes.addObject().put("nodeId", "1");
                    root.putObject("role").put("value", "RootWebArea");
                    root.putObject("name").put("value", "申请表");
                    root.putArray("childIds").add("2").add("3");

                    var secretNode = nodes.addObject().put("nodeId", "2").put("parentId", "1")
                            .put("backendDOMNodeId", 101);
                    secretNode.putObject("role").put("value", "textbox");
                    secretNode.putObject("name").put("value", "备注");
                    secretNode.putObject("value").put("value", "110101199001011234");

                    var plainNode = nodes.addObject().put("nodeId", "3").put("parentId", "1")
                            .put("backendDOMNodeId", 102);
                    plainNode.putObject("role").put("value", "textbox");
                    plainNode.putObject("name").put("value", "城市");
                    plainNode.putObject("value").put("value", "上海");
                }
                case "DOM.resolveNode" -> result.putObject("object")
                        .put("objectId", "secret-" + params.path("backendNodeId").asInt());
                case "Runtime.callFunctionOn" -> {
                    String objectId = params.path("objectId").asString("");
                    String function = params.path("functionDeclaration").asString();
                    var remote = result.putObject("result");
                    if ("secret-101".equals(objectId)) {
                        remote.putArray("value").addArray().add(2).add(2).add(14).add(10);
                    } else if (function.contains("this.prepare(")) {
                        remote.putObject("value").put("width", 32).put("height", 20).putArray("masks");
                    } else if (function.contains("this.check(")) {
                        remote.put("value", "ok");
                    }
                }
                case "Page.captureScreenshot" -> {
                    var image = new BufferedImage(32, 20, BufferedImage.TYPE_INT_RGB);
                    var g = image.createGraphics();
                    try {
                        g.setColor(Color.WHITE);
                        g.fillRect(0, 0, 32, 20);
                    } finally {
                        g.dispose();
                    }
                    var bytes = new ByteArrayOutputStream();
                    ImageIO.write(image, "png", bytes);
                    result.put("data", Base64.getEncoder().encodeToString(bytes.toByteArray()));
                }
                case "Page.navigate" -> {
                    if (params.path("url").asString("").endsWith("/error")) {
                        reply.remove("result");
                        reply.putObject("error").put("code", -32000)
                                .put("message", "Navigation blocked for 110101199001011234");
                    }
                }
            }
        }

        private void screenshot(Session socket, JsonNode request) throws IOException {
            String session = request.path("sessionId").asString();
            var remote = socket.getBasicRemote();
            remote.sendText("{\"id\":" + request.path("id").asInt() + ",\"sessionId\":\"" + session + "\",", false);
            String data = Map.of("session-A", "QQ==", "session-B", "Qg==").get(session);
            remote.sendText("\"result\":{\"data\":\"" + data + "\"}}", true);
        }
    }
}
