package io.github.dimipaun.besh.http.protocol.request;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.dimipaun.besh.spi.FileStager;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class DevNullFileHeaderTest {
    /** A stager that records every call: the reserved discard must never reach it. */
    private static final class Spy implements FileStager {
        final List<String> calls = new ArrayList<>();

        @Override public Target mintUpload(String user) {
            calls.add("mintUpload");
            return new Target("h", "https://host/stage/h", Instant.EPOCH);
        }

        @Override public Target mintDownload(String user, String name) {
            calls.add("mintDownload");
            return null;
        }

        @Override public boolean validate(String user, Direction d, String handle) {
            calls.add("validate " + handle);
            return false;
        }

        @Override public InputStream openForReading(String user, String handle) throws IOException {
            calls.add("openForReading");
            throw new IOException();
        }

        @Override public OutputStream createForWriting(String user, String name) {
            calls.add("createForWriting");
            return null;
        }

        @Override public InputStream open(String user, String name) {
            calls.add("open");
            return null;
        }

        @Override public List<String> names(String user) {
            calls.add("names");
            return List.of();
        }

        @Override public void delete(String user, String name) {
            calls.add("delete");
        }

        @Override public void storeUpload(String handle, InputStream body) {
            calls.add("storeUpload");
        }

        @Override public InputStream openDownload(String handle) {
            calls.add("openDownload");
            return null;
        }
    }

    @Test
    void devNullIsAcceptedWithoutTheStagerAndPassedThrough() {
        FakeShellService service = new FakeShellService();
        Spy spy = new Spy();
        io.github.dimipaun.besh.http.stub.RecordingEventSink sink = new io.github.dimipaun.besh.http.stub.RecordingEventSink();
        var handler = new DefaultProtocolHandler(service, hs -> java.util.Optional.of("alice"), spy,
                io.github.dimipaun.besh.security.DefaultLimits.defaults(), (out, text) -> sink, RequestOptions.defaults());
        int status = post(handler, "File: ./out.json=/dev/null\n\nusers > @./out.json");
        assertThat(status).isEqualTo(200);
        assertThat(spy.calls).isEmpty();
        assertThat(service.lastPrepare.files()).isEqualTo(Map.of("./out.json", "/dev/null"));
        assertThat(service.lastRun.files()).isEqualTo(Map.of("./out.json", "/dev/null"));
    }

    @Test
    void lookalikesAreNotTheReservedValue() {
        Harness h = new Harness();
        for (String v : List.of("/dev/null/", "//dev/null", "/dev/nul", "/DEV/NULL", " /dev/null", "file:///dev/null",
                "/dev/null?x", "./dev/null")) {
            Harness.Result r = h.post("File: ./o=" + v + "\n\nusers");
            assertThat(r.status()).as(v).isEqualTo(400);
        }
    }

    private static int post(DefaultProtocolHandler handler, String body) {
        int[] status = {0};
        try {
            handler.handle("POST", io.github.dimipaun.besh.http.wire.ProtocolHandler.headers(Harness.good()),
                    new java.io.ByteArrayInputStream(body.getBytes(java.nio.charset.StandardCharsets.UTF_8)), (s, ct, hs) -> {
                        status[0] = s;
                        return OutputStream.nullOutputStream();
                    });
        } catch (IOException e) {
            throw new java.io.UncheckedIOException(e);
        }
        return status[0];
    }
}
