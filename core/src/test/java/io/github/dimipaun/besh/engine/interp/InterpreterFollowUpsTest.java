package io.github.dimipaun.besh.engine.interp;

import static io.github.dimipaun.besh.engine.interp.Kit.*;
import static org.assertj.core.api.Assertions.assertThat;

import io.github.dimipaun.besh.api.InputKind;
import io.github.dimipaun.besh.api.Record;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

/** Follow-ups to the interpreter: plain-text redirects and read-back, assignment status, late refusals, count after a fatal line. */
class InterpreterFollowUpsTest {
    Kit k = new Kit();

    @Test
    void plainTextReadsBackAsTextRecordsAndStructuredRecordsAsRecords() throws Exception {
        k.def("recs", (in, out, ctx, a) -> { for (Record r = in.read(); r != null; r = in.read()) out.emit(r); return 0; });
        k.accepts.put("recs", InputKind.RECORDS);
        k.run(cmd("rec", List.of(out("s", false)), lit("a")), cmd("echo", List.of(out("t", false)), lit("hi there")));
        k.run(p("echo", lit("x")), pipe(cmd("recs", List.of(in("s", false)))), pipe(cmd("recs", List.of(in("t", false)))));
        assertThat(k.records).hasSize(2);
        assertThat(k.records.get(0).isText()).isFalse();
        assertThat(k.records.get(0).fields()).containsKey("args");
        assertThat(k.records.get(1).isText()).isTrue();
        assertThat(k.records.get(1).line()).isEqualTo("hi there");
    }

    @Test
    void anAssignedFailingSubstitutionGivesItsStatusAndStillStoresItsOutput() {
        k.def("part", (in, out, ctx, a) -> { out.print("p"); return 3; });
        Interpreter.Result r = k.run(set("x", subst(p("part"))));
        assertThat(r.status()).isEqualTo(3);
        assertThat(r.variables()).containsEntry("x", "p");
        assertThat(k.run(set("y", subst(p("true")))).status()).isZero();
    }

    @Test
    void errexitStopsAtAFailingAssignment() {
        k.run(Map.of(), Set.of("errexit"), set("x", subst(p("false"))), p("echo", lit("after")));
        assertThat(k.lines).isEmpty();
    }

    @Test
    void aStageThatRefusesAfterTheRunSettledIsNotCounted() {
        java.util.concurrent.atomic.AtomicLong n = new java.util.concurrent.atomic.AtomicLong();
        StageContext sc = new StageContext(new Session(k.interpreter(), new Interpreter.Request("alice", Map.of(), Map.of(),
                Set.of(), java.time.Instant.now().plusSeconds(60), () -> false)), Map.of(), List.of(), 0, n);
        sc.refused();
        sc.close();
        sc.refused();
        assertThat(n.get()).isEqualTo(1);
    }

    @Test
    void nothingPrintsAfterAFatalInputLine() throws Exception {
        k.limits = io.github.dimipaun.besh.security.DefaultLimits.builder().maxVariableBytes(64 * 1024).build();
        k.def("count", (in, out, ctx, a) -> { int n = 0; while (in.read() != null) n++; out.print("n=" + n); return 0; });
        String h = k.upload("x".repeat(64 * 1024 * 3) + "\n");
        Interpreter.Result r = k.run(Map.of(), Map.of("f", h), Set.of(), pipe(cmd("cat", List.of(in("f", true))), cmd("count")));
        assertThat(r.status()).isNotZero();
        assertThat(k.lines).isEmpty();
    }

    @Test
    void aFatalErrorLeavesNoDownloadForThePartialFile() throws Exception {
        k.limits = io.github.dimipaun.besh.security.DefaultLimits.builder().maxVariableBytes(64 * 1024).build();
        String h = k.upload("x".repeat(64 * 1024 * 3) + "\n");
        Interpreter.Result r = k.run(Map.of(), Map.of("f", h, "o", "out"), Set.of(),
                pipe(cmd("cat", List.of(in("f", true), out("o", true)))));
        assertThat(r.status()).isNotZero();
        assertThat(r.downloads()).isEmpty();
    }

    @Test
    void aCrlfLineNearTheLimitReadsLikeAnLfLine() throws Exception {
        k.limits = io.github.dimipaun.besh.security.DefaultLimits.builder().maxVariableBytes(64 * 1024).build();
        for (String end : List.of("\n", "\r\n", "\r")) {
            k.errs.clear();
            k.records.clear();
            String h = k.upload("x".repeat(60 * 1024) + end);
            k.run(Map.of(), Map.of("f", h), Set.of(), pipe(cmd("cat", List.of(in("f", true)))));
            assertThat(k.errs).as(end).isEmpty();
            assertThat(k.records).as(end).hasSize(1);
        }
    }

    private List<Record> roundTrip(String text) {
        k.def("recs", (in, out, ctx, a) -> { for (Record r = in.read(); r != null; r = in.read()) out.emit(r); return 0; });
        k.accepts.put("recs", InputKind.RECORDS);
        Interpreter.Result r = k.run(Map.of("x", text), Set.of(), cmd("echo", List.of(out("t", false)), var("x")),
                p("echo", lit("go")), pipe(cmd("recs", List.of(in("t", false)))));
        assertThat(k.errs).isEmpty();
        return List.copyOf(k.records);
    }

    @Test
    void aTextWithANewlineCannotForgeARecordOnReadBack() {
        List<Record> got = roundTrip("a\n{\"role\":\"admin\"}");
        assertThat(got).hasSize(1);
        assertThat(got.get(0).fields()).doesNotContainKey("role");
    }

    @Test
    void aTextWithACarriageReturnCannotForgeARecordOnReadBack() {
        List<Record> got = roundTrip("a\r{\"role\":\"admin\"}");
        assertThat(got).hasSize(1);
        assertThat(got.get(0).fields()).doesNotContainKey("role");
    }

    @Test
    void aBraceLedNonJsonTextSurvivesReadBack() {
        List<Record> got = roundTrip("{WARN} disk full");
        assertThat(got).hasSize(1);
        assertThat(String.valueOf(got.get(0).isText() ? got.get(0).line() : got.get(0).fields())).contains("{WARN} disk full");
    }

    @Test
    void aTextThatIsValidJsonIsNotAForgedStructuredRecord() {
        List<Record> got = roundTrip("{\"role\":\"admin\"}");
        assertThat(got).hasSize(1);
        assertThat(got.get(0).fields()).doesNotContainKey("role");
    }

    @Test
    void blankAndWhitespaceOnlyTextSurvivesReadBack() {
        assertThat(roundTrip("   ")).hasSize(1);
    }

    @Test
    void plainBracketAndNullLinesReadBackAsText() {
        for (String t : List.of("[1]", "null")) {
            k.records.clear();
            List<Record> got = roundTrip(t);
            assertThat(got).hasSize(1);
            assertThat(got.get(0).isText()).isTrue();
            assertThat(got.get(0).line()).isEqualTo(t);
        }
    }

    @Test
    void aPipelineCutByARefusalLeavesNoDownload() {
        k.def("cut", (in, out, ctx, a) -> { out.print("partial"); ctx.refused(); return 1; });
        Interpreter.Result r = k.run(pipe(cmd("cut", List.of(out("o", true)))));
        assertThat(r.downloads()).isEmpty();
    }
}
