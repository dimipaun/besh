package io.github.dimipaun.besh.engine.interp;

import static io.github.dimipaun.besh.engine.interp.Kit.*;
import static org.assertj.core.api.Assertions.assertThat;

import io.github.dimipaun.besh.api.Block;
import io.github.dimipaun.besh.lang.Position;
import io.github.dimipaun.besh.lang.ast.Node;
import io.github.dimipaun.besh.lang.ast.Node.*;
import io.github.dimipaun.besh.lang.parse.ScriptParser;
import io.github.dimipaun.besh.record.RecordJson;
import io.github.dimipaun.besh.api.Record;
import io.github.dimipaun.besh.security.DefaultLimits;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** Which argument words planning knows, and what they expand to (F64, F65, F67, F68, F69). {@code b} is bound by the script. */
class ArgumentPlansTest {
    private static final Set<String> BOUND = Set.of("b");
    private final Kit k = new Kit();
    private final List<Object> got = new ArrayList<>();
    private final Map<String, Object> vars = new HashMap<>(Map.of("x", "a b", "opt", "--force", "n", 42L, "l", List.of("p", 2L),
            "o", Map.of("f", "v", "d", Map.of("e", true)), "b", "from the request"));
    private Budget budget;

    @BeforeEach
    void capture() {
        vars.put("nil", null);
        k.def("cmd", (in, out, ctx, a) -> { got.addAll(a); return 0; });
    }

    private Interpreter.Request request(Set<String> flags) {
        return new Interpreter.Request("alice", vars, Map.of("up", "handle"), flags, Instant.now().plusSeconds(60), () -> false);
    }

    private ArgumentPlans plans(Set<String> flags, Position... inBlocks) {
        Interpreter in = k.interpreter();
        in.budgetHook = b -> budget = b;
        return ArgumentPlans.of(in, request(flags), BOUND, Set.of(inBlocks));
    }

    private static Command parse(String command) {
        Node n = new ScriptParser(DefaultLimits.defaults()).parse(command).statements().get(0);
        return (Command) (n instanceof Pipeline p ? p.elements().get(0) : n);
    }

    private void assertClean() {
        assertThat(budget.used()).isZero();
        assertThat(budget.corrupted).isFalse();
        assertThat(k.stagerCalls).isEmpty();
        assertThat(k.ran).isEmpty();
    }

    @ParameterizedTest
    @ValueSource(strings = {
        "plain", "--remove", "-5", "''", "'$b $(cmd)'", "\"\"", "\"two words\"", "--name='a b'c",
        "$x", "$opt", "$n", "$l", "$nil", "$o", "$o.f", "$o.d.e", "${x}", "${o.f}", "${o.d.e}", "$missing", "$o.nope", "${missing}",
        "--company=$x", "\"--company=$x\"", "\"${o.f}-$n\"", "pre$l",
        "{\"id\": 1, \"s\": \"t\", \"v\": $x, \"in\": {\"l\": [true, null, 1.5, \"$n\"]}}", "[]", "[1, 'a', $o.f, ${x}]",
        "a $x \"q $n\" [$l]"
    })
    void aKnownArgumentHasTheValueTheRunGives(String words) {
        Command c = parse("cmd " + words);
        ArgumentPlans plans = plans(Set.of());

        assertThat(plans.computed(c)).isEmpty();
        List<Object> known = plans.known(c).orElseThrow();
        assertThat(plans.standIn(c, "<computed>")).contains(known);
        assertClean();

        k.run(vars, Set.of(), c);
        assertThat(k.errs).isEmpty();
        assertThat(known).isEqualTo(got);
    }

    @ParameterizedTest
    @ValueSource(strings = {
        "$(cmd)", "\"$(cmd)\"", "a$(cmd)", "$b", "$b.f", "$b.f.g", "${b}", "${b.f}", "$?", "${?}", "\"$?\"", "\"${?}\"",
        "\"${b.f}\"", "\"$b\"", "-$b", "--remove$b", "$x=$b", "...$l", "...$b", "...$(cmd)", "...${l}", "@up",
        "{\"k\": $b}", "{\"k\": \"$b\"}", "{\"k\": {\"j\": [${b.f}]}}", "[1, $(cmd)]", "[...$l]", "[$?]"
    })
    void aComputedWordIsNeverKnown(String word) {
        Command c = parse("cmd first " + word + " $x");
        ArgumentPlans plans = plans(Set.of());

        assertThat(plans.computed(c)).containsExactly(c.args().get(1));
        assertThat(plans.known(c)).isEmpty();
        List<Object> standIn = plans.standIn(c, "<computed>").orElseThrow();
        assertThat(standIn).hasSize(3).startsWith("first").endsWith("a b");
        assertThat(RecordJson.toJson(Record.of("v", standIn.get(1)))).contains("<computed>");
        assertClean();
    }

