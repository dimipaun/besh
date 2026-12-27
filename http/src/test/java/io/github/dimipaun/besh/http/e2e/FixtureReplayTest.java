package io.github.dimipaun.besh.http.e2e;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.github.dimipaun.besh.http.demo.Demo;
import io.github.dimipaun.besh.http.stub.Fixture;
import io.github.dimipaun.besh.security.DefaultLimits;
import io.github.dimipaun.besh.spi.Limits;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.TestFactory;

/**
 * Replays all 20 protocol fixtures over real HTTP against the demo host, served by Besh and mounted in
 * a server of the host, so neither can drift from the spec.
 */
class FixtureReplayTest {
    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final Pattern PLACEHOLDER = Pattern.compile("<(upload-url|download-url|token)(:\\d+)?>");
    private static final HttpClient HTTP = HttpClient.newHttpClient();

    @TestFactory
    List<DynamicTest> everyFixture() {
        List<Fixture> all = Fixture.all();
        assertThat(all).hasSize(20);
        return all.stream().flatMap(f -> Stream.of(
                DynamicTest.dynamicTest(f.name() + " started", () -> replay(f, Demo::start)),
                DynamicTest.dynamicTest(f.name() + " mounted", () -> replay(f, Demo::mounted)))).toList();
    }

    /** One way to serve the demo host. */
    private interface Server {
        Demo open(Limits limits, Duration slowGap) throws IOException;
    }

    private static void replay(Fixture f, Server server) throws Exception {
        boolean cancel = f.name().equals("08-cancel");
        boolean hold = f.name().equals("16-too-many");
        Limits limits = switch (f.name()) { // the limits the fixtures assume of the demo host
            case "15-too-large" -> DefaultLimits.builder().maxBodyBytes(64).build();
            case "16-too-many" -> DefaultLimits.builder().maxConcurrentRequestsPerUser(1).build();
            default -> DefaultLimits.defaults();
        };
        try (Demo demo = server.open(limits, cancel || hold ? Duration.ofSeconds(30) : Duration.ofMillis(1500))) {
            Map<String, String> bound = new HashMap<>();
            if (cancel) {
                Fixture.Exchange x = f.exchanges().getFirst();
                try (Demo.Stream s = new Demo.Stream(demo, x.request().script())) {
                    assertThat(MAPPER.readTree(s.nextEvent())).isEqualTo(MAPPER.readTree(x.response().lines().getFirst()));
                } // the client goes away; the server must cancel the pipeline, and no end line follows
                assertThat(Demo.stopped.await(10, TimeUnit.SECONDS)).as("the pipeline was cancelled").isTrue();
                assertThat(Demo.completed).isFalse();
            } else if (hold) {
                try (Demo.Stream busy = new Demo.Stream(demo, "slow-count")) { // fills the user's one slot
                    busy.nextEvent();
                    play(demo, f, bound, f.exchanges().getFirst());
                }
                assertThat(Demo.stopped.await(10, TimeUnit.SECONDS)).as("the held request was cancelled").isTrue();
            } else {
                for (Fixture.Exchange x : f.exchanges()) {
                    play(demo, f, bound, x);
                }
            }
        }
    }

    private static void play(Demo demo, Fixture f, Map<String, String> bound, Fixture.Exchange x) throws Exception {
        Fixture.Request rq = x.request();
        StringBuilder body = new StringBuilder();
        for (Fixture.Header h : rq.bodyHeaders()) {
            body.append(h.name()).append(": ").append(substitute(h.value(), bound)).append('\n');
        }
        body.append('\n').append(rq.script());
        HttpRequest.Builder b = HttpRequest.newBuilder(URI.create(demo.base() + rq.path()))
                .method(rq.method(), HttpRequest.BodyPublishers.ofString(body.toString()));
        rq.headers().forEach(b::header);
        HttpResponse<String> res = HTTP.send(b.build(), HttpResponse.BodyHandlers.ofString());

        Fixture.Response want = x.response();
        assertThat(res.statusCode()).as(f.name() + " status: " + res.body()).isEqualTo(want.status());
        want.headers().forEach((k, v) -> assertThat(res.headers().firstValue(k)).as(k).hasValue(v));
        List<String> got = res.body().lines().filter(l -> !l.isBlank() && !l.contains("\"type\":\"ping\"")).toList();
        List<String> expected = want.lines().stream().filter(l -> !l.contains("\"type\":\"ping\"")).toList();
        assertThat(got).as(f.name() + " lines " + res.body()).hasSameSizeAs(expected);
        for (int i = 0; i < got.size(); i++) {
            match(MAPPER.readTree(expected.get(i)), MAPPER.readTree(got.get(i)), bound);
        }
    }

    private static String substitute(String v, Map<String, String> bound) {
        Matcher m = PLACEHOLDER.matcher(v);
        StringBuilder sb = new StringBuilder();
        while (m.find()) {
            assertThat(bound).as("placeholder used before it was bound").containsKey(m.group());
            m.appendReplacement(sb, Matcher.quoteReplacement(bound.get(m.group())));
        }
        return m.appendTail(sb).toString();
    }

    private static void match(JsonNode want, JsonNode got, Map<String, String> bound) throws Exception {
        if (want.isTextual() && PLACEHOLDER.matcher(want.asText()).matches()) {
            String name = want.asText();
            assertThat(got.isTextual() && !got.asText().isEmpty()).isTrue();
            if (bound.containsKey(name)) {
                assertThat(got.asText()).isEqualTo(bound.get(name));
            } else {
                bound.put(name, got.asText());
                if (name.startsWith("<upload-url")) { // the client's PUT, over HTTP to the staging endpoint
                    assertThat(HTTP.send(HttpRequest.newBuilder(URI.create(got.asText()))
                            .PUT(HttpRequest.BodyPublishers.ofString(Demo.CSV)).build(),
                            HttpResponse.BodyHandlers.discarding()).statusCode()).isBetween(200, 299);
                } else if (name.startsWith("<download-url")) { // the client's GET
                    HttpResponse<String> r = HTTP.send(HttpRequest.newBuilder(URI.create(got.asText())).build(),
                            HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
                    assertThat(r.statusCode()).isEqualTo(200);
                    assertThat(r.body()).contains("alice", "bob");
                }
            }
        } else if (want.isObject()) {
            assertThat(got.isObject()).as(got.toString()).isTrue();
            assertThat(got.size()).as(got.toString()).isEqualTo(want.size());
            for (var it = want.fields(); it.hasNext();) {
                var e = it.next();
                assertThat(got.has(e.getKey())).as(e.getKey()).isTrue();
                match(e.getValue(), got.get(e.getKey()), bound);
            }
        } else if (want.isArray()) {
            assertThat(got.size()).isEqualTo(want.size());
            for (int i = 0; i < want.size(); i++) {
                match(want.get(i), got.get(i), bound);
            }
        } else {
            assertThat(got).as("want " + want + " got " + got).isEqualTo(want);
        }
    }
}
