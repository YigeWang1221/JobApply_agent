package jobapply.workflow;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Predicate;
import jobapply.domain.AgentRun;

/**
 * 进程内运行态（P-003 C）：每个运行对象（Job 线程、Session、查状态）一条记录 {@link Run}，排队 / 在跑、哪一段、网站、
 * 停止、丢弃、插话、收尾时要做的事都在这条记录上；{@link JobThreadService}、{@link SessionRunner}、{@link StatusCheckBatch}
 * 各持有一张。「在跑 / 排队」只看这里，文件写着在跑、这里没有的是中断。
 * <p>
 * 同步只有一处：表本身不加锁，<b>由持有它的服务的实例锁保护</b>（所有增删查都在 {@code synchronized} 方法或块里）。
 * 循环线程每一步要查的停止 / 丢弃是记录上的 {@code volatile} 字段，取插话在记录自己的锁上，都不拿服务的锁。
 * <p>
 * 一次运行结束只认它自己那条记录（{@link #finish}）：丢弃、删除时记录已经移出表，旧线程收尾时什么都不改，同一个 id
 * 新开始的运行不受它影响。
 *
 * @param <P> 排队时轮到要用的东西（投递段的运行记录、查状态开始前的 {@code checked_at}）；不用时 {@link Void}
 */
final class RunTable<P> implements AutoCloseable {

    enum State { QUEUED, RUNNING }

    /** 一次运行：从排队（或马上开始）到收尾。 */
    static final class Run<P> {

        final String id;
        /** 哪一类：投递段 / 后续段 / 批量查状态 / 单个查状态……（按它分开数名额）。 */
        final String lane;
        /** 网站（同站限流用，{@link jobapply.harness.policies.BrowserToolPolicy#siteOf}）；认不出时为 null。 */
        final String site;
        State state;
        P payload;
        /** 停下时关掉它在浏览器里开的页（{@link JobThreadService#closeTabs}）；停下时挪进回收站（Session 删除）。 */
        boolean releaseWhenDone;
        boolean deleteWhenDone;
        /** 申请线程回报、桌面交接前未读的插话：收尾时补进对话，不插进正在进行的工具调用中间。 */
        final List<AgentRun.Turn> notes = new ArrayList<>();
        private volatile boolean stop;
        private volatile boolean discarded;
        private final List<AgentRun.Turn> inbox = new ArrayList<>();
        /** 排队的消息（P-004）：循环不取，等这次运行结束后和剩下的插话一起作为新消息开始下一次运行。 */
        private final List<AgentRun.Turn> queue = new ArrayList<>();

        Run(String id, String lane, String site, State state, P payload) {
            this.id = id;
            this.lane = lane;
            this.site = site;
            this.state = state;
            this.payload = payload;
        }

        /** 用户要求停下（循环每一步都查）。 */
        boolean stopRequested() {
            return stop;
        }

        void requestStop() {
            stop = true;
        }

        /** 被丢弃了（工作台丢弃 / 删除 Job）：不再写运行记录、对话和台账。 */
        boolean discarded() {
            return discarded;
        }

        void discard() {
            discarded = true;
            stop = true;
        }

        boolean running() {
            return state == State.RUNNING;
        }

        /** 运行中插话（C010）：原话放进来，循环下一次调模型之前取走。 */
        synchronized void say(AgentRun.Turn turn) {
            inbox.add(turn);
        }

        /** 取走全部插话（按到达的顺序）。 */
        synchronized List<AgentRun.Turn> take() {
            List<AgentRun.Turn> taken = List.copyOf(inbox);
            inbox.clear();
            return taken;
        }

        /** 桌面停止后新发的指示交给下一次运行，避免旧循环在检查停止与取消息之间把它拿走。 */
        synchronized List<AgentRun.Turn> takeWhileRunning() {
            return stop ? List.of() : take();
        }

        /** 还没被取走的插话（界面上显示「已插入」）。 */
        synchronized List<AgentRun.Turn> peek() {
            return List.copyOf(inbox);
        }

        /** 排队（P-004）：原话放进排队，这次运行里模型看不到，结束后作为新消息接着跑。 */
        synchronized void enqueue(AgentRun.Turn turn) {
            queue.add(turn);
        }

