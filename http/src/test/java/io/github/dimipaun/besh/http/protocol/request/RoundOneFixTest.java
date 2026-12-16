package io.github.dimipaun.besh.http.protocol.request;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.dimipaun.besh.api.Candidate;
import io.github.dimipaun.besh.api.Completion;
import io.github.dimipaun.besh.api.Record;
import io.github.dimipaun.besh.http.protocol.response.NdjsonEventWriter;
import io.github.dimipaun.besh.http.stub.RecordingEventSink;
import io.github.dimipaun.besh.http.wire.Event;
import io.github.dimipaun.besh.http.wire.EventSink;
import io.github.dimipaun.besh.security.DefaultLimits;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** Round-1 fixes on PR 37: refused end vars through the real writer, completion close, small stacks, limits. */
class RoundOneFixTest {
    private static Object nest(int containers) {
        Object o = "leaf";
        for (int i = 0; i < containers; i++) {
            o = List.of(o);
        }
        return o;
    }

    private static List<String> refusedEnd(boolean text, boolean close) {
        var bytes = new ByteArrayOutputStream();
        var w = new NdjsonEventWriter(bytes, DefaultLimits.defaults(), text);
        var a = new SinkAdapter(w);
        a.record(Record.of("a", 1));
        a.error("boom");
        a.record(Record.of("a", 2));
        a.end(0, Map.of("v", nest(1500)));
        if (close) {
            w.close();
        }
        String s = bytes.toString(StandardCharsets.UTF_8);
        return s.isEmpty() ? List.of() : List.of(s.substring(0, s.length() - 1).split("\n", -1));
    }

    @Test
    void recordsModeRefusedEndDeliversOutputThenOneNoticeAndNoEnd() {
        List<String> l = refusedEnd(false, true);
        assertThat(l).containsExactly("{\"type\":\"out\",\"record\":{\"a\":1}}",
                "{\"type\":\"err\",\"message\":\"boom\"}", "{\"type\":\"out\",\"record\":{\"a\":2}}",
                "{\"type\":\"err\",\"message\":\"end variables exceed the output limit\"}");
    }

    @Test
    void textModeRefusedEndDeliversHeldOutputInOrderThenOneNoticeAndNoEnd() {
        List<String> l = refusedEnd(true, true);
        assertThat(l).as("held output delivered").hasSizeGreaterThan(2);
        assertThat(l.getLast()).isEqualTo("{\"type\":\"err\",\"message\":\"end variables exceed the output limit\"}");
        assertThat(l.stream().filter(x -> x.contains("end variables exceed")).count()).isEqualTo(1);
        assertThat(l).noneMatch(x -> x.contains("\"type\":\"end\""));
        int boom = l.indexOf("{\"type\":\"err\",\"message\":\"boom\"}");
        assertThat(boom).as("err in order, between the two tables").isGreaterThan(0).isLessThan(l.size() - 2);
        assertThat(String.join("\n", l)).contains("1").contains("2");
    }

    @Test
    void textModeCloseWithoutEndStillDiscardsHeldOutput() { // abort/cancel: nothing is claimed about partial output
        var bytes = new ByteArrayOutputStream();
        var w = new NdjsonEventWriter(bytes, DefaultLimits.defaults(), true);
        w.send(new Event.Out(Record.of("a", 1)));
        w.close();
        assertThat(bytes.toString(StandardCharsets.UTF_8)).isEmpty();
    }

    @Test
    void textModeFailedWriteStaysCancelledAndWritesNothingMore() {
        var w = new NdjsonEventWriter(new OutputStream() {
            @Override public void write(int b) throws IOException {
                throw new IOException("gone");
            }
        }, DefaultLimits.defaults(), true);
        var a = new SinkAdapter(w);
        a.record(Record.of("a", 1));
        a.end(0, Map.of("v", nest(1500)));
        assertThat(w.cancelled()).isTrue();
        assertThat(w.send(new Event.Err("x"))).isFalse();
    }

    @Test
    void refusedEndOnAPlainSinkIsStillOneErr() {
        RecordingEventSink sink = new RecordingEventSink();
        new SinkAdapter(sink).end(0, Map.of("v", nest(3000)));
        assertThat(sink.events()).containsExactly(new Event.Err("end variables exceed the output limit"));
    }

    /** A sink whose send throws and whose close writes to the response body. */
    private static final class WritingCloseSink implements EventSink, AutoCloseable {
        private final OutputStream body;

        WritingCloseSink(OutputStream body) {
            this.body = body;
        }

        @Override public boolean send(Event event) {
            throw new IllegalStateException("send failed");
        }

        @Override public void close() throws IOException {
            body.write('x');
        }
    }

    @Test
    void completionWhoseSinkClosesWithBytesStartsOnly200() {
        Harness h = new Harness(DefaultLimits.defaults(), RequestOptions.defaults(), s -> s,
                (out, text) -> new WritingCloseSink(out), m -> { });
        h.service.completion = new Completion(List.of(new Candidate("cat", "d")), false);
        h.post("Complete: 2\n\nca");
        assertThat(h.starts).containsExactly(200);
    }

    @Test
    void completionWhoseSinkThrowsAnErrorStillGets500ThenTheErrorPropagates() {
        Harness h = new Harness(DefaultLimits.defaults(), RequestOptions.defaults(), s -> s,
                (out, text) -> new EventSink() {
                    @Override public boolean send(Event event) {
                        throw new LinkageError("boom");
                    }
                }, m -> { });
        h.service.completion = new Completion(List.of(new Candidate("cat", "d")), false);
        assertThatThrownBy(() -> h.post("Complete: 2\n\nca")).isInstanceOf(LinkageError.class);
        assertThat(h.starts).containsExactly(500);
    }

