package jobapply.domain;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 这个岗位用哪份简历（C008 / C021，{@code job.md} 的 {@code resume_choice}）：选定的原件 {@code asset} 或对话里发来的附件
 * {@code attachment}（只用于这次申请），文件名、来源（session / workspace）、排名、修改建议、用户说不用排时的原话
 * {@code skipped}、时间和 Session。没有的键不写。
 */
public record ResumeChoice(String asset, String attachment, String file, String source, List<Rank> ranking,
                           List<String> suggestions, String skipped, String at, String session) implements JobExtra {

    public static final String KEY = "resume_choice";

    /** 排名里的一份：原件键，或对话里发来的附件（{@code #编号}）。 */
    public record Rank(String key, String file, int rank, String reason, String gap) {

        Map<String, Object> toMap() {
            Map<String, Object> map = new LinkedHashMap<>();
            map.put("key", key);
            map.put("file", file);
            map.put("rank", rank);
            map.put("reason", reason);
            map.put("gap", gap);
            return map;
        }
    }

    public ResumeChoice {
        ranking = ranking == null ? null : List.copyOf(ranking);
        suggestions = suggestions == null ? null : List.copyOf(suggestions);
    }

    static ResumeChoice of(Map<String, Object> extra) {
        Map<?, ?> map = JobExtra.map(extra, KEY);
        if (map == null) {
            return null;
        }
        List<Rank> ranking = null;
        if (map.get("ranking") instanceof List<?> list) {
            ranking = new ArrayList<>();
            for (Object item : list) {
                if (item instanceof Map<?, ?> row) {
                    ranking.add(new Rank(JobExtra.text(row, "key"), orEmpty(row.get("file")),
                            row.get("rank") instanceof Number n ? n.intValue() : ranking.size() + 1,
                            orEmpty(row.get("reason")), orEmpty(row.get("gap"))));
                }
            }
        }
        List<String> suggestions = map.get("suggestions") instanceof List<?> list
                ? list.stream().map(String::valueOf).toList() : null;
        return new ResumeChoice(JobExtra.text(map, "asset"), JobExtra.text(map, "attachment"),
                JobExtra.text(map, "file"), JobExtra.text(map, "source"), ranking, suggestions,
                JobExtra.text(map, "skipped"), JobExtra.text(map, "at"), JobExtra.text(map, "session"));
    }

    /** 选的是原件或附件（不只是说了不用排）。 */
    public boolean chosen() {
        return asset != null || attachment != null;
    }

    /** {@code job.md} 里的那一份（也原样给界面）：没有的键不写。 */
    public Map<String, Object> toMap() {
        Map<String, Object> map = new LinkedHashMap<>();
        put(map, "attachment", attachment);
        put(map, "asset", asset);
        put(map, "file", file);
        put(map, "source", source);
        if (ranking != null) {
            map.put("ranking", ranking.stream().map(Rank::toMap).toList());
        }
        if (suggestions != null) {
            map.put("suggestions", new ArrayList<>(suggestions));
        }
        put(map, "skipped", skipped);
        put(map, "at", at);
        put(map, "session", session);
        return map;
    }

    @Override
    public Map<String, Object> toExtra() {
        Map<String, Object> map = new LinkedHashMap<>();
        map.put(KEY, toMap());
        return map;
    }

    private static void put(Map<String, Object> map, String key, String value) {
        if (value != null) {
            map.put(key, value);
        }
    }

    private static String orEmpty(Object value) {
        return value == null ? "" : value.toString();
    }
}
