package jobapply.tools;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import jobapply.harness.policies.BrowserToolPolicy;
import jobapply.harness.policies.FieldIntent;
import jobapply.harness.policies.SubmitGuard;
import org.springframework.ai.tool.definition.ToolDefinition;
import tools.jackson.core.JacksonException;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

/**
 * Chrome 工具的模型定义和参数翻译。{@link BrowserFillTools} 提供 Computer Use 和结构化辅助，
 * {@link BrowserReadTools} 只使用只读子集，标签页由 {@link BrowserSession} 管理。
 * {@link #translate} 将字段来源、报告信息和点击意图与执行参数分开，并将允许上传的文件编号换成路径。
 */
public final class BrowserTools {

    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final TypeReference<Map<String, Object>> MAP = new TypeReference<>() {
    };

    /** 由 {@link BrowserSession#tabs} 和 {@link BrowserSession#select} 列出和选择标签页。 */
    public static final String TABS = BrowserToolPolicy.TABS;

    /** 文件上传的参数：文件编号。 */
    public static final String FILES = "files";

    /** 只读的工具。 */
    public static final Set<String> READ_ONLY = Set.of(BrowserToolPolicy.SNAPSHOT, BrowserToolPolicy.FIND);

    private static final String FIELD_SCHEMA = """
            "fact":{"type":"string","description":"%s: the profile key or answer id (ans-NNN) the value comes from; resume if taken from the resume text (read_resume); cover_letter for a cover letter you wrote; none if you inferred it"},\
            "confidence":{"type":"string","enum":["high","medium","low"],"description":"Optional"},\
            "language":{"type":"string","enum":["zh","en"],\
            "description":"Optional: use the value in this language instead of the page language"},\
            "field":{"type":"string","description":"Optional: the id of this field in the application state; the system records the result there"}""";
    private static final String FIELD_EXTRA = FIELD_SCHEMA.formatted("Optional");

    private static final String TARGET = """
            "target":{"type":"string","description":"ref from the latest snapshot, e.g. e12"},\
            "element":{"type":"string","description":"Human-readable element description"}""";

