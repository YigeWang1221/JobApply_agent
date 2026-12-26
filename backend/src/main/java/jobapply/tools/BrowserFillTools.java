package jobapply.tools;

import com.fasterxml.jackson.annotation.JsonIgnore;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.function.BooleanSupplier;
import java.util.function.Function;
import java.util.function.UnaryOperator;
import jobapply.domain.AgentRun;
import jobapply.domain.Placeholder;
import jobapply.harness.policies.BrowserToolPolicy;
import jobapply.harness.policies.FieldClassGuard;
import jobapply.harness.policies.FieldIntent;
import jobapply.harness.policies.GuardDecision;
import jobapply.harness.policies.SnapshotRedactor;
import jobapply.harness.policies.SubmitGuard;
import jobapply.harness.policies.ToolNotAllowedException;
import jobapply.harness.runtime.RunControl;
import jobapply.persistence.PersonalEnv;
import jobapply.persistence.RunLog;
import org.springframework.ai.tool.definition.ToolDefinition;

/**
 * 申请 Mode 的 Computer Use 工具和结构化辅助。模型依据当前画面发出动作，操作后返回新画面与快照。
 * <ul>
 *   <li>硬提交守卫：提交类按钮（含确认提交对话框里的确认按钮）由 {@link SubmitGuard} 拒绝；选下拉、设日期的 target
 *       是按钮时同样判断；文本框回车 / {@code submit: true} / 空格提交由 {@link BrowserToolPolicy} 拒绝；</li>
 *   <li>C 级字段：没登记占位符的明文由 {@link FieldClassGuard} 拒绝、交给用户；登记了的 {@code {KEY}} 只在发给结构化
 *       填写工具的这一刻换成 personal.env 的真实值（{@link #withRealValues}），结果、日志、报告、对话里都是占位符；</li>
 *   <li>页面和出错说明交出去之前过 {@link SnapshotRedactor}；白名单以外的操作由 {@link BrowserToolPolicy} 拒绝。</li>
 * </ul>
 * 填写的结果作为 {@link FillEvent} 交给申请状态插件去记，打转比较用的 {@link ToolOutcome.BrowserAction} 交给打转提醒插件。
 * 开始时打开岗位页（{@link #start}）也在这里，由 {@code JobPagePlugin} 在循环开始时调用。
 */
public final class BrowserFillTools implements Tool {

    private final RunContext ctx;
    private final Workbench bench;
    private final BrowserSession browser;
    private final boolean computerUse;
    private final PersonalEnv personal;

    private BrowserFillTools(RunContext ctx) {
        this.ctx = ctx;
        this.bench = ctx.slot(Workbench.class);
        this.browser = ctx.services().browser();
        this.computerUse = browser != null && browser.computerUseEnabled();
        this.personal = bench.personal();
    }

    /** 这次运行的浏览器填写工具（同一次运行里只有一份）。 */
    public static BrowserFillTools of(RunContext ctx) {
        return ctx.slot(BrowserFillTools.class, () -> new BrowserFillTools(ctx));
    }

    /** 这次运行是否使用 Computer Use 驱动。 */
    public boolean computerUse() {
        return computerUse;
    }

    /** 全部浏览器工具 + 标签页。 */
    public static List<Tool> create(RunContext ctx) {
        BrowserFillTools tools = of(ctx);
        List<Tool> out = new ArrayList<>();
        for (ToolDefinition definition : BrowserTools.definitions(tools.computerUse)) {
            out.add(BrowserToolPolicy.VISUAL.equals(definition.name()) ? tools : Tool.of(definition, tools::run));
        }
        out.add(Tool.of(BrowserTools.tabsDefinition(), tools::tabs));
        return out;
    }

    @Override
    public ToolDefinition definition() {
        return BrowserTools.definition(BrowserToolPolicy.VISUAL);
    }

    /** 保留模型输入的普通 text 和 value，只用 personal.env 值兜底脱敏，让模型在历史里清楚看到刚输过什么。 */
    @Override
    public AgentRun.ToolCall forHistory(AgentRun.ToolCall call) {
        String redacted = SnapshotRedactor.withoutValues(call.arguments(), personal == null ? Map.of() : personal.values());
        return new AgentRun.ToolCall(call.id(), call.name(), redacted == null ? "{}" : redacted);
    }

    private BooleanSupplier stopped() {
        return ctx.has(RunControl.class) ? ctx.slot(RunControl.class).stop() : () -> false;
    }

    private String job() {
        return bench.run().job();
    }

    private String session() {
        return bench.run().session();
    }

    // ---- 开始时的页面 ----

    /**
     * 本次启动是否先不打开 Chrome 页面（C021）：这次申请开始时要先在工作台里排简历（{@link AgentRun#resumeFirst()}）、
     * 刚开工作台、上传区还没有简历、没有已认领的标签页、也还没有选定简历。
     */
    public boolean deferred() {
        AgentRun run = bench.run();
        if (!Boolean.TRUE.equals(run.resumeFirst()) || !bench.fresh() || !bench.files().isEmpty() || browser.ownsTab(run.job())) {
            return false;
        }
        return !(bench.jobs().exists(run.project(), run.job())
                && bench.resumes().current(bench.jobs().load(run.project(), run.job())));
    }

