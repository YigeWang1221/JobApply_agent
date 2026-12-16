package jobapply.agents;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import jobapply.config.ChatGptResponsesChatModel;
import jobapply.config.OpenCodeSession;
import jobapply.domain.AgentRun;
import jobapply.domain.ContextUse;
import jobapply.domain.SubRun;
import jobapply.config.ModelPresets;
import jobapply.harness.context.StateView;
import jobapply.harness.plugins.CompactionPlugin;
import jobapply.harness.plugins.ContextMeterPlugin;
import jobapply.harness.plugins.ContextView;
import jobapply.harness.plugins.ApplicationStatePlugin;
import jobapply.harness.plugins.DesktopPlugin;
import jobapply.harness.plugins.EndingPlugin;
import jobapply.harness.plugins.FollowupContextPlugin;
import jobapply.harness.plugins.JobPagePlugin;
import jobapply.harness.plugins.LoopReminderPlugin;
import jobapply.harness.plugins.OldResultsPlugin;
import jobapply.harness.plugins.OperationExperiencePlugin;
import jobapply.harness.plugins.PageElisionPlugin;
import jobapply.harness.plugins.Plugin;
import jobapply.harness.plugins.PluginChain;
import jobapply.harness.plugins.ResearchContextPlugin;
import jobapply.harness.plugins.UsagePlugin;
import jobapply.harness.runtime.AgentLoopEngine;
import jobapply.harness.runtime.Loop;
import jobapply.harness.runtime.LoopEnd;
import jobapply.harness.runtime.LoopObserver;
import jobapply.harness.runtime.RunControl;
import jobapply.harness.runtime.ToolBox;
import jobapply.harness.runtime.ToolRegistry;
import jobapply.persistence.CompactionSettingsFile;
import jobapply.persistence.AttachmentStore;
import jobapply.persistence.UsageLog;
import jobapply.persistence.SessionCompactions;
import jobapply.tools.AgentServices;
import jobapply.tools.BrowserFillTools;
import jobapply.tools.ControlTools;
import jobapply.tools.FollowupTools;
import jobapply.tools.ResearchTools;
import jobapply.tools.RunContext;
import jobapply.tools.Subagents;
import jobapply.tools.Workbench;
import org.springframework.ai.anthropic.AnthropicChatModel;
import org.springframework.ai.chat.model.ChatModel;

/**
 * Base Agent（C030）：按 {@link Mode} 装配一次运行——工具从 {@link ToolRegistry} 按 Mode 的工具集建、插件按 Mode 的
 * {@code plugins:} 组合成 {@link PluginChain}——然后跑唯一的循环 {@link AgentLoopEngine}。Session、投递段、后续段（含
 * 查状态）都从这里进；换 Mode 就换场景。
 * <p>
 * 调用方（Job 线程、Session、查状态）不直接建它，经 {@link AgentLauncher} 取：每次运行取当前的主模型。统一 Job 线程按
 * {@code job.md} 的阶段调 {@link #apply} 或 {@link #followup}；Subagent（{@link SubagentExecutor}）用自己的
 * {@link RunContext}（独立的标签页使用者 {@code sub:<id>}）和自己的 Mode 再调一次 {@link #run}，就是一个子循环。
 * Mode 写了 {@code subagents:} 时这次运行有 {@code delegate}。
 * <p>
 * 每次运行都自动接上收尾插件 {@link EndingPlugin} 和用量插件 {@link UsagePlugin}，不用写进 Mode。发往 OpenCode 的模型请求
 * 带这次运行的对话 id（{@code jobapply-<mode>-<运行 id>}，{@link OpenCodeSession}）。
 */
public final class BaseAgent {

    private final ChatModel model;
    private final AgentServices services;
    private final int contextWindow;

    /** 上下文窗口按模型名取默认值（{@link ModelPresets#contextWindow}）。 */
    public BaseAgent(ChatModel model, AgentServices services) {
        this(model, services, ModelPresets.contextWindow(
                model == null || model.getOptions() == null ? null : model.getOptions().getModel()));
    }

    /** @param contextWindow 主模型的上下文窗口（token），{@code compaction} 插件按它算 80%（P-002） */
    public BaseAgent(ChatModel model, AgentServices services, int contextWindow) {
        this.model = model;
        this.services = services;
        this.contextWindow = contextWindow;
    }

