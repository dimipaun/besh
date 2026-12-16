package io.github.dimipaun.besh.engine.exec;

import static io.github.dimipaun.besh.engine.exec.Fakes.*;
import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.Timeout.ThreadMode;

@Timeout(value = 30, threadMode = ThreadMode.SEPARATE_THREAD)
class ThreadStartFailureTest {
    @Test
    void aThreadThatCannotStartFailsTheRunAndStopsTheStagesAlreadyRunning() {
        CountDownLatch interrupted = new CountDownLatch(1);
        AtomicInteger created = new AtomicInteger();
        VirtualThreadExecutor exec = new VirtualThreadExecutor(t -> t, BoundedPipe.DEFAULT_CAPACITY, 600_000, // far above the @Timeout: only the latch countdown lets the run end
                 body -> {
            Thread real = Thread.ofVirtual().unstarted(body);
            if (created.getAndIncrement() < 1) return real;
            return new Thread(() -> { }) {
                @Override public synchronized void start() {
                    throw new OutOfMemoryError("unable to create native thread");
                }
            };
        });
        Sink out = new Sink();
        int status = exec.execute(List.of(stage((in, o, c) -> {
            try {
                Thread.sleep(60_000);
            } catch (InterruptedException e) {
                interrupted.countDown();
            }
            return 0;
        }), stage(cat(0))), out, false);
        assertThat(status).isEqualTo(1);
        assertThat(interrupted.getCount()).as("the running stage was interrupted").isZero();
        assertThat(out.errors()).containsExactly("command failed: out of resources");
    }

    @Test
    void aThrowingSinkOnTheStartFailurePathStillStopsTheStagesAlreadyRunning() {
        CountDownLatch interrupted = new CountDownLatch(1);
        AtomicInteger created = new AtomicInteger();
        VirtualThreadExecutor exec = new VirtualThreadExecutor(t -> t, BoundedPipe.DEFAULT_CAPACITY, 600_000, // far above the @Timeout: only the latch countdown lets the run end
                 body -> {
            Thread real = Thread.ofVirtual().unstarted(body);
            if (created.getAndIncrement() < 1) return real;
            return new Thread(() -> { }) {
                @Override public synchronized void start() {
                    throw new OutOfMemoryError("unable to create native thread");
                }
            };
        });
        Sink out = new Sink() {
            @Override public void err(String message) {
                throw new IllegalStateException("sink broken");
            }
        };
        int status = exec.execute(List.of(stage((in, o, c) -> {
            try {
                Thread.sleep(60_000);
            } catch (InterruptedException e) {
                interrupted.countDown();
            }
            return 0;
        }), stage(cat(0))), out, false);
        assertThat(status).isEqualTo(1);
        assertThat(interrupted.getCount()).as("the running stage was interrupted").isZero();
    }
}