    private static final List<ToolDefinition> DEFINITIONS = List.of(
            definition(BrowserToolPolicy.VISUAL,
                    "Pure-visual control on this job's Chrome tab. Prefer action='batch' with actions[] to perform "
                            + "multiple visible steps in one turn (e.g. click+type across several boxes on the same screen, "
                            + "ending with one fresh screenshot). Use action='overview' to see the whole long form with a "
                            + "scrollY ruler, then action='scroll_to' (scrollY or ratio) to jump directly to a section. "
                            + "Single actions (observe, move, click, double_click, drag, scroll, type, key) are also "
                            + "supported. Coordinates (x, y, toX, toY) and crop use the current viewport image pixel "
                            + "coordinates from top-left (requires latest frame). Never submit; never put {KEY} here.",
                    """
                    {"type":"object","properties":{
                      "action":{"type":"string","enum":["observe","overview","scroll_to","batch","move","click","double_click","drag","scroll","type","key"]},
                      "actions":{"type":"array","minItems":1,"maxItems":20,"description":"For action=batch: ordered sub-actions executed sequentially before one final screenshot.",
                        "items":{"type":"object","properties":{
                          "action":{"type":"string","enum":["move","click","double_click","drag","scroll","type","key","wait"]},
                          "x":{"type":"integer"},"y":{"type":"integer"},
                          "toX":{"type":"integer"},"toY":{"type":"integer"},
                          "deltaX":{"type":"integer"},"deltaY":{"type":"integer"},
                          "text":{"type":"string"},
                          "key":{"type":"string","enum":["Tab","Shift+Tab","ArrowUp","ArrowDown","ArrowLeft","ArrowRight",
                            "Escape","Backspace","Delete","Home","End","PageUp","PageDown",
                            "Cmd+A","Cmd+C","Cmd+X","Cmd+V","Cmd+Z","Cmd+Shift+Z",
                            "Ctrl+A","Ctrl+C","Ctrl+X","Ctrl+V","Ctrl+Z","Ctrl+Shift+Z"]},
                          "ms":{"type":"integer","minimum":50,"maximum":3000,"description":"For wait sub-action"}
                        },"required":["action"]}},
                      "scrollY":{"type":"integer","minimum":0,"description":"For action=scroll_to: target vertical CSS pixel offset from overview ruler."},
                      "ratio":{"type":"number","minimum":0,"maximum":1,"description":"For action=scroll_to: target vertical scroll ratio (0=top, 1=bottom)."},
                      "text":{"type":"string","description":"Plain text to insert for type (multiline supported)."},
                      "key":{"type":"string","enum":["Tab","Shift+Tab","ArrowUp","ArrowDown","ArrowLeft","ArrowRight",
                        "Escape","Backspace","Delete","Home","End","PageUp","PageDown",
                        "Cmd+A","Cmd+C","Cmd+X","Cmd+V","Cmd+Z","Cmd+Shift+Z",
                        "Ctrl+A","Ctrl+C","Ctrl+X","Ctrl+V","Ctrl+Z","Ctrl+Shift+Z"]},
                      "frame":{"type":"string"},"x":{"type":"integer"},"y":{"type":"integer"},
                      "toX":{"type":"integer"},"toY":{"type":"integer"},
                      "deltaX":{"type":"integer"},"deltaY":{"type":"integer"},
                      "crop":{"type":"object","description":"Region to return, in the current image's pixel coordinates (same coordinate space as x and y).",
                        "properties":{"x":{"type":"integer"},"y":{"type":"integer"},
                          "width":{"type":"integer"},"height":{"type":"integer"}},
                        "required":["x","y","width","height"]},
                      %s,"value":{"type":"string","description":"Optional: expected value for verification only."},%s
                    },"required":["action"]}""".formatted(TARGET, FIELD_EXTRA)),
            definition(BrowserToolPolicy.SNAPSHOT,
                    "Read the current page as an accessibility snapshot. Use it when the page may have changed without a "
                            + "write (e.g. after waiting) or the last snapshot was omitted. Refs in the latest snapshot are "
                            + "the only valid targets.",
                    """
                    {"type":"object","properties":{}}"""),
            definition(BrowserToolPolicy.FIND,
                    "Find elements on the current page by visible text or regex, e.g. the options of a long dropdown or an "
                            + "error message. Read-only; cheaper than reading the whole page again.",
                    """
                    {"type":"object","properties":{"text":{"type":"string"},"regex":{"type":"string"}}}"""),
            definition(BrowserToolPolicy.NAVIGATE,
                    "Navigate the job tab to a URL on the same site as the job posting (e.g. back to the posting or to the "
                            + "application form link shown on the page). Other sites are rejected.",
                    """
                    {"type":"object","properties":{"url":{"type":"string"}},"required":["url"]}"""),
            definition(BrowserToolPolicy.CLICK,
                    "Click a button, link, tab, dropdown or option. Buttons whose name looks like submitting "
                            + "(Submit, Apply, Send, 提交, 投递, 申请...) are rejected: the user clicks those. So is a "
                            + "Confirm / OK / 确定 / 确认 inside a dialog that asks whether to submit or send the application. "
                            + "For Next / Continue / Save / Confirm buttons, judge from the page context whether it is safe "
                            + "to click; if it looks like the final step that submits the application, ask the user first via ask_user.",
                    """
                    {"type":"object","properties":{%s,\
                    "purpose":{"type":"string","enum":["next_step","save_draft","confirm","open_control","unsure"]},\
                    "evidence":{"type":"string","description":"Optional note, e.g. progress shows step 2 of 4"}},\
                    "required":["target"]}""".formatted(TARGET)),
            definition(BrowserToolPolicy.TYPE,
                    "Type text into one editable field (replaces its content). Use it for one field, rich text areas and "
                            + "autocomplete inputs (then wait for suggestions and click one). Never presses Enter.",
                    """
                    {"type":"object","properties":{%s,"text":{"type":"string"},\
                    "slowly":{"type":"boolean","description":"Optional: press the keys one by one instead of pasting the text; \
                    for autocomplete inputs that only react to key presses. Slower."},%s},\
                    "required":["target","text"]}""".formatted(TARGET, FIELD_EXTRA)),
            definition(BrowserToolPolicy.FILL_FORM,
                    "Fill several fields at once: text boxes, checkboxes, radios, native comboboxes. Prefer this to fill "
                            + "everything you are sure about on the current page in one call. Read-only boxes (date and "
                            + "dropdown widgets) and custom dropdowns are skipped and listed in the result: use "
                            + "browser_select_option for dropdowns and browser_set_date for dates.",
                    """
                    {"type":"object","properties":{"fields":{"type":"array","minItems":1,"items":{"type":"object",\
                    "properties":{"target":{"type":"string"},"name":{"type":"string"},\
                    "type":{"type":"string","enum":["textbox","checkbox","radio","combobox","slider"]},\
                    "value":{"type":"string"},%s},\
                    "required":["target","name","type","value"]}}},\
                    "required":["fields"]}""".formatted(FIELD_EXTRA)),
            definition(BrowserToolPolicy.SELECT_OPTION,
                    "Choose an item in any dropdown in one call: native select, custom dropdown (also an unnamed combobox "
                            + "or a read-only box that opens a list), searchable dropdown, cascader. target is the box you "
                            + "would click to open it. The system opens it, scrolls (including a real mouse wheel for "
                            + "virtual lists) / filters the list, clicks the item and reads the box back. For a cascader "
                            + "give one value per level, e.g. [\"广东\", \"深圳\"]; if the profile only has the leaf, include "
                            + "parent categories you can infer. If the call selected a prefix and another column opened, "
                            + "add the next level from the returned option text and call again, or click it in the new "
                            + "snapshot. If nothing or several items match, nothing is clicked and the visible options of "
                            + "that level are returned: pick the exact text; if they are parent categories, choose the "
                            + "belonging parent; if they mean the same thing in different wording, pick that wording; only "
                            + "ask the user when none belongs or means the same.",
                    """
                    {"type":"object","properties":{%s,"values":{"type":"array","minItems":1,"items":{"type":"string"},\
                    "description":"Option text; one per level for a cascader"},\
                    "search":{"type":"boolean","description":"Optional: type the first value into the box first (remote \
                    search, e.g. school or city lookups)"},%s},\
                    "required":["target","values"]}""".formatted(TARGET, FIELD_EXTRA)),
            definition(BrowserToolPolicy.SET_DATE,
                    "Set a date field in one call: native date / month input, a box you can type into, a calendar grid "
                            + "(header year/month <select>, clickable year/month labels, or only prev/next arrows), or a "
                            + "wheel-style multi-column panel. target is the date box. The system types it in the box's "
                            + "format or picks it on the panel (year/month tables, header dropdowns, consecutive arrow "
                            + "paging, or scrolling wheel columns) and reads the value back. Give only as much as the field "
                            + "needs: YYYY-MM for a month field, YYYY for a year field.",
                    """
                    {"type":"object","properties":{%s,\
                    "date":{"type":"string","description":"YYYY-MM-DD, YYYY-MM or YYYY"},%s},\
                    "required":["target","date"]}""".formatted(TARGET, FIELD_EXTRA)),
            definition(BrowserToolPolicy.FILE_UPLOAD,
                    "Upload files. Pass file numbers from the available files. With target (the ref of the upload "
                            + "button or upload area, e.g. 选择文件 / 上传简历): the system sets the files directly on that "
                            + "control's file input, no click and no file chooser needed; this works even when the button "
                            + "is covered or clicking it times out. Prefer this. Without target: answers a file chooser "
                            + "that a click already opened (the snapshot shows [File chooser]); omit files to cancel it.",
                    """
                    {"type":"object","properties":{%s,"files":{"type":"array","items":{"type":"integer","minimum":1}}}}""".formatted(TARGET)),
            definition(BrowserToolPolicy.PRESS_KEY,
                    "Press a navigation key (Tab, arrows, Escape, Backspace, Delete, Home, End, PageUp, PageDown).",
                    """
                    {"type":"object","properties":{"key":{"type":"string"}},"required":["key"]}"""),
            definition(BrowserToolPolicy.WAIT_FOR,
                    "Wait for text to appear or disappear (e.g. upload finished, suggestions loaded), or for up to 10 "
                            + "seconds. Returns without a new snapshot; read the page afterwards if needed.",
                    """
                    {"type":"object","properties":{"time":{"type":"number","maximum":10},\
                    "text":{"type":"string"},"textGone":{"type":"string"}}}"""));

