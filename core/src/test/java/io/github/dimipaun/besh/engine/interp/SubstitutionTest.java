package io.github.dimipaun.besh.engine.interp;

import static io.github.dimipaun.besh.engine.interp.Kit.*;
import static org.assertj.core.api.Assertions.assertThat;

import io.github.dimipaun.besh.api.Record;
import io.github.dimipaun.besh.lang.ast.Node.*;
import io.github.dimipaun.besh.security.DefaultLimits;
import java.util.*;
import org.junit.jupiter.api.Test;

class SubstitutionTest {
    Kit k = new Kit();

    @Test
    void oneTextRecordIsAString() {
        k.run(p("rec", subst(p("echo", lit("hello world")))));
        assertThat(k.records.get(0).fields().get("args")).isEqualTo(List.of("hello world"));
    }

    @Test
    void otherwiseAListOfRecords() {
        k.def("two", (in, out, ctx, a) -> { out.emit(Record.of("n", 1)); out.emit(Record.text("t")); return 0; });
        assertThat((List<?>) k.run(set("x", subst(p("two")))).variables().get("x")).hasSize(2);
        assertThat(k.run(set("none", subst(p("true")))).variables().get("none")).isEqualTo(List.of());
    }

    @Test
    void structuredSingleRecordIsStillAList() {
        k.def("one", (in, out, ctx, a) -> { out.emit(Record.of("n", 1)); return 0; });
        assertThat((List<?>) k.run(set("x", subst(p("one")))).variables().get("x")).hasSize(1);
    }

    @Test
    void captureIsBounded() {
        k.limits = DefaultLimits.builder().maxCaptureBytes(5).build();
        var r = k.run(set("x", subst(p("echo", lit("123456789")))));
        assertThat(r.status()).isNotZero();
        assertThat(r.variables()).doesNotContainKey("x");
        assertThat(k.errs.get(0)).contains("capture limit");
    }

    @Test
    void substitutionAssignmentsDoNotLeak() {
        var r = k.run(set("a", lit("1")), set("b", subst(set("a", lit("2")), p("echo", var("a")))));
        assertThat(r.variables()).containsEntry("a", "1").containsEntry("b", "2");
    }

    @Test
    void commandsInSubstitutionsAreAuthorizedAndFailTheLine() {
        k.denied.add("echo");
        var r = k.run(p("rec", subst(p("echo", lit("x")))));
        assertThat(k.ran).doesNotContain("echo [x]");
        assertThat(k.errs).anyMatch(e -> e.contains("not available: echo"));
    }

    @Test
    void eachBlockRunsCommandsThroughTheSamePath() {
        k.def("each", (in, out, ctx, a) -> {
            for (Record r = in.read(); r != null; r = in.read()) {
                ctx.runBlock((io.github.dimipaun.besh.api.Block) ctx.rawArgs().get(0), Map.of("it", r.fields()), out);
            }
            return 0;
        });
        k.run(Map.of("pre", "P"), Set.of(), pipe(cmd("rec", lit("a")), cmd("each", block(p("echo", var("pre"), var("it", "args"))))));
        assertThat(k.lines).containsExactly("P", "[a]");
        assertThat(k.authChecks).anyMatch(c -> c.startsWith("alice:echo "));
    }

    @Test
    void blockCommandsAreDeniedAtRunTime() {
        k.def("each", (in, out, ctx, a) -> ctx.runBlock((io.github.dimipaun.besh.api.Block) ctx.rawArgs().get(0), Map.of(), out));
        k.denied.add("secret");
        k.def("secret", (in, out, ctx, a) -> { out.print("leak"); return 0; });
        k.run(p("each", block(p("secret"))));
        assertThat(k.lines).isEmpty();
        assertThat(k.ran).doesNotContain("secret []");
    }
}
