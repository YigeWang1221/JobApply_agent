package jobapply.domain;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 调研时记下的候选信息：{@code verified}（verified / not_found）、{@code official_url}、{@code lead_note}。
 * 作为「改动」使用时，为 null 的字段表示不改（{@link #merge}）。
 */
public record LeadNotes(String verified, String officialUrl, String note) implements JobExtra {

    public static final String VERIFIED = "verified";
    public static final String OFFICIAL_URL = "official_url";
    public static final String NOTE = "lead_note";

    static LeadNotes of(Map<String, Object> extra) {
        return new LeadNotes(JobExtra.text(extra, VERIFIED), JobExtra.text(extra, OFFICIAL_URL),
                JobExtra.text(extra, NOTE));
    }

    /** 用 {@code changes} 里不为 null 的字段覆盖。 */
    public LeadNotes merge(LeadNotes changes) {
        return new LeadNotes(changes.verified != null ? changes.verified : verified,
                changes.officialUrl != null ? changes.officialUrl : officialUrl,
                changes.note != null ? changes.note : note);
    }

    @Override
    public Map<String, Object> toExtra() {
        Map<String, Object> map = new LinkedHashMap<>();
        map.put(VERIFIED, verified);
        map.put(OFFICIAL_URL, officialUrl);
        map.put(NOTE, note);
        return map;
    }
}
