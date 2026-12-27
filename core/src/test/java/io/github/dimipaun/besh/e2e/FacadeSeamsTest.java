package io.github.dimipaun.besh.e2e;

import static io.github.dimipaun.besh.e2e.E2e.*;
import static org.assertj.core.api.Assertions.assertThat;

import io.github.dimipaun.besh.Shell;
import io.github.dimipaun.besh.security.DefaultLimits;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

class FacadeSeamsTest {
    @Test
    void blocksAreDroppedFromEndVariablesAndOtherValuesPassThroughUnchanged() {
        Sink s = run(shell(), "n=1\nl=[1, 2]", Map.of("keep", Map.of("a", 1), "bad", new Object()), Map.of(), Set.of());
        assertThat(s.errors).isEmpty();
        assertThat(s.vars).doesNotContainKey("bad").containsEntry("keep", Map.of("a", 1)).containsKey("n").containsKey("l");
    }

    @Test
    void oneLimitsObjectServesShellAndDefaultStager() {
        DefaultLimits limits = DefaultLimits.builder().maxStagedObjectBytes(8).build();
        Shell shell = builder().limits(limits).build();
        assertThat(shell.limits()).isSameAs(limits);
        Sink s = run(shell, "echo '0123456789abcdef' > big");
        assertThat(s.status).isNotZero(); // the stager refuses a 17-byte object: the same limits reached it
    }

    @Test
    void scriptLengthLimitComesFromTheSuppliedLimits() {
        Shell shell = builder().limits(DefaultLimits.builder().maxScriptLength(10).build()).build();
        assertThat(shell.prepare(USER, "echo aaaaaaaaaaaaaaaaaaaa", Map.of(), Map.of(), Set.of(), false))
                .isInstanceOf(io.github.dimipaun.besh.api.ShellService.Prepared.Invalid.class);
    }

    @Test
    void deepNestingNearTheParserCeilingNeverEscapesTheEngineThread() {
        int ok = 0;
        for (int n : new int[] {10, 20, 25, 30, 35, 40, 50, 60}) {
            String script = "echo a\"b$(".repeat(n) + "echo x" + ")c\"d".repeat(n);
            Sink s = run(builder().limits(DefaultLimits.builder().maxLiteralNestingDepth(64).build()).build(), script);
            assertThat(s.ends).isEqualTo(1);
            assertThat(s.errors.toString()).doesNotContain("internal error").doesNotContain("StackOverflow")
                    .doesNotContain("nested too deeply");
            if (s.errors.isEmpty()) ok++;
        }
        assertThat(ok).isGreaterThan(2);
    }

    @Test
    void interpreterUsesTheSuppliedLimits() {
        Shell shell = builder().limits(DefaultLimits.builder().maxLoopIterations(3).build()).build();
        Sink s = run(shell, "for u in $(list-users); do echo a; done\nfor i in [1, 2, 3, 4, 5]; do echo $i; done");
        assertThat(s.errors).anyMatch(e -> e.contains("iteration"));
    }

    @Test
    void interruptCancelsARunAndStillEndsOnce() throws Exception {
        Shell shell = builder().command(Sleeper.class).authorizer(
                io.github.dimipaun.besh.security.AllowListAuthorizer.of("sleeper")).build();
        Sink[] box = new Sink[1];
        Thread t = new Thread(() -> box[0] = run(shell, "sleeper"));
        t.start();
        Sleeper.STARTED.await();
        t.interrupt();
        t.join(10_000);
        assertThat(t.isAlive()).isFalse();
        assertThat(box[0].ends).isEqualTo(1);
    }

    @Test
    @Timeout(60)
    void aSinkThatIsCancelledStopsASilentRunWithoutInterruptingTheCaller() throws Exception {
        for (boolean byThrowing : new boolean[] {false, true}) {
            Silent.reset(1);
            PolledSink sink = new PolledSink();
            Caller caller = new Caller(silentShell(), sink);
            assertThat(Silent.started.await(20, TimeUnit.SECONDS)).isTrue();
            sink.throwing = byThrowing;
            sink.gone = true;
            assertThat(Silent.interrupts.await(20, TimeUnit.SECONDS)).as("the command was interrupted").isTrue();
            Silent.release.countDown();
            assertThat(caller.interruptedAfterRun()).isFalse();
            assertThat(Silent.sawCancelled).isTrue();
            assertThat(sink.ends).isEqualTo(1);
        }
    }

    @Test
    @Timeout(60)
    void aCancelledSinkInterruptsTheEngineThreadOnlyOnce() throws Exception {
        Silent.reset(2);
        PolledSink sink = new PolledSink();
        Caller caller = new Caller(silentShell(), sink);
        assertThat(Silent.started.await(20, TimeUnit.SECONDS)).isTrue();
        sink.gone = true;
        assertThat(Silent.first.await(20, TimeUnit.SECONDS)).isTrue();
        // the shell stops asking once told, so there is no later poll to wait for: about ten poll steps must stay quiet
        assertThat(Silent.interrupts.await(1, TimeUnit.SECONDS)).as("a second interrupt").isFalse();
        Silent.release.countDown();
        assertThat(caller.interruptedAfterRun()).isFalse();
    }