    @Test
    void theStandInKeepsTheLiteralTextAndTheKnownParts() {
        Command c = parse("cmd --company=$b \"--company=$b\" $x=$b ...$b {\"id\": $b, \"n\": $n} [1, ...$b] a$(cmd)z");
        ArgumentPlans plans = plans(Set.of());

        assertThat(plans.standIn(c, "<computed>").orElseThrow()).containsExactly("--company=<computed>", "--company=<computed>",
                "a b=<computed>", "<computed>", Record.of("id", "<computed>", "n", 42L), List.of(1, "<computed>"), "a<computed>z");
        assertThat(plans.standIn(c, "0").orElseThrow()).containsExactly("--company=0", "--company=0",
                "a b=0", "0", Record.of("id", "0", "n", 42L), List.of(1, "0"), "a0z");
        assertClean();
    }

    @Test
    void aBlockIsKnownAndReadsAsAtRunTime() {
        Command c = cmd("cmd", block(p("echo", var("b"))));
        ArgumentPlans plans = plans(Set.of());

        assertThat(plans.computed(c)).isEmpty();
        assertThat(plans.known(c).orElseThrow()).singleElement().isInstanceOf(Block.class).hasToString("{block}");
        assertClean();
        k.run(vars, Set.of(), c);
        assertThat(got).singleElement().isInstanceOf(Block.class).hasToString("{block}");
    }

    @Test
    void everyVariableOfACommandInsideABlockIsComputed() {
        Command c = parse("cmd lit $x ${x} \"$o.f\" [$missing] 'q'");
        ArgumentPlans plans = plans(Set.of(), c.position());

        assertThat(plans.computed(c)).isEqualTo(c.args().subList(1, 5));
        assertThat(plans.known(c)).isEmpty();
        Command literal = parse("cmd lit 'q'");
        assertThat(plans.known(literal)).contains(List.of("lit", "q"));
    }

    @Test
    void underNounsetAMissingRequestVariableIsComputed() {
        Command c = parse("cmd $missing ${missing.f} \"-$missing\" $x $nil");
        ArgumentPlans plans = plans(Set.of("nounset"));

        assertThat(plans.computed(c)).isEqualTo(c.args().subList(0, 3));
        assertThat(plans.known(c)).isEmpty();
        assertThat(plans.standIn(c, "<computed>")).contains(Arrays.asList("<computed>", "<computed>", "-<computed>", "a b", null));
    }

    @Test
    void anArgumentThatFailsToExpandIsLeftForTheRun() {
        Command c = parse("cmd $o.nope $b");
        ArgumentPlans plans = plans(Set.of("nounset"));

        assertThat(plans.known(parse("cmd $o.nope"))).isEmpty();
        assertThat(plans.computed(c)).containsExactly(c.args().get(1));
        assertThat(plans.standIn(c, "<computed>")).isEmpty();
        assertThat(plans.known(parse("cmd $x"))).as("a failure leaves the plan usable").contains(List.of("a b"));
        assertClean();
    }

    @Test
    void variablesOverTheBudgetGiveNothing() {
        k.limits = DefaultLimits.builder().maxVariableBytes(1000).build();
        vars.put("big", "z".repeat(2000));
        ArgumentPlans plans = plans(Set.of());

        assertThat(plans.known(parse("cmd lit"))).isEmpty();
        assertThat(plans.standIn(parse("cmd $b"), "<computed>")).isEmpty();
        assertThat(plans.computed(parse("cmd $b"))).hasSize(1);
        assertClean();
    }

    @Test
    void aVariableTheScriptReassignsDoesNotCrowdOutTheExpansion() {
        k.limits = DefaultLimits.builder().maxVariableBytes(1_000_000).build();
        String y = "y".repeat(200_000);
        vars.putAll(Map.of("other", "z".repeat(500_000), "y", y, "x", "--force"));
        Command c = parse("cmd --company=$other \"$y.\" $x");
        ArgumentPlans plans = ArgumentPlans.of(k.interpreter(), request(Set.of()), Set.of("other"), Set.of());

        assertThat(plans.computed(c)).containsExactly(c.args().get(0));
        assertThat(plans.standIn(c, "<computed>")).contains(List.of("--company=<computed>", y + ".", "--force"));
        k.run(vars, Set.of(), set("other", lit("1")), c); // the run frees the old value, so it has the room
        assertThat(k.errs).isEmpty();
        assertThat(got).containsExactly("--company=1", y + ".", "--force");
    }

    @Test
    void expiredPastTheDeadlineOrOnceCancelled() {
        boolean[] cancelled = {false};
        Instant now = Instant.now();
        ArgumentPlans live = ArgumentPlans.of(k.interpreter(),
                new Interpreter.Request("alice", vars, Map.of(), Set.of(), now.plusSeconds(60), () -> cancelled[0]), BOUND, Set.of());
        ArgumentPlans late = ArgumentPlans.of(k.interpreter(),
                new Interpreter.Request("alice", vars, Map.of(), Set.of(), now.minusSeconds(1), () -> false), BOUND, Set.of());

        assertThat(live.expired()).isFalse();
        cancelled[0] = true;
        assertThat(live.expired()).isTrue();
        assertThat(late.expired()).isTrue();
    }
}