    /**
     * 跑一次：到模型或系统结束这次运行。
     *
     * @param history  到现在的对话（最后一条是用户的新消息或系统说明）
     * @param appended 每一条新对话都交给它（对话类 Mode 写进 transcript）；为 null 时不交
     * @throws RuntimeException 主模型出错、重试也不行时（调用方记为出错）
     */
    public LoopEnd run(Mode mode, RunContext ctx, List<AgentRun.Turn> history, RunControl control,
                       Consumer<AgentRun.Turn> appended) {
        return run(mode, List.of(), List.of(), ctx, history, control, appended);
    }

    /** 允许在统一 Mode 上动态叠加工具集与插件（如 Session 开启本机原生应用操作）。 */
    LoopEnd run(Mode mode, List<String> extraToolsets, List<Plugin> extraPlugins, RunContext ctx,
                List<AgentRun.Turn> history, RunControl control, Consumer<AgentRun.Turn> appended) {
        if (!ctx.has(SubagentExecutor.Frame.class)) {
            // 树根：Session 是第 0 层；Job 线程（投递段、后续段）由 Session 开始，算第 1 层
            ctx.put(SubagentExecutor.Frame.class, ctx.job() == null
                    ? new SubagentExecutor.Frame(ctx.session(), 0, false)
                    : new SubagentExecutor.Frame(ctx.job(), 1, false));
        }
        SubagentExecutor.Frame frame = ctx.slot(SubagentExecutor.Frame.class);
        if (!mode.subagents().isEmpty()) {
            ctx.put(Subagents.class, new SubagentExecutor(this, services).bind(mode, ctx, control));
        }
        // 工具里要看停止开关的（run_skill_script、desktop 中止执行）从上下文取
        ctx.put(RunControl.class, control);
        List<String> toolsets = mode.tools();
        if (!extraToolsets.isEmpty()) {
            List<String> merged = new ArrayList<>(mode.tools());
            for (String extra : extraToolsets) {
                if (!merged.contains(extra)) {
                    merged.add(extra);
                }
            }
            toolsets = merged;
        }
        ToolBox tools = ToolRegistry.toolsFor(toolsets, mode.allowTools(), ctx);
        for (String name : mode.allowTools()) {
            if (!tools.has(name)) {
                throw new IllegalArgumentException(mode.source() + " 的 allow-tools 里的工具在 tools 的工具集里没有：" + name);
            }
        }
        PluginChain plugins = plugins(mode, extraPlugins, ctx);
        AgentLoopEngine engine = new AgentLoopEngine(model, mode.system(), mode.dropReplyWhenStopped(), tools,
                plugins, control, services.clock(), history, appended);
        ctx.put(Loop.class, engine);
        // 发往 OpenCode 的模型请求带这次运行的对话 id（C025-fix）：同一个 Job / Session / 子运行每次都是同一个值
        return OpenCodeSession.call("jobapply-" + mode.name() + "-" + frame.runId(), engine::run);
    }

    /**
     * 申请线程的投递段（{@link Modes#APPLY}）：跑到模型或系统结束这次运行，返回更新过的运行记录。开始时系统先确认
     * 标签页是这个岗位的（不是就打开岗位链接），再取一次快照。
     *
     * @param progress 每轮之后调用一次，交给调用方存盘
     */
    public AgentRun apply(AgentRun run, RunControl control, Consumer<AgentRun> progress) {
        RunContext ctx = new RunContext(services, run.project(), run.session(), run.job(), run.job());
        Workbench bench = ctx.put(Workbench.class, new Workbench(services.layout(), services.clock(), run, progress));
        bench.open(ControlTools.catalog(ctx));
        run(Modes.get(services.layout(), Modes.APPLY), ctx, run.conversation(), control, null);
        return ctx.slot(ApplicationStatePlugin.class).result();
    }

    /** Session 的对话（{@link Modes#SESSION}）：每一条新对话交给 {@code appended}。 */
    public void session(String projectId, String sessionId, List<AgentRun.Turn> history, RunControl control,
                        Consumer<AgentRun.Turn> appended) {
        session(projectId, sessionId, history, control, appended, false);
    }

    /**
     * Session 的对话（{@link Modes#SESSION}）：{@code desktop} 为 true 时在统一 Session 能力上串行挂载
     * {@code desktop} 工具集与 {@link DesktopPlugin}，保留简历、候选池、搜索、记忆与上下文压缩能力。
     */
    public LoopEnd session(String projectId, String sessionId, List<AgentRun.Turn> history, RunControl control,
                           Consumer<AgentRun.Turn> appended, boolean desktop) {
        RunContext ctx = new RunContext(services, projectId, sessionId, null, sessionId);
        List<String> extraToolsets = desktop ? List.of("desktop") : List.of();
        List<Plugin> extraPlugins = desktop ? List.of(new DesktopPlugin(services.layout(), projectId, sessionId))
                : List.of();
        return run(Modes.get(services.layout(), Modes.SESSION), extraToolsets, extraPlugins, ctx, history, control,
                appended);
    }

