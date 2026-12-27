package io.github.dimipaun.besh.http.protocol.request;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.github.dimipaun.besh.http.stub.RecordingEventSink;
import io.github.dimipaun.besh.http.wire.ProtocolHandler;
import io.github.dimipaun.besh.security.DefaultLimits;
import io.github.dimipaun.besh.spi.Authenticator;
import io.github.dimipaun.besh.spi.Detacher;
import io.github.dimipaun.besh.spi.Limits;
import io.github.dimipaun.besh.staging.InMemoryFileStager;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicLong;

/** Builds a {@link DefaultProtocolHandler} over fakes and posts requests to it. */
final class Harness {
    static final byte[] KEY = "test-key-not-secret-0123456789abcdef".getBytes(StandardCharsets.UTF_8);
    static final String TOKEN = "Bearer test-token-not-secret";
    private static final ObjectMapper MAPPER = new ObjectMapper();

    /** A clock the test moves by hand. */
    static final class TestClock extends Clock {
        final AtomicLong millis = new AtomicLong(1_700_000_000_000L);

        @Override public java.time.ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override public Clock withZone(java.time.ZoneId zone) {
            return this;
        }

        @Override public Instant instant() {
            return Instant.ofEpochMilli(millis.get());
        }
    }

    record Result(int status, String contentType, Map<String, String> headers, String body) {
        JsonNode json() {
            try {
                return MAPPER.readTree(body);
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
        }
    }

    final FakeShellService service = new FakeShellService();
    final TestClock clock = new TestClock();
    final InMemoryFileStager stager;
    final RecordingEventSink sink = new RecordingEventSink();
    /** The status of every {@code Response.start} call, in order. */
    final List<Integer> starts = new ArrayList<>();
    final DefaultProtocolHandler handler;

    Harness() {
        this(DefaultLimits.defaults(), RequestOptions.defaults());
    }

    Harness(Limits limits, RequestOptions options) {
        this(limits, options, java.util.function.UnaryOperator.identity(), null, m -> { });
    }

    Harness(Limits limits, RequestOptions options, java.util.function.UnaryOperator<io.github.dimipaun.besh.spi.FileStager> wrap,
            io.github.dimipaun.besh.http.protocol.request.EventSinkFactory sinks, java.util.function.Consumer<String> log) {
        this(limits, options, wrap, sinks, null, log);
    }

    Harness(Limits limits, RequestOptions options, java.util.function.UnaryOperator<io.github.dimipaun.besh.spi.FileStager> wrap,
            io.github.dimipaun.besh.http.protocol.request.EventSinkFactory sinks, Detacher detacher,
            java.util.function.Consumer<String> log) {
        stager = new InMemoryFileStager(KEY, limits, "https://host/stage", Duration.ofMinutes(10), clock);
        Authenticator auth = h -> {
            List<String> a = h.get("Authorization");
            return a != null && a.size() == 1 && a.getFirst().equals(TOKEN) ? Optional.of("alice")
                    : a != null && a.size() == 1 && a.getFirst().equals("Bearer bob-token-not-secret") ? Optional.of("bob")
                    : Optional.empty();
        };
        handler = new DefaultProtocolHandler(service, auth, wrap.apply(stager), limits,
                sinks != null ? sinks : (out, text) -> sink, options.withConfirmKey(KEY).withClock(clock), detacher, log);
    }

    /** Standard headers of a good request. */
    static Map<String, List<String>> good() {
        Map<String, List<String>> h = new LinkedHashMap<>();
        h.put("Content-Type", List.of("application/x-besh"));
        h.put("Authorization", List.of(TOKEN));
        return h;
    }

    static Map<String, List<String>> with(String name, String... values) {
        Map<String, List<String>> h = good();
        h.put(name, List.of(values));
        return h;
    }

    Result post(String body) {
        return send("POST", good(), body.getBytes(StandardCharsets.UTF_8));
    }

    Result post(Map<String, List<String>> headers, String body) {
        return send("POST", headers, body.getBytes(StandardCharsets.UTF_8));
    }

    Result send(String method, Map<String, List<String>> headers, byte[] body) {
        List<Object> out = new ArrayList<>();
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        int[] status = {0};
        String[] type = {null};
        Map<String, String> extra = new LinkedHashMap<>();
        try {
            handler.handle(method, ProtocolHandler.headers(headers), new ByteArrayInputStream(body),
                    (s, ct, h) -> {
                        status[0] = s;
                        starts.add(s);
                        type[0] = ct;
                        extra.putAll(h);
                        return new OutputStream() {
                            @Override public void write(int b) {
                                bytes.write(b);
                            }
                        };
                    });
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        return new Result(status[0], type[0], extra, bytes.toString(StandardCharsets.UTF_8));
    }

    /** Lands an upload as a client's PUT would, and returns its URL's handle. */
    String upload(String url) {
        String handle = url.substring(url.lastIndexOf('/') + 1);
        try {
            stager.storeUpload(handle, new ByteArrayInputStream("data".getBytes(StandardCharsets.UTF_8)));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        return handle;
    }
}
