package jobapply.domain;

import java.util.Map;

/**
 * {@code job.md} 里一组建模了的核心键（P-003 D）：{@link CheckSchedule}、{@link Closure}、{@link PortalState}、
 * {@link LeadNotes}、{@link ResumeChoice}、{@link Rounds}。读写都经强类型对象，落盘格式（键名、嵌套结构）不变；
 * 没建模的键（评分、材料、用户手工加的键等）仍在 {@link Job#extra()} 原样保留。
 */
public interface JobExtra {

    /**
     * 写回 {@code job.md} 的键值（键名同落盘格式）。值为 null 表示清掉：原来有这个键时写成空值，原来没有时不新增
     * （{@link Job#with(JobExtra)}）。
     */
    Map<String, Object> toExtra();

    /** 读一个键的文字：没有、空白时为 null。 */
    static String text(Map<?, ?> map, String key) {
        Object value = map == null ? null : map.get(key);
        if (value == null) {
            return null;
        }
        String text = value.toString();
        return text.isBlank() ? null : text;
    }

    /** 读一个嵌套的对象：不是对象时为 null。 */
    static Map<?, ?> map(Map<?, ?> map, String key) {
        return map != null && map.get(key) instanceof Map<?, ?> nested ? nested : null;
    }
}