    /** 仅供当前模型请求和重试使用，字节不跟随记录序列化。 */
    public record ObservedPage(PageSnapshot page, String description, @JsonIgnore byte[] image) {
    }

    public ObservedPage start() {
        return observe(openPage());
    }

    private BrowserToolPolicy.Context policy(PageSnapshot page) {
        return BrowserToolPolicy.Context.model(SnapshotIndex.of(page), bench.siteUrls(),
                ctx.services().layout().uploadsDir(job()));
    }

    /** 打开、切页或使用结构化辅助后，补取同一目标的当前画面。观察失败不能把已完成的写操作变成待重试。 */
    private ObservedPage observe(PageSnapshot fallback) {
        if (!computerUse) {
            return new ObservedPage(fallback, "", null);
        }
        try {
            return observed(browser.visual(job(), Map.of("action", "observe"), policy(fallback), stopped()));
        } catch (BrowserException.ToolFailed | BrowserException.Stalled | BrowserSession.TabLost
                 | ToolNotAllowedException e) {
            return new ObservedPage(fallback, "未取得画面（" + SnapshotRedactor.redact(e.getMessage())
                    + "）。操作前先用 computer_use observe 重新观察。", null);
        }
    }

    private static ObservedPage observed(BrowserSession.Observation seen) {
        BrowserSession.Frame frame = seen.frame();
        if (frame == null) {
            return new ObservedPage(seen.page(), "暂未取得画面，先看快照或重新 observe。", null);
        }
        String extra = frame.note() == null || frame.note().isBlank() ? "" : " " + frame.note();
        if (frame.id() == null || frame.id().isBlank()) {
            return new ObservedPage(seen.page(), "整页视觉概览（" + frame.width() + "×" + frame.height() + " 像素）。" + extra,
                    frame.jpeg());
        }
        return new ObservedPage(seen.page(), "画面 frame=" + frame.id() + "，" + frame.width()
                + "×" + frame.height() + " 像素，左上角为原点（点击与 crop 均用此像素坐标）。" + extra, frame.jpeg());
    }

    /**
     * 开始时的页面：用户刚转交了一个标签页就切过去；否则正在用的标签页还认得出就用它；否则新开岗位链接，告诉模型
     * 上次做到的页面，由它决定要不要用 {@code browser_tabs} 找回去。说明作为 {@code page} 条加进对话。
     */
    private PageSnapshot openPage() {
        AgentRun run = bench.run();
        BrowserSession.TabInfo handed = browser.takeHandover(run.job());
        if (handed != null) {
            try {
                PageSnapshot page = browser.select(run.job(), handed.index());
                ctx.add(AgentRun.Turn.page(handedText(handed) + "系统切过去了，下面是它的快照。"));
                return page;
            } catch (IllegalArgumentException e) {
                ctx.add(AgentRun.Turn.page(handedText(handed) + "但它现在已经不在了（可能被关掉），系统没有读它。"));
            } catch (BrowserException.ToolFailed e) {
                ctx.add(AgentRun.Turn.page(handedText(handed) + "系统切过去时出错（" + e.getMessage() + "），"
                        + "要在它上面做，用 browser_tabs select " + handed.index() + " 切过去。"));
            }
        }
        if (browser.ownsTab(run.job())) {
            try {
                PageSnapshot page = browser.snapshot(run.job());
                ctx.add(AgentRun.Turn.page("系统取了一次当前页面。"));
                return page;
            } catch (BrowserSession.TabLost e) {
                // 认不出了：新开岗位链接
            }
        }
        String lastUrl = run.lastPage() == null ? null : run.lastPage().url();
        PageSnapshot opened = browser.open(run.url(), run.job());
        if (lastUrl == null) {
            ctx.add(AgentRun.Turn.page("系统打开了岗位链接 " + run.url() + "。"));
        } else {
            ctx.add(AgentRun.Turn.page("系统打开了岗位链接 " + run.url() + "。上次做到的页面是 " + lastUrl
                    + "（应用重启、浏览器重连或者那一页被关掉后，系统不再记得它在哪个标签页）。那一页要是还开着、"
                    + "上面有填了一半的内容，用 browser_tabs list 找到它（网址对得上的那页），select 过去接着做。"));
        }
        return opened;
    }

    /** 「用户把标签页 N（标题、网址）交给你了。」 */
    private static String handedText(BrowserSession.TabInfo tab) {
        return "用户把标签页 " + tab.index() + "（" + (tab.title() == null || tab.title().isBlank() ? "无标题"
                : tab.title()) + "，" + tab.url() + "）交给你了。";
    }

    /** 运行中用户转交了一个标签页：结果后面附一句，由模型决定要不要 {@code browser_tabs select} 过去。 */
    private String withHandover(String text) {
        BrowserSession.TabInfo handed = browser.takeHandover(job());
        return handed == null ? text : text + "\n系统：" + handedText(handed) + "要在它上面做，用 browser_tabs select "
                + handed.index() + " 切过去。";
    }

    // ---- 浏览器工具 ----

