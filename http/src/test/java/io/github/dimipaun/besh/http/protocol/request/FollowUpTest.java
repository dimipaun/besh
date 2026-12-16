package io.github.dimipaun.besh.http.protocol.request;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.dimipaun.besh.api.Candidate;
import io.github.dimipaun.besh.api.Completion;
import io.github.dimipaun.besh.http.wire.Event;
import io.github.dimipaun.besh.http.wire.EventSink;
import io.github.dimipaun.besh.security.DefaultLimits;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

/** Request-side follow-ups: response start bookkeeping, sink failures, and the body-limit arithmetic. */
class FollowUpTest {
    private static Harness with(EventSinkFactory sinks, List<String> log) {
        return new Harness(DefaultLimits.defaults(), RequestOptions.defaults(), s -> s, sinks, log::add);
    }

    @Test
    void aFactoryThatWritesThenThrowsDoesNotStartASecondResponse() {
        List<String> log = new ArrayList<>();
        Harness h = with((out, text) -> {
            try {
                out.write("{\"type\":\"ping\"}\n".getBytes());
                out.flush();
            } catch (IOException e) {
                throw new AssertionError(e);
            }
            throw new IllegalStateException("sink down");
        }, log);
        Harness.Result r = h.post("\nusers");
        assertThat(h.starts).as("one response start, no 500 after bytes were written").containsExactly(200);
        assertThat(r.body()).doesNotContain("internal error");
        assertThat(log).hasSize(1);
    }

    @Test
    void aFactoryThatThrowsBeforeWritingStillGetsTheJson500() {
        Harness h = with((out, text) -> {
            throw new IllegalStateException("sink down");
        }, new ArrayList<>());
        assertThat(h.post("\nusers").status()).isEqualTo(500);
        assertThat(h.starts).containsExactly(500);
    }

    @Test
    void aSinkThatThrowsOnSendInACompletionIsTheFixed500() {
        Harness h = with((out, text) -> e -> {
            throw new IllegalStateException("send failed");
        }, new ArrayList<>());
        h.service.completion = new Completion(List.of(new Candidate("cat", "d")), false);
        Harness.Result r = h.post("Complete: 2\n\nca");
        assertThat(h.starts).containsExactly(500);
        assertThat(r.body()).isEqualTo("{\"error\":\"internal error\"}");
    }

    @Test
    void aSinkThatWritesThenThrowsOnSendInACompletionAbortsWithoutASecondStart() {
        Harness h = with((out, text) -> e -> {
            try {
                out.write("x\n".getBytes());
            } catch (IOException io) {
                throw new AssertionError(io);
            }
            throw new IllegalStateException("send failed");
        }, new ArrayList<>());
        h.service.completion = new Completion(List.of(new Candidate("cat", "d")), false);
        Harness.Result r = h.post("Complete: 2\n\nca");
        assertThat(h.starts).containsExactly(200);
        assertThat(r.body()).doesNotContain("internal error");
    }

    @Test
    void theResponseStartsAtTheFirstByteBeforeTheEngineRuns() {
        Harness[] box = new Harness[1];
        List<List<Integer>> atRun = new ArrayList<>();
        box[0] = with((out, text) -> {
            try {
                out.write("{\"type\":\"ping\"}\n".getBytes()); // the writer's first byte, e.g. an early ping
                out.flush();
            } catch (IOException e) {
                throw new AssertionError(e);
            }
            return box[0].sink;
        }, new ArrayList<>());
        box[0].service.onRun = () -> atRun.add(List.copyOf(box[0].starts));
        Harness.Result r = box[0].post("\nusers");
        assertThat(atRun).as("200 headers were flushed before the engine ran").containsExactly(List.of(200));
        assertThat(r.status()).isEqualTo(200);
        assertThat(r.contentType()).isEqualTo("application/x-ndjson");
    }

    @Test
    void bodyAtTheArrayLimitIsRefusedNotSilentlyTruncated() throws IOException {
        InputStream endless = new InputStream() {
            @Override public int read() {
                return 'a';
            }
        };
        // a limit above what an array can hold must refuse a body that fills the array, not cut it off at 2 GiB
        assertThatThrownBy(() -> DefaultProtocolHandler.readBounded(endless, Long.MAX_VALUE, 16)).isInstanceOf(Refusal.class);
        assertThatThrownBy(() -> DefaultProtocolHandler.readBounded(endless, 16, 16)).isInstanceOf(Refusal.class);
        assertThatThrownBy(() -> DefaultProtocolHandler.readBounded(endless, 15, 16)).isInstanceOf(Refusal.class);
        assertThat(DefaultProtocolHandler.readBounded(new ByteArrayInputStream(new byte[15]), Long.MAX_VALUE, 16)).hasSize(15);
    }

    @Test
    void bodiesUnderBothLimitsAreRead() throws IOException {
        byte[] body = "abc".getBytes();
        assertThat(DefaultProtocolHandler.readBounded(new ByteArrayInputStream(body), 3, 16)).isEqualTo(body);
        assertThat(DefaultProtocolHandler.readBounded(new ByteArrayInputStream(body), Long.MAX_VALUE, 16)).isEqualTo(body);
        assertThatThrownBy(() -> DefaultProtocolHandler.readBounded(new ByteArrayInputStream(body), 2, 16))
                .isInstanceOf(Refusal.class);
    }
}
