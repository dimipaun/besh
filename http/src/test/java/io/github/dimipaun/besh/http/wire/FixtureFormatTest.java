package io.github.dimipaun.besh.http.wire;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.github.dimipaun.besh.http.stub.Fixture;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;

/** Parses every fixture and checks it against docs/protocol.md, so the fixtures cannot rot. */
class FixtureFormatTest {

    static final List<String> NAMES = List.of("01-run", "02-missing-file", "03-missing-var", "04-confirm",
            "05-syntax-error", "06-render-text", "07-complete", "08-cancel", "09-download", "10-unauthenticated",
            "11-denied", "12-bad-var", "13-cross-origin", "14-invalid-handle", "15-too-large", "16-too-many", "17-ping",
            "18-confirm-option", "19-detach", "20-repeat", "21-background");
    /** The status of every exchange, pinned so that editing a fixture's status fails here. */
    static final Map<String, List<Integer>> STATUSES = Map.ofEntries(
            Map.entry("01-run", List.of(200)), Map.entry("02-missing-file", List.of(428, 200)),
            Map.entry("03-missing-var", List.of(428, 200)), Map.entry("04-confirm", List.of(428, 428, 200)),
            Map.entry("05-syntax-error", List.of(400)), Map.entry("06-render-text", List.of(200)),
            Map.entry("07-complete", List.of(200, 200)), Map.entry("08-cancel", List.of(200)),
            Map.entry("09-download", List.of(200, 200)), Map.entry("10-unauthenticated", List.of(401)),
            Map.entry("11-denied", List.of(403)), Map.entry("12-bad-var", List.of(400, 400)),
            Map.entry("13-cross-origin", List.of(403, 400)), Map.entry("14-invalid-handle", List.of(400, 428)),
            Map.entry("15-too-large", List.of(413)), Map.entry("16-too-many", List.of(429)),
            Map.entry("17-ping", List.of(200)), Map.entry("18-confirm-option", List.of(200, 428, 200, 400)),
            Map.entry("19-detach", List.of(428, 200, 400)), Map.entry("20-repeat", List.of(428, 200, 409)),
            Map.entry("21-background", List.of(428, 200, 400, 400)));
    static final Set<String> HEADERS = Set.of("Var", "File", "Set", "Confirm", "Render", "Complete", "Detach");
    static final Pattern PLACEHOLDER = Pattern.compile("<(upload-url|download-url|token)(:\\d+)?>");
    /** Response field that may hold each placeholder kind. */
    static final Map<String, String> FIELD_OF = Map.of("upload", "upload-url", "download", "download-url", "token", "token");
    static final ObjectMapper JSON = new ObjectMapper();

    @Test
    void allFixturesExist() {
        assertThat(STATUSES.keySet()).containsExactlyInAnyOrderElementsOf(NAMES);
        assertThat(Fixture.all().stream().map(Fixture::name)).containsExactlyElementsOf(NAMES);
    }

    @Test
    void everyFixtureFollowsTheFormat() {
        for (Fixture f : Fixture.all()) {
            check(f);
        }
    }

    static void check(Fixture f) {
        if (STATUSES.containsKey(f.name())) { // ad-hoc fixtures in tests are not pinned
            assertThat(f.exchanges().stream().map(x -> x.response().status()).toList())
                    .as(f.name() + " pinned statuses").isEqualTo(STATUSES.get(f.name()));
        }
        assertThat(f.exchanges()).as(f.name()).isNotEmpty();
        Set<String> bound = new HashSet<>();
        for (Fixture.Exchange x : f.exchanges()) {
            request(f, x.request(), bound);
            response(f, x.response(), bound);
        }
        Fixture.Response last = f.exchanges().getLast().response();
        assertThat(last.disconnect()).as(f.name() + " disconnect").isEqualTo(f.name().equals("08-cancel"));
    }

