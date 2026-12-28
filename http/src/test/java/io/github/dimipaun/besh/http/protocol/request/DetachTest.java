package io.github.dimipaun.besh.http.protocol.request;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.databind.JsonNode;
import io.github.dimipaun.besh.Shell;
import io.github.dimipaun.besh.api.ShellService;
import io.github.dimipaun.besh.api.ShellService.Item;
import io.github.dimipaun.besh.api.ShellService.Prepared;
import io.github.dimipaun.besh.http.demo.Demo;
import io.github.dimipaun.besh.http.protocol.response.NdjsonEventWriter;
import io.github.dimipaun.besh.http.wire.Event;
import io.github.dimipaun.besh.http.wire.EventSink;
import io.github.dimipaun.besh.security.AllowListAuthorizer;
import io.github.dimipaun.besh.security.DefaultLimits;
import io.github.dimipaun.besh.spi.Auditor;
import io.github.dimipaun.besh.spi.Detacher;
import io.github.dimipaun.besh.spi.Limits;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Supplier;
import org.junit.jupiter.api.Test;

/** The {@code Detach} header: a checked and confirmed script goes to the host, once, instead of running. */
class DetachTest {
    private static final String INTERNAL = "{\"error\":\"internal error\"}";
    private static final EventSinkFactory WRITER = (out, text) -> new NdjsonEventWriter(out, DefaultLimits.defaults(), text);

    private record Job(String user, String script, Map<String, Object> vars, Set<String> flags) {
    }

    private final List<Job> jobs = new ArrayList<>();
    private final List<String> log = new ArrayList<>();

    /** A detacher that records the job, then answers with {@code id}. */
    private Detacher answering(Supplier<String> id) {
        return (user, script, vars, flags) -> {
            jobs.add(new Job(user, script, vars, flags));
            return id.get();
        };
    }

    private Harness harness(Limits limits, EventSinkFactory sinks, Detacher detacher) {
        return new Harness(limits, RequestOptions.defaults(), s -> s, sinks, detacher, log::add);
    }

    private Harness harness() {
        return harness(DefaultLimits.defaults(), WRITER, answering(() -> "job-1"));
    }

    private static void needsConfirmation(Harness h) {
        h.service.prepare = c -> c.confirmed() ? new Prepared.Ready()
                : new Prepared.Missing(List.of(new Item(Item.Kind.CONFIRM, "purge", "Sure?")));
    }

    private static String token(Harness.Result r) {
        assertThat(r.status()).isEqualTo(428);
        return r.json().get("missing").get(0).get("token").asText();
    }

    private void headerError(Harness h, String body, String error, Integer line) {
        Harness.Result r = h.post(body);
        assertThat(r.status()).isEqualTo(400);
        JsonNode j = r.json();
        assertThat(j.get("where").asText()).isEqualTo("header");
        assertThat(j.get("error").asText()).isEqualTo(error);
        assertThat(j.path("line").asInt(-1)).isEqualTo(line == null ? -1 : line);
        assertThat(jobs).isEmpty();
        assertThat(h.service.prepareCalls).isZero();
    }

    @Test
    void aReadyScriptGoesToTheHostOnceWithTheClientsOwnFlags() {
        Harness h = harness();
        Harness.Result r = h.post("Var: n=2\nVar: x=null\nSet: errexit\nDetach: true\n\npurge $n");
        assertThat(r.status()).isEqualTo(200);
        assertThat(r.contentType()).isEqualTo("application/x-ndjson");
        assertThat(r.body()).isEqualTo("{\"type\":\"detached\",\"id\":\"job-1\"}\n"
                + "{\"type\":\"end\",\"status\":0,\"vars\":{\"n\":2,\"x\":null}}\n");
        assertThat(jobs).singleElement().satisfies(j -> {
            assertThat(j.user()).isEqualTo("alice");
            assertThat(j.script()).isEqualTo("purge $n");
            assertThat(j.vars()).containsEntry("n", 2).containsEntry("x", null).hasSize(2);
            assertThat(j.flags()).containsExactly("errexit");
        });
        assertThat(h.service.lastPrepare.flags()).containsExactlyInAnyOrder("errexit", ShellService.DETACH);
        assertThat(h.service.lastRun).as("nothing runs in the request").isNull();
    }

    @Test
    void theIdIsEncodedAsJson() {
        String id = "a\"}\n{\"type\":\"end\"}";
        Harness.Result r = harness(DefaultLimits.defaults(), WRITER, answering(() -> id)).post("Detach: true\n\nx");
        assertThat(r.body().lines()).hasSize(2);
        assertThat(r.json().get("id").asText()).isEqualTo(id); // the first of the two values
    }

