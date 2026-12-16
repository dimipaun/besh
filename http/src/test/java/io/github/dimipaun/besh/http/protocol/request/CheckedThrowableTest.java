package io.github.dimipaun.besh.http.protocol.request;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.dimipaun.besh.api.Candidate;
import io.github.dimipaun.besh.api.Completion;
import io.github.dimipaun.besh.api.ShellService.Item;
import io.github.dimipaun.besh.api.ShellService.Prepared;
import io.github.dimipaun.besh.security.DefaultLimits;
import io.github.dimipaun.besh.http.wire.EventSink;
import io.github.dimipaun.besh.http.wire.ProtocolHandler;
import io.github.dimipaun.besh.spi.FileStager;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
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

    /** A stager whose mintUpload throws a checked exception without a throws clause. */
    private static final class SneakyStager implements FileStager {
        @Override public Target mintUpload(String user) {
            SneakyStager.<RuntimeException>sneaky(new Exception("boom"));
            return null;
        }

        @SuppressWarnings("unchecked")
        private static <T extends Throwable> void sneaky(Throwable t) throws T {
            throw (T) t;
        }

        @Override public Target mintDownload(String user, String name) { throw new UnsupportedOperationException(); }
        @Override public boolean validate(String user, Direction d, String handle) { throw new UnsupportedOperationException(); }
        @Override public InputStream openForReading(String user, String handle) { throw new UnsupportedOperationException(); }
        @Override public OutputStream createForWriting(String user, String name) { throw new UnsupportedOperationException(); }
        @Override public InputStream open(String user, String name) { throw new UnsupportedOperationException(); }
        @Override public List<String> names(String user) { throw new UnsupportedOperationException(); }
        @Override public void delete(String user, String name) { throw new UnsupportedOperationException(); }
        @Override public void storeUpload(String handle, InputStream body) { throw new UnsupportedOperationException(); }
        @Override public InputStream openDownload(String handle) { throw new UnsupportedOperationException(); }
    }

    @Test
    void aCheckedThrowableFromMintUploadIsTheJson500() {
        Harness h = new Harness(DefaultLimits.defaults(), RequestOptions.defaults(), s -> new SneakyStager(), null, m -> { });
        h.service.prepare = c -> new Prepared.Missing(List.of(new Item(Item.Kind.UPLOAD, "./a", null)));
        Harness.Result r = h.post("\nusers");
        assertThat(r.status()).isEqualTo(500);
        assertThat(r.body()).isEqualTo("{\"error\":\"internal error\"}");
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