    @Override
    public ToolOutcome run(ToolInput input) {
        AgentRun.ToolCall call = input.call();
        String name = call.name();
        BrowserTools.Call translated;
        try {
            translated = BrowserTools.translate(name, call.arguments(), bench.stagedPaths(), bench.latest());
        } catch (IllegalArgumentException e) {
            return failed(call, name, targetOf(call.arguments()), call.arguments(), true, e.getMessage());
        }
        String baseline = null;
        if (bench.latest() == null) {
            EnsuredPage ensured = ensurePage(call, translated);
            if (ensured.outcome() != null) {
                return ensured.outcome();
            }
            baseline = ensured.baseline();
        }
        ToolOutcome out = act(call, translated);
        if (baseline != null && out.action() != null) {
            ToolOutcome.BrowserAction a = out.action();
            out = out.observed(new ToolOutcome.BrowserAction(a.tool(), a.target(), a.action(), a.write(), a.failed(),
                    a.observed(), baseline, a.repeated()));
        }
        return out;
    }

    /** 守卫、C 级字段、跳过不能键入的字段，然后发给浏览器；没填的字段原因跟着结果交出去。 */
    private ToolOutcome act(AgentRun.ToolCall call, BrowserTools.Call translated) {
        String tool = translated.tool();
        PageSnapshot latest = bench.latest();
        String ref = translated.args().get("target") instanceof String target ? target : null;

        if (BrowserToolPolicy.CLICK.equals(tool)
                && SubmitGuard.click(latest, ref) instanceof GuardDecision.Reject reject) {
            return rejected(call, translated, ref, reject.reason(), Workbench.buttonName(latest, ref));
        }
        String targetRole = SnapshotIndex.of(latest).find(ref).map(SnapshotIndex.Node::role).orElse(null);
        if ((BrowserToolPolicy.SELECT_OPTION.equals(tool) || BrowserToolPolicy.SET_DATE.equals(tool))
                && ("button".equals(targetRole) || "generic".equals(targetRole))) {
            // 选下拉、设日期会真实点击 target 来打开它（C016）：target 是按钮或没有角色的元素时照点击守卫判断，
            // 提交类按钮一样不点（下拉框、输入框本身点了不会提交，不拦）
            if (SubmitGuard.click(latest, ref) instanceof GuardDecision.Reject reject) {
                return rejected(call, translated, ref, reject.reason(), Workbench.buttonName(latest, ref));
            }
        }
        if (!translated.fields().isEmpty()) {
            ToolOutcome classC = classC(call, translated);
            if (classC != null) {
                return classC;
            }
        }
        // 只读框、自定义下拉上键入必然等满动作超时（C016 A）：发出之前查一次，这些字段不发，其余照常
        List<FillEvent> skippedEvents = new ArrayList<>();
        String skipped = null;
        if (BrowserToolPolicy.TYPE.equals(tool) || BrowserToolPolicy.FILL_FORM.equals(tool)) {
            Map<String, String> skip = cannotFill(translated);
            if (!skip.isEmpty()) {
                String reasons = reasons(translated, skip);
                for (FieldIntent field : translated.fields()) {
                    if (skip.containsKey(field.ref())) {
                        skippedEvents.add(new FillEvent.Skipped(field, latest, "没有填：" + skip.get(field.ref())));
                    }
                }
                BrowserTools.Call rest = without(translated, skip.keySet());
                if (rest == null) {
                    return failed(call, tool, ref, translated.args().toString(), true,
                            "没有填，这次调用没有发出：" + reasons + "。").filled(skippedEvents);
                }
                translated = rest;
                skipped = "这些字段没有填：" + reasons + "。其余字段照常填了。";
            }
        }
        // 没发出的字段的原因排在这次调用的结果前面记
        ToolOutcome sent = send(call, translated, ref, skipped);
        List<FillEvent> events = new ArrayList<>(skippedEvents);
        events.addAll(sent.fills());
        return new ToolOutcome(sent.result(), sent.page(), sent.ending(), sent.pageGone(), sent.action(), events,
                sent.image());
    }

