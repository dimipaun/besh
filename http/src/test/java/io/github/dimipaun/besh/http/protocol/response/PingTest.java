package io.github.dimipaun.besh.http.protocol.response;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.dimipaun.besh.api.Record;
import io.github.dimipaun.besh.http.wire.Event;
import java.util.Map;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

class PingTest {

    @Test
    void pingAfterFiveSecondsOfSilence() {
        Support s = new Support();
        s.advanceSeconds(4);
        s.writer.tick();
        assertThat(s.lines()).isEmpty();
        s.advanceSeconds(1);
        s.writer.tick();
        assertThat(s.lines()).containsExactly("{\"type\":\"ping\"}");
        s.writer.tick(); // the ping itself restarts the silence
        assertThat(s.lines()).hasSize(1);
    }

    @Test
    void outputResetsTheSilence() {
        Support s = new Support();
        s.advanceSeconds(4);
        s.writer.send(new Event.Out(Record.of("a", 1)));
        s.advanceSeconds(4);
        s.writer.tick();
        assertThat(s.lines()).hasSize(1);
    }

    @Test
    void noPingAfterEnd() {
        Support s = new Support();
        s.writer.send(new Event.End(0, Map.of()));
        s.advanceSeconds(60);
        s.writer.tick();
        assertThat(s.lines()).hasSize(1);
    }

    @Test
    void pingDoesNotCountAgainstTheOutputLimit() {
        Support s = new Support(io.github.dimipaun.besh.security.DefaultLimits.builder().maxOutputBytes(400).build(), false);
        for (int i = 0; i < 50; i++) {
            s.advanceSeconds(5);
            s.writer.tick();
        }
        assertThat(s.lines()).hasSize(50);
        assertThat(s.writer.cancelled()).isFalse();
        assertThat(s.writer.send(new Event.Out(Record.of("a", 1)))).isTrue();
        assertThat(s.lines()).hasSize(51);
    }

    @Test
    @Timeout(10)
    void listenerOnFailedPingMayCallCancelledFromAnotherThread() {
        var clock = new java.util.concurrent.atomic.AtomicLong(10_000_000_000L);
        var w = new NdjsonEventWriter(new java.io.OutputStream() {
            @Override public void write(int b) throws java.io.IOException {
                throw new java.io.IOException("gone");
            }
        }, io.github.dimipaun.besh.security.DefaultLimits.builder().build(), false, clock::get,
                java.time.Duration.ofSeconds(5));
        w.onCancel(() -> {
            var t = new Thread(w::cancelled);
            t.start();
            try {
                t.join();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        });
        clock.addAndGet(6_000_000_000L);
        w.tick();
        assertThat(w.cancelled()).isTrue();
    }

    @Test
    void onlyAFailedPingAbandonsTheWriter() {
        var failing = new java.io.OutputStream() {
            @Override public void write(int b) throws java.io.IOException {
                throw new java.io.IOException("gone");
            }
        };
        Support ping = new Support(failing);
        ping.writer.tick(); // no silence yet: nothing was written
        assertThat(ping.writer.abandoned()).isFalse();
        ping.advanceSeconds(5);
        ping.writer.tick();
        assertThat(ping.writer.abandoned()).isTrue();

        Support stage = new Support(failing);
        assertThat(stage.writer.send(new Event.Out(Record.of("a", 1)))).isFalse();
        stage.advanceSeconds(5);
        stage.writer.tick();
        assertThat(stage.writer.cancelled()).isTrue();
        assertThat(stage.writer.abandoned()).as("a stage's failed write").isFalse();

        Support limit = new Support(io.github.dimipaun.besh.security.DefaultLimits.builder().maxOutputBytes(130).build(), false);
        limit.writer.send(new Event.Out(Record.of("a", "x".repeat(80))));
        limit.advanceSeconds(5);
        limit.writer.tick();
        assertThat(limit.writer.cancelled()).isTrue();
        assertThat(limit.writer.abandoned()).as("the output limit").isFalse();

        Support healthy = new Support();
        healthy.advanceSeconds(5);
        healthy.writer.tick();
        assertThat(healthy.lines()).hasSize(1);
        assertThat(healthy.writer.abandoned()).as("a ping that was written").isFalse();
    }

    @Test
    @Timeout(10)
    void schedulerDrivesTicks() throws Exception {
        Support s = new Support();
        s.advanceSeconds(10);
        var ses = Executors.newSingleThreadScheduledExecutor();
        try {
            var f = s.writer.schedule(ses);
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(8);
            while (s.lines().isEmpty() && System.nanoTime() < deadline) {
                Thread.sleep(20);
            }
            f.cancel(false);
            assertThat(s.lines()).contains("{\"type\":\"ping\"}");
        } finally {
            ses.shutdownNow();
        }
    }

    @Test
    void schedulingTwiceCancelsTheFirstTick() {
        Support s = new Support();
        var ses = Executors.newSingleThreadScheduledExecutor();
        try {
            var first = s.writer.schedule(ses);
            var second = s.writer.schedule(ses);
            assertThat(first.isCancelled()).isTrue();
            assertThat(second.isCancelled()).isFalse();
            s.writer.send(new Event.Out(Record.of("a", 1)));
            s.writer.send(new Event.End(0, Map.of()));
            assertThat(second.isCancelled()).isTrue();
        } finally {
            ses.shutdownNow();
        }
    }

    @Test
    void truncationCancelsTheTick() {
        Support s = new Support(io.github.dimipaun.besh.security.DefaultLimits.builder().maxOutputBytes(130).build(), false);
        var ses = Executors.newSingleThreadScheduledExecutor();
        try {
            var f = s.writer.schedule(ses);
            s.writer.send(new Event.Out(Record.of("a", "x".repeat(80))));
            assertThat(f.isCancelled()).isTrue();
        } finally {
            ses.shutdownNow();
        }
    }

    @Test
    @Timeout(20)
    void aSenderStalledInTheStreamDoesNotStallTick() throws Exception {
        java.util.concurrent.CountDownLatch inWrite = new java.util.concurrent.CountDownLatch(1);
        java.util.concurrent.CountDownLatch release = new java.util.concurrent.CountDownLatch(1);
        Support s = new Support(new java.io.OutputStream() {
            @Override public void write(int b) {
                inWrite.countDown();
                try {
                    release.await();
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            }
        });
        s.advanceSeconds(10);
        var sender = Executors.newSingleThreadExecutor();
        var ticker = Executors.newSingleThreadExecutor();
        try {
            sender.submit(() -> s.writer.send(new Event.Out(Record.of("a", 1))));
            assertThat(inWrite.await(5, TimeUnit.SECONDS)).isTrue();
            var tick = ticker.submit(s.writer::tick);
            try {
                tick.get(2, TimeUnit.SECONDS); // best effort: a busy lock means skip this tick
            } catch (java.util.concurrent.TimeoutException stalled) {
                throw new AssertionError("tick waited for the lock held by a stalled sender");
            }
            assertThat(ticker.submit(s.writer::abandoned).get(5, TimeUnit.SECONDS)).as("abandoned never blocks").isFalse();
        } finally {
            release.countDown();
            sender.shutdown();
            ticker.shutdown();
        }
    }
}