    private static void request(Fixture f, Fixture.Request r, Set<String> bound) {
        assertThat(r.method()).as(f.name()).isEqualTo("POST");
        assertThat(r.headers()).as(f.name()).containsKey("Content-Type");
        for (Fixture.Header h : r.bodyHeaders()) {
            assertThat(HEADERS).as(f.name() + " header " + h.name()).contains(h.name());
            Matcher m = PLACEHOLDER.matcher(h.value());
            if (m.find()) {
                String kind = m.group(1);
                String whole = m.group();
                if (h.name().equals("File")) {
                    assertThat(h.value()).as(f.name()).endsWith("=" + whole);
                    assertThat(kind).as(f.name() + " File handle").isEqualTo("upload-url");
                } else {
                    assertThat(h.name()).as(f.name() + " " + whole + " only in File or Confirm").isEqualTo("Confirm");
                    assertThat(h.value()).as(f.name()).isEqualTo(whole);
                    assertThat(kind).as(f.name() + " Confirm value").isEqualTo("token");
                }
                assertThat(bound).as(f.name() + " " + whole + " used before bound").contains(whole);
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

    private static void response(Fixture f, Fixture.Response r, Set<String> bound) {
        assertThat(List.of(200, 400, 401, 403, 409, 413, 428, 429)).as(f.name()).contains(r.status());
        List<JsonNode> nodes = new ArrayList<>();
        for (String line : r.lines()) {
            try {
                nodes.add(JSON.readTree(line));
            } catch (Exception e) {
                throw new AssertionError(f.name() + ": not JSON: " + line, e);
            }
        }
        for (JsonNode n : nodes) {
            placeholders(f, n, null, bound);
        }
        if (r.status() != 200) {
            assertThat(nodes).as(f.name()).hasSize(1);
            assertThat(r.status() == 429 ? r.headers() : Map.of("Retry-After", "")).as(f.name()).containsKey("Retry-After");
            status(f, r.status(), nodes.getFirst());
            return;
        }
        assertThat(nodes).as(f.name()).isNotEmpty();
        for (JsonNode n : nodes) {
            event(f, n);
        }
        if (r.disconnect()) {
            return;
        }
        assertThat(nodes.getLast().path("type").asText()).as(f.name() + " ends with end").isEqualTo("end");
        assertThat(nodes.stream().filter(n -> n.path("type").asText().equals("end"))).as(f.name()).hasSize(1);
    }

    /** A placeholder is a whole string value in its own field, and each is bound once per fixture. */
    private static void placeholders(Fixture f, JsonNode n, String field, Set<String> bound) {
        if (n.isTextual()) {
            String v = n.asText();
            Matcher m = PLACEHOLDER.matcher(v);
            if (m.find()) {
                assertThat(m.group()).as(f.name() + " placeholder is the whole value").isEqualTo(v);
                assertThat(FIELD_OF.get(field)).as(f.name() + " " + v + " in field " + field).isEqualTo(m.group(1));
                assertThat(bound.add(v)).as(f.name() + " " + v + " bound twice").isTrue();
            } else {
                assertThat(v).as(f.name()).doesNotContain("<upload-url", "<download-url", "<token");
            }
        } else if (n.isObject()) {
            n.properties().forEach(e -> placeholders(f, e.getValue(), e.getKey(), bound));
        } else if (n.isArray()) {
            n.forEach(c -> placeholders(f, c, field, bound));
        }
    }

    private static void status(Fixture f, int status, JsonNode body) {
        assertThat(body.isObject()).as(f.name()).isTrue();
        if (status == 428) {
            missing(f, body.get("missing"));
            return;
        }
        assertThat(body.path("error").isTextual()).as(f.name() + " error").isTrue();
        if (status == 400) {
            assertThat(body.path("where").asText()).as(f.name() + " where").isIn("header", "script");
            assertThat(body.has("line")).as(f.name() + " line and column go together").isEqualTo(body.has("column"));
            if (body.has("line")) {
                assertThat(body.get("line").asInt(0)).as(f.name() + " line").isGreaterThanOrEqualTo(1);
                assertThat(body.get("column").asInt(0)).as(f.name() + " column").isGreaterThanOrEqualTo(1);
            }
        }
        if (status == 400 && body.path("error").asText().startsWith("invalid file handle")) {
            assertThat(body.path("file").isTextual()).as(f.name() + " file field").isTrue();
            assertThat(body.path("error").asText()).as(f.name()).endsWith(body.get("file").asText());
            assertThat(body.path("where").asText()).as(f.name()).isEqualTo("header");
        }
        if (status == 403 && body.path("error").asText().startsWith("not available")) {
            assertThat(body.path("denied").isArray() && !body.get("denied").isEmpty()).as(f.name() + " denied list").isTrue();
            body.get("denied").forEach(d -> assertThat(d.isTextual() && !d.asText().isEmpty()).as(f.name()).isTrue());
        }
    }

    private static void event(Fixture f, JsonNode e) {
        String type = e.path("type").asText(null);
        assertThat(type).as(f.name() + ": " + e).isNotNull();
        String at = f.name() + " " + type;
        switch (type) {
            case "out" -> assertThat(e.path("record").isObject()).as(at + ".record").isTrue();
            case "err" -> assertThat(e.path("message").isTextual()).as(at + ".message").isTrue();
            case "file" -> {
                assertThat(e.path("name").isTextual()).as(at + ".name").isTrue();
                assertThat(e.path("download").isTextual()).as(at + ".download").isTrue();
            }
            case "candidate" -> {
                assertThat(e.path("text").isTextual()).as(at + ".text").isTrue();
                assertThat(!e.has("description") || e.get("description").isTextual()).as(at + ".description").isTrue();
            }
            case "detached" -> assertThat(e.path("id").isTextual() && !e.get("id").asText().isBlank()).as(at + ".id").isTrue();
            case "localFile" -> assertThat(e.size()).as(at + " has no fields").isEqualTo(1);
            case "ping" -> assertThat(e.size()).as(at + " has no fields").isEqualTo(1);
            case "end" -> {
                assertThat(e.path("status").isInt()).as(at + ".status").isTrue();
                assertThat(e.path("vars").isObject()).as(at + ".vars").isTrue();
            }
            default -> throw new AssertionError(f.name() + ": unknown event type " + type);
        }
    }

    private static void missing(Fixture f, JsonNode missing) {
        assertThat(missing != null && missing.isArray() && !missing.isEmpty()).as(f.name() + " missing[]").isTrue();
        boolean other = false;
        boolean confirm = false;
        for (JsonNode m : missing) {
            String kind = m.path("kind").asText();
            assertThat(kind).as(f.name()).isIn("file", "variable", "confirm");
            assertThat(m.path("name").isTextual()).as(f.name() + " " + kind + ".name").isTrue();
            if (kind.equals("file")) {
                assertThat(m.path("upload").isTextual()).as(f.name() + " file.upload").isTrue();
            }
            if (kind.equals("confirm")) {
                assertThat(m.path("prompt").isTextual()).as(f.name() + " confirm.prompt").isTrue();
                assertThat(m.path("token").isTextual()).as(f.name() + " confirm.token").isTrue();
            }
            confirm |= kind.equals("confirm");
            other |= !kind.equals("confirm");
        }
        assertThat(confirm && other).as(f.name() + " confirm only after files and variables resolve").isFalse();
    }

    @Test
    void everyStatusAndEventInTheDocIsInAFixture() throws Exception {
        String doc = Files.readString(Path.of(System.getProperty("besh.fixtures")).getParent().getParent().resolve("protocol.md"));
        Set<Integer> used = new HashSet<>();
        Set<String> types = new HashSet<>();
        for (Fixture f : Fixture.all()) {
            f.exchanges().forEach(x -> {
                used.add(x.response().status());
                if (x.response().status() == 200) {
                    x.response().lines().forEach(l -> types.add(JSON_TYPE.matcher(l).results().findFirst().map(m -> m.group(1)).orElse("?")));
                }
            });
        }
        Set<Integer> documented = new HashSet<>();
        Matcher s = Pattern.compile("(?m)^\\| (\\d{3}) \\|").matcher(doc.substring(doc.indexOf("## Responses"), doc.indexOf("**Precedence")));
        while (s.find()) {
            documented.add(Integer.parseInt(s.group(1)));
        }
        Set<String> events = new HashSet<>();
        Matcher e = Pattern.compile("(?m)^\\| `(\\w+)` \\|").matcher(doc.substring(doc.indexOf("## Events"), doc.indexOf("- Ignore unknown")));
        while (e.find()) {
            events.add(e.group(1));
        }
        assertThat(documented).isNotEmpty().isEqualTo(used);
        assertThat(events).isNotEmpty().isEqualTo(types);
    }

    static final Pattern JSON_TYPE = Pattern.compile("\"type\":\"(\\w+)\"");

    @Test
    void parserRejectsAMissingPathAndANonNumericStatus() {
        assertThatThrownBy(() -> Fixture.parse("x", ">>> POST\n\n\ncat\n<<< 200\n\n")).isInstanceOf(IllegalArgumentException.class).hasMessageContaining("path");
        assertThatThrownBy(() -> Fixture.parse("x", ">>> POST /\n\n\ncat\n<<< abc\n\n")).isInstanceOf(IllegalArgumentException.class).hasMessageContaining("status");
    }

    @Test
    void changingAFixtureStatusFails() throws Exception {
        assertThatThrownBy(() -> check(Fixture.parse("10-unauthenticated", read("10-unauthenticated").replace("<<< 401", "<<< 403"))))
                .isInstanceOf(AssertionError.class).hasMessageContaining("pinned statuses");
        assertThatThrownBy(() -> check(Fixture.parse("14-invalid-handle", read("14-invalid-handle").replace(",\"file\":\"./users.csv\"", ""))))
                .isInstanceOf(AssertionError.class).hasMessageContaining("file field");
        assertThatThrownBy(() -> check(Fixture.parse("05-syntax-error", read("05-syntax-error").replace(",\"where\":\"script\"", ""))))
                .isInstanceOf(AssertionError.class).hasMessageContaining("where");
    }

    private static String read(String name) throws Exception {
        return Files.readString(Path.of(System.getProperty("besh.fixtures"), name + ".txt"));
    }

    @Test
    void parserRejectsABodyWithoutTheBlankLine() {
        assertThatThrownBy(() -> Fixture.parse("x", ">>> POST /\nContent-Type: application/x-besh\n\nVar: a=1\ncat\n<<< 200\n\n"))
                .hasMessageContaining("blank line");
    }

    @Test
    void parserRejectsAnHttpHeaderWithoutColonSpace() {
        assertThatThrownBy(() -> Fixture.parse("x", ">>> POST /\nContent-Type:application/x-besh\n\n\ncat\n<<< 200\n\n"))
                .hasMessageContaining("Name: value");
        assertThatThrownBy(() -> Fixture.parse("x", ">>> POST /\n\n\ncat\n<<< 200\nBad\n\n"))
                .hasMessageContaining("Name: value");
    }

    @Test
    void mutatedFixturesFail() throws Exception {
        assertThatThrownBy(() -> check(Fixture.parse("09-download", read("09-download").replace("\"download\"", "\"url\""))))
                .isInstanceOf(AssertionError.class).hasMessageContaining("download");
        assertThatThrownBy(() -> check(Fixture.parse("11-denied", read("11-denied").replace(",\"denied\":[\"drop-db\",\"frobnicate\"]", ""))))
                .isInstanceOf(AssertionError.class).hasMessageContaining("denied list");
        assertThatThrownBy(() -> check(Fixture.parse("02-missing-file", read("02-missing-file").replace("\"upload\":\"<upload-url>\"", "\"download\":\"<upload-url>\""))))
                .isInstanceOf(AssertionError.class);
        assertThatThrownBy(() -> check(Fixture.parse("05-syntax-error", read("05-syntax-error").replace(",\"column\":14", ""))))
                .isInstanceOf(AssertionError.class).hasMessageContaining("together");
        assertThatThrownBy(() -> check(Fixture.parse("04-confirm", read("04-confirm").replace("\"prompt\"", "\"ask\""))))
                .isInstanceOf(AssertionError.class).hasMessageContaining("prompt");
    }

    @Test
    void numberedPlaceholdersAllowTwoMissingFiles() {
        String two = ">>> POST /besh\nContent-Type: application/x-besh\nAuthorization: Bearer t\n\n\ncat @a @b\n"
                + "<<< 428\nContent-Type: application/json\n\n"
                + "{\"missing\":[{\"kind\":\"file\",\"name\":\"a\",\"upload\":\"<upload-url>\"},"
                + "{\"kind\":\"file\",\"name\":\"b\",\"upload\":\"<upload-url:2>\"}]}\n"
                + ">>> POST /besh\nContent-Type: application/x-besh\nAuthorization: Bearer t\n\nFile: a=<upload-url>\nFile: b=<upload-url:2>\n\ncat @a @b\n"
                + "<<< 200\nContent-Type: application/x-ndjson\n\n{\"type\":\"end\",\"status\":0,\"vars\":{}}\n";
        check(Fixture.parse("two", two));
        assertThatThrownBy(() -> check(Fixture.parse("two", two.replace("<upload-url:2>\"}]}", "<upload-url>\"}]}"))))
                .isInstanceOf(AssertionError.class).hasMessageContaining("bound twice");
    }
}
