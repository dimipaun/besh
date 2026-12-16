package io.github.dimipaun.besh.engine.exec;

import static io.github.dimipaun.besh.engine.exec.Fakes.*;
import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.Timeout.ThreadMode;

@Timeout(value = 10, threadMode = ThreadMode.SEPARATE_THREAD)
class VirtualThreadExecutorTest {
    @Test
    void stagesRunOnVirtualThreadsAndKeepOrder() {
        List<Boolean> virtual = new CopyOnWriteArrayList<>();
        var probe = (io.github.dimipaun.besh.api.ShellCommand) (in, out, c) -> {
            virtual.add(Thread.currentThread().isVirtual());
            return cat(0).run(in, out, c);
        };
        Sink out = new Sink();
        int status = new VirtualThreadExecutor().execute(
                List.of(stage(source(0, "a", "b", "c")), stage(probe), stage(probe)), out, false);
        assertThat(status).isZero();
        assertThat(out.events).containsExactly("R:a", "R:b", "R:c");
        assertThat(virtual).containsExactly(true, true);
    }

    @Test
    void propagatorWrapsEveryStageOnTheCallerThread() {
        AtomicInteger wrapped = new AtomicInteger();
        Thread caller = Thread.currentThread();
        var exec = new VirtualThreadExecutor(task -> {
            assertThat(Thread.currentThread()).isSameAs(caller);
            wrapped.incrementAndGet();
            return task;
        }, 64);
        exec.execute(List.of(stage(source(0, "a")), stage(cat(0)), stage(cat(0))), new Sink(), false);
        assertThat(wrapped.get()).isEqualTo(3);
    }

    @Test
    void fullPipeBlocksTheProducer() throws Exception {
        AtomicInteger sent = new AtomicInteger();
        CountDownLatch release = new CountDownLatch(1);
        CountDownLatch started = new CountDownLatch(1);
        var slow = (io.github.dimipaun.besh.api.ShellCommand) (in, out, c) -> {
            started.countDown();
            try {
                release.await();
            } catch (InterruptedException e) {
                return 1;
            }
            return cat(0).run(in, out, c);
        };
        var exec = new VirtualThreadExecutor(task -> task, 4);
        Thread t = Thread.ofVirtual().start(() -> exec.execute(
                List.of(stage((in, out, c) -> {
                    for (int i = 0; i < 100; i++) {
                        sent.incrementAndGet();
                        out.print("x" + i);
                    }
                    return 0;
                }), stage(slow)), new Sink(), false));
        started.await();
        Thread.sleep(200);
        assertThat(sent.get()).isLessThanOrEqualTo(4 + 1);
        release.countDown();
        t.join();
        assertThat(sent.get()).isEqualTo(100);
    }
}