    private ToolOutcome send(AgentRun.ToolCall call, BrowserTools.Call translated, String ref, String skipped) {
        String tool = translated.tool();
        PageSnapshot before = bench.latest();
        BrowserToolPolicy.Context policy = policy(before);
        if (BrowserToolPolicy.FIND.equals(tool)) {
            return find(call, translated, policy);
        }
        PageSnapshot after;
        boolean visual = BrowserToolPolicy.VISUAL.equals(tool);
        ObservedPage seen;
        boolean readBack;
        BrowserSession.Observation visualSeen = null;
        try {
            if (visual) {
                visualSeen = browser.visual(job(), translated.args(), policy, stopped());
                seen = observed(visualSeen);
                readBack = visualReadBack(translated, before, seen.page());
            } else {
                // 只有结构化辅助能在实际发送时替换已登记的占位符。
                PageSnapshot result = browser.act(job(), tool, !translated.write() ? translated.args()
                        : withRealValues(translated, text -> Placeholder.keyOf(text).filter(bench.placeholders()::contains)
                        .flatMap(personal::value)), policy, stopped());
                readBack = browser.takeReadBack(job());
                seen = observe(result);
            }
            after = seen.page();
        } catch (ToolNotAllowedException e) {
            return rejected(call, translated, ref, e.getMessage(),
                    visual && Set.of("click", "double_click", "drag").contains(String.valueOf(translated.args().get("action")))
                            ? "坐标目标（受保护或无法识别）" : null);
        } catch (BrowserException.Disconnected e) {
            return disconnected(call, e.getMessage());
        } catch (BrowserException.Stalled e) {
            if (visual) {
                return failed(call, tool, ref, translated.args().toString(), translated.write(),
                        "视觉调用没有回应，结果未知。请先重新观察，不要直接重做。");
            }
            return stalled(call, e.getMessage());
        } catch (BrowserException.ToolFailed e) {
            // 选下拉、设日期没成时，说明里有页面上的选项原文：照快照一样过脱敏（C016）
            String message = SnapshotRedactor.redact(e.getMessage());
            List<String> options = e.options().stream().map(SnapshotRedactor::redact).toList();
            return failed(call, tool, ref, translated.args().toString(), translated.write(), message)
                    .filled(List.of(new FillEvent.NotFilled(translated, before, message, options, e.needDay())));
        } catch (BrowserSession.TabLost e) {
            return tabLost(call, e.getMessage());
        } catch (IllegalStateException e) {
            return disconnected(call, e.getMessage());
        }

        bench.setLatest(after);
        boolean changedPage = !(after.url() + after.title()).equals(before.url() + before.title());
        String notice = browser.takeNotice(job());
        if (visual && notice != null) {
            // 点击切换到了新标签页，旧字段的 ref 在新页面没有意义。
            readBack = false;
        }
        BrowserSession.Receipt receipt = visualSeen == null ? null : visualSeen.receipt();
        // 一步都没执行（跳过、挡住）：这次调用没有改动页面，按失败交回，不记填写结果
        boolean executed = receipt == null || receipt.done() > 0;
        if (!executed) {
            readBack = false;
        }
        // 点开了新标签页时原页画面不变是正常的，不提示无变化
        boolean noChange = receipt != null && receipt.noVisibleChange() && notice == null;
        SubmitGuard.ClickIntent click = translated.click();
        bench.log(RunLog.Entry.toolCall(session(), bench.step(), tool, ref, Workbench.element(before, ref),
                click == null ? null : click.purpose(), click == null ? null : click.evidence(),
                Workbench.page(after), changedPage ? "page_changed" : "ok"));
        if (receipt != null) {
            logTiming(call, receipt);
        }

        StringBuilder text = new StringBuilder();
        if (visual) {
            if (receipt != null) {
                text.append(SnapshotRedactor.redact(receipt.text()));
                if (noChange) {
                    text.append("系统：").append(BrowserSession.NO_VISIBLE_CHANGE);
                }
            } else if (translated.write()) {
                text.append("已发出 ").append(translated.args().get("action")).append(" 动作，请检查新画面。");
            }
            if (!translated.fields().isEmpty()) {
                text.append(readBack ? "字段值已核对。" : "未能核实这个字段，请看新快照再判断。");
            }
        } else {
            text.append(resultText(translated));
        }
        text.append(seen.description());
        if (skipped != null) {
            text.append("\n系统：").append(skipped);
        }
        if (notice != null) {
            text.append("\n系统：").append(SnapshotRedactor.redact(notice));
        }
        String handed = withHandover("");
        if (!handed.isEmpty()) {
            text.append(handed);
        }
        SubmitGuard.pageWarning(after).ifPresent(warning -> text.append("\n系统提醒：").append(warning));
        // 点开了下拉、级联、日期面板：只给弹出层那一块（C016 F）；判断不了时给整页
        PageSnapshot shown = BrowserToolPolicy.CLICK.equals(tool) || BrowserToolPolicy.TYPE.equals(tool)
                ? jobapply.harness.context.PopupView.of(before, after, ref).orElse(after) : after;
        ToolOutcome.VisualSignal signal = receipt == null ? null : new ToolOutcome.VisualSignal(receipt.status(),
                receipt.reason(), receipt.done(), receipt.total(), noChange,
                visualSeen.frame() == null ? null : visualSeen.frame().hash());
        ToolOutcome out = ToolOutcome.of(call, text.toString(), executed ? AgentRun.ToolResult.DONE
                        : AgentRun.ToolResult.FAILED).withPage(shown)
                .observed(new ToolOutcome.BrowserAction(tool, ref, translated.args().toString(), translated.write(),
                        !executed, executed ? pageText(after) : SnapshotRedactor.redact(receipt.text()), null,
                        RunLog.Entry.loopDetected(session(), bench.step(), "repeat",
                        tool, ref, Workbench.element(before, ref), Workbench.page(after)), signal));
        out = out.withImage(seen.image());
        return executed && (translated.write() || !translated.fields().isEmpty())
                ? out.filled(List.of(new FillEvent.Filled(translated, before, after, readBack))) : out;
    }

