package jobapply.workflow;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Clock;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;

class RuntimeEventsTest {

    /** 流式增量（P002-T03）只推给连着的订阅：不占序号、不进缓冲，带 Last-Event-ID 重连时不补发。 */
    @Test
    void deltasReachLiveSubscribersButAreNeverReplayed() throws InterruptedException {
        RuntimeEvents events = new RuntimeEvents(Clock.systemUTC());
        java.util.List<RuntimeEvents.Event> live = new java.util.concurrent.CopyOnWriteArrayList<>();
        CountDownLatch got = new CountDownLatch(2);
        events.subscribe(null, events.session("s1", java.util.Set.of()), event -> {
            live.add(event);
            got.countDown();
        }, () -> { });
        String before = events.subscribe(null, events.all(), event -> { }, () -> { }).position();

        events.observer("s1", null).delta(new jobapply.harness.runtime.ModelCaller.Delta("text", "你好"));
        events.changed("s1", null);

        assertThat(got.await(5, TimeUnit.SECONDS)).isTrue();
        assertThat(live.getFirst().name()).isEqualTo(RuntimeEvents.DELTA);
        assertThat(live.getFirst().seq()).isZero();
        RuntimeEvents.Subscription replay = events.subscribe(before, events.all(), event -> { }, () -> { });
        assertThat(replay.reset()).isFalse();
        assertThat(replay.backlog()).extracting(RuntimeEvents.Event::name).containsExactly(RuntimeEvents.CHANGED);
    }

    /** 连接卡住时积压到上限就断开（C006-fix-2 最终审查第 4 条）；发布的一方不被挡住。 */
    @Test
    void stalledSubscriberIsDroppedOnceItsBacklogIsFull() throws InterruptedException {
        RuntimeEvents events = new RuntimeEvents(Clock.systemUTC());
        CountDownLatch release = new CountDownLatch(1);
        CountDownLatch dropped = new CountDownLatch(1);
        events.subscribe(null, events.all(), event -> {
            try {
                release.await();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }, dropped::countDown);
        try {
            // 投递任务最多取走一条卡在 sink 里，其余在队列里；多两条一定超过上限
            for (int i = 0; i < RuntimeEvents.BUFFER + 2; i++) {
                events.changed("s1", "j1");
            }
            assertThat(dropped.await(10, TimeUnit.SECONDS)).isTrue();
        } finally {
            release.countDown();
        }
    }
}
