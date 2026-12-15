package jobapply.tools;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.BooleanSupplier;
import java.util.regex.Pattern;
import jobapply.domain.AgentRun;
import jobapply.harness.policies.BrowserToolPolicy;
import jobapply.harness.policies.FieldClassGuard;
import jobapply.harness.policies.SnapshotRedactor;
import jobapply.harness.runtime.RunControl;
import jobapply.persistence.EnvFile;
import jobapply.persistence.PersonalEnv;
import jobapply.persistence.StorageLayout;
import org.springframework.ai.tool.definition.ToolDefinition;
import tools.jackson.databind.json.JsonMapper;

/** 一次 Session 本机运行的窗口绑定。桌面不解析占位符，不与浏览器共享焦点或输入。 */
public final class DesktopTools implements Tool {

    private static final String SOCKET_PROPERTY = "jobapply.desktop.socket";
    private static final String SOCKET_ENV = "JOBAPPLY_DESKTOP_SOCKET";
    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final Set<String> INPUTS = Set.of("move", "click", "double_click", "drag", "scroll", "type", "key");
    private static final Pattern PLACEHOLDER = Pattern.compile("\\{[A-Z_][A-Z0-9_]{0,127}}");
    private static final Pattern CREDENTIAL = Pattern.compile(
            "(?i)(?:password|secret|api[_ -]?key|(?:access[_ -]?)?token|密码|密钥)\\s*[:=：]|\\bbearer\\s+\\S+"
                    + "|\\b(?:sk-|gh[pousr]_|xox[baprs]-)[a-z0-9_-]{12,}|://[^/\\s]+:[^/\\s]+@");

    private static final ToolDefinition DESKTOP = Tool.definition("desktop",
            "操作指定的 macOS 原生窗口。open 激活应用，observe 重新观察。用最新 frame 和图像像素坐标或 ref 操作，"
                    + "每个动作后自动观察。不可用于浏览器、提交、登录或敏感字段。",
            """
            {"type":"object","additionalProperties":false,"required":["action"],"properties":{
              "action":{"type":"string","enum":["open","observe","move","click","double_click","drag","scroll","type","key"]},
              "app":{"type":"string","description":"open 需要应用名或 bundle id，observe 可用 app 或最新 frame"},
              "window":{"type":"integer","description":"观察返回的目标窗口编号，切换后重新观察时可省略"},
              "view":{"type":"string","enum":["both","image","ax"],"description":"默认同时返回截图与辅助功能树"},
              "crop":{"type":"object","description":"裁剪区域，使用当前画面的图像像素坐标（原点在左上角）","additionalProperties":false,
                      "required":["x","y","width","height"],"properties":{"x":{"type":"number"},"y":{"type":"number"},
                      "width":{"type":"number"},"height":{"type":"number"}}},
              "frame":{"type":"string","description":"动作必填，来自最近一次观察"},
              "ref":{"type":"string","description":"最新观察的控件编号，代替起点坐标"},
              "x":{"type":"number"},"y":{"type":"number"},
              "toX":{"type":"number","description":"拖动终点横坐标"},"toY":{"type":"number","description":"拖动终点纵坐标"},
              "deltaX":{"type":"integer","description":"向右为正"},"deltaY":{"type":"integer","description":"向下为正"},
              "text":{"type":"string","description":"输入到当前焦点的普通文字，保留换行与空格"},
              "key":{"type":"string","description":"如 Cmd+N/A/C/X/V/Z/S/F/W/O、Opt+Backspace、Shift+ArrowLeft、Tab、Escape，以及非提交文本区内的 Return/Space。禁止回车或空格提交"}
            }}""");
    private static final ToolDefinition ASK = Tool.definition(ControlTools.ASK_USER,
            "请用户接管，说明需要做什么和如何继续。",
            """
            {"type":"object","properties":{"message":{"type":"string"}},"required":["message"]}""");

    private final StorageLayout layout;
    private final BooleanSupplier stop;
    private final DesktopConnection connection;
    private final String runId = UUID.randomUUID().toString();
    private String frame;

    public DesktopTools(StorageLayout layout, BooleanSupplier stop) {
        this(layout, stop, socketPath());
    }

    DesktopTools(StorageLayout layout, BooleanSupplier stop, String socket) {
        this.layout = layout;
        this.stop = stop;
        this.connection = socket == null || socket.isBlank() ? null : new DesktopConnection(socket.strip());
    }

    public static boolean available() {
        return socketPath() != null;
    }

    static String socketPath() {
        String property = System.getProperty(SOCKET_PROPERTY);
        if (property != null && !property.isBlank()) {
            return property.strip();
        }
        String env = System.getenv(SOCKET_ENV);
        return env != null && !env.isBlank() ? env.strip() : null;
    }

    /** ToolRegistry 按需自装配入口：只暴露 {@code desktop} 工具，{@code ask_user} 由统一 Session 的 {@code research} 工具集提供。 */
    public static List<Tool> create(RunContext ctx) {
        DesktopTools desktop = ctx.slot(DesktopTools.class, () -> new DesktopTools(
                ctx.services().layout(),
                ctx.has(RunControl.class) ? ctx.slot(RunControl.class).stop() : () -> false));
        return List.of(desktop);
    }

    public List<Tool> tools() {
        return List.of(this, Tool.of(ASK, ControlTools::askUserSimple));
    }

    @Override
    public ToolDefinition definition() {
        return DESKTOP;
    }

