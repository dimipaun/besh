package io.github.dimipaun.besh.engine.exec;

import static io.github.dimipaun.besh.engine.exec.Fakes.*;
import static org.assertj.core.api.Assertions.assertThat;

import io.github.dimipaun.besh.Meter;
import io.github.dimipaun.besh.api.Context;
import io.github.dimipaun.besh.api.Executor.Stage;
import io.github.dimipaun.besh.api.Record;
import io.github.dimipaun.besh.api.ShellCommand;
import io.github.dimipaun.besh.record.RecordSize;
import io.github.dimipaun.besh.security.DefaultLimits;
import io.github.dimipaun.besh.spi.Limits;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.Timeout.ThreadMode;

/** Records queued in a pipe or buffered between stages are charged to the budget while they wait. */
@Timeout(value = 20, threadMode = ThreadMode.SEPARATE_THREAD)
class PipeBudgetTest {
    static final Limits LIMITS = DefaultLimits.builder().maxExecutionTime(Duration.ofSeconds(30)).build();
    static final Record ROW = Record.text("x".repeat(100));
    static final long COST = RecordSize.cost(ROW, LIMITS);
    static final String LINE = "x".repeat(100);

    final AtomicBoolean cancelled = new AtomicBoolean();

    Context ctx(Meter m) {
        return Fakes.ctx(LIMITS, cancelled, m);
    }

    Stage st(ShellCommand c, Meter m) {
        return new Stage(c, ctx(m));
    }

    // ---- BoundedPipe ----

    @Test
    void queuedRecordsAreChargedWhileQueuedAndGivenBackAtTake() {
        Meter m = new Meter(100 * COST);
        BoundedPipe p = new BoundedPipe(64, ctx(m), Long.MAX_VALUE);
        for (int i = 0; i < 3; i++) assertThat(p.put(ROW)).isZero();
        assertThat(m.used()).as("three queued").isEqualTo(3 * COST);
        p.take();
        assertThat(m.used()).as("one taken").isEqualTo(2 * COST);
        p.closeConsumer();
        assertThat(m.used()).as("consumer closed: queue dropped").isZero();
        assertThat(m.negative()).isFalse();
    }

    @Test
    void abortGivesBackWhatIsQueued() {
        Meter m = new Meter(100 * COST);
        BoundedPipe p = new BoundedPipe(64, ctx(m), Long.MAX_VALUE);
        p.put(ROW);
        p.put(ROW);
        p.abort();
        assertThat(m.used()).as("abort released the queue").isZero();
        assertThat(m.negative()).isFalse();
    }

    @Test
    void putIsRefusedOverBudgetWhenNothingIsQueuedToWaitFor() {
        Meter m = new Meter(COST - 1);
        BoundedPipe p = new BoundedPipe(64, ctx(m), Long.MAX_VALUE);
        assertThat(p.put(ROW)).isEqualTo(BoundedPipe.OVER_BUDGET);
        assertThat(m.used()).isZero();
    }

    @Test
    void putWaitsForTheConsumerWhenTheBudgetIsFullOfQueuedRecords() throws Exception {
        Meter m = new Meter(2 * COST);
        BoundedPipe p = new BoundedPipe(64, ctx(m), Long.MAX_VALUE);
        p.put(ROW);
        p.put(ROW);
        int[] result = {-1};
        Thread t = Thread.ofVirtual().start(() -> result[0] = p.put(ROW));
        Thread.sleep(100);
        assertThat(result[0]).as("still waiting for budget").isEqualTo(-1);
        p.take();
        t.join(5000);
        assertThat(result[0]).as("queued after the consumer drained one").isZero();
        assertThat(m.peak()).isLessThanOrEqualTo(2 * COST);
        p.abort();
        assertThat(m.used()).isZero();
    }

    @Test
    void abortWakesAProducerWaitingForBudget() throws Exception {
        Meter m = new Meter(COST);
        BoundedPipe p = new BoundedPipe(64, ctx(m), Long.MAX_VALUE);
        p.put(ROW);
        int[] result = {-1};
        Thread t = Thread.ofVirtual().start(() -> result[0] = p.put(ROW));
        Thread.sleep(50);
        p.abort();
        t.join(5000);
        assertThat(result[0]).as("refused as aborted, not over budget").isEqualTo(1);
        assertThat(m.used()).isZero();
        assertThat(m.negative()).isFalse();
    }

    // ---- VirtualThreadExecutor ----

    private static ShellCommand rows(int n) {
        return (in, out, c) -> {
            for (int i = 0; i < n && !c.isCancelled(); i++) {
                if (!out.print(LINE)) break;
            }
            return 0;
        };
    }

