package jobapply.tools;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.BooleanSupplier;
import java.util.function.Function;
import jobapply.harness.policies.BrowserToolPolicy;
import org.springframework.core.io.ClassPathResource;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** 同一 Chrome 目标页的键鼠、表单和文件输入。只有固定脚本可请求下一步动作，字段值总是作为数据传入。 */
final class ChromeInput {

    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final TypeReference<Map<String, Object>> OBJECT = new TypeReference<>() {};
    private static final String FORM_GROUP = "jobapply-form";
    private static final String INPUT = script("input.js");
    private static final String INSPECT = script("chrome-inspect.js");
    private final CdpSession session;

    static String script(String name) {
        try {
            return new ClassPathResource("browser/" + name).getContentAsString(StandardCharsets.UTF_8).strip();
        } catch (IOException e) {
            throw new UncheckedIOException("读取 Chrome 页面脚本失败：" + name, e);
        }
    }

    ChromeInput(CdpSession session) {
        this.session = session;
    }

    boolean act(String tool, Map<String, Object> args, BooleanSupplier stop) {
        check(stop);
        String ref = (String) args.get("target");
        switch (tool) {
            case BrowserToolPolicy.CLICK -> run(ref, Map.of("action", "click"), null, stop);
            case BrowserToolPolicy.TYPE -> run(ref, Map.of("action", "textbox", "slowly", Boolean.TRUE.equals(args.get("slowly"))),
                    (String) args.get("text"), stop);
            case BrowserToolPolicy.FILL_FORM -> {
                for (Object item : (List<?>) args.get("fields")) {
                    Map<?, ?> field = (Map<?, ?>) item;
                    String target = (String) field.get("target");
                    if (!(field.get("value") instanceof String value)) {
                        throw new BrowserException.ToolFailed("填写字段需要字符串 value");
                    }
                    String type = String.valueOf(field.get("type"));
                    switch (type) {
                        case "textbox" -> run(target, Map.of("action", type), value, stop);
                        case "combobox" -> run(target, Map.of("action", "select", "values", List.of(value)), null, stop);
                        case "radio", "checkbox", "slider" ->
                                run(target, Map.of("action", type, "value", value), null, stop);
                        default -> throw new BrowserException.ToolFailed("不支持的表单控件类型");
                    }
                }
            }
            case BrowserToolPolicy.SELECT_OPTION -> {
                return run(ref, Map.of("action", "select", "values", args.get("values")), null, stop);
            }
            case BrowserToolPolicy.SET_DATE -> {
                return run(ref, Map.of("action", "date", "date", args.get("date")), null, stop);
            }
            case BrowserToolPolicy.PRESS_KEY -> key((String) args.get("key"));
            case BrowserToolPolicy.FILE_UPLOAD -> upload(ref, strings(args.get("paths")), stop);
            default -> throw new BrowserException.ToolFailed("未知 Chrome 操作");
        }
        return false;
    }

    Map<String, Map<String, Object>> inspect(List<String> refs) {
        Map<String, Map<String, Object>> found = new LinkedHashMap<>();
        for (String ref : refs) {
            JsonNode info = withNode(ref, id -> invoke(id, INSPECT, true, false).path("value"));
            if (info.isObject()) found.put(ref, JSON.convertValue(info, OBJECT));
        }
        return found;
    }

    /** 预检通过的路径只交给 Chrome。未指定目标时只接收这个标签页最近打开的选择框。 */
    private void upload(String ref, List<String> files, BooleanSupplier stop) {
        if (ref == null) {
            Integer chooser = session.fileChooser();
            if (chooser == null) throw new BrowserException.ToolFailed("当前页面没有待处理的文件选择框");
            if (!files.isEmpty()) {
                session.call("DOM.setFileInputFiles", Map.of("backendNodeId", chooser, "files", files));
            }
        } else {
            withNode(ref, id -> {
                JsonNode file = invoke(id, INSPECT, false, true);
                if (!file.hasNonNull("objectId")) {
                    throw new BrowserException.ToolFailed("目标附近找不到唯一可用的文件输入框，请先点上传入口");
                }
                check(stop);
                return session.call("DOM.setFileInputFiles",
                        Map.of("objectId", file.path("objectId").asString(), "files", files));
            });
        }
        session.clearFileChooser();
    }

    /** 视觉操作在 ChromeVision 中已核对焦点、字段级别和当前帧。只插入文字，不产生回车或空格按键。 */
    void type(String text) {
        session.call("Input.insertText", Map.of("text", text));
    }