    /**
     * 一次模型调用翻译后的结果。
     *
     * @param tool        模型调用的工具名
     * @param args        发给 Chrome 执行端的参数（多出来的参数已去掉，文件编号已换成路径）
     * @param fields      写字段时每个字段的 {@link FieldIntent}，按顺序；不是写字段时为空
     * @param click       点击时的 {@link SubmitGuard.ClickIntent}；不是点击时为 null
     * @param fileNumbers 上传时模型给的文件编号；不是上传时为空
     */
    public record Call(String tool, Map<String, Object> args, List<FieldIntent> fields,
                       SubmitGuard.ClickIntent click, List<Integer> fileNumbers) {

        public Call {
            args = args == null ? Map.of() : args;
            fields = fields == null ? List.of() : List.copyOf(fields);
            fileNumbers = fileNumbers == null ? List.of() : List.copyOf(fileNumbers);
        }

        /** 会改变页面的调用（快照、查找、纯视觉观察/概览以外的）。 */
        public boolean write() {
            return !READ_ONLY.contains(tool) && !BrowserToolPolicy.WAIT_FOR.equals(tool)
                    && !(BrowserToolPolicy.VISUAL.equals(tool)
                    && ("observe".equals(args.get("action")) || "overview".equals(args.get("action"))));
        }
    }