    /** 开启本机原生应用操作的 Session 对话：走统一 {@link Modes#SESSION}，独占锁由 {@link AgentLauncher} 管理。 */
    public LoopEnd desktop(String projectId, String sessionId, List<AgentRun.Turn> history, RunControl control,
                           Consumer<AgentRun.Turn> appended) {
        return session(projectId, sessionId, history, control, appended, true);
    }

    /**
     * 工作台的后续段（{@link Modes#FOLLOWUP}，含查状态）：浏览器只读，用自己的标签页 {@code followup:<job>}。
     *
     * @param sessionId 台账事件记在哪个 Session 下（申请线程的、或者发现它的）
     */
    public void followup(String projectId, String jobId, String sessionId, List<AgentRun.Turn> history,
                         RunControl control, Consumer<AgentRun.Turn> appended) {
        run(Modes.get(services.layout(), Modes.FOLLOWUP), new RunContext(services, projectId, sessionId, jobId,
                FollowupTools.tabOwner(jobId)), history, control, appended);
    }

    /**
     * 系统直接起一次 Subagent（不经过父运行的 {@code delegate}，例如批量查状态的 {@code portal-check}）：子运行的对话存在
     * {@code subruns/<id>.json}，返回它的记录。
     *
     * @param parentRunId 它属于哪个运行（例如 Job id）
     * @param depth       在树里第几层
     */
    public SubRun subagent(String modeName, String projectId, String sessionId, String jobId, String parentRunId,
                           int depth, String task, RunControl control) {
        return new SubagentExecutor(this, services).run(Modes.get(services.layout(), modeName), projectId, sessionId,
                jobId, parentRunId, depth, task, control);
    }

    /**
     * Mode 里写的插件，按顺序建；没有这个插件时抛出（Mode 写错了）。最后自动接上收尾（{@link EndingPlugin}）和用量
     * （{@link UsagePlugin}）。
     */
    private PluginChain plugins(Mode mode, List<Plugin> extraPlugins, RunContext ctx) {
        List<Plugin> plugins = new ArrayList<>();
        boolean insertedExtra = false;
        for (String name : mode.plugins()) {
            if ("compaction".equals(name) && !extraPlugins.isEmpty() && !insertedExtra) {
                addExtraPlugins(plugins, extraPlugins);
                insertedExtra = true;
            }
            switch (name) {
                case "application-state" -> plugins.add(ctx.put(ApplicationStatePlugin.class,
                        new ApplicationStatePlugin(ctx.slot(Workbench.class), services.layout(), services.clock(),
                                mode.skills())));
                case "job-page" -> plugins.add(new JobPagePlugin(ctx.slot(Workbench.class), BrowserFillTools.of(ctx)));
                case "page-elision" -> plugins.add(new PageElisionPlugin());
                case "loop-reminder" -> plugins.add(new LoopReminderPlugin(services.limits(),
                        ctx.has(Workbench.class) ? ctx.slot(Workbench.class)::log : null));
                case "old-results" -> plugins.add(new OldResultsPlugin(ResearchTools.OLD_PAGE));
                case "session-attachments" -> plugins.add(new Plugin() {
                    @Override
                    public void context(ContextView view) {
                        view.attachments(new AttachmentStore(services.layout().sessionAttachmentsDir(
                                ctx.project(), ctx.session())));
                    }
                });
                case "desktop" -> plugins.add(new DesktopPlugin(services.layout(), ctx.project(), ctx.session()));
                case "research-context" -> plugins.add(new ResearchContextPlugin(services.layout(), services.clock(),
                        ctx.project(), ctx.session(), ControlTools.catalog(ctx), mode.skills()));
                case "followup-context" -> plugins.add(new FollowupContextPlugin(services.layout(), services.clock(),
                        ctx.project(), ctx.job(), ControlTools.catalog(ctx), mode.skills()));
                case "compaction" -> plugins.add(compaction(mode, ctx));
                // P-003 之前的收尾插件名（用户 storage 里的旧 Mode 可能还写着）：收尾现在每次运行都自动接上，这里跳过
                case "conversation-ending", "limit-note", "ending" -> {
                }
                default -> throw new IllegalArgumentException(mode.source() + " 的 plugins 里没有这个插件：" + name);
            }
        }
        if (!extraPlugins.isEmpty() && !insertedExtra) {
            addExtraPlugins(plugins, extraPlugins);
        }
        // 操作经验主动注入（P-006 T04）：有岗位页的 Mode 自动接上，放在打转提醒之后（看得到它追加的提醒）；
        // 不写进 Mode 文件，用户 storage 里的旧 apply.md 也能用上
        if (mode.plugins().contains("job-page") && services.experience() != null) {
            plugins.add(new OperationExperiencePlugin(services.experience(), ctx.slot(Workbench.class)));
        }
        // 收尾（P-003 合一）：申请 Mode 写进自己的申请状态；子运行交回父运行；其余的给用户一条回复
        EndingPlugin.Style style = mode.plugins().contains("application-state") ? EndingPlugin.Style.STATE
                : ctx.slot(SubagentExecutor.Frame.class).subagent() ? EndingPlugin.Style.HAND_BACK
                : EndingPlugin.Style.REPLY;
        plugins.add(new EndingPlugin(mode.limitNote(), style));
        // 用量（P-002）：每次运行都记，不用写进 Mode；申请工作台另外按它计数、记过程日志。
        // 上下文占用（P-004）：会自动压缩的 Mode 把这次的输入 token（与 CompactionPlugin 同一口径）、窗口和按类别的明细
        // （T04：ContextMeterPlugin 量最终要发的那份，放在收尾插件之后、用量插件之前）报给工作台与观察者
        Workbench bench = ctx.has(Workbench.class) ? ctx.slot(Workbench.class) : null;
        boolean compacts = mode.plugins().contains("compaction");
        ContextMeterPlugin meter = compacts ? new ContextMeterPlugin() : null;
        if (meter != null) {
            plugins.add(meter);
        }
        LoopObserver observer = ctx.has(RunControl.class) ? ctx.slot(RunControl.class).observer() : LoopObserver.NONE;
        UsagePlugin.Listener listener = bench == null && !compacts ? null : (in, out) -> {
            if (bench != null) {
                bench.modelCalled(in, out);
            }
            if (meter != null && in > 0) {
                ContextUse use = meter.use(in, contextWindow);
                if (bench != null) {
                    bench.contextUsed(use);
                    // 马上存一次盘（工作台随 changed 重读），不等这一轮工具做完：长工具（子任务）期间也看得到最新占用
                    if (ctx.has(Loop.class)) {
                        Loop loop = ctx.slot(Loop.class);
                        bench.saveProgress(loop.turns(), loop.calls());
                    }
                }
                observer.context(use);
            }
        };
        plugins.add(new UsagePlugin(new UsageLog(services.layout(), services.clock()), provider(model),
                model.getDefaultOptions() == null ? null : model.getDefaultOptions().getModel(), mode.name(),
                ctx.session(), ctx.job(), listener));
        return new PluginChain(plugins);
    }