    @Test
    void aForegroundRequestNeverReachesTheDetacher() {
        Harness h = harness();
        assertThat(h.post("\nusers").status()).isEqualTo(200);
        assertThat(jobs).isEmpty();
        assertThat(h.service.lastPrepare.flags()).isEmpty();
        assertThat(h.service.lastRun).isNotNull();
    }

    @Test
    void badHeadersAre400() {
        Harness h = harness();
        headerError(h, "Detach: false\n\nx", "invalid Detach value", 1);
        headerError(h, "Detach: TRUE\n\nx", "invalid Detach value", 1);
        headerError(h, "Detach: true \n\nx", "invalid Detach value", 1);
        headerError(h, "Detach: true\nDetach: true\n\nx", "duplicate Detach", 2);
        headerError(h, "Complete: 1\nDetach: true\n\nx", "Detach cannot be combined with Complete or Render", 2);
        headerError(h, "Detach: true\nRender: text\n\nx", "Detach cannot be combined with Complete or Render", 1);
        headerError(h, "Set: detach\n\nx", "unknown Set flag", 1);
        assertThat(h.service.completeCalls).isZero();
    }

    @Test
    void withoutADetacherTheHeaderIs400() {
        headerError(new Harness(), "Detach: true\n\nx", "Detach is not supported", null);
    }

    @Test
    void aDestructiveScriptIsConfirmedFirst() {
        Harness h = harness();
        needsConfirmation(h);
        String token = token(h.post("Detach: true\n\npurge"));
        assertThat(jobs).isEmpty();
        assertThat(h.post("Detach: true\nConfirm: " + token + "\n\npurge").status()).isEqualTo(200);
        assertThat(jobs).hasSize(1);
        assertThat(h.service.lastPrepare.confirmed()).isTrue();
    }

    @Test
    void aTokenIsBoundToDetach() {
        Harness h = harness();
        needsConfirmation(h);
        String foreground = token(h.post("\npurge"));
        String detached = token(h.post("Detach: true\n\npurge"));
        token(h.post("Detach: true\nConfirm: " + foreground + "\n\npurge")); // asked again
        token(h.post("Confirm: " + detached + "\n\npurge"));
        assertThat(jobs).isEmpty();
        assertThat(h.service.lastRun).isNull();
        assertThat(h.post("Confirm: " + foreground + "\n\npurge").status()).as("each is good for its own kind").isEqualTo(200);
        assertThat(jobs).isEmpty();
    }

    @Test
    void aRefusedScriptIsNeverDetached() {
        Harness h = harness();
        h.service.prepare = c -> new Prepared.Denied(List.of("drop-db"));
        assertThat(h.post("Detach: true\n\ndrop-db").status()).isEqualTo(403);
        h.service.prepare = c -> new Prepared.Invalid("a detached script cannot use @path", 1, 5);
        Harness.Result r = h.post("Detach: true\n\ncat @./f");
        assertThat(r.status()).isEqualTo(400);
        assertThat(r.json().get("where").asText()).isEqualTo("script");
        h.service.prepare = c -> new Prepared.Missing(List.of(new Item(Item.Kind.VARIABLE, "n", null)));
        assertThat(h.post("Detach: true\n\nx $n").status()).isEqualTo(428);
        assertThat(jobs).isEmpty();
    }

    @Test
    void theSinkIsOpenBeforeDetachAndNothingIsSentUntilItReturns() {
        List<String> order = new ArrayList<>();
        Harness[] box = new Harness[1];
        box[0] = harness(DefaultLimits.defaults(), (out, text) -> {
            order.add("open");
            return e -> order.add(e.type());
        }, (user, script, vars, flags) -> {
            order.add("detach");
            assertThat(box[0].starts).isEmpty();
            return "job-1";
        });
        assertThat(box[0].post("Detach: true\n\nx").status()).isEqualTo(200);
        assertThat(order).containsExactly("open", "detach", "detached", "end");
    }

    @Test
    void aSinkThatCannotOpenIs500AndNothingIsDetached() {
        Harness h = harness(DefaultLimits.defaults(), (out, text) -> {
            throw new IllegalStateException("closed");
        }, answering(() -> "job-1"));
        Harness.Result r = h.post("Detach: true\n\nx");
        assertThat(r.status()).isEqualTo(500);
        assertThat(r.body()).isEqualTo(INTERNAL);
        assertThat(jobs).isEmpty();
    }

    @Test
    void aClientKnownToBeGoneIsNotDetached() {
        List<Event> sent = new ArrayList<>();
        Harness h = harness(DefaultLimits.defaults(), (out, text) -> new EventSink() {
            @Override public boolean send(Event e) {
                return sent.add(e);
            }

            @Override public boolean abandoned() {
                return true;
            }
        }, answering(() -> "job-1"));
        h.post("Detach: true\n\nx");
        assertThat(jobs).isEmpty();
        assertThat(sent).isEmpty();
    }

