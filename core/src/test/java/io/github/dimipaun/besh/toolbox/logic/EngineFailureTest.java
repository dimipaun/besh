package io.github.dimipaun.besh.toolbox.logic;

import static io.github.dimipaun.besh.toolbox.logic.Fakes.*;
import static org.assertj.core.api.Assertions.assertThat;

import io.github.dimipaun.besh.api.Context;
import io.github.dimipaun.besh.api.ExpressionEngine;
import io.github.dimipaun.besh.api.Record;
import io.github.dimipaun.besh.expr.ExpressionEvaluationException;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

/** The T14 engine throws an unchecked ExpressionEvaluationException from Predicate.test; the commands map it. */
class EngineFailureTest {
    private static final String SECRET = "s3cret-pattern";

    enum Case {
        DEADLINE(124, "deadline", () -> failure(ExpressionEvaluationException.Reason.DEADLINE, "deadline exceeded")),
        CANCELLED(124, "cancel", () -> failure(ExpressionEvaluationException.Reason.CANCELLED, "cancelled")),
        BUDGET_DEADLINE(124, "deadline", () -> failure(ExpressionEvaluationException.Reason.DEADLINE, SECRET)),
        BUDGET_CANCELLED(124, "cancel", () -> failure(ExpressionEvaluationException.Reason.CANCELLED, SECRET)),
        TOO_LONG(2, "too long", () -> failure(ExpressionEvaluationException.Reason.TOO_LONG, SECRET)),
        TOO_COMPLEX(2, "too complex", () -> failure(ExpressionEvaluationException.Reason.TOO_COMPLEX, SECRET)),
        BAD_PATTERN(2, "pattern", () -> failure(ExpressionEvaluationException.Reason.BAD_PATTERN, "bad regex: " + SECRET));

        final int status;
        final String word;
        final Supplier<RuntimeException> make;

        Case(int status, String word, Supplier<RuntimeException> make) {
            this.status = status;
            this.word = word;
            this.make = make;
        }
    }

    private static ExpressionEvaluationException failure(ExpressionEvaluationException.Reason reason, String message) {
        return ExpressionEvaluationException.of(reason, message);
    }

    private static Context throwing(Case c) {
        ExpressionEngine engine = (expr, vars) -> r -> {
            throw c.make.get();
        };
        Context base = ctx(Map.of());
        return (Context) java.lang.reflect.Proxy.newProxyInstance(Fakes.class.getClassLoader(),
                new Class<?>[] {Context.class}, (p, m, a) -> m.getName().equals("expressions") ? engine
                        : m.invoke(base, a));
    }

    private static void check(Case c, int status, Out out) {
        assertThat(status).isEqualTo(c.status);
        assertThat(out.errors).singleElement().asString().containsIgnoringCase(c.word).doesNotContain(SECRET);
    }

    @ParameterizedTest @EnumSource(Case.class)
    void whereMapsEngineFailures(Case c) {
        Out out = new Out();
        check(c, parse(new Where(), "a == 1").run(input(Record.of("a", 1)), out, throwing(c)), out);
    }

    @ParameterizedTest @EnumSource(Case.class)
    void grepWhereMapsEngineFailures(Case c) {
        Out out = new Out();
        check(c, parse(new Grep(), "--where", "a == 1").run(input(Record.of("a", 1)), out, throwing(c)), out);
    }

    @ParameterizedTest @EnumSource(Case.class)
    void testMapsEngineFailures(Case c) {
        Out out = new Out();
        check(c, parse(new TestCommand(), "a == 1").run(input(), out, throwing(c)), out);
    }

    @Test
    void whereWithoutADeadlineFailsClearlyInsteadOfNpe() {
        Out out = new Out();
        var c = ctx(Map.of(), null, 10_000, List.of(), (b, o) -> 0);
        assertThat(parse(new Where(), "a == 1").run(input(Record.of("a", 1)), out, c)).isEqualTo(2);
        assertThat(out.errors).singleElement().asString().contains("deadline");
    }

    @Test
    void testWithoutADeadlineFailsClearlyInsteadOfNpe() {
        Out out = new Out();
        var c = ctx(Map.of(), null, 10_000, List.of(), (b, o) -> 0);
        assertThat(parse(new TestCommand(), "1 == 1").run(input(), out, c)).isEqualTo(2);
        assertThat(out.errors).singleElement().asString().contains("deadline");
    }

    @Test
    void whereScanLoopStopsOnCancelEvenWhenTheEngineNeverLooks() {
        var in = new Counting(1_000_000, i -> Record.of("n", i));
        int[] seen = {0};
        BooleanSupplier flips = () -> ++seen[0] > 5;
        var c = ctx(Map.of(), Instant.now().plusSeconds(60), 10_000, List.of(), (b, o) -> 0, flips);
        Out out = new Out();
        assertThat(parse(new Where(), "n == -1").run(in, out, c)).isEqualTo(124);
        assertThat(in.reads.get()).isLessThan(20);
        assertThat(out.errors).singleElement().asString().contains("cancel");
    }
}