    private static ShellCommand endlessRows() {
        return rows(Integer.MAX_VALUE);
    }

    /** Keeps every row it reads, charging each (like sort); fails the run like the toolbox does if refused. */
    private static ShellCommand keepAll(AtomicInteger kept) {
        return (in, out, c) -> {
            long held = 0;
            try {
                for (Record r; (r = in.read()) != null;) {
                    long cost = RecordSize.cost(r, LIMITS);
                    if (!c.charge(cost)) {
                        throw new io.github.dimipaun.besh.util.SizeBudgetExceeded();
                    }
                    held += cost;
                    kept.incrementAndGet();
                }
                return 0;
            } finally {
                c.release(held);
            }
        };
    }

    /** Holds exactly one row at a time (charge the new one, give back the old), like a streaming-with-lookbehind command. */
    private static ShellCommand holdOne(AtomicInteger seen) {
        return (in, out, c) -> {
            long held = 0;
            try {
                for (Record r; (r = in.read()) != null;) {
                    long cost = RecordSize.cost(r, LIMITS);
                    c.release(held);
                    held = 0;
                    if (!c.charge(cost)) {
                        return 1;
                    }
                    held = cost;
                    seen.incrementAndGet();
                }
                return 0;
            } finally {
                c.release(held);
            }
        };
    }

    @Test
    void queuedRowsAreChargedWhileQueuedInTheRealExecutor() {
        Meter m = new Meter(1000 * COST);
        CountDownLatchBox gate = new CountDownLatchBox();
        ShellCommand slowSink = (in, out, c) -> { // does not read until told
            gate.await();
            for (Record r; (r = in.read()) != null;) { }
            return 0;
        };
        Thread opener = Thread.ofVirtual().start(() -> {
            long end = System.nanoTime() + 5_000_000_000L;
            while (m.peak() < 10 * COST && System.nanoTime() < end) Thread.onSpinWait();
            gate.open();
        });
        int status = new VirtualThreadExecutor(t -> t, 10).execute(List.of(st(rows(50), m), st(slowSink, m)), new Sink(), false);
        assertThat(status).isZero();
        assertThat(m.peak()).as("ten rows sat in the pipe, charged").isGreaterThanOrEqualTo(10 * COST);
        assertThat(m.used()).as("all given back").isZero();
        assertThat(m.negative()).isFalse();
        opener.interrupt();
    }

    @Test
    void producerFailsCleanlyWhenOneRowAlreadyExceedsTheBudget() {
        Meter m = new Meter(COST - 1);
        Sink out = new Sink();
        int status = new VirtualThreadExecutor().execute(List.of(st(endlessRows(), m), st(keepAll(new AtomicInteger()), m)), out, false);
        assertThat(status).isEqualTo(1);
        assertThat(out.errors()).singleElement().asString().contains("size limit exceeded");
        assertThat(m.used()).isZero();
        assertThat(m.negative()).isFalse();
    }

    @Test
    void stalledConsumerWithAFullBudgetEndsAtTheTimeLimitWithEverythingReleased() {
        Meter m = new Meter(3 * COST);
        Limits quick = DefaultLimits.builder().maxExecutionTime(Duration.ofMillis(300)).build();
        ShellCommand stalled = (in, out, c) -> {
            try {
                Thread.sleep(60_000);
            } catch (InterruptedException e) {
                return 124;
            }
            return 0;
        };
        Sink out = new Sink();
        int status = new VirtualThreadExecutor().execute(List.of(
                new Stage(endlessRows(), Fakes.ctx(quick, cancelled, m)), new Stage(stalled, Fakes.ctx(quick, cancelled, m))), out, false);
        assertThat(status).as("back-pressure ends at the time limit").isEqualTo(124);
        assertThat(m.peak()).isLessThanOrEqualTo(3 * COST);
        assertThat(m.used()).isZero();
        assertThat(m.negative()).isFalse();
    }

    @Test
    void consumerThatNeedsACharge_whilePipeAndBudgetAreFull_failsInsteadOfDeadlocking() {
        Meter m = new Meter(4 * COST);
        AtomicInteger kept = new AtomicInteger();
        Sink out = new Sink();
        int status = new VirtualThreadExecutor(t -> t, 2).execute(List.of(st(rows(100), m), st(keepAll(kept), m)), out, false);
        assertThat(status).isEqualTo(1);
        assertThat(out.errors()).anyMatch(e -> e.contains("size limit exceeded"));
        assertThat(kept.get()).as("it kept what fit").isPositive().isLessThan(100);
        assertThat(m.peak()).isLessThanOrEqualTo(4 * COST);
        assertThat(m.used()).isZero();
        assertThat(m.negative()).isFalse();
    }

