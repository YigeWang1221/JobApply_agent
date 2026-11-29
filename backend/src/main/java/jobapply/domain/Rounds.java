package jobapply.domain;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 招聘轮次（C014-A）：{@code rounds} 一轮一条摘要（{@link HiringRound}），{@code next_event} 是最近一个还没到的
 * pending 轮次（{@code {what, at}}，没有时为空）。
 */
public record Rounds(List<HiringRound> list, NextEvent next) implements JobExtra {

    public static final String KEY = "rounds";
    public static final String NEXT_EVENT = "next_event";

    /** 下一件事。 */
    public record NextEvent(String what, String at) {
    }

    public Rounds {
        list = list == null ? List.of() : List.copyOf(list);
    }

    static Rounds of(Job job, Map<String, Object> extra) {
        Map<?, ?> next = JobExtra.map(extra, NEXT_EVENT);
        NextEvent event = next == null || JobExtra.text(next, "what") == null && JobExtra.text(next, "at") == null
                ? null : new NextEvent(JobExtra.text(next, "what"), JobExtra.text(next, "at"));
        return new Rounds(HiringRound.of(job), event);
    }

    public Rounds withList(List<HiringRound> rounds) {
        return new Rounds(rounds, next);
    }

    public Rounds withNext(NextEvent event) {
        return new Rounds(list, event);
    }

    @Override
    public Map<String, Object> toExtra() {
        Map<String, Object> map = new LinkedHashMap<>();
        map.put(KEY, list.stream().map(HiringRound::toMap).toList());
        if (next == null) {
            map.put(NEXT_EVENT, null);
        } else {
            Map<String, Object> event = new LinkedHashMap<>();
            event.put("what", next.what());
            event.put("at", next.at());
            map.put(NEXT_EVENT, event);
        }
        return map;
    }
}
