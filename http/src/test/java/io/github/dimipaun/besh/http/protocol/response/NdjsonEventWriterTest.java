package io.github.dimipaun.besh.http.protocol.response;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.dimipaun.besh.api.Record;
import io.github.dimipaun.besh.http.wire.Event;
import io.github.dimipaun.besh.security.DefaultLimits;
import java.io.IOException;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

class NdjsonEventWriterTest {

    @Test
    void endLineWrittenExactlyOnce() {
        Support s = new Support();
        assertThat(s.writer.send(new Event.End(0, Map.of("a", 1)))).isTrue();
        assertThat(s.writer.send(new Event.End(1, Map.of()))).isFalse();
        assertThat(s.lines()).containsExactly("{\"type\":\"end\",\"status\":0,\"vars\":{\"a\":1}}");
    }

    @Test
    void eventsAfterEndAreIgnored() {
        Support s = new Support();
        s.writer.send(new Event.End(0, Map.of()));
        assertThat(s.writer.send(new Event.Out(Record.of("a", 1)))).isFalse();
        assertThat(s.writer.send(new Event.Ping())).isFalse();
        assertThat(s.lines()).hasSize(1);
    }

    @Test
    void writesEveryEventType() {
        Support s = new Support();
        s.writer.send(new Event.Out(Record.of("n", 1, "inner", Record.of("x", "y"))));
        s.writer.send(new Event.Out(Record.text("hi")));
        s.writer.send(new Event.Err("oops"));
        s.writer.send(new Event.File("./o.json", "https://h/d/abc"));
        s.writer.send(new Event.Candidate("cat", null));
        s.writer.send(new Event.LocalFile());
        s.writer.send(new Event.Detached("job \"1\""));
        assertThat(s.lines()).containsExactly(
                "{\"type\":\"out\",\"record\":{\"n\":1,\"inner\":{\"x\":\"y\"}}}",
                "{\"type\":\"out\",\"record\":{\"line\":\"hi\"}}",
                "{\"type\":\"err\",\"message\":\"oops\"}",
                "{\"type\":\"file\",\"name\":\"./o.json\",\"download\":\"https://h/d/abc\"}",
                "{\"type\":\"candidate\",\"text\":\"cat\",\"description\":null}",
                "{\"type\":\"localFile\"}",
                "{\"type\":\"detached\",\"id\":\"job \\\"1\\\"\"}");
    }

    @Test
    void controlCharactersCannotForgeFraming() {
        Support s = new Support();
        String evil = "a\n{\"type\":\"end\",\"status\":0,\"vars\":{}}\r  \u0085\u0000b";
        s.writer.send(new Event.Out(Record.of("line", evil)));
        s.writer.send(new Event.Err(evil));
        s.writer.send(new Event.File(evil, evil));
        assertThat(s.text().split("\n", -1)).hasSize(4); // three lines plus the empty tail
        assertThat(s.text()).doesNotContain("\r", " ", " ", "\u0085");
        assertThat(s.json()).extracting(n -> n.get("type").asText()).containsExactly("out", "err", "file");
        assertThat(s.json().get(0).get("record").get("line").asText()).isEqualTo(evil);
    }

    @Test
    void unserializableRecordBecomesFixedErrNotice() {
        Support s = new Support();
        assertThat(s.writer.send(new Event.Out(Record.of("secret-name", Double.NaN)))).isTrue();
        assertThat(s.writer.send(new Event.Out(Record.of("k", Double.POSITIVE_INFINITY)))).isTrue();
        assertThat(s.json()).extracting(n -> n.get("type").asText()).containsExactly("err", "err");
        assertThat(s.text()).doesNotContain("secret-name", "NaN", "Infinity");
    }

    private static final String VARS_NOTICE = "{\"type\":\"err\",\"message\":\"end variables exceed the output limit\"}";

    private static void assertVarsOmitted(Support s, AtomicInteger cancels, boolean sent) {
        assertThat(sent).isFalse();
        assertThat(s.lines()).containsExactly(VARS_NOTICE);
        assertThat(s.writer.cancelled()).isFalse();
        assertThat(cancels).hasValue(0);
        assertThat(s.writer.send(new Event.Err("late"))).isFalse(); // ended
        assertThat(s.writer.send(new Event.End(0, Map.of()))).isFalse();
        s.writer.close();
        s.writer.close(); // idempotent
        assertThat(s.lines()).containsExactly(VARS_NOTICE);
    }

    @Test
    void unserializableVarsWriteOneNoticeAndNoEnd() {
        for (Object bad : new Object[] {Double.NaN, deepList(200)}) {
            Support s = new Support();
            AtomicInteger cancels = new AtomicInteger();
            s.writer.onCancel(cancels::incrementAndGet);
            assertVarsOmitted(s, cancels, s.writer.send(new Event.End(0, Map.of("v", bad))));
            assertThat(s.text()).doesNotContain("NaN");
        }
    }