    /**
     * 四段同源时钟耗时（P-006 T01）记进过程日志：画面→命令就绪、就绪→开始、执行、输入结束→可用新图，另记无图累计次数。
     * 只有时间、步数与结果类别，不记画面和填写内容。「就绪」取这次模型回复收完的时间（{@link Workbench#modelReadyAt}）。
     */
    private void logTiming(AgentRun.ToolCall call, BrowserSession.Receipt receipt) {
        BrowserSession.Timing t = receipt.timing();
        long ready = bench.modelReadyAt();
        boolean noFrame = t.newFrameAt() == 0;
        int noFrames = noFrame && receipt.done() > 0 ? bench.noFrame() : bench.noFrames();
        String note = "call=" + call.id() + " target=" + t.target() + " frame=" + t.frame()
                + " steps=" + receipt.done() + "/" + receipt.total()
                + " capture_to_ready_ms=" + millis(t.frameReadyAt(), ready)
                + " ready_to_start_ms=" + millis(ready, t.startedAt())
                + " execution_ms=" + millis(t.startedAt(), t.inputEndedAt())
                + " input_to_frame_ms=" + millis(t.inputEndedAt(), t.newFrameAt())
                + " new_frame=" + !noFrame + " no_frame_total=" + noFrames
                + (t.vision() == null ? "" : " " + t.vision());
        bench.log(RunLog.Entry.timing(session(), bench.step(), BrowserToolPolicy.VISUAL, receipt.status(),
                receipt.reason(), note));
    }

    /** 两个 {@link System#nanoTime()} 时间点之间的毫秒数；任一缺失或顺序不对时为 {@code -}。 */
    private static String millis(long from, long to) {
        return from <= 0 || to <= 0 || to < from ? "-" : String.valueOf((to - from) / 1_000_000);
    }

    /** 核对的是控件的实际值，不把点到的选项文字、临近同名字段或已经换页的 ref 当作成功。 */
    static boolean visualReadBack(BrowserTools.Call call, PageSnapshot before, PageSnapshot after) {
        if (call.fields().isEmpty() || !Objects.equals(before.url(), after.url())) {
            return false;
        }
        String ref = call.fields().getFirst().ref();
        SnapshotIndex.Node old = SnapshotIndex.of(before).find(ref).orElse(null);
        SnapshotIndex.Node now = SnapshotIndex.of(after).find(ref).orElse(null);
        return old != null && now != null && now.known() && Objects.equals(old.role(), now.role())
                && Objects.equals(old.name(), now.name())
                && Set.of("textbox", "combobox", "spinbutton", "searchbox").contains(now.role())
                && call.args().getOrDefault("value", call.args().get("text")) instanceof String value && !value.isBlank()
                && value.strip().equals(now.text().strip());
    }

    /** 这次 {@code browser_type} / {@code browser_fill_form} 里键入不会生效的字段 → 原因（C016 A）；查不了时为空。 */
    private Map<String, String> cannotFill(BrowserTools.Call call) {
        SnapshotIndex index = SnapshotIndex.of(bench.latest());
        Map<String, String> fields = new LinkedHashMap<>();
        if (BrowserToolPolicy.TYPE.equals(call.tool()) && call.args().get("target") instanceof String target) {
            fields.put(target, "textbox");
        } else if (call.args().get("fields") instanceof List<?> list) {
            for (Object item : list) {
                if (item instanceof Map<?, ?> map && map.get("target") instanceof String target
                        && map.get("type") instanceof String type) {
                    fields.putIfAbsent(target, type);
                }
            }
        }
        fields.keySet().removeIf(target -> !index.contains(target));
        try {
            return browser.cannotFill(job(), fields);
        } catch (RuntimeException e) {
            return Map.of(); // 检查不了就照常发出，出错由那次调用报
        }
    }

    /** 「名字」原因；「名字」…… */
    private String reasons(BrowserTools.Call call, Map<String, String> skip) {
        SnapshotIndex index = SnapshotIndex.of(bench.latest());
        List<String> out = new ArrayList<>();
        skip.forEach((target, reason) -> {
            String label = call.fields().stream().filter(field -> target.equals(field.ref()))
                    .map(BrowserFillTools::fieldLabel).filter(Objects::nonNull).findFirst()
                    .orElse(index.find(target).map(SnapshotIndex.Node::name).filter(name -> !name.isBlank())
                            .orElse(target));
            out.add("「" + label + "」（" + target + "）" + reason);
        });
        return String.join("；", out);
    }