        /** 排着队的消息（界面上显示「排队中」）。 */
        synchronized List<AgentRun.Turn> queued() {
            return List.copyOf(queue);
        }

        /** 取消第 {@code index} 条排队的消息；已经没有这一条（运行结束时已经发出）时返回 false。 */
        synchronized boolean unqueue(int index) {
            if (index < 0 || index >= queue.size()) {
                return false;
            }
            queue.remove(index);
            return true;
        }

        /** 收尾时取走剩下的全部：先是没被看到的插话，再是排队的消息（按到达的顺序）。 */
        synchronized List<AgentRun.Turn> drain() {
            List<AgentRun.Turn> all = new ArrayList<>(inbox);
            all.addAll(queue);
            inbox.clear();
            queue.clear();
            return all;
        }
    }

    private final Map<String, Run<P>> runs = new LinkedHashMap<>();
    private final ExecutorService pool;

    /** @param threadName 运行线程的名字前缀（按需建、空闲回收的守护线程） */
    RunTable(String threadName) {
        AtomicInteger number = new AtomicInteger();
        this.pool = Executors.newCachedThreadPool(runnable -> {
            Thread thread = new Thread(runnable, threadName + "-" + number.incrementAndGet());
            thread.setDaemon(true);
            return thread;
        });
    }

    Run<P> get(String id) {
        return runs.get(id);
    }

    boolean has(String id) {
        return runs.containsKey(id);
    }

    boolean isEmpty() {
        return runs.isEmpty();
    }

    /** 现在的全部记录（排队的顺序）。 */
    List<Run<P>> all() {
        return List.copyOf(runs.values());
    }

    List<String> ids() {
        return List.copyOf(runs.keySet());
    }

    /** 放进一条新记录（同一个 id 已经有了时调用方先拒绝）；排在所有排队的后面。 */
    Run<P> add(String id, String lane, String site, State state, P payload) {
        Run<P> run = new Run<>(id, lane, site, state, payload);
        runs.put(id, run);
        return run;
    }

    /** 移出这个 id 的记录（丢弃、排队时停下、删除）；没有时为 null。 */
    Run<P> remove(String id) {
        return runs.remove(id);
    }

    /** 这次运行结束：表里还是它自己时移出，返回 true；已经被丢弃 / 换成新的一次时什么都不动，返回 false。 */
    boolean finish(Run<P> run) {
        return runs.remove(run.id, run);
    }

    /** 这一类在跑的个数。 */
    int running(String lane) {
        return (int) runs.values().stream().filter(run -> run.running() && run.lane.equals(lane)).count();
    }

    int queued(String lane) {
        return (int) runs.values().stream().filter(run -> !run.running() && run.lane.equals(lane)).count();
    }

    /**
     * 按排队的顺序挑出这一类能开始的，改成在跑并返回（调用方交给 {@link #start}）：在跑的少于 {@code limit}，并且同一个
     * 网站在跑的少于 {@code perSite}；网站满了的跳过，后面别的网站的可以先走。{@code ready} 为 false 的留在队里。
     */
    List<Run<P>> dispatch(String lane, int limit, int perSite, Predicate<Run<P>> ready) {
        Map<String, Integer> sites = new HashMap<>();
        int busy = 0;
        for (Run<P> run : runs.values()) {
            if (run.running() && run.lane.equals(lane)) {
                busy++;
                if (run.site != null) {
                    sites.merge(run.site, 1, Integer::sum);
                }
            }
        }
        List<Run<P>> started = new ArrayList<>();
        for (Iterator<Run<P>> it = runs.values().iterator(); it.hasNext() && busy < limit; ) {
            Run<P> run = it.next();
            if (run.running() || !run.lane.equals(lane) || !ready.test(run)) {
                continue;
            }
            if (run.site != null && sites.getOrDefault(run.site, 0) >= perSite) {
                continue;
            }
            run.state = State.RUNNING;
            busy++;
            if (run.site != null) {
                sites.merge(run.site, 1, Integer::sum);
            }
            started.add(run);
        }
        return started;
    }

    /** 在运行线程上跑 {@code work}。 */
    void start(Runnable work) {
        pool.submit(Objects.requireNonNull(work));
    }

    @Override
    public void close() {
        pool.shutdownNow();
    }
}