    @Test
    void failedWriteOfTheVarsNoticeCancels() {
        AtomicInteger cancels = new AtomicInteger();
        var w = new NdjsonEventWriter(new OutputStream() {
            @Override public void write(int b) throws IOException {
                throw new IOException("gone");
            }
        }, DefaultLimits.builder().build(), false);
        w.onCancel(cancels::incrementAndGet);
        assertThat(w.send(new Event.End(0, Map.of("v", Double.NaN)))).isFalse();
        assertThat(cancels).hasValue(1);
    }

    static Object deepList(int depth) {
        Object deep = "leaf";
        for (int i = 0; i < depth; i++) {
            deep = List.of(deep);
        }
        return deep;
    }

    private static Object sharedDag() { // 1000 x 1000 x 1000 logical elements, a few KB of heap
        Object l = java.util.Collections.nCopies(1000, "x");
        l = java.util.Collections.nCopies(1000, l);
        return java.util.Collections.nCopies(1000, l);
    }

    @Test
    @Timeout(60)
    void sharedSubtreeValueHitsTheNoticeInsteadOfExhaustingMemory() {
        for (boolean render : new boolean[] {false, true}) {
            Support s = new Support(DefaultLimits.builder().build(), render);
            assertThat(s.writer.send(new Event.Out(Record.of("k", sharedDag())))).isTrue();
            assertThat(s.writer.send(new Event.End(0, Map.of()))).isTrue();
            assertThat(s.json()).extracting(n -> n.get("type").asText()).containsExactly("err", "end");
            assertThat(s.json().get(0).get("message").asText()).isEqualTo("a record could not be serialized");
        }
    }

    @Test
    @Timeout(60)
    void sharedSubtreeWithinTheLimitStillSerializes() {
        Support s = new Support(DefaultLimits.builder().maxOutputBytes(100_000).build(), false);
        Object l = java.util.Collections.nCopies(100, java.util.Collections.nCopies(100, "x"));
        assertThat(s.writer.send(new Event.Out(Record.of("k", l)))).isTrue();
        assertThat(s.json().get(0).get("type").asText()).isEqualTo("out");
    }

    @Test
    void failedWriteCancels() {
        AtomicInteger cancels = new AtomicInteger();
        var w = new NdjsonEventWriter(new OutputStream() {
            @Override public void write(int b) throws IOException {
                throw new IOException("client /secret/path gone");
            }
        }, DefaultLimits.builder().build(), false);
        w.onCancel(cancels::incrementAndGet);
        assertThat(w.cancelled()).isFalse();
        assertThat(w.send(new Event.Err("x"))).isFalse();
        assertThat(w.cancelled()).isTrue();
        assertThat(w.send(new Event.Err("y"))).isFalse();
        assertThat(w.send(new Event.End(0, Map.of()))).isFalse();
        assertThat(cancels).hasValue(1);
        w.onCancel(cancels::incrementAndGet); // late listener runs at once
        assertThat(cancels).hasValue(2);
    }

    @Test
    void listenersRunExactlyOnce() {
        AtomicInteger a = new AtomicInteger();
        AtomicInteger b = new AtomicInteger();
        var w = new NdjsonEventWriter(new OutputStream() {
            @Override public void write(int x) throws IOException {
                throw new IOException("gone");
            }
        }, DefaultLimits.builder().build(), false);
        w.onCancel(a::incrementAndGet);
        w.send(new Event.Err("x"));
        w.send(new Event.Err("y"));
        w.onCancel(b::incrementAndGet);
        w.onCancel(b::incrementAndGet);
        assertThat(a).hasValue(1);
        assertThat(b).hasValue(2);
    }

    @Test
    @Timeout(20)
    void concurrentRegistrationRunsEachListenerOnce() throws Exception {
        for (int round = 0; round < 200; round++) {
            var w = new NdjsonEventWriter(new OutputStream() {
                @Override public void write(int x) throws IOException {
                    throw new IOException("gone");
                }
            }, DefaultLimits.builder().build(), false);
            AtomicInteger runs = new AtomicInteger();
            CountDownLatch go = new CountDownLatch(1);
            var t = new Thread(() -> {
                try {
                    go.await();
                } catch (InterruptedException e) {
                    return;
                }
                w.onCancel(runs::incrementAndGet);
            });
            t.start();
            go.countDown();
            w.send(new Event.Err("x"));
            t.join();
            assertThat(runs).hasValue(1);
        }
    }

