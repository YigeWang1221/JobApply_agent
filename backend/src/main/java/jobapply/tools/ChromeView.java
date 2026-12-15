package jobapply.tools;

import java.util.ArrayDeque;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.regex.PatternSyntaxException;
import java.util.stream.Collectors;
import jobapply.harness.policies.FieldClassGuard;
import jobapply.harness.policies.SnapshotRedactor;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** 直接读取目标标签页的无障碍树。结构供定位、提交检查和字段读回，画面由同一标签页单独采集。 */
final class ChromeView {

    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final Set<String> STATES = Set.of("disabled", "readonly", "required", "focused", "checked",
            "selected", "pressed", "expanded", "multiline", "invalid");
    private static final Set<String> LEAF_ROLES = Set.of("textbox", "searchbox", "spinbutton", "button", "link", "option");
    private static final Pattern CREDENTIALS = Pattern.compile("://[^/?#\\s]+@");
    private static final Pattern PRIVATE_QUERY = Pattern.compile(
            "(?i)([?&#](?:api[_-]?key|access[_-]?token|refresh[_-]?token|id[_-]?token|client[_-]?secret|password|passwd|secret)=)[^&#]*");
    private static final Pattern PRIVATE_INPUT = Pattern.compile(
            "(?i)密码|口令|验证码|密钥|password|passcode|one.time.code|api[ _-]?key|access[ _-]?token");

    private ChromeView() {
    }

    static PageSnapshot snapshot(CdpSession session) {
        JsonNode info = session.targetInfo();
        if (session.dialogOpen()) {
            // 模态确认框可能阻塞页面命令。只报告状态，不读弹框正文，也不代替用户确认。
            return page(info, null, "dialog with message，需用户处理");
        }
        JsonNode nodes = session.call("Accessibility.getFullAXTree", Map.of()).path("nodes");
        return page(info, nodes, session.fileChooser() == null ? "" : "[File chooser]");
    }

    static PageSnapshot page(JsonNode info, JsonNode nodes, String modal) {
        String url = info.path("url").asString("");
        if (url.isBlank()) {
            throw new BrowserException.ToolFailed("无法确认标签页网址，请重新观察。");
        }
        String title = FieldClassGuard.withoutClassC(info.path("title").asString("")).text();
        return new PageSnapshot(publicUrl(url), title, nodes == null ? "" : render(nodes), modal);
    }

    /** AX 的 nodeId 只用于本次遍历。模型拿到的 ref 始终来自实际 DOM 元素，可直接用 DOM.resolveNode 重新定位。 */
    private static String render(JsonNode nodes) {
        if (!nodes.isArray() || nodes.isEmpty()) {
            throw new BrowserException.ToolFailed("Chrome 暂未返回页面结构，请重新观察。");
        }
        record Visit(String id, int depth) {
        }
        Map<String, JsonNode> byId = new HashMap<>();
        String root = nodes.get(0).path("nodeId").asString("");
        for (JsonNode node : nodes) {
            String id = node.path("nodeId").asString("");
            byId.put(id, node);
            if ("RootWebArea".equals(value(node, "role")) && !node.has("parentId")) {
                root = id;
            }
        }
        var pending = new ArrayDeque<Visit>();
        pending.push(new Visit(root, 0));
        StringBuilder out = new StringBuilder();
        while (!pending.isEmpty()) {
            Visit visit = pending.pop();
            JsonNode node = byId.remove(visit.id());
            if (node == null) {
                continue;
            }
            String role = role(value(node, "role"));
            String name = value(node, "name");
            int depth = visit.depth();
            // 无语义包装只略过本层。保留具名分组、对话框和正文，供祖先字段分级和确认按钮判断使用。
            if (!node.path("ignored").asBoolean(false) && !role.isEmpty()
                    && !(role.equals("generic") && name.isBlank() && !focusable(node))) {
                if (role.equals("text") || role.equals("document")) {
                    name = FieldClassGuard.withoutClassC(name).text();
                }
                if (role.equals("text")) {
                    if (!name.isBlank()) {
                        out.append("  ".repeat(depth)).append("- text: ").append(quoted(name)).append('\n');
                    }
                    continue;
                }
                append(out, node, depth++, role, name);
                // 输入框常把内容重复为子文本。按钮和链接的内部图标也不能绕过按钮名成为单独的点击目标。
                if (LEAF_ROLES.contains(role)) {
                    continue;
                }
            }
            JsonNode children = node.path("childIds");
            for (int i = children.size() - 1; i >= 0; i--) {
                pending.push(new Visit(children.get(i).asString(""), depth));
            }
        }
        return out.toString().stripTrailing();
    }

