package jobapply.domain;

import java.util.List;

/**
 * 当前上下文占用（P-004）：最近一次模型调用的输入 token（统一后的 promptTokens，含缓存命中，口径同
 * {@code CompactionPlugin}）、那次调用时主模型的上下文窗口，以及按类别拆开的明细。
 * <p>
 * 明细由 {@code ContextMeterPlugin} 在组装请求时按字符数估算各类别，再按这次真实的 {@code tokens} 等比校正，
 * 所以各项之和等于 {@code tokens}。没有明细（P-004 T04 之前存下的）时为空列表。
 *
 * @param parts 按类别的 token 数；类别键见 {@link Part}
 */
public record ContextUse(long tokens, int window, List<Part> parts) {

    /** 系统提示词（Mode 正文与插件补的段落）。 */
    public static final String SYSTEM = "system";
    /** 发给模型的工具定义（名字、说明、参数 Schema）。 */
    public static final String TOOLS = "tools";
    /** 上下文里的 skill 目录。 */
    public static final String SKILLS = "skills";
    /** 资料与记忆：画像、偏好、资料键 / 有效资料、站点与公司记录、经验总结等插件注入的上下文。 */
    public static final String MEMORY = "memory";
    /** 申请状态与 Plan（投递段接在最后一条消息末尾的那段）。 */
    public static final String STATE = "state";
    /** 最新页面快照。 */
    public static final String PAGE = "page";
    /** 压缩摘要（压缩过时的锚点）。 */
    public static final String SUMMARY = "summary";
    /** 对话历史（用户、助手、工具结果）。 */
    public static final String MESSAGES = "messages";

    public ContextUse {
        parts = parts == null ? List.of() : List.copyOf(parts);
    }

    public ContextUse(long tokens, int window) {
        this(tokens, window, List.of());
    }

    /** 一个类别用了多少 token。 */
    public record Part(String key, long tokens) {
    }
}
