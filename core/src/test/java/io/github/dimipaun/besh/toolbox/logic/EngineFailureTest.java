package io.github.dimipaun.besh.toolbox.logic;

import static io.github.dimipaun.besh.toolbox.logic.Fakes.*;
import static org.assertj.core.api.Assertions.assertThat;

import io.github.dimipaun.besh.api.Context;
import io.github.dimipaun.besh.api.ExpressionEngine;
import io.github.dimipaun.besh.api.Record;
import io.github.dimipaun.besh.expr.ExpressionEvaluationException;
import io.github.dimipaun.besh.util.RegexBudgetExceeded;
import java.lang.reflect.Constructor;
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
        DEADLINE(124, "deadline", () -> failure("deadline exceeded", null)),
        CANCELLED(124, "cancel", () -> failure("cancelled", null)),
        BUDGET_DEADLINE(124, "deadline", () -> failure(SECRET, budget("DEADLINE"))),
        BUDGET_CANCELLED(124, "cancel", () -> failure(SECRET, budget("CANCELLED"))),
        TOO_LONG(2, "too long", () -> failure(SECRET, budget("TOO_LONG"))),
        TOO_COMPLEX(2, "too complex", () -> failure(SECRET, budget("TOO_COMPLEX"))),
        BAD_PATTERN(2, "pattern", () -> failure("bad regex: " + SECRET, null));

        final int status;
        final String word;
        final Supplier<RuntimeException> make;

        Case(int status, String word, Supplier<RuntimeException> make) {
            this.status = status;
            this.word = word;
            this.make = make;
        }
    }

    private static RegexBudgetExceeded budget(String reason) {
        try {
            Constructor<RegexBudgetExceeded> k = RegexBudgetExceeded.class.getDeclaredConstructor(
                    RegexBudgetExceeded.Reason.class);
            k.setAccessible(true);
            return k.newInstance(RegexBudgetExceeded.Reason.valueOf(reason));
        } catch (ReflectiveOperationException e) {
            throw new AssertionError(e);
        }
    }

    private static ExpressionEvaluationException failure(String message, Throwable cause) {
        try {
            Constructor<ExpressionEvaluationException> k = ExpressionEvaluationException.class
                    .getDeclaredConstructor(String.class, Throwable.class);
            k.setAccessible(true);
            return k.newInstance(message, cause);
        } catch (ReflectiveOperationException e) {
            throw new AssertionError(e);
        }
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