    /** A sink whose send throws an Error and whose close flushes bytes, which starts the 200. */
    private static final class ErrorThenWritingCloseSink implements EventSink, AutoCloseable {
        private final OutputStream body;
        private final List<String> trace;

        ErrorThenWritingCloseSink(OutputStream body, List<String> trace) {
            this.body = body;
            this.trace = trace;
        }

        @Override public boolean send(Event event) {
            throw new LinkageError("boom");
        }

        @Override public void close() throws IOException {
            trace.add("close");
            body.write('x');
        }
    }

    @Test
    void errorFromSendWhoseCloseStartsThe200StillPropagates() {
        List<String> trace = new java.util.ArrayList<>();
        Harness h = new Harness(DefaultLimits.defaults(), RequestOptions.defaults(), s -> s,
                (out, text) -> new ErrorThenWritingCloseSink(out, trace), m -> { });
        h.service.completion = new Completion(List.of(new Candidate("cat", "d")), false);
        assertThatThrownBy(() -> h.post("Complete: 2\n\nca")).isInstanceOf(LinkageError.class);
        assertThat(h.starts).containsExactly(200);
        assertThat(trace).containsExactly("close");
    }

    @Test
    void errorPropagatesEvenWhenTheFiveHundredCannotBeWritten() {
        Harness h = new Harness(DefaultLimits.defaults(), RequestOptions.defaults(), s -> s,
                (out, text) -> new EventSink() {
                    @Override public boolean send(Event event) {
                        throw new LinkageError("boom");
                    }
                }, m -> { });
        h.service.completion = new Completion(List.of(new Candidate("cat", "d")), false);
        List<Integer> starts = new java.util.ArrayList<>();
        assertThatThrownBy(() -> h.handler.handle("POST",
                io.github.dimipaun.besh.http.wire.ProtocolHandler.headers(Harness.good()),
                new java.io.ByteArrayInputStream("Complete: 2\n\nca".getBytes(StandardCharsets.UTF_8)),
                (s, ct, hd) -> {
                    starts.add(s);
                    throw new IOException("client gone");
                })).isInstanceOf(LinkageError.class).hasSuppressedException(new IOException("client gone"));
        assertThat(starts).containsExactly(500);
    }

    @Test
    void anErrorFromTheFiveHundredsOwnStartDoesNotReplaceTheOriginal() {
        Harness h = new Harness(DefaultLimits.defaults(), RequestOptions.defaults(), s -> s,
                (out, text) -> new EventSink() {
                    @Override public boolean send(Event event) {
                        throw new LinkageError("boom");
                    }
                }, m -> { });
        h.service.completion = new Completion(List.of(new Candidate("cat", "d")), false);
        assertThatThrownBy(() -> h.handler.handle("POST",
                io.github.dimipaun.besh.http.wire.ProtocolHandler.headers(Harness.good()),
                new java.io.ByteArrayInputStream("Complete: 2\n\nca".getBytes(StandardCharsets.UTF_8)),
                (s, ct, hd) -> {
                    throw new InternalError("start");
                })).isInstanceOf(LinkageError.class).hasMessage("boom").hasSuppressedException(new InternalError("start"));
    }

    @Test
    void loggerThatThrowsStillRefusesWithA500() {
        Harness h = new Harness(DefaultLimits.defaults(), RequestOptions.defaults(), s -> s,
                (out, text) -> new EventSink() {
                    @Override public boolean send(Event event) {
                        throw new IllegalStateException("send failed");
                    }
                }, m -> {
                    throw new LinkageError("log");
                });
        h.service.completion = new Completion(List.of(new Candidate("cat", "d")), false);
        assertThat(h.post("Complete: 2\n\nca").status()).isEqualTo(500);
        assertThat(h.starts).containsExactly(500);
    }

    @Test
    void shrinkingTheStackStillTakesTheNoticePath() throws Exception {
        Object deep = nest(990);
        for (long stack : new long[] {32 * 1024, 64 * 1024, 128 * 1024}) {
            RecordingEventSink sink = new RecordingEventSink();
            Throwable[] err = {null};
            Thread t = new Thread(null, () -> {
                try {
                    new SinkAdapter(sink).end(0, Map.of("v", deep));
                } catch (Throwable e) {
                    err[0] = e;
                }
            }, "small", stack);
            t.start();
            t.join();
            assertThat(err[0]).as("stack " + stack).isNull();
            assertThat(sink.events()).as("stack " + stack).hasSize(1);
        }
        // at least one of those stacks overflowed: prove the notice path ran
        RecordingEventSink tiny = new RecordingEventSink();
        Thread t = new Thread(null, () -> new SinkAdapter(tiny).end(0, Map.of("v", deep)), "tiny", 32 * 1024);
        t.start();
        t.join();
        assertThat(tiny.events()).containsExactly(new Event.Err("end variables exceed the output limit"));
    }

    @Test
    void outputLimitBelowTheWriterMinimumFailsAtHandlerConstruction() {
        long min = NdjsonEventWriter.MIN_OUTPUT_BYTES;
        assertThatThrownBy(() -> new Harness(DefaultLimits.builder().maxOutputBytes(min - 1).build(),
                RequestOptions.defaults())).isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("maxOutputBytes");
        new Harness(DefaultLimits.builder().maxOutputBytes(min).build(), RequestOptions.defaults());
    }
}