    /** 有 C 级字段时拒绝整次调用（不发给浏览器），报告里记为「用户亲填」；没有时为 null。 */
    private ToolOutcome classC(AgentRun.ToolCall call, BrowserTools.Call translated) {
        String tool = translated.tool();
        PageSnapshot latest = bench.latest();
        SnapshotIndex index = SnapshotIndex.of(latest);
        List<String> labels = new ArrayList<>();
        List<String> missing = new ArrayList<>();
        List<FillEvent> events = new ArrayList<>();
        List<String> values = values(translated);
        Set<String> placeholders = bench.placeholders();
        for (int i = 0; i < translated.fields().size(); i++) {
            FieldIntent field = translated.fields().get(i);
            String value = !BrowserToolPolicy.VISUAL.equals(tool) && i < values.size() ? values.get(i) : null;
            if (FieldClassGuard.check(index, field.ref(), field.label(), value, placeholders, personal::has)
                    instanceof GuardDecision.Handoff) {
                Placeholder.keyOf(value).filter(placeholders::contains).filter(key -> !personal.has(key))
                        .ifPresent(key -> missing.add(FieldClassGuard.missingValue(key)));
                String label = fieldLabel(field);
                if (label == null) {
                    label = index.find(field.ref()).map(SnapshotIndex.Node::name).filter(name -> !name.isBlank())
                            .orElse(field.ref() == null ? "（未命名字段）" : field.ref());
                }
                labels.add(label);
                bench.log(RunLog.Entry.guard(session(), bench.step(), tool, field.ref(),
                        Workbench.element(latest, field.ref()), "handoff", Workbench.page(latest),
                        "C 级字段由用户亲自填写"));
                events.add(new FillEvent.HandedOff(field, label, latest.title()));
            }
        }
        if (labels.isEmpty()) {
            return null;
        }
        return ToolOutcome.rejected(call, "被拒绝，这次调用没有执行：「" + String.join("」「", labels) + "」是 C 级字段，由用户亲自填写"
                + (missing.isEmpty() ? "" : "（" + String.join("；", missing) + "）") + "。"
                + "把其它字段去掉再填；最后用 ask_user 请用户在浏览器里填这些字段。").filled(events);
    }

    private ToolOutcome find(AgentRun.ToolCall call, BrowserTools.Call translated, BrowserToolPolicy.Context policy) {
        String found;
        try {
            found = browser.find(job(), translated.args(), policy);
        } catch (ToolNotAllowedException e) {
            return rejected(call, translated, null, e.getMessage(), null);
        } catch (BrowserSession.TabLost e) {
            return tabLost(call, e.getMessage());
        } catch (BrowserException.Disconnected | IllegalStateException e) {
            return disconnected(call, e.getMessage());
        } catch (BrowserException.Stalled e) {
            return stalled(call, e.getMessage());
        } catch (BrowserException.ToolFailed e) {
            return failed(call, translated.tool(), null, translated.args().toString(), false, e.getMessage());
        }
        String redacted = SnapshotRedactor.redact(found == null ? "" : found);
        bench.log(RunLog.Entry.toolCall(session(), bench.step(), translated.tool(), null, null, null, null,
                Workbench.page(bench.latest()), "ok"));
        return ToolOutcome.done(call, "找到的内容：\n" + redacted).observed(new ToolOutcome.BrowserAction(
                translated.tool(), null, translated.args().toString(), false, false,
                pageText(bench.latest()) + "\n" + redacted, null, null));
    }

    /**
     * 阶段一（匹配简历）尚未打开页面时，模型首次调用浏览器工具（C021）：自动打开岗位链接并取初始快照。
     * 若本次调用本身就是 {@code browser_snapshot} 或打开当前岗位链接的 {@code browser_navigate}，直接返回初始快照。
     */
    private EnsuredPage ensurePage(AgentRun.ToolCall call, BrowserTools.Call translated) {
        PageSnapshot latest;
        try {
            latest = openPage();
        } catch (BrowserException.Disconnected e) {
            return new EnsuredPage(disconnected(call, e.getMessage()), null);
        } catch (BrowserException.Stalled e) {
            return new EnsuredPage(stalled(call, e.getMessage()), null);
        } catch (BrowserException.ToolFailed e) {
            return new EnsuredPage(failed(call, translated.tool(), null, translated.args().toString(), false,
                    e.getMessage()), null);
        }
        bench.setLatest(latest);
        String baseline = latest == null ? null : pageText(latest);
        String tool = translated.tool();
        boolean sameNav = BrowserToolPolicy.NAVIGATE.equals(tool)
                && translated.args().get("url") instanceof String url
                && (url.equals(bench.run().url()) || (latest != null && url.equals(latest.url())));
        if (BrowserToolPolicy.SNAPSHOT.equals(tool) || sameNav || computerUse && BrowserToolPolicy.FIND.equals(tool)) {
            ObservedPage seen;
            try {
                seen = observe(latest);
            } catch (BrowserException.Disconnected e) {
                return new EnsuredPage(disconnected(call, e.getMessage()), null);
            }
            latest = seen.page();
            bench.setLatest(latest);
            baseline = pageText(latest);
            if (BrowserToolPolicy.FIND.equals(tool)) {
                ToolOutcome found = find(call, translated, policy(latest));
                return new EnsuredPage(found.withText(found.result().text() + "\n" + seen.description())
                        .withImage(seen.image()).withPage(latest), baseline);
            }
            bench.log(RunLog.Entry.toolCall(session(), bench.step(), tool, null, null, null, null,
                    Workbench.page(latest), "ok"));
            StringBuilder text = new StringBuilder("完成。系统已打开岗位页面并取了快照：").append(seen.description());
            SubmitGuard.pageWarning(latest).ifPresent(warning -> text.append("\n系统提醒：").append(warning));
            return new EnsuredPage(ToolOutcome.done(call, text.toString()).withPage(latest).withImage(seen.image())
                    .observed(new ToolOutcome.BrowserAction(null, null, null, false, false, null, baseline, null)),
                    baseline);
        }
        return new EnsuredPage(null, baseline);
    }

    /** {@link #ensurePage} 的结果：直接交回的结果（不用再发这次调用时为 null），和刚取的页面（比较的起点）。 */
    private record EnsuredPage(ToolOutcome outcome, String baseline) {
    }

