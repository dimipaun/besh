package io.github.dimipaun.besh.http.wire;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;

/** Parses every fixture and checks it against docs/protocol.md, so the fixtures cannot rot. */
class FixtureFormatTest {

    static final List<String> NAMES = List.of("01-run", "02-missing-file", "03-missing-var", "04-confirm",
            "05-syntax-error", "06-render-text", "07-complete", "08-cancel", "09-download", "10-unauthenticated",
            "11-denied", "12-bad-var", "13-cross-origin");
    static final Set<String> HEADERS = Set.of("Var", "File", "Set", "Confirm", "Render", "Complete");
    static final Set<String> PLACEHOLDERS = Set.of("<upload-url>", "<download-url>", "<token>");
    static final ObjectMapper JSON = new ObjectMapper();

    @Test
    void thirteenFixturesExist() {
        assertThat(Fixture.all().stream().map(Fixture::name)).containsExactlyElementsOf(NAMES);
    }

    @Test
    void everyFixtureFollowsTheFormat() throws Exception {
        for (Fixture f : Fixture.all()) {
            assertThat(f.exchanges()).as(f.name()).isNotEmpty();
            Set<String> bound = new HashSet<>();
            for (Fixture.Exchange x : f.exchanges()) {
                request(f, x.request(), bound);
                response(f, x.response(), bound);
            }
            Fixture.Response last = f.exchanges().getLast().response();
            assertThat(last.disconnect()).as(f.name() + " disconnect").isEqualTo(f.name().equals("08-cancel"));
        }
    }

    private void request(Fixture f, Fixture.Request r, Set<String> bound) {
        assertThat(r.method()).as(f.name()).isEqualTo("POST");
        assertThat(r.headers()).as(f.name()).containsKey("Content-Type");
        for (Fixture.Header h : r.bodyHeaders()) {
            assertThat(HEADERS).as(f.name() + " header " + h.name()).contains(h.name());
            for (String p : PLACEHOLDERS) {
                if (h.value().contains(p)) {
                    assertThat(h.value()).as(f.name()).matches(".*=" + p + "|" + p);
                    assertThat(bound).as(f.name() + " " + p + " used before bound").contains(p);
                }
            }
        }
        assertThat(r.script()).as(f.name()).isNotBlank();
        if (!f.name().equals("13-cross-origin")) {
            assertThat(r.headers().get("Content-Type")).as(f.name()).isEqualTo("application/x-besh");
        }
        if (!f.name().equals("10-unauthenticated")) {
            assertThat(r.headers()).as(f.name()).containsKey("Authorization");
        }
    }

    private void response(Fixture f, Fixture.Response r, Set<String> bound) throws Exception {
        assertThat(List.of(200, 400, 401, 403, 428)).as(f.name()).contains(r.status());
        for (String line : r.lines()) {
            for (String p : PLACEHOLDERS) {
                if (line.contains(p)) {
                    assertThat(line).as(f.name()).contains("\"" + p + "\"");
                    bound.add(p);
                }
            }
            assertThat(line.replaceAll("\"<(upload-url|download-url|token)>\"", "\"x\"")).as(f.name()).doesNotContain("<");
        }
        if (r.status() != 200) {
            assertThat(r.lines()).as(f.name()).hasSize(1);
            JsonNode body = JSON.readTree(r.lines().getFirst());
            assertThat(body.isObject()).as(f.name()).isTrue();
            if (r.status() == 428) {
                missing(f, body.get("missing"));
            } else {
                assertThat(body.path("error").isTextual()).as(f.name()).isTrue();
            }
            return;
        }
        assertThat(r.lines()).as(f.name()).isNotEmpty();
        for (String line : r.lines()) {
            assertThat(JSON.readTree(line).path("type").isTextual()).as(f.name() + ": " + line).isTrue();
        }
        if (r.disconnect()) {
            return;
        }
        JsonNode end = JSON.readTree(r.lines().getLast());
        assertThat(end.path("type").asText()).as(f.name() + " ends with end").isEqualTo("end");
        assertThat(end.path("status").isInt()).as(f.name()).isTrue();
        assertThat(end.path("vars").isObject()).as(f.name()).isTrue();
        assertThat(r.lines().stream().filter(l -> l.startsWith("{\"type\":\"end\""))).as(f.name()).hasSize(1);
    }

    private void missing(Fixture f, JsonNode missing) {
        assertThat(missing.isArray() && !missing.isEmpty()).as(f.name()).isTrue();
        boolean other = false;
        boolean confirm = false;
        for (JsonNode m : missing) {
            String kind = m.path("kind").asText();
            assertThat(kind).as(f.name()).isIn("file", "variable", "confirm");
            assertThat(m.path("name").isTextual() || kind.equals("confirm")).as(f.name()).isTrue();
            if (kind.equals("file")) {
                assertThat(m.path("upload").asText()).as(f.name()).isEqualTo("<upload-url>");
            }
            if (kind.equals("confirm")) {
                assertThat(m.path("prompt").isTextual()).as(f.name()).isTrue();
                assertThat(m.path("token").asText()).as(f.name()).isEqualTo("<token>");
            }
            confirm |= kind.equals("confirm");
            other |= !kind.equals("confirm");
        }
        assertThat(confirm && other).as(f.name() + " confirm only after files and variables resolve").isFalse();
    }

    @Test
    void parserRejectsABodyWithoutTheBlankLine() {
        assertThatThrownBy(() -> Fixture.parse("x", ">>> POST /\nContent-Type: application/x-besh\n\nVar: a=1\ncat\n<<< 200\n\n"))
                .hasMessageContaining("blank line");
    }
}
