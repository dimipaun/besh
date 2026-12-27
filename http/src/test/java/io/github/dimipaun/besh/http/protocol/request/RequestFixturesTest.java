package io.github.dimipaun.besh.http.protocol.request;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.github.dimipaun.besh.api.Completion;
import io.github.dimipaun.besh.api.ResultSink;
import io.github.dimipaun.besh.api.ShellService;
import io.github.dimipaun.besh.http.stub.Fixture;
import io.github.dimipaun.besh.http.demo.Demo;
import io.github.dimipaun.besh.http.wire.Event;
import io.github.dimipaun.besh.http.wire.EventSink;
import io.github.dimipaun.besh.http.wire.ProtocolHandler;
import io.github.dimipaun.besh.record.RecordJson;
import io.github.dimipaun.besh.security.DefaultLimits;
import io.github.dimipaun.besh.spi.Limits;
import io.github.dimipaun.besh.staging.InMemoryFileStager;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestFactory;

/** Replays the request-side fixtures (02-05, 07, 10-16, 20) against the demo host's shell, in process, with a fixed clock and confirm key. */
class RequestFixturesTest {
    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final Pattern PLACEHOLDER = Pattern.compile("<(upload-url|download-url|token)(:\\d+)?>");
    private static final Set<String> NAMES = Set.of("02-missing-file", "03-missing-var", "04-confirm", "05-syntax-error",
            "07-complete", "10-unauthenticated", "11-denied", "12-bad-var", "13-cross-origin", "14-invalid-handle", "20-repeat");

    /** The demo shell, but a request for {@code hold} blocks in prepare until released (to fill the concurrency slot). */
    private static final class HoldingService implements ShellService {
        final ShellService inner;
        volatile CountDownLatch inside;
        volatile CountDownLatch release;

        HoldingService(ShellService inner) {
            this.inner = inner;
        }

        @Override
        public Prepared prepare(String user, String script, Map<String, Object> vars, Map<String, String> files,
                Set<String> flags, boolean confirmed) {
            if (inside != null) {
                inside.countDown();
                try {
                    release.await(10, TimeUnit.SECONDS);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            }
            return inner.prepare(user, script, vars, files, flags, confirmed);
        }

        @Override
        public void run(String user, String script, Map<String, Object> vars, Map<String, String> files,
                Set<String> flags, boolean confirmed, ResultSink sink) {
            inner.run(user, script, vars, files, flags, confirmed, sink);
        }

        @Override
        public Completion complete(String user, String line, int cursor, Map<String, Object> vars) {
            return inner.complete(user, line, cursor, vars);
        }
    }

    private static final class Replay {
        final HoldingService service;
        final InMemoryFileStager stager;
        final DefaultProtocolHandler handler;
        final Map<String, String> bound = new HashMap<>();

        Replay(Limits limits) {
            stager = new InMemoryFileStager(Demo.KEY, limits, "https://host/stage", Duration.ofMinutes(10), Demo.CLOCK);
            service = new HoldingService(Demo.shell(limits, stager, Demo.errorsLast()));
            handler = new DefaultProtocolHandler(service, Demo.AUTHENTICATOR, stager, limits, (out, text) -> lines(out),
                    RequestOptions.defaults().withConfirmKey(Demo.KEY).withClock(Demo.CLOCK));
        }

        void play(Fixture.Exchange x) throws IOException {
            Fixture.Request rq = x.request();
            Map<String, List<String>> headers = new LinkedHashMap<>();
            rq.headers().forEach((k, v) -> headers.put(k, List.of(v)));
            StringBuilder body = new StringBuilder();
            for (Fixture.Header h : rq.bodyHeaders()) {
                body.append(h.name()).append(": ").append(substitute(h.value())).append('\n');
            }
            body.append('\n').append(rq.script());
            int[] status = {0};
            Map<String, String> resHeaders = new LinkedHashMap<>();
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            handler.handle(rq.method(), ProtocolHandler.headers(headers),
                    new ByteArrayInputStream(body.toString().getBytes(StandardCharsets.UTF_8)), (s, ct, h) -> {
                        status[0] = s;
                        resHeaders.put("Content-Type", ct);
                        resHeaders.putAll(h);
                        return out;
                    });
            Fixture.Response want = x.response();
            assertThat(status[0]).isEqualTo(want.status());
            want.headers().forEach((k, v) -> assertThat(resHeaders).containsEntry(k, v));
            List<String> got = out.toString(StandardCharsets.UTF_8).lines().filter(l -> !l.isBlank()).toList();
            List<String> expected = want.lines().stream().filter(l -> !l.contains("\"type\":\"ping\"")).toList();
            assertThat(got).hasSameSizeAs(expected);
            for (int i = 0; i < got.size(); i++) {
                match(MAPPER.readTree(expected.get(i)), MAPPER.readTree(got.get(i)));
            }
        }

