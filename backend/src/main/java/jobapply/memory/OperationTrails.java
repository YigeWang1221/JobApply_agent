package jobapply.memory;

import java.net.URI;
import java.time.Clock;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import jobapply.domain.AgentRun;
import jobapply.domain.Language;
import jobapply.harness.policies.FieldClassGuard;
import jobapply.harness.policies.SnapshotRedactor;
import jobapply.persistence.PersonalEnv;
import jobapply.persistence.StorageLayout;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * 从一次投递的运行记录（{@code runs/<job>.json} 的对话）和过程日志（{@code run-log.jsonl}）里筛出「高摩擦但最终解决」的
 * 控件片段（P-006 T04），并把它写成可以交给模型蒸馏的脱敏文字。
 * <p>
 * 怎么算一段：浏览器工具出现卡壳信号（{@link StuckSignal}：失败 / 被拒 / stale_context / 画面无变化 / 打转提醒）后，
 * 在随后 {@link #WINDOW} 步内又至少出现一次卡壳（共 ≥2 次），接着有一次没有卡壳的写操作成功了，就是一段；中间用了
 * {@code ask_user} 的不算（是用户帮忙解的，模型学不到打法）。
 * <p>
 * 交给模型的只有：站点、页面标题、工具名、参数里的元素描述与动作名（<b>不带填写的值</b>）、结果状态和结果第一行。
 * 全部再过 {@link Redaction}：{@code personal.env} 与个人资料里的值换回 {@code {KEY}}、C 级值去掉、邮箱电话与 Base64 去掉。
 */
public final class OperationTrails {

    /** 第一次卡壳后最多看几步。 */
    static final int WINDOW = 12;
    /** 一段最多给模型看几步。 */
    private static final int MAX_STEPS = 14;
    private static final int FAIL_CHARS = 160;
    private static final int OK_CHARS = 80;
    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final Set<String> READ_ONLY = Set.of("browser_snapshot", "browser_find", "browser_tabs",
            "browser_wait_for", "browser_navigate");
    private static final Set<String> CU_READ_ONLY = Set.of("observe", "overview", "screenshot", "zoom", "crop",
            "scroll", "scroll_to", "wait");
    /** 参数里只留这些键（元素描述、动作名、按键）；值、文字、坐标都不要。 */
    private static final List<String> KEPT_ARGS = List.of("element", "action", "key", "purpose", "kind");
    private static final Set<String> TWO_PART_SUFFIX = Set.of("com.cn", "net.cn", "org.cn", "gov.cn", "edu.cn",
            "com.hk", "co.uk", "co.jp", "com.sg", "com.au");

    /** 一步：工具、去掉值的参数、结果状态与第一行、当时的页面。 */
    record Step(String tool, String action, String args, String status, String text, String pageTitle, String host) {

        boolean stuck() {
            return StuckSignal.of(status, text).isPresent();
        }

        boolean write() {
            if ("computer_use".equals(tool)) {
                return action == null || !CU_READ_ONLY.contains(action);
            }
            return tool.startsWith("browser_") && !READ_ONLY.contains(tool);
        }
    }

    /** 一段高摩擦脱困片段；{@code id} 由工作台和第一次卡壳的调用编号决定，重算时不变。 */
    record Episode(String id, String job, String host, String site, String pageTitle, List<Step> steps, int frictions) {
    }

    private OperationTrails() {
    }

    /** 一次运行里的片段，按卡壳次数从多到少。 */
    static List<Episode> episodes(AgentRun run, List<Map<String, Object>> runLog) {
        List<Step> steps = steps(run, runLog);
        List<Episode> out = new ArrayList<>();
        int i = 0;
        while (i < steps.size()) {
            Step first = steps.get(i);
            if (!first.stuck() || "ask_user".equals(first.tool())) {
                i++;
                continue;
            }
            int frictions = 0;
            int resolved = -1;
            for (int j = i; j < steps.size() && j < i + WINDOW; j++) {
                Step step = steps.get(j);
                if ("ask_user".equals(step.tool())) {
                    break;
                }
                if (step.stuck()) {
                    frictions++;
                } else if (frictions >= 2 && step.write() && "done".equals(step.status())) {
                    resolved = j;
                    break;
                }
            }
            if (resolved < 0) {
                i++;
                continue;
            }
            // 把成功之后紧跟的一步也带上，看得出打法是不是真的走通了
            int end = Math.min(Math.min(resolved + 2, steps.size()), i + MAX_STEPS);
            List<Step> part = steps.subList(i, end);
            String id = run.job() + "#" + i;
            out.add(new Episode(id, run.job(), first.host(), site(first.host()), first.pageTitle(), List.copyOf(part),
                    frictions));
            i = resolved + 1;
        }
        out.sort(Comparator.comparingInt((Episode e) -> -e.frictions()));
        return out;
    }

    /** 片段写成给模型看的文字（调用方再过 {@link Redaction#apply}）。 */
    static String describe(Episode episode) {
        StringBuilder out = new StringBuilder();
        out.append("片段 ").append(episode.id()).append("\n站点：").append(nonNull(episode.host()))
                .append("\n页面：").append(nonNull(episode.pageTitle())).append('\n');
        int n = 1;
        for (Step step : episode.steps()) {
            out.append(n++).append(". ").append(step.tool());
            if (!step.args().isBlank()) {
                out.append(" ").append(step.args());
            }
            String signal = StuckSignal.of(step.status(), step.text()).orElse(null);
            out.append(" → ").append(step.status()).append(signal == null || signal.equals(StuckSignal.FAILED)
                    ? "" : "（" + signal + "）");
            String line = firstLine(step.text(), step.stuck() ? FAIL_CHARS : OK_CHARS);
            if (!line.isBlank()) {
                out.append("：").append(line);
            }
            out.append('\n');
        }
        return out.toString();
    }

    /** 浏览器工具和 ask_user 的调用，按顺序；页面标题与地址按工具名顺序对到过程日志的行上。 */
    private static List<Step> steps(AgentRun run, List<Map<String, Object>> runLog) {
        Map<String, AgentRun.ToolCall> calls = new HashMap<>();
        List<Map<String, Object>> logged = runLog.stream()
                .filter(row -> "tool_call".equals(row.get("kind")) || "guard".equals(row.get("kind"))).toList();
        int pointer = 0;
        String host = host(run.url());
        String title = null;
        List<Step> out = new ArrayList<>();
        for (AgentRun.Turn turn : run.conversation() == null ? List.<AgentRun.Turn>of() : run.conversation()) {
            turn.calls().forEach(call -> calls.put(call.id(), call));
            for (AgentRun.ToolResult result : turn.results()) {
                AgentRun.ToolCall call = calls.get(result.id());
                String tool = result.name() == null && call != null ? call.name() : result.name();
                if (tool == null || !(tool.startsWith("browser_") || tool.equals("computer_use")
                        || tool.equals("ask_user"))) {
                    continue;
                }
                // 过程日志里同名工具的下一行（往后最多看 3 行），对上了就取它的页面
                for (int k = pointer; k < logged.size() && k < pointer + 3; k++) {
                    if (tool.equals(logged.get(k).get("tool"))) {
                        Object path = logged.get(k).get("url_path");
                        Object pageTitle = logged.get(k).get("page_title");
                        if (path != null && host(path.toString()) != null) {
                            host = host(path.toString());
                        }
                        if (pageTitle != null) {
                            title = pageTitle.toString();
                        }
                        pointer = k + 1;
                        break;
                    }
                }
                out.add(new Step(tool, action(call), args(call), nonNull(result.status()), nonNull(result.text()), title,
                        host));
            }
        }
        return out;
    }

    private static String action(AgentRun.ToolCall call) {
        JsonNode node = parse(call);
        return node == null || node.get("action") == null ? null : node.get("action").asString();
    }

    private static JsonNode parse(AgentRun.ToolCall call) {
        if (call == null || call.arguments() == null || call.arguments().isBlank()) {
            return null;
        }
        try {
            JsonNode node = JSON.readTree(call.arguments());
            return node != null && node.isObject() ? node : null;
        } catch (RuntimeException e) {
            return null;
        }
    }

    /** 参数只留元素描述、动作名和按键；{@code batch} 只留每一步的动作名；表单只留字段名。 */
    private static String args(AgentRun.ToolCall call) {
        JsonNode node = parse(call);
        if (node == null) {
            return "";
        }
        List<String> parts = new ArrayList<>();
        for (String key : KEPT_ARGS) {
            JsonNode value = node.get(key);
            if (value != null && value.isValueNode() && !value.asString().isBlank()) {
                parts.add(key + "=" + clip(value.asString(), 60));
            }
        }
        if (node.get("actions") instanceof JsonNode actions && actions.isArray()) {
            List<String> names = new ArrayList<>();
            actions.forEach(a -> names.add(a.path("action").asString("?")));
            parts.add("batch=[" + String.join(",", names) + "]");
        }
        if (node.get("fields") instanceof JsonNode fields && fields.isArray()) {
            List<String> names = new ArrayList<>();
            fields.forEach(f -> names.add(clip(f.path("name").asString(f.path("element").asString("?")), 30)));
            parts.add("fields=[" + String.join(",", names) + "]");
        }
        return String.join(" ", parts);
    }

    /** 主机名；解析不了时为 null。 */
    public static String host(String url) {
        if (url == null || url.isBlank()) {
            return null;
        }
        try {
            String host = URI.create(url.strip()).getHost();
            return host == null ? null : host.toLowerCase(Locale.ROOT);
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    /** 站点：去掉子域名（{@code app-tc.mokahr.com → mokahr.com}，{@code a.b.com.cn → b.com.cn}）；同一招聘系统的各家共用。 */
    public static String site(String host) {
        if (host == null || host.isBlank()) {
            return "unknown";
        }
        String[] labels = host.toLowerCase(Locale.ROOT).split("\\.");
        if (labels.length <= 2) {
            return host.toLowerCase(Locale.ROOT);
        }
        String lastTwo = labels[labels.length - 2] + "." + labels[labels.length - 1];
        int keep = TWO_PART_SUFFIX.contains(lastTwo) ? 3 : 2;
        return String.join(".", List.of(labels).subList(labels.length - keep, labels.length));
    }

    /** 页面地址对应的站点；地址解析不了时为 null。 */
    public static String siteOfUrl(String url) {
        String host = host(url);
        return host == null ? null : site(host);
    }

    private static String firstLine(String text, int max) {
        String line = text == null ? "" : text.strip().lines().findFirst().orElse("");
        return clip(line, max);
    }

    private static String clip(String text, int max) {
        return text.length() > max ? text.substring(0, max) + "…" : text;
    }

    private static String nonNull(String value) {
        return value == null ? "" : value;
    }

    /**
     * 交给模型之前、写进卡片之前的脱敏：复用 {@link SnapshotRedactor#withoutValues}（{@code personal.env} 的值换回
     * {@code {KEY}}）与 {@link FieldClassGuard#withoutClassC}；个人资料（{@link ProfileResolver}）里的值同样换成
     * {@code {字段名}}；另外去掉邮箱、电话号码、{@code data:} 地址与长 Base64 串。
     */
    static final class Redaction {

        private static final Pattern EMAIL = Pattern.compile("[\\w.+-]+@[\\w-]+(\\.[\\w-]+)+");
        private static final Pattern PHONE = Pattern.compile("(?<![\\d-])(\\+\\d[\\d -]{7,}\\d|1[3-9]\\d{9})(?![\\d-])");
        private static final Pattern DATA_URL = Pattern.compile("data:[\\w/+.-]+;base64,[A-Za-z0-9+/=]+");
        private static final Pattern BASE64 = Pattern.compile("[A-Za-z0-9+/=]{120,}");

        private final Map<String, String> secrets;
        private final Map<String, String> profile;

        Redaction(Map<String, String> secrets, Map<String, String> profile) {
            this.secrets = secrets == null ? Map.of() : secrets;
            this.profile = profile == null ? Map.of() : profile;
        }

        /** 这个 Project 下的脱敏：读 {@code personal.env} 的值（只在内存里比对）和中英文有效资料。 */
        static Redaction of(StorageLayout layout, Clock clock, String projectId) {
            Map<String, String> profile = new LinkedHashMap<>();
            try {
                ProfileResolver resolver = new ProfileResolver(layout, clock);
                for (Language language : Language.values()) {
                    resolver.resolve(projectId, List.of(), language).forEach((key, fact) -> {
                        if (fact.value() != null && fact.value().strip().length() >= 2) {
                            profile.put(key + "@" + language.code(), fact.value().strip());
                        }
                    });
                }
            } catch (RuntimeException e) {
                // 资料读不了时只靠其余几层脱敏
            }
            return new Redaction(new PersonalEnv(layout).values(), profile);
        }

        String apply(String text) {
            if (text == null || text.isEmpty()) {
                return "";
            }
            String out = SnapshotRedactor.withoutValues(text, secrets);
            List<Map.Entry<String, String>> longestFirst = profile.entrySet().stream()
                    .sorted(Comparator.comparingInt((Map.Entry<String, String> e) -> e.getValue().length()).reversed())
                    .toList();
            for (Map.Entry<String, String> entry : longestFirst) {
                String key = entry.getKey().substring(0, entry.getKey().lastIndexOf('@'));
                out = out.replace(entry.getValue(), "{" + key + "}");
            }
            out = FieldClassGuard.withoutClassC(out).text();
            out = DATA_URL.matcher(out).replaceAll(FieldClassGuard.REMOVED);
            out = BASE64.matcher(out).replaceAll(FieldClassGuard.REMOVED);
            out = EMAIL.matcher(out).replaceAll(FieldClassGuard.REMOVED);
            return PHONE.matcher(out).replaceAll(FieldClassGuard.REMOVED);
        }
    }
}