    private static String role(String raw) {
        return switch (raw.toLowerCase(Locale.ROOT)) {
            case "none", "inlinetextbox", "linebreak", "presentation" -> "";
            case "rootwebarea", "webarea" -> "document";
            case "statictext" -> "text";
            case "comboboxselect", "textfieldwithcombobox" -> "combobox";
            case "menulistpopup" -> "listbox";
            case "menulistoption", "listboxoption" -> "option";
            case "date", "datetime", "time", "inputtime" -> "textbox";
            case "togglebutton", "popupbutton" -> "button";
            default -> raw.toLowerCase(Locale.ROOT);
        };
    }

    private static boolean focusable(JsonNode node) {
        for (JsonNode property : node.path("properties")) {
            if (property.path("name").asString("").equals("focusable") && value(property, "value").equals("true")) {
                return true;
            }
        }
        return false;
    }

    private static void append(StringBuilder out, JsonNode node, int depth, String role, String name) {
        String indent = "  ".repeat(depth);
        out.append(indent).append("- ").append(role);
        if (!name.isBlank()) {
            out.append(' ').append(quoted(name));
        }
        String url = "";
        for (JsonNode property : node.path("properties")) {
            String key = property.path("name").asString("");
            String value = value(property, "value");
            if (STATES.contains(key) && value.equals("true")) {
                out.append(" [").append(key).append(']');
            } else if (key.equals("checked") && value.equals("mixed")) {
                out.append(" [checked=mixed]");
            } else if (key.equals("url") && role.equals("link") && (value.startsWith("https://") || value.startsWith("http://"))) {
                url = publicUrl(value);
            }
        }
        int backendId = node.path("backendDOMNodeId").asInt(0);
        if (backendId > 0 && !role.equals("document")) {
            out.append(" [ref=e").append(backendId).append(']');
        }
        String current = value(node, "value");
        if (!current.isEmpty()) {
            out.append(": ").append(PRIVATE_INPUT.matcher(name).find() ? FieldClassGuard.REMOVED : quoted(current));
        }
        out.append('\n');
        if (!url.isEmpty()) {
            out.append(indent).append("  - /url: ").append(url).append('\n');
        }
    }

    private static String publicUrl(String url) {
        String address = CREDENTIALS.matcher(url).replaceFirst("://");
        return PRIVATE_QUERY.matcher(address).replaceAll("$1[已隐藏]");
    }

    private static String value(JsonNode node, String key) {
        return node.path(key).path("value").asString("");
    }

    private static String quoted(String value) {
        return JSON.writeValueAsString(value).replace("[ref=", "\\u005bref=");
    }

    /** 先整页遮值再取匹配行，避免丢失祖先分组后把敏感字段当作普通文字。 */
    static String find(PageSnapshot page, Map<String, Object> args) {
        String text = ToolInput.text(args.get("text"));
        String regex = ToolInput.text(args.get("regex"));
        if (text == null && regex == null) {
            throw new BrowserException.ToolFailed("查找时请提供 text 或 regex。");
        }
        try {
            Pattern query = regex == null ? Pattern.compile(text, Pattern.LITERAL | Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE)
                    : Pattern.compile(regex);
            String matches = SnapshotRedactor.redact(page.snapshot()).lines().filter(query.asPredicate())
                    .map(String::strip).collect(Collectors.joining("\n"));
            return matches.isEmpty() ? "No matches" : matches;
        } catch (PatternSyntaxException e) {
            throw new BrowserException.ToolFailed("查找用的正则表达式格式不正确。");
        }
    }
}