    @Test
    @Timeout(60)
    void anInterruptFromTheHostStaysSetWhenTheSinkIsCancelledAfterwards() throws Exception {
        Silent.reset(2);
        PolledSink sink = new PolledSink();
        Caller caller = new Caller(silentShell(), sink);
        assertThat(Silent.started.await(20, TimeUnit.SECONDS)).isTrue();
        caller.thread.interrupt();
        assertThat(Silent.first.await(20, TimeUnit.SECONDS)).as("the command saw it, and ignores it").isTrue();
        sink.gone = true;
        assertThat(Silent.interrupts.await(20, TimeUnit.SECONDS)).as("the sink's own interrupt").isTrue();
        Silent.release.countDown();
        assertThat(caller.interruptedAfterRun()).isTrue();
        assertThat(sink.ends).isEqualTo(1);
    }

    @Test
    @Timeout(60)
    void aSinkThatIsNotCancelledIsPolledAndLeavesTheRunAlone() throws Exception {
        Silent.reset(1);
        PolledSink sink = new PolledSink();
        Caller caller = new Caller(silentShell(), sink);
        assertThat(sink.polls.await(5, TimeUnit.SECONDS)).as("three polls, 100 ms apart").isTrue();
        Silent.release.countDown();
        assertThat(caller.interruptedAfterRun()).isFalse();
        assertThat(Silent.interrupts.getCount()).isEqualTo(1);
        assertThat(Silent.sawCancelled).isFalse();
        assertThat(sink.status).isZero();
        assertThat(new Sink().cancelled()).as("the default").isFalse();
    }

    private static Shell silentShell() {
        return builder().command(Silent.class).authorizer(
                io.github.dimipaun.besh.security.AllowListAuthorizer.of("silent")).build();
    }

    /** Runs {@code silent} on its own thread and remembers that thread's interrupt flag after {@code run} returned. */
    private static final class Caller {
        private final AtomicBoolean interrupted = new AtomicBoolean();
        final Thread thread;

        Caller(Shell shell, Sink sink) {
            thread = new Thread(() -> {
                shell.run(USER, "silent", Map.of(), Map.of(), Set.of(), false, sink);
                interrupted.set(Thread.currentThread().isInterrupted());
            });
            thread.setDaemon(true);
            thread.start();
        }

        boolean interruptedAfterRun() throws InterruptedException {
            thread.join(20_000);
            assertThat(thread.isAlive()).isFalse();
            return interrupted.get();
        }
    }

    private static final class PolledSink extends Sink {
        final CountDownLatch polls = new CountDownLatch(3);
        volatile boolean gone;
        volatile boolean throwing;

        @Override
        public boolean cancelled() {
            polls.countDown();
            if (gone && throwing) throw new IllegalStateException("broken sink");
            return gone;
        }
    }

    /** Emits nothing and ignores interruption: it only counts the interrupts, until it is released. */
    @picocli.CommandLine.Command(name = "silent")
    @io.github.dimipaun.besh.api.Accepts(io.github.dimipaun.besh.api.InputKind.NONE)
    @io.github.dimipaun.besh.api.Emits(io.github.dimipaun.besh.api.OutputKind.NONE)
    public static class Silent implements io.github.dimipaun.besh.api.ShellCommand {
        static volatile CountDownLatch started;
        static volatile CountDownLatch first;
        static volatile CountDownLatch interrupts;
        static volatile CountDownLatch release;
        static volatile boolean sawCancelled;

        static void reset(int expectedInterrupts) {
            started = new CountDownLatch(1);
            first = new CountDownLatch(1);
            interrupts = new CountDownLatch(expectedInterrupts);
            release = new CountDownLatch(1);
            sawCancelled = false;
        }

        public int run(io.github.dimipaun.besh.api.Input in, io.github.dimipaun.besh.api.Output out,
                io.github.dimipaun.besh.api.Context ctx) {
            started.countDown();
            while (true) {
                try {
                    release.await();
                    sawCancelled = ctx.isCancelled();
                    return 0;
                } catch (InterruptedException e) {
                    first.countDown();
                    interrupts.countDown();
                }
            }
        }
    }

    @picocli.CommandLine.Command(name = "sleeper")
    @io.github.dimipaun.besh.api.Accepts(io.github.dimipaun.besh.api.InputKind.NONE)
    @io.github.dimipaun.besh.api.Emits(io.github.dimipaun.besh.api.OutputKind.NONE)
    public static class Sleeper implements io.github.dimipaun.besh.api.ShellCommand {
        static final java.util.concurrent.CountDownLatch STARTED = new java.util.concurrent.CountDownLatch(1);

        public int run(io.github.dimipaun.besh.api.Input in, io.github.dimipaun.besh.api.Output out,
                io.github.dimipaun.besh.api.Context ctx) {
            STARTED.countDown();
            long end = System.nanoTime() + 20_000_000_000L;
            while (!ctx.isCancelled() && System.nanoTime() < end) {
                try { Thread.sleep(10); } catch (InterruptedException e) { break; }
            }
            return 0;
        }
    }
}
