package jobapply.tools;

import java.io.IOException;
import java.net.URI;
import java.net.URLDecoder;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * 各家搜索 / 读取接口的 HTTP 调用（P-004 T05），只管发请求、解析结果、把失败归类（{@link Failure}）；按什么顺序试、冷却、
 * 会话粘住由 {@link WebSearch} 决定。Exa / Parallel / Firecrawl 走各自的公开 MCP 端点（JSON-RPC {@code tools/call}，
 * 不用先 {@code initialize}，返回可能是 SSE 也可能是普通 JSON），不填 key 也能用；填了 key 时带上。只用 java.net.http。
 * key 只放在请求头 / 查询参数里，不进异常信息。
 */
final class SearchProviders {

    static final String DEEPSEEK_SEARCH = "https://api.deepseek.com/v1/tools/search";
    static final String DEEPSEEK_FETCH = "https://api.deepseek.com/v1/tools/fetch";
    static final String EXA_MCP = "https://mcp.exa.ai/mcp";
    static final String PARALLEL_MCP = "https://search.parallel.ai/mcp";
    static final String FIRECRAWL_MCP = "https://mcp.firecrawl.dev/v2/mcp";
    static final String TAVILY_SEARCH = "https://api.tavily.com/search";
    static final String ZHIPU_SEARCH = "https://open.bigmodel.cn/api/paas/v4/web_search";
    /** 每家要几条（最后只给模型 {@link WebSearch#RESULTS} 条）。 */
    static final int COUNT = 8;
    private static final Duration TIMEOUT = Duration.ofSeconds(25);
    private static final Duration READ_TIMEOUT = Duration.ofSeconds(45);
    /** 第三方接口用的通用客户端名；不冒充别的产品。 */
    private static final String CLIENT = "JobApply/1.0";
    private static final String BROWSER_AGENT = "Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15_7) AppleWebKit/537.36 "
            + "(KHTML, like Gecko) Chrome/141.0 Safari/537.36";
    private static final Pattern DDG_TITLE = Pattern.compile(
            "<a[^>]+class=\"result__a\"[^>]+href=\"([^\"]+)\"[^>]*>(.*?)</a>", Pattern.DOTALL);
    private static final Pattern DDG_SNIPPET = Pattern.compile(
            "<(a|div|td)[^>]+class=\"result__snippet\"[^>]*>(.*?)</\\1>", Pattern.DOTALL);
    private static final Pattern TAG = Pattern.compile("<[^>]+>");
    private static final Pattern EXA_BLOCK = Pattern.compile("\\n\\n---\\n\\n");
    private static final Pattern EXA_URL = Pattern.compile("(?m)^URL:\\s*(.+)$");
    private static final Pattern EXA_TITLE = Pattern.compile("(?m)^Title:\\s*(.+)$");
    private static final Pattern EXA_TEXT = Pattern.compile("(?m)^(?:Highlights|Text):\\s*\\n?([\\s\\S]*)$");
    private static final JsonMapper JSON = JsonMapper.builder().build();

    /** 失败的种类决定 {@link WebSearch} 怎么处理：限流冷却、额度用完冷却 15 分钟、key 无效不回退、其它换下一家。 */
    enum Kind { RATE_LIMITED, QUOTA, BAD_KEY, OTHER }

    /** 一次调用失败。信息里不含 key。 */
    static final class Failure extends IOException {

        final Kind kind;
        /** 限流时服务端给的 Retry-After；没有时为 null。 */
        final Duration retryAfter;

        Failure(Kind kind, String message, Duration retryAfter) {
            super(message);
            this.kind = kind;
            this.retryAfter = retryAfter;
        }

        Failure(String message) {
            this(Kind.OTHER, message, null);
        }
    }