    /** 保留普通输入历史，仅对 personal.env 与 .env 真值做兜底脱敏，让模型清楚看到自己刚写了什么。 */
    @Override
    public AgentRun.ToolCall forHistory(AgentRun.ToolCall call) {
        String raw = call.arguments();
        if (raw == null || raw.isBlank()) {
            return call;
        }
        try {
            var args = new LinkedHashMap<>(ToolInput.parse(raw));
            boolean changed = false;
            if (args.get("text") instanceof String value) {
                String clean = redactSecrets(value);
                if (!clean.equals(value)) {
                    args.put("text", clean);
                    changed = true;
                }
            }
            String serialized = changed ? JSON.writeValueAsString(args) : raw;
            String redacted = redactSecrets(serialized);
            return redacted.equals(raw) ? call : new AgentRun.ToolCall(call.id(), call.name(), redacted);
        } catch (ToolInput.BadArguments | UncheckedIOException e) {
            return new AgentRun.ToolCall(call.id(), call.name(), "{}");
        }
    }

    @Override
    public ToolOutcome run(ToolInput input) {
        AgentRun.ToolCall call = input.call();
        String action = input.text("action");
        if (action == null || !INPUTS.contains(action) && !action.equals("open") && !action.equals("observe")) {
            return ToolOutcome.rejected(call, "未执行，请指定有效的桌面动作。");
        }
        if (connection == null) {
            return pause(call, "未执行，请从 JobApply macOS App 启动本机操作。");
        }
        if (INPUTS.contains(action) || input.args().containsKey("frame")) {
            if (frame == null || !frame.equals(input.text("frame"))) {
                return ToolOutcome.rejected(call, "未执行，请先用 open 或 observe 观察目标应用，使用这次运行的最新 frame。");
            }
        }
        if (input.args().containsKey("submit")) {
            return ToolOutcome.rejected(call, "未执行，最终提交由用户完成。");
        }
        if ("type".equals(action)) {
            String text = input.args().get("text") instanceof String value ? value : "";
            if (text.isEmpty() || PLACEHOLDER.matcher(text).find() || sensitive(text)) {
                return ToolOutcome.rejected(call, "未执行，桌面只接受非空的普通文字，敏感信息交给用户填写。");
            }
        }
        var request = new LinkedHashMap<>(input.args());
        request.put("run", runId);
        request.put("words", BrowserToolPolicy.visualWords());
        frame = null;
        try {
            return receipt(call, connection.exchange(request, stop));
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return pause(call, "结果未知，桌面操作已中断。请检查窗口后继续。");
        } catch (IOException | IllegalArgumentException e) {
            // 不把连接内容或解析异常带进记录。动作可能已经发出，不能自动重试。
            return pause(call, "结果未知，未收到有效的本机操作回执。请检查窗口和 macOS App 后继续。");
        }
    }

    private ToolOutcome receipt(AgentRun.ToolCall call, Map<String, Object> reply) {
        String status = String.valueOf(reply.get("status"));
        String prefix = switch (status) {
            case "done" -> "已完成";
            case "partial" -> "部分完成";
            case "skipped" -> "未执行";
            default -> "结果未知";
        };
        String text = ToolInput.text(reply.get("text"));
        String ax = ToolInput.text(reply.get("ax"));
        String image = ToolInput.text(reply.get("image"));
        String inspection = reply.get("inspection") instanceof String s ? s : null;
        if (text == null
                || sensitive(text + "\n" + (ax == null ? "" : ax) + "\n" + (inspection == null ? "" : inspection))) {
            return pause(call, prefix + "，窗口可能含有敏感内容，已隐藏本次观察。请接管并确认窗口后继续。");
        }
        String summary = prefix + "，" + text;
        boolean handoff = Boolean.TRUE.equals(reply.get("takeover"));
        if (handoff && status.equals("done")) {
            return ToolOutcome.done(call, summary).ending(new Ending.Waiting(summary));
        }
        if (handoff || !status.equals("done") && !status.equals("skipped")) {
            return pause(call, summary);
        }
        if (status.equals("skipped")) {
            return ToolOutcome.rejected(call, summary);
        }
        frame = ToolInput.text(reply.get("frame"));
        ToolOutcome outcome = ToolOutcome.done(call, ax == null ? summary : summary + "\n" + ax);
        return image == null ? outcome : outcome.withImage(Base64.getDecoder().decode(image));
    }

    private static ToolOutcome pause(AgentRun.ToolCall call, String message) {
        return ToolOutcome.failed(call, message).ending(new Ending.Waiting(message));
    }

    /** 仅在本机内存核对可见文本。命中显式凭证、C 级真值或本机密钥真值时连同图片一起丢弃，避免只遮文字却泄露像素。 */
    private boolean sensitive(String text) {
        if (CREDENTIAL.matcher(text).find() || FieldClassGuard.withoutClassC(text).removed() > 0) {
            return true;
        }
        if (layout == null) {
            return false;
        }
        try {
            return !text.equals(SnapshotRedactor.withoutValues(text, new PersonalEnv(layout).values()))
                    || !text.equals(SnapshotRedactor.withoutValues(text, new EnvFile(layout.envFile()).entries()));
        } catch (UncheckedIOException e) {
            return true;
        }
    }

    private String redactSecrets(String text) {
        if (text == null || text.isEmpty() || layout == null) {
            return text;
        }
        String withoutPersonal = SnapshotRedactor.withoutValues(text, new PersonalEnv(layout).values());
        return SnapshotRedactor.withoutValues(withoutPersonal, new EnvFile(layout.envFile()).entries());
    }
}