        private String substitute(String v) {
            Matcher m = PLACEHOLDER.matcher(v);
            StringBuilder sb = new StringBuilder();
            while (m.find()) {
                String name = m.group();
                assertThat(bound).as("placeholder used before it was bound: " + name).containsKey(name);
                m.appendReplacement(sb, Matcher.quoteReplacement(bound.get(name)));
            }
            return m.appendTail(sb).toString();
        }

        private void match(JsonNode want, JsonNode got) {
            if (want.isTextual() && PLACEHOLDER.matcher(want.asText()).matches()) {
                String name = want.asText();
                assertThat(got.isTextual() && !got.asText().isEmpty()).isTrue();
                if (bound.containsKey(name)) {
                    assertThat(got.asText()).isEqualTo(bound.get(name));
                } else {
                    bound.put(name, got.asText());
                    if (name.startsWith("<upload-url")) { // the client's PUT
                        String handle = got.asText().substring(got.asText().lastIndexOf('/') + 1);
                        try {
                            stager.storeUpload(handle, new ByteArrayInputStream(Demo.CSV.getBytes(StandardCharsets.UTF_8)));
                        } catch (IOException e) {
                            throw new UncheckedIOException(e);
                        }
                    }
                }
            } else if (want.isObject()) {
                assertThat(got.isObject()).isTrue();
                assertThat(got.size()).as(got.toString()).isEqualTo(want.size());
                want.fields().forEachRemaining(e -> match(e.getValue(), got.get(e.getKey())));
            } else if (want.isArray()) {
                assertThat(got.size()).isEqualTo(want.size());
                for (int i = 0; i < want.size(); i++) {
                    match(want.get(i), got.get(i));
                }
            } else {
                assertThat(got).isEqualTo(want);
            }
        }
    }

    /** Writes events as NDJSON lines; stands in for the response side (T22) in this test only. */
    private static EventSink lines(OutputStream out) {
        return e -> {
            ObjectNode n = MAPPER.createObjectNode().put("type", e.type());
            try {
                switch (e) {
                    case Event.Out o -> n.set("record", MAPPER.readTree(RecordJson.toJson(o.record())));
                    case Event.Err r -> n.put("message", r.message());
                    case Event.File f -> n.put("name", f.name()).put("download", f.download());
                    case Event.Candidate c -> n.put("text", c.text()).put("description", c.description());
                    case Event.Detached j -> n.put("id", j.id());
                    case Event.End d -> n.put("status", d.status()).set("vars", MAPPER.valueToTree(d.vars()));
                    case Event.LocalFile l -> { }
                    case Event.Ping p -> { }
                }
                out.write((n + "\n").getBytes(StandardCharsets.UTF_8));
                return true;
            } catch (IOException ex) {
                return false;
            }
        };
    }

    private static Fixture fixture(String name) {
        return Fixture.all().stream().filter(f -> f.name().equals(name)).findFirst().orElseThrow();
    }

    @TestFactory
    List<DynamicTest> requestFixtures() {
        List<DynamicTest> tests = new ArrayList<>();
        for (Fixture f : Fixture.all()) {
            if (NAMES.contains(f.name())) {
                tests.add(DynamicTest.dynamicTest(f.name(), () -> {
                    Replay r = new Replay(DefaultLimits.defaults());
                    for (Fixture.Exchange x : f.exchanges()) {
                        r.play(x);
                    }
                }));
            }
        }
        assertThat(tests).hasSize(NAMES.size());
        return tests;
    }

    @Test
    void tooLarge15() throws IOException {
        Replay r = new Replay(DefaultLimits.builder().maxBodyBytes(64).build());
        for (Fixture.Exchange x : fixture("15-too-large").exchanges()) {
            r.play(x);
        }
    }

    @Test
    void tooMany16() throws Exception {
        Replay r = new Replay(DefaultLimits.builder().maxConcurrentRequestsPerUser(1).build());
        r.service.inside = new CountDownLatch(1);
        r.service.release = new CountDownLatch(1);
        Thread busy = Thread.ofVirtual().start(() -> {
            try {
                r.play(fixture("01-run").exchanges().getFirst());
            } catch (IOException | AssertionError e) {
                // the held request's own result is not under test
            }
        });
        assertThat(r.service.inside.await(10, TimeUnit.SECONDS)).isTrue();
        for (Fixture.Exchange x : fixture("16-too-many").exchanges()) {
            r.play(x);
        }
        r.service.release.countDown();
        busy.join();
    }
}
