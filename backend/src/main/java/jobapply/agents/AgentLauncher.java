package jobapply.agents;

import java.nio.file.Files;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Consumer;
import java.util.function.IntSupplier;
import java.util.function.Supplier;
import jobapply.domain.AgentRun;
import jobapply.domain.SubRun;
import jobapply.harness.runtime.LoopEnd;
import jobapply.harness.runtime.RunControl;
import jobapply.persistence.PlaybookSeeder;
import jobapply.tools.AgentServices;
import jobapply.tools.Ending;
import org.springframework.ai.chat.model.ChatModel;

/**
 * 起一次 Agent 运行的唯一入口（P-003）：Job 线程（投递段、后续段）、Session、查状态都从这里进，不再各自拼
 * {@link AgentServices} 和 {@link BaseAgent}。每次运行：
 * <ul>
 *   <li>取当前的主模型（改了模型设置，下一次运行就用新的；没有配置时抛出，调用方记成出错）；</li>
 *   <li>把预置 skill 补进 storage（{@link PlaybookSeeder}）只做一次：建 launcher（应用启动）时 storage 目录已经在就
 *       当场补；还没有（还没选数据位置，C017：启动时不在默认位置建文件夹）就等第一次运行前再补；</li>
 *   <li>浏览器断着的话再留一次重连，真要用浏览器时才连（C006-fix-browser 第 1 节）。</li>
 * </ul>
 * 发往 OpenCode 的对话 id 由 {@link BaseAgent#run} 统一带上。
 */
public final class AgentLauncher {

    private final Supplier<ChatModel> model;
    private final IntSupplier contextWindow;
    private final AgentServices services;
    private final AtomicBoolean seeded = new AtomicBoolean();
    // 整次本机任务持有前台输入权，等待模型期间也不允许同一实例内另一条对话切走窗口；Chrome 按页操作不占用它。
    private final ReentrantLock desktopLock = new ReentrantLock();

    /**
     * @param model         主模型，每次运行时才取
     * @param contextWindow 主模型的上下文窗口（{@code models.yaml} 可覆盖）；为 null 时按模型名取默认值
     * @param services      工具和插件共用的服务（应用里一份）
     */
    public AgentLauncher(Supplier<ChatModel> model, IntSupplier contextWindow, AgentServices services) {
        this.model = model;
        this.contextWindow = contextWindow;
        this.services = services;
        if (Files.isDirectory(services.layout().root())) {
            seedOnce();
        }
    }

    public AgentServices services() {
        return services;
    }

    /** 主模型配好了没有：没有时抛出（在调用方的线程上先查，错误直接返回给用户）。 */
    public void requireModel() {
        model.get();
    }

    /** 投递段跑一次（{@link BaseAgent#apply}），返回更新过的运行记录。 */
    public AgentRun apply(AgentRun run, RunControl control, Consumer<AgentRun> progress) {
        var browser = services.browser();
        return browser == null ? agent().apply(run, control, progress)
                : browser.duringApplication(() -> agent().apply(run, control, progress));
    }

    /** 后续段跑一次（{@link BaseAgent#followup}）。 */
    public void followup(String projectId, String jobId, String sessionId, List<AgentRun.Turn> history,
                         RunControl control, Consumer<AgentRun.Turn> appended) {
        agent().followup(projectId, jobId, sessionId, history, control, appended);
    }

    /** Session 对话跑一次（{@link BaseAgent#session}）。 */
    public void session(String projectId, String sessionId, List<AgentRun.Turn> history, RunControl control,
                        Consumer<AgentRun.Turn> appended) {
        agent().session(projectId, sessionId, history, control, appended);
    }

    /** 同一 Session 的本机操作：按实例独占前台输入权，把结束原因交回 Session 以决定排队消息何时恢复。 */
    public LoopEnd desktop(String projectId, String sessionId, List<AgentRun.Turn> history, RunControl control,
                           Consumer<AgentRun.Turn> appended) {
        if (!desktopLock.tryLock()) {
            return new LoopEnd.Ended(new Ending.Waiting("另一条对话正在操作本机。请先停止那里的操作，再回来继续。"));
        }
        try {
            return agent().desktop(projectId, sessionId, history, control, appended);
        } finally {
            desktopLock.unlock();
        }
    }

    /** 系统直接起一次 Subagent（{@link BaseAgent#subagent}，例如查状态的 {@code portal-check}）。 */
    public SubRun subagent(String modeName, String projectId, String sessionId, String jobId, String parentRunId,
                           int depth, String task, RunControl control) {
        return agent().subagent(modeName, projectId, sessionId, jobId, parentRunId, depth, task, control);
    }

    /** 读一个 Mode（storage 里的优先），取它的开场白、任务文本这类模板用。 */
    public Mode mode(String name) {
        return Modes.get(services.layout(), name);
    }

    private void seedOnce() {
        if (seeded.compareAndSet(false, true)) {
            try {
                new PlaybookSeeder(services.layout(), services.clock()).seed();
            } catch (RuntimeException e) {
                seeded.set(false);
                throw e;
            }
        }
    }

    private BaseAgent agent() {
        ChatModel main = model.get();
        seedOnce();
        if (services.browser() != null) {
            services.browser().retryOnNextUse();
        }
        return contextWindow == null ? new BaseAgent(main, services)
                : new BaseAgent(main, services, contextWindow.getAsInt());
    }
}