    private BrowserTools() {
    }

    private static final ToolDefinition TABS_DEFINITION = definition(TABS,
            "List or switch tabs in the user's Chrome. list shows every open tab (index, title, URL) and marks the "
                    + "one you are using, the ones that are yours, and the ones another task is using (never touch "
                    + "those). Use the user's own tabs when the user asks you to, or to get back to a page you were "
                    + "working on. select switches to an index from list and returns its snapshot.",
            """
            {"type":"object","properties":{"action":{"type":"string","enum":["list","select"]},\
            "index":{"type":"integer","minimum":0,"description":"For select: an index from list"}},\
            "required":["action"]}""");

    /** 完整目录，供名称查询和只读工具筛选。投递运行必须按所选驱动装配。 */
    public static List<ToolDefinition> definitions() {
        return DEFINITIONS;
    }

    /** 当前投递可用的工具。开启 Computer Use 时走纯视觉主线，去掉会冲突的 DOM 填表工具，仅留文件上传与 C 级 {KEY} 通道。 */
    public static List<ToolDefinition> definitions(boolean computerUse) {
        if (!computerUse) {
            return DEFINITIONS.stream().filter(d -> !BrowserToolPolicy.VISUAL.equals(d.name())).toList();
        }
        Set<String> disabledInVisual = Set.of(
                BrowserToolPolicy.CLICK, BrowserToolPolicy.PRESS_KEY,
                BrowserToolPolicy.FILL_FORM, BrowserToolPolicy.SELECT_OPTION, BrowserToolPolicy.SET_DATE);
        return DEFINITIONS.stream()
                .filter(d -> !disabledInVisual.contains(d.name()))
                .map(BrowserTools::computerUseDefinition).toList();
    }

    private static ToolDefinition computerUseDefinition(ToolDefinition tool) {
        String description = switch (tool.name()) {
            case BrowserToolPolicy.TYPE -> "ONLY for filling a registered Class-C {KEY} placeholder (such as ID number "
                    + "or salary from personal.env). For all ordinary text input use computer_use (click + type or batch).";
            case BrowserToolPolicy.WAIT_FOR -> "Wait up to 10 seconds for page text or loading.";
            default -> null;
        };
        return description == null ? tool : definition(tool.name(), description, tool.inputSchema());
    }

