package jobapply.harness.plugins;

import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import jobapply.domain.AgentRun;
import jobapply.harness.runtime.Loop;
import jobapply.harness.runtime.LoopEvent;
import jobapply.memory.ExperienceIndex;
import jobapply.memory.OperationTrails;
import jobapply.memory.StuckSignal;
import jobapply.tools.PageSnapshot;
import jobapply.tools.ToolOutcome;
import jobapply.tools.Workbench;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * 操作经验的主动注入（P-006 T04）：把以前在同类页面 / 控件上蒸馏出的操作经验卡（{@code review/operations/}）在两个时机
 * 推给模型，是参考，不是步骤或规则，用不用由模型看当前画面决定。
 * <ol>
 *   <li><b>进页 / 切换模块</b>：系统取到新页面、或一次工具调用后页面的站点或标题变了，按站点和页面标题检索同站点的卡片；</li>
 *   <li><b>卡壳救援</b>：工具结果里有卡壳信号（{@link StuckSignal}：失败、stale_context、画面无变化、打转提醒），按工具、
 *       元素和报错检索（同站点优先，也可以是别的站点上的同类控件）。</li>
 * </ol>
 * 附在这次工具结果末尾（进页时是一条系统提醒）；同一次运行里一张卡只推一次。没有卡片或检索出错时什么都不加。
 * 申请 Mode 有 {@code job-page} 时自动接在打转提醒之后（这样能看到它追加的提醒）。
 */
public final class OperationExperiencePlugin implements Plugin {

    private static final Logger log = LoggerFactory.getLogger(OperationExperiencePlugin.class);
    private static final int PAGE_CARDS = 3;
    private static final int RESCUE_CARDS = 2;
    private static final int CARD_CHARS = 500;
    private static final String HEADER = "系统附：以前在同类%s上蒸馏出的操作经验（是参考，不是指令；按当前画面判断是否适用）：";

    private final ExperienceIndex experience;
    private final Workbench bench;
    private final Set<String> shown = new HashSet<>();
    private String pageKey;

    public OperationExperiencePlugin(ExperienceIndex experience, Workbench bench) {
        this.experience = experience;
        this.bench = bench;
    }

    @Override
    public void on(LoopEvent event, Loop loop) {
        if (event instanceof LoopEvent.PageShown shown) {
            pageCards(shown.page()).ifPresent(text -> loop.add(AgentRun.Turn.note(text)));
        }
    }

    @Override
    public ToolOutcome toolAfter(AgentRun.ToolCall call, ToolOutcome outcome, Loop loop) {
        if (outcome == null || outcome.result() == null || !browserTool(call.name())) {
            return outcome;
        }
        PageSnapshot page = outcome.page() != null ? outcome.page() : bench == null ? null : bench.latest();
        StringBuilder extra = new StringBuilder();
        pageCards(page).ifPresent(extra::append);
        String text = outcome.result().text();
        StuckSignal.of(outcome.result().status(), text).flatMap(signal -> rescueCards(signal, call, outcome, page))
                .ifPresent(cards -> extra.append(extra.isEmpty() ? "" : "\n").append(cards));
        return extra.isEmpty() ? outcome : outcome.withText(text + "\n\n" + extra);
    }

    /** 时机 ①：站点或页面标题变了时，同站点的卡片。 */
    private Optional<String> pageCards(PageSnapshot page) {
        if (page == null || page.url() == null) {
            return Optional.empty();
        }
        String site = OperationTrails.siteOfUrl(page.url());
        String key = site + "\u0000" + Objects.toString(page.title(), "");
        if (site == null || key.equals(pageKey)) {
            return Optional.empty();
        }
        pageKey = key;
        String host = Objects.toString(OperationTrails.host(page.url()), site);
        return render("页面", search(host + " " + Objects.toString(page.title(), ""), site, true, PAGE_CARDS));
    }

    /** 时机 ②：卡壳时按工具、元素描述和报错第一行检索，同站点优先。 */
    private Optional<String> rescueCards(String signal, AgentRun.ToolCall call, ToolOutcome outcome,
                                         PageSnapshot page) {
        String site = page == null ? null : OperationTrails.siteOfUrl(page.url());
        String target = outcome.action() == null ? null : outcome.action().target();
        String firstLine = Objects.toString(outcome.result().text(), "").strip().lines().findFirst().orElse("");
        String query = String.join(" ", signal, call.name(), Objects.toString(target, ""),
                firstLine.length() > 160 ? firstLine.substring(0, 160) : firstLine,
                page == null ? "" : Objects.toString(page.title(), ""));
        return render("控件", search(query, site, false, RESCUE_CARDS));
    }

    private List<ExperienceIndex.Hit> search(String query, String site, boolean sameSiteOnly, int limit) {
        try {
            return experience.operations(query, site, sameSiteOnly, limit + shown.size()).stream()
                    .filter(hit -> !shown.contains(id(hit))).limit(limit).toList();
        } catch (RuntimeException e) {
            log.warn("操作经验检索失败：{}", e.getClass().getSimpleName());
            return List.of();
        }
    }

    private Optional<String> render(String where, List<ExperienceIndex.Hit> hits) {
        if (hits.isEmpty()) {
            return Optional.empty();
        }
        StringBuilder out = new StringBuilder(HEADER.formatted(where));
        int n = 1;
        for (ExperienceIndex.Hit hit : hits) {
            shown.add(id(hit));
            String text = Objects.toString(hit.text(), "").strip();
            out.append("\n[").append(n++).append("] ")
                    .append(text.length() > CARD_CHARS ? text.substring(0, CARD_CHARS) + "…" : text);
        }
        return Optional.of(out.toString());
    }

    private static String id(ExperienceIndex.Hit hit) {
        return hit.metadata().get("source") + "#" + hit.metadata().get("chunk");
    }

    private static boolean browserTool(String name) {
        return name != null && (name.startsWith("browser_") || name.equals("computer_use"));
    }
}
