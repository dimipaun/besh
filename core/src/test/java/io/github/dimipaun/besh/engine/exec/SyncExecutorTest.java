package io.github.dimipaun.besh.engine.exec;

import static io.github.dimipaun.besh.engine.exec.Fakes.*;
import static org.assertj.core.api.Assertions.assertThat;

import io.github.dimipaun.besh.api.Executor.Stage;
import io.github.dimipaun.besh.security.DefaultLimits;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.Timeout.ThreadMode;

@Timeout(value = 10, threadMode = ThreadMode.SEPARATE_THREAD)
class SyncExecutorTest {
    @Test
    void runsOnCallerThreadAndPushesToOutput() {
        AtomicReference<Thread> ran = new AtomicReference<>();
        Sink out = new Sink();
        int status = new SyncExecutor().execute(List.of(
                stage((in, o, c) -> {
                    ran.set(Thread.currentThread());
                    o.print("a");
                    o.print("b");
                    return 0;
                }),
                stage(cat(0))), out, false);
        assertThat(status).isZero();
        assertThat(out.events).containsExactly("R:a", "R:b");
        assertThat(ran.get()).isSameAs(Thread.currentThread());
    }

    @Test
    void statusIsLastStage() {
        assertThat(new SyncExecutor().execute(List.of(stage(source(5, "x")), stage(cat(0))), new Sink(), false)).isZero();
        assertThat(new SyncExecutor().execute(List.of(stage(source(0, "x")), stage(cat(3))), new Sink(), false)).isEqualTo(3);
    }

    @Test
    void errorsStayInOrderWithOutput() {
        Sink out = new Sink();
        new SyncExecutor().execute(List.of(stage((in, o, c) -> {
            o.print("a");
            o.err("warn");
            o.print("b");
            return 0;
        })), out, false);
        assertThat(out.events).containsExactly("R:a", "E:warn", "R:b");
    }

    @Test
    void timeLimitStopsAnEndlessProducer() {
        Sink out = new Sink();
        AtomicInteger sent = new AtomicInteger();
        int status = new SyncExecutor().execute(
                List.of(stage((in, o, c) -> {
                    while (!c.isCancelled() && o.print("n" + sent.incrementAndGet())) {
                        java.util.concurrent.locks.LockSupport.parkNanos(1_000_000);
                    }
                    return 0;
                }, Duration.ofMillis(150)), stage(cat(0))), out, false);
        assertThat(status).isEqualTo(124);
        assertThat(out.errors()).contains("execution time limit exceeded");
    }

    @Test
    void intermediateBufferIsBounded() {
        var limits = DefaultLimits.builder().maxBufferedRows(10).build();
        var ctx = Fakes.ctx(Duration.ofSeconds(30), new AtomicBoolean());
        Stage first = new Stage(endless(new AtomicInteger(), 0), limitedCtx(ctx, limits));
        Sink out = new Sink();
        int status = new SyncExecutor().execute(List.of(first, stage(cat(0))), out, false);
        assertThat(status).isEqualTo(1);
        assertThat(out.errors()).containsExactly("intermediate result exceeds the buffered row limit");
    }

    private static io.github.dimipaun.besh.api.Context limitedCtx(io.github.dimipaun.besh.api.Context base,
            io.github.dimipaun.besh.spi.Limits limits) {
        return (io.github.dimipaun.besh.api.Context) java.lang.reflect.Proxy.newProxyInstance(
                base.getClass().getClassLoader(), new Class<?>[] {io.github.dimipaun.besh.api.Context.class},
                (p, m, a) -> m.getName().equals("limits") ? limits : m.invoke(base, a));
    }

    @Test
    void firstCauseWinsBetweenDeadlineAndCancel() {
        var cancelled = new java.util.concurrent.atomic.AtomicBoolean();
        Sink out = new Sink();
        int status = new SyncExecutor().execute(List.of(stage((in, o, c) -> {
            java.util.concurrent.locks.LockSupport.parkNanos(150_000_000L);
            cancelled.set(true);
            c.isCancelled();
            return 0;
        }, cancelled, Duration.ofMillis(50))), out, false);
        assertThat(status).isEqualTo(124);
        assertThat(out.errors()).containsExactly("execution time limit exceeded");
        out = new Sink();
        status = new SyncExecutor().execute(List.of(stage(source(0, "a"), new java.util.concurrent.atomic.AtomicBoolean(true))), out, false);
        assertThat(status).isEqualTo(124);
        assertThat(out.errors()).containsExactly("cancelled");
    }

    @Test
    void lastStageCutShortBySinkIsNotAnError() {
        var sink = new Sink() {
            @Override
            public boolean print(String line) {
                return false;
            }
        };
        assertThat(new SyncExecutor().execute(List.of(stage((in, o, c) -> o.print("x") ? 0 : 124)), sink, false)).isZero();
    }

    @Test
    void hugeTimeLimitIsACleanFailure() {
        Sink out = new Sink();
        int status = new SyncExecutor().execute(List.of(hugeLimitStage(source(0, "a"))), out, false);
        assertThat(status).isEqualTo(1);
        assertThat(out.events).containsExactly("E:command failed: internal error");
    }
}
