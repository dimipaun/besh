package io.github.dimipaun.besh.http.protocol.request;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.dimipaun.besh.api.Candidate;
import io.github.dimipaun.besh.api.Completion;
import io.github.dimipaun.besh.http.wire.Event;
import io.github.dimipaun.besh.http.wire.EventSink;
import io.github.dimipaun.besh.http.wire.ProtocolHandler;
import io.github.dimipaun.besh.security.DefaultLimits;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

/** Round-2 fixes on PR 42: a throwing finally must not replace the original Error nor start a second response. */
class RoundTwoFixTest {
    private static final String ORIGIN = "https://app.example";

    /** What the sink's close does: nothing, write, throw an IOException, throw an Error, or write then throw an Error. */
    enum Close { OK, WRITES, IOE, ERROR, WRITES_THEN_ERROR }

    /** The sink fails with {@code failure}, after writing a byte if {@code after}; its close then behaves as {@code close}. */
    private static final class Sink implements EventSink, AutoCloseable {
        final OutputStream body;
        final boolean after;
        final Throwable failure;
        final Close close;
        final Error closeError = new LinkageError("close");

        Sink(OutputStream body, boolean after, Throwable failure, Close close) {
            this.body = body;
            this.after = after;
            this.failure = failure;
            this.close = close;
        }

        private void write() {
            try {
                body.write('x');
            } catch (IOException ignored) {
                // the failure under test is the one that follows
            }
        }

        @Override public boolean send(Event event) {
            if (after) {
                write();
            }
            sneaky(failure);
            return true;
        }

        @Override public void close() throws IOException {
            if (close == Close.WRITES || close == Close.WRITES_THEN_ERROR) {
                write();
            }
            if (close == Close.IOE) {
                throw new IOException("close");
            }
            if (close == Close.ERROR || close == Close.WRITES_THEN_ERROR) {
                throw closeError;
            }
        }

        @SuppressWarnings("unchecked")
        private static <T extends Throwable> void sneaky(Throwable t) throws T {
            throw (T) t;
        }
    }

    private record Outcome(Throwable thrown, List<Integer> starts, Map<String, String> headers500, Sink sink) { }

    /** Runs one completion whose sink fails; the response's stream may throw on write or close. */
    private static Outcome run(Throwable failure, boolean after, Close close, boolean logThrows, boolean writeIoe,
            boolean closeIoe) {
        Sink[] made = new Sink[1];
        Harness h = new Harness(DefaultLimits.defaults(),
                RequestOptions.defaults().withOrigins(Set.of(ORIGIN), true), s -> s,
                (out, text) -> made[0] = new Sink(out, after, failure, close), m -> {
                    if (logThrows) {
                        throw new LinkageError("log");
                    }
                });
        h.service.completion = new Completion(List.of(new Candidate("cat", "d")), false);
        Map<String, List<String>> headers = new LinkedHashMap<>(Harness.good());
        headers.put("Origin", List.of(ORIGIN));
        List<Integer> starts = new ArrayList<>();
        Map<String, String> h500 = new LinkedHashMap<>();
        Throwable thrown = null;
        try {
            h.handler.handle("POST", ProtocolHandler.headers(headers),
                    new ByteArrayInputStream("Complete: 2\n\nca".getBytes(StandardCharsets.UTF_8)), (s, ct, hd) -> {
                        starts.add(s);
                        if (s == 500) {
                            h500.putAll(hd);
                        }
                        return new OutputStream() {
                            @Override public void write(int b) throws IOException {
                                if (writeIoe) {
                                    throw new IOException("w");
                                }
                            }

                            @Override public void close() throws IOException {
                                if (closeIoe) {
                                    throw new IOException("c");
                                }
                            }
                        };
                    });
        } catch (Throwable t) {
            thrown = t;
        }
        return new Outcome(thrown, starts, h500, made[0]);
    }

    /** (a) The sink fails with an Error after bytes are out and the response stream's close throws an IOException. */
    @Test
    void errorAfterBytesSurvivesAFailingResponseClose() {
        Error original = new LinkageError("send");
        Outcome o = run(original, true, Close.OK, false, false, true);
        assertThat(o.thrown()).as("the original Error propagates").isSameAs(original);
        assertThat(o.thrown().getSuppressed()).anyMatch(t -> t instanceof IOException && "c".equals(t.getMessage()));
        assertThat(o.starts()).containsExactly(200);
    }

    /** (b) The sink fails with an Error before any byte and its close throws an Error: still the original, still a CORS 500. */
    @Test
    void errorBeforeBytesSurvivesAThrowingSinkClose() {
        Error original = new LinkageError("send");
        Outcome o = run(original, false, Close.ERROR, false, false, false);
        assertThat(o.thrown()).as("the original Error propagates").isSameAs(original);
        assertThat(o.thrown().getSuppressed()).containsExactly(o.sink().closeError);
        assertThat(o.starts()).containsExactly(500);
        assertThat(o.headers500()).containsEntry("Access-Control-Allow-Origin", ORIGIN);
    }

    /** (c) The sink fails with an Error before any byte and its close writes, then throws an Error: one 200, the original. */
    @Test
    void errorBeforeBytesSurvivesACloseThatWritesThenThrows() {
        Error original = new LinkageError("send");
        Outcome o = run(original, false, Close.WRITES_THEN_ERROR, false, false, false);
        assertThat(o.thrown()).as("the original Error propagates").isSameAs(original);
        assertThat(o.thrown().getSuppressed()).contains(o.sink().closeError);
        assertThat(o.starts()).as("no 500 after the 200").containsExactly(200);
    }

    /** The throw axes: sink failure kind x when x close behaviour x logger x response write x response close. */
    @Test
    void everyCombinationAnswersOnceAndTheOriginalErrorWins() {
        int cells = 0;
        boolean[] bools = {false, true};
        for (boolean error : bools) {
            for (boolean after : bools) {
                for (Close close : Close.values()) {
                    for (boolean logThrows : bools) {
                        for (boolean writeIoe : bools) {
                            for (boolean closeIoe : bools) {
                                Throwable failure = error ? new LinkageError("send") : new IllegalStateException("send");
                                String cell = (error ? "Error" : "RTE") + "/after=" + after + " close=" + close
                                        + " log=" + logThrows + " writeIoe=" + writeIoe + " closeIoe=" + closeIoe;
                                Outcome o = run(failure, after, close, logThrows, writeIoe, closeIoe);
                                cells++;
                                if (error || close != Close.ERROR) { // an Error from the close of an RTE's sink replaces it: no response
                                    assertThat(o.starts()).as(cell + " starts").hasSize(1);
                                }
                                if (!o.starts().isEmpty() && o.starts().getFirst() == 500) {
                                    assertThat(o.headers500()).as(cell + " CORS")
                                            .containsEntry("Access-Control-Allow-Origin", ORIGIN);
                                }
                                if (error) {
                                    assertThat(o.thrown()).as(cell + " original").isSameAs(failure);
                                    if (close == Close.ERROR || close == Close.WRITES_THEN_ERROR) {
                                        assertThat(o.thrown().getSuppressed()).as(cell + " suppressed")
                                                .isNotEmpty(); // finish's own finally may mask the close Error with the stream's IOException
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
        assertThat(cells).isEqualTo(160);
    }
}