    @Test
    void consumerThatHoldsOneRowAtATimeNeverStallsTheTightBudget() {
        Meter m = new Meter(4 * COST); // pipe of 2, plus the row the consumer holds, plus its next one while it swaps
        AtomicInteger seen = new AtomicInteger();
        Sink out = new Sink();
        int status = new VirtualThreadExecutor(t -> t, 2).execute(List.of(st(rows(500), m), st(holdOne(seen), m)), out, false);
        assertThat(status).isZero();
        assertThat(seen.get()).isEqualTo(500);
        assertThat(m.peak()).isLessThanOrEqualTo(4 * COST);
        assertThat(m.used()).isZero();
    }

    @Test
    void cancelReleasesEverythingQueued() throws Exception {
        Meter m = new Meter(1000 * COST);
        ShellCommand slow = (in, out, c) -> {
            try {
                Thread.sleep(60_000);
            } catch (InterruptedException e) {
                return 124;
            }
            return 0;
        };
        Thread t = Thread.ofVirtual().start(() -> {
            try {
                Thread.sleep(200);
            } catch (InterruptedException e) {
                return;
            }
            cancelled.set(true);
        });
        int status = new VirtualThreadExecutor().execute(List.of(st(endlessRows(), m), st(slow, m)), new Sink(), false);
        assertThat(status).isEqualTo(124);
        assertThat(m.peak()).as("rows were queued").isPositive();
        assertThat(m.used()).as("cancel released the queue").isZero();
        assertThat(m.negative()).isFalse();
        t.join();
    }

    @Test
    void earlyTerminationDownstreamReleasesEverything() {
        Meter m = new Meter(1000 * COST);
        Sink out = new Sink();
        int status = new VirtualThreadExecutor().execute(List.of(st(endlessRows(), m), st(head(3), m)), out, false);
        assertThat(status).isZero();
        assertThat(out.events).hasSize(3);
        assertThat(m.used()).as("head ended early: the queue was dropped").isZero();
        assertThat(m.negative()).isFalse();
    }

    @Test
    void aFailingStageReleasesEverything() {
        Meter m = new Meter(1000 * COST);
        ShellCommand boom = (in, out, c) -> {
            in.read();
            throw new IllegalStateException("secret");
        };
        Sink out = new Sink();
        int status = new VirtualThreadExecutor().execute(List.of(st(endlessRows(), m), st(boom, m), st(cat(0), m)), out, false);
        assertThat(status).isEqualTo(1);
        assertThat(m.used()).isZero();
        assertThat(m.negative()).isFalse();
    }

    @Test
    void anAbandonedStageCannotLeakACharge() throws Exception {
        Meter m = new Meter(1000 * COST);
        ShellCommand stubborn = (in, out, c) -> { // ignores interrupts and the flag, keeps pushing for 600 ms
            long end = System.nanoTime() + 600_000_000L;
            while (System.nanoTime() < end) {
                out.print(LINE);
                try {
                    Thread.sleep(5);
                } catch (InterruptedException e) {
                    // ignored on purpose
                }
            }
            return 0;
        };
        Limits quick = DefaultLimits.builder().maxExecutionTime(Duration.ofMillis(100)).build();
        var exec = new VirtualThreadExecutor(t -> t, 64, 50);
        int status = exec.execute(List.of(new Stage(stubborn, Fakes.ctx(quick, cancelled, m)),
                new Stage(cat(0), Fakes.ctx(quick, cancelled, m))), new Sink(), false);
        assertThat(status).isEqualTo(124);
        assertThat(m.used()).as("at return").isZero();
        Thread.sleep(800);
        assertThat(m.used()).as("after the abandoned stage ended").isZero();
        assertThat(m.negative()).isFalse();
    }

    // ---- SyncExecutor ----

    @Test
    void syncExecutorChargesTheBufferBetweenStagesAndGivesItBack() {
        Meter m = new Meter(1000 * COST);
        Sink out = new Sink();
        int status = new SyncExecutor().execute(List.of(st(rows(20), m), st(cat(0), m), st(cat(0), m)), out, false);
        assertThat(status).isZero();
        assertThat(out.events).hasSize(20);
        assertThat(m.peak()).as("the buffer was charged").isGreaterThanOrEqualTo(20 * COST);
        assertThat(m.used()).isZero();
        assertThat(m.negative()).isFalse();
    }