    void key(String key) {
        BrowserToolPolicy.check(BrowserToolPolicy.PRESS_KEY, key == null ? Map.of() : Map.of("key", key),
                BrowserToolPolicy.Context.model(null, null, null));
        Map<String, Object> shortcut = shortcut(key);
        if (shortcut != null) {
            press(shortcut);
            return;
        }
        String code = "Shift+Tab".equals(key) ? "Tab" : key;
        int vk = switch (code) {
            case "Backspace" -> 8;
            case "Tab" -> 9;
            case "Escape" -> 27;
            case "PageUp" -> 33;
            case "PageDown" -> 34;
            case "End" -> 35;
            case "Home" -> 36;
            case "ArrowLeft" -> 37;
            case "ArrowUp" -> 38;
            case "ArrowRight" -> 39;
            case "ArrowDown" -> 40;
            case "Delete" -> 46;
            default -> throw blocked();
        };
        press(Map.of("key", code, "code", code, "windowsVirtualKeyCode", vk,
                "modifiers", "Shift+Tab".equals(key) ? 8 : 0));
    }

    /**
     * 解析常用编辑快捷键（Cmd/Meta/Ctrl + A/C/X/V/Z 与 +Shift+Z，大小写兼容）。
     * macOS Chrome 下通过 CDP 附带 Blink commands 数组，确保编辑快捷键真正生效。
     */
    private static Map<String, Object> shortcut(String key) {
        if (key == null || !key.contains("+")) {
            return null;
        }
        String[] parts = key.split("\\+", -1);
        if (parts.length < 2 || parts.length > 3) {
            return null;
        }
        int modifiers = 0;
        boolean shift = false;
        boolean primary = false;
        for (int i = 0; i < parts.length - 1; i++) {
            switch (parts[i].toLowerCase(Locale.ROOT)) {
                case "cmd", "meta" -> {
                    if (primary) return null;
                    primary = true;
                    modifiers |= 4;
                }
                case "ctrl" -> {
                    if (primary) return null;
                    primary = true;
                    modifiers |= 2;
                }
                case "shift" -> {
                    if (shift) return null;
                    shift = true;
                    modifiers |= 8;
                }
                default -> {
                    return null;
                }
            }
        }
        if (!primary) {
            return null;
        }
        String letter = parts[parts.length - 1].toUpperCase(Locale.ROOT);
        if (shift && !"Z".equals(letter)) {
            return null;
        }
        int vk;
        String command;
        switch (letter) {
            case "A" -> {
                vk = 65;
                command = "selectAll";
            }
            case "C" -> {
                vk = 67;
                command = "copy";
            }
            case "X" -> {
                vk = 88;
                command = "cut";
            }
            case "V" -> {
                vk = 86;
                command = "paste";
            }
            case "Z" -> {
                vk = 90;
                command = shift ? "redo" : "undo";
            }
            default -> {
                return null;
            }
        }
        Map<String, Object> params = new LinkedHashMap<>();
        params.put("key", shift ? letter : letter.toLowerCase(Locale.ROOT));
        params.put("code", "Key" + letter);
        params.put("windowsVirtualKeyCode", vk);
        params.put("modifiers", modifiers);
        params.put("commands", List.of(command));
        return params;
    }

    private void press(Map<String, Object> keys) {
        Map<String, Object> event = new LinkedHashMap<>(keys);
        event.put("type", keys.containsKey("text") ? "keyDown" : "rawKeyDown");
        try {
            session.call("Input.dispatchKeyEvent", event);
        } finally {
            event.remove("text");
            event.remove("commands");
            event.put("type", "keyUp");
            session.call("Input.dispatchKeyEvent", event);
        }
    }

    /** 批量填表与下拉过滤都先由固定函数选中目标内容。逐字输入时每次核对焦点，避免后半段写到别的字段。 */
    private void replace(String handle, String text, boolean slowly, BooleanSupplier stop) {
        if (!slowly || text.isEmpty()) {
            allowed(handle, stop);
            if (text.isEmpty()) key("Backspace");
            else type(text);
            return;
        }
        text.codePoints().forEachOrdered(cp -> {
            allowed(handle, stop);
            String s = Character.toString(cp);
            if (Character.isWhitespace(cp) || Character.isISOControl(cp)) type(s);
            else press(Map.of("key", s, "text", s));
        });
    }

