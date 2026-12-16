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

    private static final io.github.dimipaun.besh.api.ShellCommand NOT_INTERRUPTIBLE = (in, out, c) -> {
        long end = System.nanoTime() + 3_000_000_000L;
        while (System.nanoTime() < end) {
            java.util.concurrent.locks.LockSupport.parkNanos(5_000_000);
        }
        return 0;
    };

    @Test
    void propagatorThrowingBeforeTheBodyFailsTheRunPromptly() {
        Sink out = new Sink();
        long t0 = System.nanoTime();
        int status = new VirtualThreadExecutor(task -> () -> {
            throw new IllegalStateException("secret");
        }, 64).execute(List.of(stage(source(0, "a"), java.time.Duration.ofSeconds(3))), out, false);
        assertThat(status).isEqualTo(1);
        assertThat(out.errors()).containsExactly("command failed: internal error");
        assertThat(System.nanoTime() - t0).isLessThan(2_000_000_000L);
    }

    @Test
    void propagatorThrowingAfterTheBodyKeepsTheStageResult() {
        Sink out = new Sink();
        int status = new VirtualThreadExecutor(task -> () -> {
            task.run();
            throw new IllegalStateException("restore failed");
        }, 64).execute(List.of(stage(source(7, "a"))), out, false);
        assertThat(status).isEqualTo(7);
        assertThat(out.events).containsExactly("R:a");
    }

    @Test
    void wrapThrowingPropagatesToTheCaller() {
        var exec = new VirtualThreadExecutor(task -> {
            throw new IllegalStateException("wrap");
        }, 64);
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> exec.execute(List.of(stage(source(0, "a"))), new Sink(), false))
                .isInstanceOf(IllegalStateException.class);
    }

    @Test
    void completedRunKeepsItsStatusWhenCancellationFlipsAfterTheLastStage() {
        var cancelled = new java.util.concurrent.atomic.AtomicBoolean();
        Sink out = new Sink();
        int status = new VirtualThreadExecutor().execute(List.of(stage((in, o, c) -> {
            o.print("a");
            cancelled.set(true);
            return 0;
        }, cancelled)), out, false);
        assertThat(status).isZero();
        assertThat(out.errors()).isEmpty();
    }

    @Test
    void stageBlockedInsideTheSinkDoesNotHoldTheCallerPastTheGrace() throws Exception {
        CountDownLatch release = new CountDownLatch(1);
        var sink = new Sink() {
            @Override
            public boolean print(String line) {
                boolean interrupted = false;
                while (true) {
                    try {
                        release.await();
                        break;
                    } catch (InterruptedException e) {
                        interrupted = true;
                    }
                }
                return true;
            }
        };
        var exec = new VirtualThreadExecutor(task -> task, 64, 300);
        long t0 = System.nanoTime();
        try {
            int status = exec.execute(List.of(stage(source(0, "a"), java.time.Duration.ofMillis(200))), sink, false);
            assertThat(status).isEqualTo(124);
            assertThat(System.nanoTime() - t0).isLessThan(3_000_000_000L);
        } finally {
            release.countDown();
        }
    }

    @Test
    void stageIgnoringInterruptsIsAbandonedAfterTheGrace() {
        Sink out = new Sink();
        long t0 = System.nanoTime();
        int status = new VirtualThreadExecutor(task -> task, 64, 300).execute(
                List.of(stage(NOT_INTERRUPTIBLE, java.time.Duration.ofMillis(200))), out, false);
        long ms = (System.nanoTime() - t0) / 1_000_000;
        assertThat(status).isEqualTo(124);
        assertThat(ms).isBetween(400L, 2_500L);
        assertThat(out.errors()).containsExactly("execution time limit exceeded");
    }

    @Test
    void failingStageCancelsUnblockedSleepersBesideIt() {
        var pollsFlag = (io.github.dimipaun.besh.api.ShellCommand) (in, out, c) -> {
            while (!c.isCancelled()) {
                try {
                    Thread.sleep(10);
                } catch (InterruptedException e) {
                    // ignore: only the shared flag may stop this stage
                }
            }
            return 124;
        };
        long t0 = System.nanoTime();
        int status = new VirtualThreadExecutor().execute(List.of(stage(sleeper()), stage(pollsFlag),
                stage((in, out, c) -> {
                    throw new IllegalStateException();
                })), new Sink(), false);
        assertThat(status).isEqualTo(1);
        assertThat(System.nanoTime() - t0).isLessThan(3_000_000_000L);
    }

    @Test
    void lastStageCutShortBySinkIsNotAnError() {
        var sink = new Sink() {
            @Override
            public boolean print(String line) {
                return false;
            }
        };
        for (boolean pipefail : new boolean[] {false, true}) {
            assertThat(new VirtualThreadExecutor().execute(
                    List.of(stage((in, o, c) -> o.print("x") ? 0 : 124)), sink, pipefail)).isZero();
        }
    }

    @Test
    void hugeTimeLimitIsACleanFailure() {
        Sink out = new Sink();
        int status = new VirtualThreadExecutor().execute(
                List.of(hugeLimitStage(source(0, "a"))), out, false);
        assertThat(status).isEqualTo(1);
        assertThat(out.events).containsExactly("E:command failed: internal error");
    }
}