    /** 读到的一页：标题可能为空，正文多半是 Markdown。 */
    record Page(String title, String text) {
    }

    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10))
            .followRedirects(HttpClient.Redirect.NORMAL).build();

    // ---------- 搜索 ----------

    List<WebSearch.Result> deepseek(String query, String key) throws IOException, InterruptedException {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("query", query.length() > 128 ? query.substring(0, 128) : query);
        body.put("count", COUNT);
        JsonNode root = postJson(DEEPSEEK_SEARCH, body, Map.of("Authorization", "Bearer " + key), true, true, TIMEOUT);
        List<WebSearch.Result> results = new ArrayList<>();
        for (JsonNode item : root.path("results")) {
            String summary = item.path("summary").asString("");
            results.add(new WebSearch.Result(item.path("title").asString(""), item.path("url").asString(""),
                    summary.isBlank() ? item.path("snippet").asString("") : summary));
        }
        return results;
    }

    List<WebSearch.Result> exa(String query, String key) throws IOException, InterruptedException {
        String endpoint = key == null ? EXA_MCP : EXA_MCP + "?exaApiKey=" + encode(key);
        JsonNode result = mcp(endpoint, "web_search_exa", Map.of("query", query, "numResults", COUNT), Map.of(),
                key != null, TIMEOUT);
        List<WebSearch.Result> results = new ArrayList<>();
        for (String block : EXA_BLOCK.split(firstText(result))) {
            Matcher url = EXA_URL.matcher(block);
            if (!url.find()) {
                continue;
            }
            Matcher title = EXA_TITLE.matcher(block);
            Matcher text = EXA_TEXT.matcher(block);
            String name = title.find() ? title.group(1).strip() : "";
            results.add(new WebSearch.Result("N/A".equals(name) ? "" : name, url.group(1).strip(),
                    text.find() ? text.group(1).strip() : ""));
        }
        return results;
    }

    List<WebSearch.Result> parallel(String query, String key) throws IOException, InterruptedException {
        JsonNode result = mcp(PARALLEL_MCP, "web_search", Map.of("objective", query, "search_queries", List.of(query)),
                bearer(key), key != null, TIMEOUT);
        List<WebSearch.Result> results = new ArrayList<>();
        for (JsonNode item : structured(result).path("results")) {
            results.add(new WebSearch.Result(item.path("title").asString(""), item.path("url").asString(""),
                    joined(item.path("excerpts"))));
        }
        return results;
    }

    List<WebSearch.Result> firecrawl(String query, String key) throws IOException, InterruptedException {
        JsonNode result = mcp(FIRECRAWL_MCP, "firecrawl_search", Map.of("query", query, "limit", COUNT), bearer(key),
                key != null, TIMEOUT);
        JsonNode data = parse(firstText(result));
        List<WebSearch.Result> results = new ArrayList<>();
        for (JsonNode item : data.path("data").path("web")) {
            results.add(new WebSearch.Result(item.path("title").asString(""), item.path("url").asString(""),
                    item.path("description").asString("")));
        }
        return results;
    }

    List<WebSearch.Result> tavily(String query, String key) throws IOException, InterruptedException {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("query", query);
        body.put("search_depth", "basic");
        body.put("max_results", COUNT);
        JsonNode root = postJson(TAVILY_SEARCH, body, Map.of("Authorization", "Bearer " + key), true, true, TIMEOUT);
        List<WebSearch.Result> results = new ArrayList<>();
        for (JsonNode item : root.path("results")) {
            results.add(new WebSearch.Result(item.path("title").asString(""), item.path("url").asString(""),
                    item.path("content").asString("")));
        }
        return results;
    }

    List<WebSearch.Result> zhipu(String query, String key) throws IOException, InterruptedException {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("search_engine", "search_std");
        body.put("search_query", query);
        body.put("count", COUNT);
        JsonNode root = postJson(ZHIPU_SEARCH, body, Map.of("Authorization", "Bearer " + key), true, true, TIMEOUT);
        List<WebSearch.Result> results = new ArrayList<>();
        for (JsonNode item : root.path("search_result")) {
            results.add(new WebSearch.Result(item.path("title").asString(""), item.path("link").asString(""),
                    item.path("content").asString("")));
        }
        return results;
    }

    List<WebSearch.Result> brave(String query, String key) throws IOException, InterruptedException {
        URI uri = URI.create("https://api.search.brave.com/res/v1/web/search?count=" + COUNT + "&q=" + encode(query));
        HttpResponse<String> response = http.send(HttpRequest.newBuilder(uri).timeout(TIMEOUT)
                        .header("Accept", "application/json").header("X-Subscription-Token", key).GET().build(),
                HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        check(response, true, true);
        List<WebSearch.Result> results = new ArrayList<>();
        for (JsonNode item : parse(response.body()).path("web").path("results")) {
            results.add(new WebSearch.Result(item.path("title").asString(""), item.path("url").asString(""),
                    text(item.path("description").asString(""))));
        }
        return results;
    }

    List<WebSearch.Result> searxng(String base, String query) throws IOException, InterruptedException {
        URI uri = URI.create(base.replaceAll("/+$", "") + "/search?format=json&q=" + encode(query));
        HttpResponse<String> response = http.send(HttpRequest.newBuilder(uri).timeout(TIMEOUT).GET().build(),
                HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        check(response, false, false);
        List<WebSearch.Result> results = new ArrayList<>();
        for (JsonNode item : parse(response.body()).path("results")) {
            results.add(new WebSearch.Result(item.path("title").asString(""), item.path("url").asString(""),
                    item.path("content").asString("")));
        }
        return results;
    }

    List<WebSearch.Result> duckDuckGo(String query) throws IOException, InterruptedException {
        HttpRequest request = HttpRequest.newBuilder(URI.create("https://html.duckduckgo.com/html/"))
                .timeout(TIMEOUT)
                .header("User-Agent", BROWSER_AGENT)
                .header("Content-Type", "application/x-www-form-urlencoded")
                .POST(HttpRequest.BodyPublishers.ofString("q=" + encode(query)))
                .build();
        HttpResponse<String> response = http.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        if (response.statusCode() == 202) {
            throw new Failure(Kind.RATE_LIMITED, "被限流（HTTP 202）", null);
        }
        check(response, false, false);
        String body = response.body();
        if (body.contains("anomaly-modal") || body.contains("challenge-form")) {
            throw new Failure(Kind.RATE_LIMITED, "被限流（要求人机验证）", null);
        }
        List<WebSearch.Result> results = new ArrayList<>();
        Matcher m = DDG_TITLE.matcher(body);
        List<int[]> spans = new ArrayList<>();
        List<String[]> titles = new ArrayList<>();
        while (m.find()) {
            spans.add(new int[] {m.start(), m.end()});
            titles.add(new String[] {m.group(1), m.group(2)});
        }
        for (int i = 0; i < titles.size() && results.size() < COUNT; i++) {
            String url = ddgTarget(titles.get(i)[0]);
            if (url == null) {
                continue;
            }
            int end = i + 1 < spans.size() ? spans.get(i + 1)[0] : body.length();
            Matcher snippet = DDG_SNIPPET.matcher(body.substring(spans.get(i)[1], end));
            results.add(new WebSearch.Result(text(titles.get(i)[1]), url, snippet.find() ? text(snippet.group(2)) : ""));
        }
        return results;
    }

    // ---------- 读取（web_fetch 的回退） ----------

    /** DeepSeek Fetch：403 是对方安全策略拒读、404 是没有可用内容，都只算这一页读不了（不当成 key 无效）。 */
    Page deepseekFetch(String url, String key) throws IOException, InterruptedException {
        JsonNode root = postJson(DEEPSEEK_FETCH, Map.of("url", url), Map.of("Authorization", "Bearer " + key), true,
                false, READ_TIMEOUT);
        return new Page(root.path("title").asString(""), root.path("content").asString(""));
    }

    Page parallelFetch(String url, String key) throws IOException, InterruptedException {
        JsonNode result = mcp(PARALLEL_MCP, "web_fetch", Map.of("urls", List.of(url)), bearer(key), key != null,
                READ_TIMEOUT);
        for (JsonNode item : structured(result).path("results")) {
            String text = item.path("full_content").asString("");
            return new Page(item.path("title").asString(""), text.isBlank() ? joined(item.path("excerpts")) : text);
        }
        return new Page("", "");
    }

    Page firecrawlScrape(String url, String key) throws IOException, InterruptedException {
        Map<String, Object> args = new LinkedHashMap<>();
        args.put("url", url);
        args.put("formats", List.of("markdown"));
        args.put("onlyMainContent", true);
        JsonNode result = mcp(FIRECRAWL_MCP, "firecrawl_scrape", args, bearer(key), key != null, READ_TIMEOUT);
        JsonNode data = parse(firstText(result));
        return new Page(data.path("metadata").path("title").asString(""), data.path("markdown").asString(""));
    }

    // ---------- 共用 ----------

    private JsonNode postJson(String url, Object body, Map<String, String> headers, boolean keyed,
                              boolean forbiddenIsBadKey, Duration timeout) throws IOException, InterruptedException {
        HttpRequest.Builder request = HttpRequest.newBuilder(URI.create(url)).timeout(timeout)
                .header("Content-Type", "application/json").header("Accept", "application/json")
                .header("User-Agent", CLIENT)
                .POST(HttpRequest.BodyPublishers.ofString(JSON.writeValueAsString(body), StandardCharsets.UTF_8));
        headers.forEach(request::header);
        HttpResponse<String> response = http.send(request.build(), HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        check(response, keyed, forbiddenIsBadKey);
        return parse(response.body());
    }

    /** MCP {@code tools/call}：返回 {@code result}。{@code isError}（多半是免费额度用完）算额度失败。 */
    private JsonNode mcp(String endpoint, String tool, Map<String, Object> arguments, Map<String, String> headers,
                         boolean keyed, Duration timeout) throws IOException, InterruptedException {
        Map<String, Object> call = new LinkedHashMap<>();
        call.put("jsonrpc", "2.0");
        call.put("id", 1);
        call.put("method", "tools/call");
        call.put("params", Map.of("name", tool, "arguments", arguments));
        HttpRequest.Builder request = HttpRequest.newBuilder(URI.create(endpoint)).timeout(timeout)
                .header("Content-Type", "application/json").header("Accept", "application/json, text/event-stream")
                .header("User-Agent", CLIENT)
                .POST(HttpRequest.BodyPublishers.ofString(JSON.writeValueAsString(call), StandardCharsets.UTF_8));
        headers.forEach(request::header);
        HttpResponse<String> response = http.send(request.build(), HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        check(response, keyed, true);
        JsonNode message = rpcMessage(response.body());
        if (message == null) {
            throw new Failure("返回的内容看不懂");
        }
        if (message.has("error")) {
            throw new Failure("MCP 出错：" + shorten(message.path("error").path("message").asString("未知错误")));
        }
        JsonNode result = message.path("result");
        if (result.path("isError").asBoolean(false)) {
            throw new Failure(Kind.QUOTA, "工具报错（多半是免费额度用完）：" + shorten(firstText(result)), null);
        }
        return result;
    }

    /** 整个响应是一条 JSON，或者是 SSE（{@code data: } 行）；只认带 id、不带 method 的那条（回答本次调用的）。 */
    static JsonNode rpcMessage(String body) {
        if (body == null) {
            return null;
        }
        JsonNode direct = answer(body.strip());
        if (direct != null) {
            return direct;
        }
        for (String line : body.split("\n")) {
            if (line.startsWith("data:")) {
                JsonNode data = answer(line.substring(5).strip());
                if (data != null) {
                    return data;
                }
            }
        }
        return null;
    }

    private static JsonNode answer(String payload) {
        if (!payload.startsWith("{")) {
            return null;
        }
        try {
            JsonNode node = JSON.readTree(payload);
            return node.has("id") && !node.has("method") && (node.has("result") || node.has("error")) ? node : null;
        } catch (RuntimeException e) {
            return null;
        }
    }

    /** HTTP 状态归类。{@code keyed}：这次带了 key（401/403 才能说是 key 的问题）。 */
    private static void check(HttpResponse<String> response, boolean keyed, boolean forbiddenIsBadKey) throws Failure {
        int status = response.statusCode();
        if (status / 100 == 2) {
            return;
        }
        String detail = errorDetail(response.body());
        String message = "HTTP " + status + (detail.isEmpty() ? "" : "：" + detail);
        if (status == 429) {
            throw new Failure(Kind.RATE_LIMITED, "被限流（" + message + "）", retryAfter(response));
        }
        if (status == 402 || status == 432) {
            throw new Failure(Kind.QUOTA, "余额或额度不够（" + message + "）", null);
        }
        if (keyed && (status == 401 || status == 403 && forbiddenIsBadKey)) {
            // 不带对方的说明：有的服务会在报错里回显（打码的）key
            throw new Failure(Kind.BAD_KEY, "HTTP " + status, null);
        }
        throw new Failure(message);
    }

    private static Duration retryAfter(HttpResponse<String> response) {
        return response.headers().firstValue("Retry-After").map(String::strip).filter(v -> v.matches("\\d{1,6}"))
                .map(v -> Duration.ofSeconds(Long.parseLong(v))).orElse(null);
    }

    /** 错误响应里的简短说明（OpenAI 式 {@code error.message}、{@code message}、{@code detail}）。 */
    private static String errorDetail(String body) {
        if (body == null || body.isBlank()) {
            return "";
        }
        try {
            JsonNode root = JSON.readTree(body);
            JsonNode error = root.path("error");
            String text = error.isObject() ? error.path("message").asString("") : error.asString("");
            if (text.isBlank()) {
                text = root.path("message").asString(root.path("detail").asString(""));
            }
            return shorten(text);
        } catch (RuntimeException e) {
            return "";
        }
    }

    private static JsonNode structured(JsonNode result) throws Failure {
        JsonNode structured = result.path("structuredContent");
        return structured.isMissingNode() || structured.isNull() ? parse(firstText(result)) : structured;
    }

    private static String firstText(JsonNode result) {
        for (JsonNode item : result.path("content")) {
            String text = item.path("text").asString("");
            if (!text.isBlank()) {
                return text;
            }
        }
        return "";
    }

    private static String joined(JsonNode array) {
        List<String> parts = new ArrayList<>();
        for (JsonNode item : array) {
            String text = item.asString("");
            if (!text.isBlank()) {
                parts.add(text.strip());
            }
        }
        return String.join("\n\n", parts);
    }

    private static JsonNode parse(String body) throws Failure {
        try {
            return JSON.readTree(body == null || body.isBlank() ? "{}" : body);
        } catch (RuntimeException e) {
            throw new Failure("返回的不是 JSON");
        }
    }

    private static Map<String, String> bearer(String key) {
        return key == null ? Map.of() : Map.of("Authorization", "Bearer " + key);
    }

    private static String shorten(String text) {
        String clean = text == null ? "" : text.replaceAll("\\s+", " ").strip();
        return clean.length() > 200 ? clean.substring(0, 200) + "…" : clean;
    }

    /** DuckDuckGo 的结果链接是 {@code //duckduckgo.com/l/?uddg=<真正的网址>}；广告链接跳过。 */
    private static String ddgTarget(String href) {
        String decoded = href.replace("&amp;", "&");
        int at = decoded.indexOf("uddg=");
        String url = at < 0 ? decoded : URLDecoder.decode(decoded.substring(at + 5).split("&")[0], StandardCharsets.UTF_8);
        if (url.contains("duckduckgo.com/y.js") || !(url.startsWith("http://") || url.startsWith("https://"))) {
            return null;
        }
        return url;
    }

    static String text(String html) {
        if (html == null) {
            return "";
        }
        return TAG.matcher(html).replaceAll("").replace("&amp;", "&").replace("&quot;", "\"").replace("&#x27;", "'")
                .replace("&lt;", "<").replace("&gt;", ">").replaceAll("\\s+", " ").strip();
    }

    private static String encode(String value) {
        return URLEncoder.encode(value, StandardCharsets.UTF_8);
    }
}
