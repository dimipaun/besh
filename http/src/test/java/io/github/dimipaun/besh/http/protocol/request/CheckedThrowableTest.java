package io.github.dimipaun.besh.http.protocol.request;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.dimipaun.besh.api.Candidate;
import io.github.dimipaun.besh.api.Completion;
import io.github.dimipaun.besh.security.DefaultLimits;
import io.github.dimipaun.besh.http.wire.EventSink;
import io.github.dimipaun.besh.http.wire.ProtocolHandler;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.Test;

/** A checked throwable sneaking out of the engine must not escape the handler; an Error from a sink close must not leak the stream. */
class CheckedThrowableTest {
    private static Harness with(EventSinkFactory sinks, List<String> log) {
        return new Harness(DefaultLimits.defaults(), RequestOptions.defaults(), s -> s, sinks, log::add);
    }

    @Test
    void aCheckedThrowableFromRunIsLoggedLikeARuntimeFailure() {
        List<String> log = new ArrayList<>();
        Harness h = with(null, log);
        h.service.sneakyRun = new Exception("boom");
        h.post("\nusers"); // must not throw
        assertThat(log).containsExactly("engine run failed: java.lang.Exception");
    }

    @Test
    void aCheckedThrowableFromPrepareIsTheJson500() {
        Harness h = with(null, new ArrayList<>());
        h.service.sneakyPrepare = new Exception("boom");
        assertThat(h.post("\nusers").status()).isEqualTo(500);
    }

    @Test
    void aCheckedThrowableFromCompleteIsTheJson500() {
        Harness h = with(null, new ArrayList<>());
        h.service.completion = new Completion(List.of(new Candidate("cat", "d")), false);
        h.service.sneakyComplete = new Exception("boom");
        assertThat(h.post("Complete: 2\n\nca").status()).isEqualTo(500);
    }

    /** An EventSink whose send fails and whose close writes (starting the 200) and then throws an Error. */
    private static final class WritingThenErroring implements EventSink, AutoCloseable {
        private final OutputStream out;

        WritingThenErroring(OutputStream out) {
            this.out = out;
        }

        @Override public boolean send(io.github.dimipaun.besh.http.wire.Event e) {
            throw new IllegalStateException("send failed");
        }

        @Override public void close() throws IOException {
            out.write('x');
            throw new AssertionError("close failed");
        }
    }

    @Test
    void anErrorFromACloseThatWroteStillClosesTheStream() {
        AtomicBoolean closed = new AtomicBoolean();
        Harness h = with((out, text) -> new WritingThenErroring(out), new ArrayList<>());
        h.service.completion = new Completion(List.of(new Candidate("cat", "d")), false);
        ProtocolHandler.Response response = (s, ct, hd) -> new OutputStream() {
            @Override public void write(int b) { }

            @Override public void close() {
                closed.set(true);
            }
        };
        assertThatThrownBy(() -> h.handler.handle("POST", io.github.dimipaun.besh.http.wire.ProtocolHandler.headers(Harness.good()),
                new ByteArrayInputStream("Complete: 2\n\nca".getBytes(StandardCharsets.UTF_8)), response))
                .isInstanceOf(AssertionError.class);
        assertThat(closed).isTrue();
    }
}