    /** 浏览器工具里名字是 {@code name} 的那个定义。 */
    public static ToolDefinition definition(String name) {
        return DEFINITIONS.stream().filter(d -> d.name().equals(name)).findFirst()
                .orElseThrow(() -> new IllegalArgumentException("没有这个浏览器工具：" + name));
    }

    /** 标签页工具的定义（{@link #TABS}）。 */
    public static ToolDefinition tabsDefinition() {
        return TABS_DEFINITION;
    }

    public static boolean isBrowserTool(String name) {
        return DEFINITIONS.stream().anyMatch(d -> d.name().equals(name));
    }

    /**
     * 把模型的一次工具调用翻译成 Chrome 调用。参数不是 JSON 对象、字段的 {@code language} 不对、
     * 文件编号不存在时抛出 {@link IllegalArgumentException}（说明交给模型，调用没有发出）。
     * 白名单和守卫不在这里检查。
     *
     * @param argumentsJson 模型给的参数（JSON 文本）
     * @param files         这次可以上传的文件（{@code storage/uploads/<job-id>/} 下的副本），编号 1 对应第一个
     */
    public static Call translate(String tool, String argumentsJson, List<Path> files) {
        return translate(tool, argumentsJson, files, null);
    }

    static Call translate(String tool, String argumentsJson, List<Path> files, PageSnapshot latest) {
        if (!isBrowserTool(tool)) {
            throw new IllegalArgumentException("没有这个浏览器工具：" + tool);
        }
        Map<String, Object> args = parse(tool, argumentsJson);
        return switch (tool) {
            case BrowserToolPolicy.CLICK ->
                    new Call(tool, SubmitGuard.ClickIntent.strip(args), List.of(), SubmitGuard.ClickIntent.from(args),
                            List.of());
            case BrowserToolPolicy.VISUAL -> {
                boolean typing = "type".equals(args.get("action"));
                // 看图输入不要求模型查找 ref。自动带上当前焦点用于执行端复核和填写后读回，不移动焦点。
                if (typing && !args.containsKey("target")) {
                    SnapshotIndex.of(latest).focusedRef().ifPresent(ref -> args.put("target", ref));
                }
                List<FieldIntent> fields = List.of();
                boolean hasValue = args.containsKey("value");
                boolean hasMeta = hasValue || nonBlank(args, "target") || nonBlank(args, "element")
                        || nonBlank(args, FieldIntent.FIELD) || nonBlank(args, FieldIntent.FACT);
                if (hasValue || (typing && hasMeta)) {
                    FieldIntent intent = checked(tool, FieldIntent.from(args));
                    fields = List.of(intent);
                }
                yield new Call(tool, FieldIntent.strip(args), fields, null, List.of());
            }
            case BrowserToolPolicy.TYPE, BrowserToolPolicy.SELECT_OPTION, BrowserToolPolicy.SET_DATE -> {
                FieldIntent intent = checked(tool, FieldIntent.from(args));
                yield new Call(tool, FieldIntent.strip(args), List.of(intent), null, List.of());
            }
            case BrowserToolPolicy.FILL_FORM -> fillForm(args);
            case BrowserToolPolicy.FILE_UPLOAD -> upload(args, files == null ? List.of() : files);
            default -> new Call(tool, args, List.of(), null, List.of());
        };
    }

    private static Call fillForm(Map<String, Object> args) {
        if (!(args.get("fields") instanceof List<?> list)) {
            // 交给白名单报错（缺少 fields）
            return new Call(BrowserToolPolicy.FILL_FORM, args, List.of(), null, List.of());
        }
        List<FieldIntent> intents = new ArrayList<>();
        List<Object> stripped = new ArrayList<>();
        for (Object item : list) {
            if (item instanceof Map<?, ?> map) {
                @SuppressWarnings("unchecked")
                Map<String, Object> field = (Map<String, Object>) map;
                intents.add(checked(BrowserToolPolicy.FILL_FORM, FieldIntent.from(field)));
                stripped.add(FieldIntent.strip(field));
            } else {
                stripped.add(item);
            }
        }
        Map<String, Object> rest = new LinkedHashMap<>(args);
        rest.put("fields", stripped);
        return new Call(BrowserToolPolicy.FILL_FORM, rest, intents, null, List.of());
    }