    // ---- 标签页 ----

    /**
     * 模型的 {@code browser_tabs}：{@code list} 列出所有标签页（标出正在用的、它自己开的或用户转交的），
     * {@code select} 切过去并取快照；能碰哪些由提示词约束。由 {@link BrowserSession} 以系统身份去列、去切。
     */
    private ToolOutcome tabs(ToolInput input) {
        AgentRun.ToolCall call = input.call();
        Object action = input.args().get("action");
        try {
            if ("list".equals(action)) {
                List<BrowserSession.TabInfo> listed = browser.tabs(job());
                bench.log(RunLog.Entry.toolCall(session(), bench.step(), BrowserTools.TABS, null, null, null, null,
                        Workbench.page(bench.latest()), "ok"));
                return ToolOutcome.done(call, withHandover(listed.isEmpty() ? "现在没有标签页。"
                        : BrowserReadTools.TABS_HEADER + BrowserReadTools.tabLines(listed)));
            }
            if ("select".equals(action)) {
                if (!(input.args().get("index") instanceof Number number) || number.intValue() < 0) {
                    return ToolOutcome.failed(call, "失败：select 要给 browser_tabs list 列出的序号 index");
                }
                PageSnapshot before = bench.latest();
                ObservedPage seen = observe(browser.select(job(), number.intValue()));
                PageSnapshot after = seen.page();
                bench.setLatest(after);
                bench.log(RunLog.Entry.toolCall(session(), bench.step(), BrowserTools.TABS, null, null, null, null,
                        Workbench.page(after), before == null || !after.url().equals(before.url()) ? "page_changed" : "ok"));
                StringBuilder text = new StringBuilder("已切到标签页 ").append(number.intValue())
                        .append("。系统取了新的快照：").append(seen.description());
                SubmitGuard.pageWarning(after).ifPresent(warning -> text.append("\n系统提醒：").append(warning));
                return ToolOutcome.done(call, text.toString()).withPage(after).withImage(seen.image());
            }
            return ToolOutcome.failed(call, "失败：browser_tabs 的 action 只能是 list 或 select");
        } catch (IllegalArgumentException e) {
            return ToolOutcome.failed(call, "失败：" + e.getMessage() + "。");
        } catch (BrowserException.Disconnected e) {
            return disconnected(call, e.getMessage());
        } catch (BrowserException.Stalled e) {
            return stalled(call, e.getMessage());
        } catch (BrowserException.ToolFailed e) {
            return ToolOutcome.failed(call, "失败：" + e.getMessage());
        }
    }

    // ---- 结果 ----

    /** 正在用的标签页认不出了（或者还没有）：这次没有操作，原话交给模型，由它 list / select 或者重新打开岗位链接。 */
    private ToolOutcome tabLost(AgentRun.ToolCall call, String reason) {
        return ToolOutcome.failed(call, withHandover("失败：" + reason + "。"));
    }

    private ToolOutcome rejected(AgentRun.ToolCall call, BrowserTools.Call translated, String ref, String reason,
                                 String button) {
        String tool = translated.tool();
        bench.log(RunLog.Entry.guard(session(), bench.step(), tool, ref, Workbench.element(bench.latest(), ref),
                "reject", Workbench.page(bench.latest()), reason));
        ToolOutcome out = ToolOutcome.rejected(call, "被拒绝：" + reason).observed(new ToolOutcome.BrowserAction(tool,
                ref, translated.args().toString(), translated.write(), true, reason, null, null));
        return button != null && !button.isBlank() ? out.filled(List.of(new FillEvent.Refused(button.strip()))) : out;
    }

    private ToolOutcome failed(AgentRun.ToolCall call, String tool, String ref, String action, boolean write,
                               String message) {
        bench.log(RunLog.Entry.toolCall(session(), bench.step(), tool, ref, Workbench.element(bench.latest(), ref),
                null, null, Workbench.page(bench.latest()), "error"));
        return ToolOutcome.failed(call, "失败：" + message)
                .observed(new ToolOutcome.BrowserAction(tool, ref, action, write, true, message, null, null));
    }

    /**
     * 浏览器断开了：这次调用失败，运行结束（申请 Mode 断开 = 停下等用户说重连，agent-runtime.md 7.1）。断开本身记在
     * 全局的连接状态里（{@link BrowserSession#state()}）。
     */
    private static ToolOutcome disconnected(AgentRun.ToolCall call, String reason) {
        return ToolOutcome.failed(call, "失败：浏览器连接断开了。").ending(new Ending.Disconnected(reason));
    }

    /**
     * 浏览器这次没回应（连接还在）：只是这次调用失败，运行照常继续，由模型决定再试、换做法还是问用户
     * （C011-fix；不停下等用户）。
     */
    private static ToolOutcome stalled(AgentRun.ToolCall call, String reason) {
        return ToolOutcome.failed(call, "失败：" + reason + "。这次操作没有完成；可以等一下再试、取一次快照核对、换个做法，"
                + "或者用 browser_navigate 重新打开页面；一直没有回应时用 ask_user 请用户看一下 Chrome。");
    }