    /** 结构化辅助只操作单个控件，跨步骤的自绘面板交给模型看图处理。 */
    private boolean run(String ref, Map<String, Object> args, String text, BooleanSupplier stop) {
        check(stop);
        return withNode(ref, id -> {
            String handle = invoke(id, INPUT, false, args, BrowserToolPolicy.visualWords()).path("objectId").asString("");
            if (handle.isEmpty()) throw blocked();
            check(stop);
            JsonNode step = invoke(handle, "function(){return this.prepare()}", true).path("value");
            return switch (step.path("kind").asString("")) {
                case "tap" -> {
                    tap(handle, step.path("x").asDouble(), step.path("y").asDouble(), stop);
                    if ("click".equals(args.get("action"))) yield false;
                    boolean checked = invoke(handle, "function(){return this.checked()}", true).path("value").asBoolean();
                    boolean expected = !"false".equals(args.get("value"));
                    if (checked != expected) {
                        throw new BrowserException.ToolFailed("选中状态与预期不一致，请看图核对");
                    }
                    yield true;
                }
                case "replace" -> {
                    replace(handle, text, Boolean.TRUE.equals(args.get("slowly")), stop);
                    yield false;
                }
                case "done" -> step.path("verified").asBoolean(false);
                case "visual" -> throw new BrowserException.ToolFailed("自绘面板请用 computer_use 看图操作，逐步核对。");
                case "incomplete" -> throw new BrowserException.ToolFailed("日期精度不足，请确认缺少的月份或日期。",
                        List.of(), ((String) args.get("date")).contains("-"));
                case "invalid" -> throw new BrowserException.ToolFailed("日期无效，未修改。");
                case "options" -> {
                    List<String> options = step.path("options").valueStream().map(JsonNode::asString).toList();
                    throw new BrowserException.ToolFailed("未找到唯一选项，请核对：" + String.join("、", options), options, false);
                }
                default -> throw blocked();
            };
        });
    }

    private void tap(String handle, double x, double y, BooleanSupplier stop) {
        session.call("Input.dispatchMouseEvent", Map.of("type", "mouseMoved", "x", x, "y", y));
        allowed(handle, stop);
        session.call("Input.dispatchMouseEvent", Map.of("type", "mousePressed", "x", x, "y", y,
                "button", "left", "buttons", 1, "clickCount", 1));
        session.call("Input.dispatchMouseEvent", Map.of("type", "mouseReleased", "x", x, "y", y,
                "button", "left", "buttons", 0, "clickCount", 1));
    }

    private void allowed(String handle, BooleanSupplier stop) {
        if (!invoke(handle, "function(){return this.allowed()}", true).path("value").asBoolean(false)) throw blocked();
        check(stop);
    }

    private static void check(BooleanSupplier stop) {
        if (stop.getAsBoolean() || Thread.currentThread().isInterrupted()) {
            throw new BrowserException.ToolFailed("已停止操作，继续前请重新观察当前页面");
        }
    }

    private static BrowserException.ToolFailed blocked() {
        return new BrowserException.ToolFailed("目标已变化、被遮挡或可能触发提交，请重新观察");
    }

    /** 节点只在本轮存在，派生的远程对象继承同一个组，不跨动作缓存。 */
    private <T> T withNode(String ref, Function<String, T> use) {
        if (ref == null || !ref.matches("e[0-9]+")) throw blocked();
        int backend;
        try {
            backend = Integer.parseInt(ref.substring(1));
        } catch (NumberFormatException e) {
            throw blocked();
        }
        JsonNode object = session.call("DOM.resolveNode", Map.of("backendNodeId", backend, "objectGroup", FORM_GROUP))
                .path("object");
        if (!object.hasNonNull("objectId")) throw blocked();
        try {
            return use.apply(object.path("objectId").asString());
        } finally {
            // 原生弹框会阻塞脚本命令。下一次表单操作会连同上一轮的对象一起释放。
            if (!session.dialogOpen()) {
                try {
                    session.call("Runtime.releaseObjectGroup", Map.of("objectGroup", FORM_GROUP));
                } catch (BrowserException | BrowserSession.TabLost ignored) {
                    // 清理阶段失败不覆盖主异常（例如页面已跳转或标签页已关闭）。
                }
            }
        }
    }

    private JsonNode invoke(String objectId, String script, boolean byValue, Object... args) {
        var arguments = Arrays.stream(args).map(v -> Map.of("value", v)).toList();
        JsonNode result = session.call("Runtime.callFunctionOn", Map.of("objectId", objectId,
                "functionDeclaration", script, "arguments", arguments, "returnByValue", byValue,
                "awaitPromise", true, "userGesture", true));
        if (result.has("exceptionDetails")) throw blocked();
        return result.path("result");
    }

    private static List<String> strings(Object value) {
        return value instanceof List<?> list ? list.stream().map(String::valueOf).toList() : List.of();
    }
}
