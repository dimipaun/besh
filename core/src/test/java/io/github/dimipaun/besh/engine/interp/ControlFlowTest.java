package io.github.dimipaun.besh.engine.interp;

import static io.github.dimipaun.besh.engine.interp.Kit.*;
import static org.assertj.core.api.Assertions.assertThat;

import io.github.dimipaun.besh.api.Record;
import io.github.dimipaun.besh.lang.ast.Node.*;
import io.github.dimipaun.besh.security.DefaultLimits;
import java.util.*;
import org.junit.jupiter.api.Test;

class ControlFlowTest {
    Kit k = new Kit();

    @Test
    void listOperatorsFollowStatus() {
        k.run(and(p("true"), p("echo", lit("a"))), and(p("false"), p("echo", lit("no"))),
                or(p("false"), p("echo", lit("b"))), or(p("true"), p("echo", lit("no"))), seq(p("false"), p("echo", lit("c"))));
        assertThat(k.lines).containsExactly("a", "b", "c");
    }

    @Test
    void ifTestsPipelineStatus() {
        k.run(new If(p("false"), script(p("echo", lit("then"))), script(p("echo", lit("else"))), pos()),
                new If(p("true"), script(p("echo", lit("yes"))), null, pos()));
        assertThat(k.lines).containsExactly("else", "yes");
    }

    @Test
    void whileLoopsUntilStatusFails() {
        int[] n = {0};
        k.def("three", (in, out, ctx, a) -> ++n[0] <= 3 ? 0 : 1);
        k.run(new While(p("three"), script(p("echo", lit("x"))), pos()));
        assertThat(k.lines).containsExactly("x", "x", "x");
    }

    @Test
    void runawayWhileIsBounded() {
        k.limits = DefaultLimits.builder().maxLoopIterations(5).build();
        var r = k.run(new While(p("true"), script(p("echo", lit("x"))), pos()));
        assertThat(k.lines).hasSize(5);
        assertThat(r.status()).isNotZero();
        assertThat(k.errs).singleElement().asString().matches("\\d+:\\d+: .*iteration limit");
    }

    @Test
    void forIteratesAListValueWithoutSplitting() {
        k.run(Map.of("xs", List.of("a b", "c")), Set.of(), new For("i", List.of(var("xs")), script(p("echo", var("i"))), pos()));
        assertThat(k.lines).containsExactly("a b", "c");
    }

    @Test
    void forIteratesLiteralWordsAndSubstitutionRecords() {
        k.def("two", (in, out, ctx, a) -> { out.emit(Record.of("n", 1)); out.emit(Record.of("n", 2)); return 0; });
        k.run(new For("i", List.of(lit("p"), lit("q")), script(p("echo", var("i"))), pos()),
                new For("r", List.of(subst(p("two"))), script(p("echo", var("r", "n"))), pos()));
        assertThat(k.lines).containsExactly("p", "q", "1", "2");
    }

    @Test
    void forOverTooManyItemsIsBounded() {
        k.limits = DefaultLimits.builder().maxLoopIterations(2).build();
        var r = k.run(Map.of("xs", List.of(1, 2, 3)), Set.of(), new For("i", List.of(var("xs")), script(p("echo", var("i"))), pos()));
        assertThat(r.status()).isNotZero();
        assertThat(k.lines).isEmpty();
    }

    @Test
    void pipelineFeedsStagesAndPipefail() {
        k.def("fail1", (in, out, ctx, a) -> 3);
        k.run(pipe(cmd("rec", lit("x")), cmd("cat")));
        assertThat(k.records).hasSize(1);
        assertThat(k.run(pipe(cmd("fail1"), cmd("true"))).status()).isZero();
        assertThat(k.run(Map.of(), Set.of("pipefail"), pipe(cmd("fail1"), cmd("true"))).status()).isEqualTo(3);
    }

    @Test
    void literalHeadIsADataSource() {
        var rl = new RecordLiteral(List.of(new Entry(sq("k"), lit("v"), pos())), pos());
        k.run(pipe(rl, cmd("cat")));
        assertThat(k.records.get(0).fields()).isEqualTo(Map.of("k", "v"));
    }

    @Test
    void deeplyNestedScriptFailsCleanlyAtTheLimit() {
        assertThat(nested(10_000)).isNotNull();
        var r = k.run(nested(10_000));
        assertThat(r.status()).isNotZero();
        assertThat(k.errs.get(0)).contains("nested too deeply");
    }

    @Test
    void stackOverflowIsCaughtAtTheBoundary() {
        k.limits = DefaultLimits.builder().maxLiteralNestingDepth(10_000_000).build();
        var r = k.run(nested(400_000));
        assertThat(r.status()).isNotZero();
        assertThat(k.errs.get(0)).contains("nested too deeply");
    }

    private static If nested(int n) {
        If cur = new If(p("true"), script(p("echo", lit("deep"))), null, pos());
        for (int i = 0; i < n; i++) {
            cur = new If(p("true"), script(cur), null, pos());
        }
        return cur;
    }
}
