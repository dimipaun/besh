package io.github.dimipaun.besh.engine.exec;

import static io.github.dimipaun.besh.engine.exec.Fakes.*;
import static org.assertj.core.api.Assertions.assertThat;

import io.github.dimipaun.besh.api.Executor.Stage;
import io.github.dimipaun.besh.api.ShellCommand;
import io.github.dimipaun.besh.expr.ExpressionEvaluationException;
import io.github.dimipaun.besh.util.RegexBudgetExceeded;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.Timeout.ThreadMode;

@Timeout(value = 10, threadMode = ThreadMode.SEPARATE_THREAD)
class CancellationTest {
    /** Blocks reading input that never comes, until cancelled. */
    private static final ShellCommand BLOCKED = (in, out, c) -> {
        in.read();
        return 124;
    };

    @Test
    void contextCancelInterruptsAllStages() throws Exception {
        AtomicBoolean cancel = new AtomicBoolean();
        Sink out = new Sink();
        var ctx = ctx(Duration.ofSeconds(30), cancel);
        CountDownLatch up = new CountDownLatch(1);
        ShellCommand never = (in, o, c) -> {
            up.countDown();
            return sleeper().run(in, o, c);
        };
        AtomicInteger result = new AtomicInteger(-1);
        Thread t = Thread.ofVirtual().start(() -> result.set(new VirtualThreadExecutor().execute(
                List.of(new Stage(never, ctx), new Stage(BLOCKED, ctx)), out, false)));
        up.await();
        cancel.set(true);
        t.join();
        assertThat(result.get()).isEqualTo(124);
        assertThat(out.errors()).containsExactly("cancelled");
    }

    @Test
    void interruptingTheCallerCancels() throws Exception {
        AtomicInteger result = new AtomicInteger(-1);
        AtomicBoolean flag = new AtomicBoolean();
        Thread t = Thread.ofPlatform().start(() -> {
            result.set(new VirtualThreadExecutor().execute(List.of(stage(sleeper()), stage(BLOCKED)), new Sink(), false));
            flag.set(Thread.currentThread().isInterrupted());
        });
        Thread.sleep(100);
        t.interrupt();
        t.join();
        assertThat(result.get()).isEqualTo(124);
        assertThat(flag.get()).isTrue();
    }

    @Test
    void failingStageCancelsTheOthers() {
        AtomicInteger sent = new AtomicInteger();
        Sink out = new Sink();
        int status = new VirtualThreadExecutor().execute(List.of(
                stage((in, o, c) -> {
                    while (o.print("n" + sent.incrementAndGet())) {
                        // endless, ignores isCancelled: only the pipe unwinding stops it
                    }
                    return 0;
                }),
                stage((in, o, c) -> {
                    o.print("go");
                    throw new IllegalStateException("secret-detail");
                }),
                stage(BLOCKED)), out, true);
        assertThat(status).isEqualTo(1);
        assertThat(out.errors()).containsExactly("command failed: internal error");
    }

    @Test
    void expressionAndRegexExceptionsGiveAFixedMessage() {
        for (var e : List.of(make(ExpressionEvaluationException.class), make(RegexBudgetExceeded.class))) {
            Sink out = new Sink();
            int status = new VirtualThreadExecutor().execute(List.of(stage((in, o, c) -> {
                throw e;
            })), out, false);
            assertThat(status).isEqualTo(1);
            assertThat(out.errors()).containsExactly("command failed: expression or pattern limit exceeded");
        }
    }

    @Test
    void stackOverflowAndOutOfMemoryFailTheStageAndCancelThePipeline() {
        for (Error err : List.of(new StackOverflowError(), new OutOfMemoryError("secret-detail"))) {
            Sink out = new Sink();
            AtomicInteger sent = new AtomicInteger();
            int status = new VirtualThreadExecutor().execute(List.of(
                    stage(endless(sent, 0)),
                    stage((in, o, c) -> {
                        in.read();
                        throw err;
                    })), out, false);
            assertThat(status).isEqualTo(1);
            assertThat(out.errors()).containsExactly("command failed: out of resources");
        }
    }

    @Test
    void syncExecutorMapsFailuresToo() {
        Sink out = new Sink();
        int status = new SyncExecutor().execute(List.of(stage((in, o, c) -> {
            throw new StackOverflowError();
        }), stage(cat(0))), out, false);
        assertThat(status).isEqualTo(1);
        assertThat(out.errors()).containsExactly("command failed: out of resources");
    }
}