    @Test
    void aFailingDetacherIsAPlain500() {
        List<Supplier<String>> bad = List.of(() -> null, () -> "", () -> " \t", () -> {
            throw new IllegalStateException("secret-host");
        });
        for (Supplier<String> id : bad) {
            jobs.clear();
            log.clear();
            Harness h = harness(DefaultLimits.defaults(), WRITER, answering(id));
            Harness.Result r = h.post("Detach: true\n\nx");
            assertThat(h.starts).containsExactly(500);
            assertThat(r.body()).isEqualTo(INTERNAL);
            assertThat(jobs).hasSize(1);
            assertThat(log).containsExactly("detach failed: java.lang.IllegalStateException");
        }
    }

    @Test
    void anErrorFromTheDetacherIsA500AndPropagates() {
        Harness h = harness(DefaultLimits.defaults(), WRITER, answering(() -> {
            throw new AssertionError("secret-host");
        }));
        assertThatThrownBy(() -> h.post("Detach: true\n\nx")).isInstanceOf(AssertionError.class);
        assertThat(h.starts).containsExactly(500);
    }

    @Test
    void aFailureAfterAPingCutsTheStreamOff() {
        AtomicLong nanos = new AtomicLong();
        NdjsonEventWriter[] writer = new NdjsonEventWriter[1];
        Harness h = harness(DefaultLimits.defaults(), (out, text) -> writer[0] = new NdjsonEventWriter(out,
                DefaultLimits.defaults(), text, nanos::get, Duration.ofSeconds(5)), answering(() -> {
                    nanos.addAndGet(Duration.ofSeconds(6).toNanos());
                    writer[0].tick();
                    throw new IllegalStateException("secret-host");
                }));
        Harness.Result r = h.post("Detach: true\n\nx");
        assertThat(h.starts).containsExactly(200);
        assertThat(r.body()).isEqualTo("{\"type\":\"ping\"}\n");
        assertThat(log).containsExactly("detach failed: java.lang.IllegalStateException");
    }

    @Test
    void thePermitIsHeldUntilTheRequestEndsAndThenReleased() {
        List<Integer> nested = new ArrayList<>();
        Harness[] box = new Harness[1];
        box[0] = harness(DefaultLimits.builder().maxConcurrentRequestsPerUser(1).build(), WRITER, answering(() -> {
            nested.add(box[0].post("\nusers").status());
            if (jobs.size() == 1) {
                throw new IllegalStateException("first one fails");
            }
            return "job";
        }));
        assertThat(box[0].post("Detach: true\n\nx").status()).isEqualTo(500);
        assertThat(box[0].post("Detach: true\n\nx").status()).isEqualTo(200);
        assertThat(box[0].post("Detach: true\n\nx").status()).isEqualTo(200);
        assertThat(nested).containsExactly(429, 429, 429);
    }

    private void scriptError(Harness h, String body, String error, int line, int column) {
        Harness.Result r = h.post(body);
        assertThat(r.status()).as(body).isEqualTo(400);
        assertThat(r.body()).isEqualTo("{\"error\":\"" + error + "\",\"where\":\"script\",\"line\":" + line
                + ",\"column\":" + column + "}");
        assertThat(jobs).isEmpty();
        assertThat(h.service.prepareCalls).isZero();
        assertThat(h.service.lastRun).isNull();
    }

    @Test
    void aTrailingAmpersandIsTheSameRequestAsDetach() {
        String headers = "Var: n=2\nVar: x=null\nSet: errexit\n";
        Harness header = harness();
        Harness.Result expected = header.post(headers + "Detach: true\n\npurge $n");
        for (String body : List.of("\npurge $n &", "\npurge $n & # nightly\n", "Render: text\n\npurge $n &",
                "Detach: true\n\npurge $n &")) {
            Harness h = harness();
            Harness.Result r = h.post(headers + body);
            assertThat(r).as(body).isEqualTo(expected);
            assertThat(h.service.lastPrepare).as(body).isEqualTo(header.service.lastPrepare);
            assertThat(h.service.prepareCalls).isEqualTo(1);
            assertThat(h.service.lastRun).as("nothing runs in the request").isNull();
        }
        assertThat(expected.status()).isEqualTo(200);
        assertThat(header.service.lastPrepare.script()).isEqualTo("purge $n");
        assertThat(jobs).as("one job per request").hasSize(5).containsOnly(jobs.getFirst());
        assertThat(jobs.getFirst().script()).isEqualTo("purge $n");
        assertThat(jobs.getFirst().flags()).containsExactly("errexit");
    }