    @Test
    void syncExecutorFailsWithTheFixedSizeErrorWhenTheBufferDoesNotFit() {
        Meter m = new Meter(5 * COST);
        Sink out = new Sink();
        int status = new SyncExecutor().execute(List.of(st(rows(20), m), st(cat(0), m)), out, false);
        assertThat(status).isEqualTo(1);
        assertThat(out.errors()).singleElement().asString().contains("size limit exceeded");
        assertThat(m.peak()).isLessThanOrEqualTo(5 * COST);
        assertThat(m.used()).isZero();
        assertThat(m.negative()).isFalse();
    }

    @Test
    void syncExecutorReleasesWhenAStageThrowsOrIsCancelled() {
        Meter m = new Meter(1000 * COST);
        ShellCommand boom = (in, out, c) -> {
            in.read();
            throw new IllegalStateException("secret");
        };
        assertThat(new SyncExecutor().execute(List.of(st(rows(20), m), st(boom, m), st(cat(0), m)), new Sink(), false)).isEqualTo(1);
        assertThat(m.used()).as("after a throw").isZero();
        cancelled.set(true);
        new SyncExecutor().execute(List.of(st(rows(20), m), st(cat(0), m)), new Sink(), false);
        assertThat(m.used()).as("after a cancel").isZero();
        assertThat(m.negative()).isFalse();
    }

    @Test
    void syncBufferDoesNotKeepAConsumedRowReachable() {
        Meter m = new Meter(1_000_000);
        List<java.lang.ref.WeakReference<Record>> made = new ArrayList<>();
        ShellCommand producer = (in, out, c) -> {
            for (int i = 0; i < 5; i++) {
                Record r = Record.text("row" + i);
                made.add(new java.lang.ref.WeakReference<>(r));
                out.emit(r);
            }
            return 0;
        };
        boolean[] firstReachable = {true};
        ShellCommand consumer = (in, out, c) -> {
            in.read();
            in.read(); // the buffer is still alive (the stage has not ended); the first row is long consumed
            for (int i = 0; i < 5; i++) System.gc();
            firstReachable[0] = made.get(0).get() != null;
            return 0;
        };
        new SyncExecutor().execute(List.of(st(producer, m), st(consumer, m)), new Sink(), false);
        assertThat(firstReachable[0]).as("the first row was released and dropped by the buffer").isFalse();
    }

    @Test
    void thePerPipeByteCapLeavesTheConsumerRoomToCharge() throws Exception {
        long v = 100 * COST;
        Limits lim = DefaultLimits.builder().maxExecutionTime(Duration.ofSeconds(30)).maxVariableBytes(v).build();
        Meter m = new Meter(v);
        boolean[] consumerCharged = {false};
        ShellCommand consumer = (in, out, c) -> {
            try {
                Thread.sleep(500); // the producer has long saturated the pipe
            } catch (InterruptedException e) {
                return 124;
            }
            long used = m.used();
            consumerCharged[0] = c.charge(v / 4);
            assertThat(used).as("queued bytes stop at half the budget (one pipe) plus one row").isLessThanOrEqualTo(v / 2 + COST);
            c.release(v / 4);
            return 0;
        };
        new VirtualThreadExecutor(t -> t, 100_000).execute(List.of(
                new Stage(endlessRows(), Fakes.ctx(lim, cancelled, m)), new Stage(consumer, Fakes.ctx(lim, cancelled, m))),
                new Sink(), false);
        assertThat(consumerCharged[0]).as("the consumer could still charge for itself").isTrue();
    }

    @Test
    void theContextTheStagesSeeForwardsChargeAndReleaseToTheHost() {
        Meter m = new Meter(1000);
        long[] seen = new long[3];
        boolean[] ok = new boolean[2];
        ShellCommand cmd = (in, out, c) -> {
            ok[0] = c.charge(10);
            seen[0] = m.used();
            c.release(4);
            seen[1] = m.used();
            ok[1] = c.charge(5000); // refused by the host's budget, not swallowed
            return 0;
        };
        new SyncExecutor().execute(List.of(st(cmd, m)), new Sink(), false);
        assertThat(ok).containsExactly(true, false);
        assertThat(seen).startsWith(10, 6);
    }

    /** A one-shot gate usable from virtual threads. */
    private static final class CountDownLatchBox {
        private final java.util.concurrent.CountDownLatch l = new java.util.concurrent.CountDownLatch(1);

        void open() {
            l.countDown();
        }

        void await() {
            try {
                l.await();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }
    }

}
