package io.github.dimipaun.besh.http.protocol.response;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import io.github.dimipaun.besh.api.Record;
import io.github.dimipaun.besh.http.stub.Fixture;
import io.github.dimipaun.besh.http.wire.Event;
import io.github.dimipaun.besh.security.DefaultLimits;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** Feeds the events of fixtures 01, 06, 09 and 17 straight into the writer; no ShellServiceStub. */
class ResponseFixturesTest {

    private static Fixture fixture(String name) {
        return Fixture.all().stream().filter(f -> f.name().equals(name)).findFirst().orElseThrow();
    }

    @SuppressWarnings("unchecked")
    private static Event toEvent(JsonNode n) {
        return switch (n.get("type").asText()) {
            case "out" -> new Event.Out(Record.of(fields(n.get("record"))));
            case "err" -> new Event.Err(n.get("message").asText());
            case "file" -> new Event.File(n.get("name").asText(), "https://host/stage/download-handle");
            case "ping" -> new Event.Ping();
            case "end" -> new Event.End(n.get("status").asInt(),
                    (Map<String, Object>) JSON_VALUE.convertValue(n.get("vars"), Map.class));
            default -> throw new AssertionError(n);
        };
    }

    private static final com.fasterxml.jackson.databind.ObjectMapper JSON_VALUE = Support.JSON;

    private static Object[] fields(JsonNode rec) {
        List<Object> kv = new ArrayList<>();
        rec.fields().forEachRemaining(e -> {
            kv.add(e.getKey());
            kv.add(JSON_VALUE.convertValue(e.getValue(), Object.class));
        });
        return kv.toArray();
    }

    private static void replay(Fixture.Response expected, Support s, boolean render, List<Event> input) {
        for (Event e : input) {
            s.writer.send(e);
        }
        compare(expected, s);
    }

    private static void compare(Fixture.Response expected, Support s) {
        List<JsonNode> got = s.json().stream().filter(n -> !n.get("type").asText().equals("ping")).toList();
        List<JsonNode> want = expected.lines().stream().filter(l -> !l.contains("\"ping\"")).map(l -> {
            try {
                return Support.JSON.readTree(l);
            } catch (Exception e) {
                throw new AssertionError(l, e);
            }
        }).toList();
        assertThat(got).hasSameSizeAs(want);
        for (int i = 0; i < want.size(); i++) {
            JsonNode w = want.get(i);
            JsonNode g = got.get(i);
            if (w.has("download")) { // placeholder: any non-empty string
                assertThat(g.get("download").asText()).isNotEmpty();
                assertThat(g.get("name")).isEqualTo(w.get("name"));
            } else {
                assertThat(g).isEqualTo(w);
            }
        }
    }

    private static List<Event> eventsOf(Fixture.Response r) {
        return r.lines().stream().map(l -> {
            try {
                return toEvent(Support.JSON.readTree(l));
            } catch (Exception e) {
                throw new AssertionError(l, e);
            }
        }).toList();
    }

    @Test
    void run() {
        Fixture.Response r = fixture("01-run").exchanges().getFirst().response();
        replay(r, new Support(), false, eventsOf(r));
    }

    @Test
    void renderText() {
        Fixture.Response r = fixture("06-render-text").exchanges().getFirst().response();
        List<Event> in = List.of(
                new Event.Out(Record.of("name", "alice", "role", "admin")),
                new Event.Out(Record.of("name", "bob", "role", "viewer")),
                new Event.End(0, Map.of()));
        replay(r, new Support(DefaultLimits.builder().build(), true), true, in);
    }

    @Test
    void download() {
        for (Fixture.Exchange x : fixture("09-download").exchanges()) {
            replay(x.response(), new Support(), false, eventsOf(x.response()));
        }
    }

    @Test
    void ping() {
        Fixture.Response r = fixture("17-ping").exchanges().getFirst().response();
        Support s = new Support();
        List<Event> in = eventsOf(r).stream().filter(e -> !(e instanceof Event.Ping)).toList();
        s.writer.send(in.get(0));
        s.advanceSeconds(5);
        s.writer.tick();
        for (Event e : in.subList(1, in.size())) {
            s.writer.send(e);
        }
        assertThat(s.lines()).contains("{\"type\":\"ping\"}");
        assertThat(s.lines().indexOf("{\"type\":\"ping\"}")).isEqualTo(1);
        compare(r, s);
    }
}