    @Test
    void theAuditIsTheSameForBothForms() {
        List<String> audit = new ArrayList<>();
        Shell shell = Shell.builder().command(Demo.Company.class).authorizer(AllowListAuthorizer.of("company"))
                .auditor(new Auditor() {
                    @Override public void request(RequestEntry e) {
                        audit.add(e.user() + "|" + e.script() + "|" + e.status());
                    }

                    @Override public void command(CommandEntry e) {
                        audit.add("command " + e.command());
                    }
                }).build();
        Harness h = harness();
        h.service.prepare = c -> shell.prepare(c.user(), c.script(), c.vars(), c.files(), c.flags(), c.confirmed());
        List<List<String>> entries = new ArrayList<>();
        for (String body : List.of("Detach: true\n\ncompany --remove 101", "\ncompany --remove 101 &")) {
            audit.clear();
            String token = token(h.post(body));
            assertThat(h.post("Confirm: " + token + "\n" + body).status()).isEqualTo(200);
            entries.add(List.copyOf(audit));
        }
        assertThat(entries.get(1)).isEqualTo(entries.get(0)).hasSize(2);
        assertThat(entries.get(0).getLast()).isEqualTo("alice|company --remove 101|0");
        assertThat(jobs).hasSize(2);
    }

    @Test
    void aTokenIsGoodForBothBackgroundFormsAndNeverAcrossToTheForeground() {
        String header = "Detach: true\n\npurge";
        String ampersand = "\npurge &";
        String foreground = "\npurge";
        Harness h = harness();
        needsConfirmation(h);
        String fromHeader = "Confirm: " + token(h.post(header)) + "\n";
        String fromAmpersand = "Confirm: " + token(h.post(ampersand)) + "\n";
        String fromForeground = "Confirm: " + token(h.post(foreground)) + "\n";

        token(h.post(fromHeader + foreground)); // each is asked again
        token(h.post(fromAmpersand + foreground));
        token(h.post(fromForeground + ampersand));
        token(h.post(fromForeground + header));
        assertThat(jobs).isEmpty();
        assertThat(h.service.lastRun).isNull();

        for (String body : List.of(fromHeader + ampersand, fromAmpersand + header, fromAmpersand + ampersand)) {
            jobs.clear();
            assertThat(h.post(body).status()).as(body).isEqualTo(200);
            assertThat(jobs).singleElement().satisfies(j -> assertThat(j.script()).isEqualTo("purge"));
        }
        assertThat(h.service.lastRun).isNull();
    }

    @Test
    void anAmpersandAfterSeveralStatementsIs400() {
        String error = "'&' runs one command in the background; it cannot follow several";
        scriptError(harness(), "\na; b &", error, 1, 6);
        scriptError(harness(), "Var: n=1\n\na\nb &", error, 2, 3);
        scriptError(harness(), "Detach: true\n\na; b &", error, 1, 6);
        scriptError(new Harness(), "\na; b &", error, 1, 6); // before the missing detacher
    }

    @Test
    void withoutADetacherAnAmpersandIs400() {
        scriptError(new Harness(), "\npurge $n &", "background runs are not supported", 1, 10);
        headerError(new Harness(), "Detach: true\n\nx &", "Detach is not supported", null);
    }

    @Test
    void anInvalidFileHandleIsReportedBeforeTheAmpersand() {
        for (Harness h : List.of(harness(), new Harness())) {
            for (String script : List.of("a; b &", "a &")) {
                Harness.Result r = h.post("File: ./a=https://evil.example/x\n\n" + script);
                assertThat(r.status()).isEqualTo(400);
                assertThat(r.json().get("where").asText()).isEqualTo("header");
                assertThat(r.json().get("file").asText()).isEqualTo("./a");
            }
            assertThat(h.service.prepareCalls).isZero();
        }
        assertThat(jobs).isEmpty();
    }

    @Test
    void aCompletionRequestKeepsItsAmpersand() {
        for (Harness h : List.of(harness(), new Harness())) {
            for (String script : List.of("us &", "a; us &")) {
                assertThat(h.post("Complete: 2\n\n" + script).status()).isEqualTo(200);
                assertThat(h.service.lastCompleteLine).isEqualTo(script);
                assertThat(h.service.lastCompleteCursor).isEqualTo(2);
            }
            assertThat(h.service.prepareCalls).isZero();
        }
        assertThat(jobs).isEmpty();
    }

    @Test
    void renderStaysRefusedWithDetachAlsoBeforeAnAmpersand() {
        headerError(harness(), "Detach: true\nRender: text\n\nx &", "Detach cannot be combined with Complete or Render", 1);
    }
}