    @Test
    @Timeout(20)
    void concurrentSendsNeverInterleaveLines() throws Exception {
        var sink = new java.io.ByteArrayOutputStream();
        var slow = new OutputStream() { // unsynchronized, byte by byte: only the writer's lock keeps lines whole
            @Override public void write(int b) {
                sink.write(b);
                if ((b & 15) == 0) {
                    Thread.yield();
                }
            }
        };
        Support s = new Support(slow);
        int threads = 8;
        int per = 500;
        var pool = Executors.newFixedThreadPool(threads);
        CountDownLatch go = new CountDownLatch(1);
        for (int t = 0; t < threads; t++) {
            int id = t;
            pool.submit(() -> {
                go.await();
                for (int i = 0; i < per; i++) {
                    s.writer.send(new Event.Out(Record.of("t", id, "i", i, "pad", "x".repeat(200))));
                }
                return null;
            });
        }
        go.countDown();
        pool.shutdown();
        assertThat(pool.awaitTermination(15, TimeUnit.SECONDS)).isTrue();
        s.bytes.writeBytes(sink.toByteArray());
        List<Integer> next = new ArrayList<>(java.util.Collections.nCopies(threads, 0));
        for (var n : s.json()) { // each thread's own events stay in order
            int id = n.get("record").get("t").asInt();
            assertThat(n.get("record").get("i").asInt()).isEqualTo(next.get(id));
            next.set(id, next.get(id) + 1);
        }
        assertThat(s.lines()).hasSize(threads * per);
    }

    @Test
    void aThrowingCancelListenerDoesNotStopTheOthers() {
        var failing = new java.io.OutputStream() {
            public void write(int b) throws java.io.IOException {
                throw new java.io.IOException("x");
            }
        };
        Support s = new Support(failing);
        var ran = new java.util.concurrent.atomic.AtomicInteger();
        s.writer.onCancel(() -> {
            throw new IllegalStateException("boom");
        });
        s.writer.onCancel(ran::incrementAndGet);
        s.writer.send(new Event.Err("x"));
        assertThat(ran).hasValue(1);
    }


    /** Runs on a thread with a tiny stack and rethrows anything it threw, so an escaping StackOverflowError fails the test. */
    private static void onSmallStack(Runnable r) throws Exception {
        Throwable[] thrown = {null};
        Thread t = new Thread(null, () -> {
            try {
                r.run();
            } catch (Throwable e) {
                thrown[0] = e;
            }
        }, "small-stack", 128 * 1024);
        t.start();
        t.join();
        if (thrown[0] != null) {
            throw new AssertionError("send threw " + thrown[0], thrown[0]);
        }
    }

    @Test
    void deepVarsThatOverflowTheSendersStackTakeTheNoticePathWithoutCopyingAgain() throws Exception {
        Object[] deep = {null};
        Thread builder = new Thread(null, () -> {
            Object o = "leaf";
            for (int i = 0; i < 990; i++) {
                o = List.of(o);
            }
            deep[0] = o;
        }, "big-stack", 512L * 1024 * 1024);
        builder.start();
        builder.join();
        var end = new Event.End(0, Map.of("v", deep[0])); // the one copy, on the test thread
        Support s = new Support(DefaultLimits.builder().maxVarNestingDepth(2000).build(), false);
        boolean[] sent = {true};
        onSmallStack(() -> sent[0] = s.writer.send(end));
        assertThat(sent[0]).as("end with vars the codec cannot walk on this stack").isFalse();
        assertThat(s.lines()).containsExactly(VARS_NOTICE);
        assertThat(s.writer.send(new Event.End(0, Map.of()))).as("a later end must not wipe the client's vars").isFalse();
        assertThat(s.lines()).containsExactly(VARS_NOTICE);
    }

    /** Accepts {@code okBytes} bytes, then throws once mid-line; later writes succeed, as on a flaky stream. */
    private static final class Dropping extends OutputStream {
        final StringBuilder got = new StringBuilder();
        private final int okBytes;
        private boolean tripped;

        Dropping(int okBytes) {
            this.okBytes = okBytes;
        }

        @Override public void write(int b) throws IOException {
            if (got.length() == okBytes && !tripped) {
                tripped = true;
                throw new IOException("gone");
            }
            got.append((char) b);
        }
    }

    @Test
    void endIsNotWrittenAfterTheHeldRunFailedHalfWay() {
        Dropping out = new Dropping(10);
        var w = new NdjsonEventWriter(out, DefaultLimits.builder().build(), true);
        assertThat(w.send(new Event.Out(Record.of("a", 1)))).isTrue(); // held for the table render
        assertThat(w.send(new Event.End(0, Map.of("v", 1)))).isFalse();
        assertThat(out.got.toString()).as("nothing may follow the torn line").doesNotContain("\"end\"").doesNotContain("err");
        assertThat(w.cancelled()).isTrue();
    }
}