    private static void addExtraPlugins(List<Plugin> target, List<Plugin> extras) {
        for (Plugin extra : extras) {
            if (target.stream().noneMatch(existing -> existing.getClass().equals(extra.getClass()))) {
                target.add(extra);
            }
        }
    }

    /**
     * 上下文压缩：断点的下标是原始对话的下标，Session 的存在 Session 下（{@code transcript.jsonl}），投递段的存在这个
     * 岗位下（{@code run.conversation()}，摘要时一并交上申请状态）。摘要提示词是 Mode 的 {@code templates.compaction}。
     */
    private CompactionPlugin compaction(Mode mode, RunContext ctx) {
        Workbench bench = ctx.has(Workbench.class) ? ctx.slot(Workbench.class) : null;
        boolean session = ctx.job() == null && ctx.session() != null;
        if (!session && (ctx.job() == null || bench == null)) {
            throw new IllegalArgumentException(mode.source() + " 的 compaction 插件只用于 Session 或申请工作台");
        }
        SessionCompactions store = session ? new SessionCompactions(services.layout(), ctx.project(), ctx.session())
                : SessionCompactions.forJob(services.layout(), ctx.project(), ctx.job());
        // 阈值（P-004 T04）：设置里的全局值，每次调模型前读一次
        CompactionSettingsFile threshold = new CompactionSettingsFile(services.layout());
        return new CompactionPlugin(model, provider(model), contextWindow, store, services.clock(),
                mode.template(Mode.COMPACTION, Map.of()), bench == null ? null : () -> StateView.render(null, bench.state()),
                threshold::threshold);
    }

    /** 主模型的接口格式（用量按它换算缓存字段）。 */
    private static String provider(ChatModel model) {
        if (model instanceof AnthropicChatModel) {
            return UsagePlugin.ANTHROPIC;
        }
        return model instanceof ChatGptResponsesChatModel ? UsagePlugin.CHATGPT : UsagePlugin.OPENAI;
    }
}