    // ---- 小工具 ----

    /** 交给打转提醒比较的页面：遮掉 C 级值以后的地址、标题、快照和弹出状态。 */
    public static String pageText(PageSnapshot page) {
        PageSnapshot redacted = SnapshotRedactor.redact(page);
        return redacted.url() + "\n" + redacted.title() + "\n" + redacted.modalState() + "\n" + redacted.snapshot();
    }

    private static String resultText(BrowserTools.Call call) {
        if (!call.write()) {
            return "完成。";
        }
        if (!call.fileNumbers().isEmpty()) {
            return "已上传文件 " + call.fileNumbers() + "。系统取了新的快照：";
        }
        return "完成。系统取了新的快照：";
    }

    /**
     * 去掉 {@code refs} 这些字段之后的 {@code browser_fill_form}（C016 A）；一个都不剩、或者不是 fill_form 时为 null。
     * 字段的 {@link FieldIntent} 和字段一一对应，一起去掉。
     */
    private static BrowserTools.Call without(BrowserTools.Call call, Set<String> refs) {
        if (!BrowserToolPolicy.FILL_FORM.equals(call.tool()) || !(call.args().get("fields") instanceof List<?> list)) {
            return null;
        }
        List<Object> kept = new ArrayList<>();
        List<FieldIntent> intents = new ArrayList<>();
        int at = 0;
        for (Object item : list) {
            if (!(item instanceof Map<?, ?> map)) {
                kept.add(item);
                continue;
            }
            FieldIntent intent = at < call.fields().size() ? call.fields().get(at) : null;
            at++;
            if (!refs.contains(map.get("target"))) {
                kept.add(item);
                if (intent != null) {
                    intents.add(intent);
                }
            }
        }
        if (intents.isEmpty()) {
            return null;
        }
        Map<String, Object> args = new LinkedHashMap<>(call.args());
        args.put("fields", kept);
        return new BrowserTools.Call(call.tool(), args, intents, call.click(), call.fileNumbers());
    }

    /** 每个字段填进去的值，顺序同 {@link BrowserTools.Call#fields()}。只在内存里用来判断和写报告。 */
    public static List<String> values(BrowserTools.Call call) {
        Map<String, Object> args = call.args();
        return switch (call.tool()) {
            case BrowserToolPolicy.VISUAL ->
                    List.of(String.valueOf(args.getOrDefault("value", args.getOrDefault("text", ""))));
            case BrowserToolPolicy.TYPE -> List.of(String.valueOf(args.getOrDefault("text", "")));
            case BrowserToolPolicy.SET_DATE -> List.of(String.valueOf(args.getOrDefault("date", "")));
            case BrowserToolPolicy.SELECT_OPTION -> List.of(args.get("values") instanceof List<?> list
                    ? String.join("、", list.stream().map(String::valueOf).toList()) : "");
            case BrowserToolPolicy.FILL_FORM -> {
                List<String> values = new ArrayList<>();
                if (args.get("fields") instanceof List<?> list) {
                    for (Object item : list) {
                        if (item instanceof Map<?, ?> map) {
                            values.add(String.valueOf(map.get("value") == null ? "" : map.get("value")));
                        }
                    }
                }
                yield values;
            }
            default -> List.of();
        };
    }

    /**
     * 发给结构化辅助的参数：值正好是资料里登记过的占位符 {@code {KEY}}、personal.env 里有值的，换成真实值（C014-D）。
     * 只在这一次调用里用，不存、不记日志。C 级字段能不能填已经由 {@link FieldClassGuard} 判断过。
     */
    static Map<String, Object> withRealValues(BrowserTools.Call call, Function<String, Optional<String>> realValue) {
        UnaryOperator<Object> real = value -> value instanceof String text
                ? realValue.apply(text).<Object>map(found -> found).orElse(value) : value;
        Map<String, Object> args = new LinkedHashMap<>(call.args());
        switch (call.tool()) {
            case BrowserToolPolicy.TYPE -> args.computeIfPresent("text", (key, text) -> real.apply(text));
            case BrowserToolPolicy.SET_DATE -> args.computeIfPresent("date", (key, date) -> real.apply(date));
            case BrowserToolPolicy.SELECT_OPTION -> args.computeIfPresent("values", (key, values) ->
                    values instanceof List<?> list ? list.stream().map(real).toList() : values);
            case BrowserToolPolicy.FILL_FORM -> args.computeIfPresent("fields", (key, fields) ->
                    fields instanceof List<?> list ? list.stream().map(item -> {
                        if (!(item instanceof Map<?, ?> map) || !map.containsKey("value")) {
                            return item;
                        }
                        Map<Object, Object> field = new LinkedHashMap<>(map);
                        field.put("value", real.apply(map.get("value")));
                        return field;
                    }).toList() : fields);
            default -> {
            }
        }
        return args;
    }

    public static String fieldLabel(FieldIntent field) {
        return field.label() == null || field.label().isBlank() ? null : field.label().strip();
    }

    private static String targetOf(String argumentsJson) {
        try {
            return ToolInput.parse(argumentsJson).get("target") instanceof String target ? target : null;
        } catch (IllegalArgumentException e) {
            return null;
        }
    }
}