    private static Call upload(Map<String, Object> args, List<Path> files) {
        Map<String, Object> rest = new LinkedHashMap<>(args);
        Object given = rest.remove(FILES);
        if (given == null) {
            return new Call(BrowserToolPolicy.FILE_UPLOAD, rest, List.of(), null, List.of());
        }
        if (!(given instanceof List<?> list)) {
            throw new IllegalArgumentException(BrowserToolPolicy.FILE_UPLOAD + " 的 files 必须是文件编号的列表");
        }
        List<Integer> numbers = new ArrayList<>();
        List<String> paths = new ArrayList<>();
        for (Object item : list) {
            if (!(item instanceof Number number) || number.doubleValue() != Math.rint(number.doubleValue())
                    || number.intValue() < 1 || number.intValue() > files.size()) {
                throw new IllegalArgumentException(BrowserToolPolicy.FILE_UPLOAD + " 的文件编号 " + item
                        + " 不存在（可用 1–" + files.size() + "）");
            }
            numbers.add(number.intValue());
            paths.add(files.get(number.intValue() - 1).toAbsolutePath().normalize().toString());
        }
        rest.put("paths", paths);
        return new Call(BrowserToolPolicy.FILE_UPLOAD, rest, List.of(), null, numbers);
    }

    private static FieldIntent checked(String tool, FieldIntent intent) {
        String problem = intent.problem();
        if (problem != null) {
            throw new IllegalArgumentException(tool + "：" + problem);
        }
        return intent;
    }

    private static Map<String, Object> parse(String tool, String argumentsJson) {
        if (argumentsJson == null || argumentsJson.isBlank()) {
            return new LinkedHashMap<>();
        }
        try {
            Map<String, Object> parsed = JSON.readValue(argumentsJson, MAP);
            return parsed == null ? new LinkedHashMap<>() : new LinkedHashMap<>(parsed);
        } catch (JacksonException e) {
            throw new IllegalArgumentException(tool + " 的参数不是 JSON 对象");
        }
    }

    private static ToolDefinition definition(String name, String description, String schema) {
        return ToolDefinition.builder().name(name).description(description).inputSchema(schema).build();
    }

    private static boolean nonBlank(Map<String, Object> args, String key) {
        return args.get(key) instanceof String text && !text.isBlank();
    }

    /** 两种驱动共用的填写前控件判断。 */
    static String cannotFill(Map<String, Object> info, String type) {
        if (info == null || !("textbox".equals(type) || "combobox".equals(type))) {
            return null;
        }
        if (Boolean.TRUE.equals(info.get("disabled"))) {
            return "是禁用的（disabled），现在不能填";
        }
        boolean nativeSelect = Boolean.TRUE.equals(info.get("nativeSelect"));
        if ("combobox".equals(type)) {
            return nativeSelect ? null : "不是原生下拉框（select），fill_form 选不了：请用 computer_use 看图操作，或使用 browser_select_option";
        }
        if (nativeSelect) {
            return "是原生下拉框（select）：用 browser_select_option，或用 computer_use 看图操作";
        }
        if (!Boolean.TRUE.equals(info.get("fillable"))) {
            String role = info.get("role") instanceof String r && !r.isEmpty() ? " role=" + r : "";
            return "不是输入框（<" + info.get("tag") + role + ">），键入不会生效：请用 computer_use 看图操作，或使用 browser_select_option / browser_set_date";
        }
        if (Boolean.TRUE.equals(info.get("readonly"))) {
            return "是只读的显示框（readonly，日期和下拉控件常这样），键入不会生效：请用 computer_use 看图操作，或使用 browser_select_option / browser_set_date";
        }
        return null;
    }
}
