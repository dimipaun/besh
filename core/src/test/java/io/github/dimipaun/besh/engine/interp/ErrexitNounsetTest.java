package io.github.dimipaun.besh.engine.interp;

import static io.github.dimipaun.besh.engine.interp.Kit.*;
import static org.assertj.core.api.Assertions.assertThat;

import io.github.dimipaun.besh.api.Record;
import io.github.dimipaun.besh.lang.ast.Node.*;
import io.github.dimipaun.besh.security.DefaultLimits;
import java.util.*;
import org.junit.jupiter.api.Test;

class ErrexitNounsetTest {
    Kit k = new Kit();

    @Test
    void errexitStopsAtTheFirstFailure() {
        var r = k.run(Map.of(), Set.of("errexit"), p("echo", lit("a")), p("false"), p("echo", lit("b")));
        assertThat(k.lines).containsExactly("a");
        assertThat(r.status()).isEqualTo(1);
    }

    @Test
    void withoutErrexitTheScriptContinues() {
        k.run(p("false"), p("echo", lit("b")));
        assertThat(k.lines).containsExactly("b");
    }

    @Test
    void errexitIgnoresConditionsAndListLeftSides() {
        k.run(Map.of(), Set.of("errexit"), new If(p("false"), script(p("true")), null, pos()),
                or(p("false"), p("echo", lit("a"))), and(p("false"), p("echo", lit("no"))), p("echo", lit("b")));
        assertThat(k.lines).containsExactly("a", "b");
    }

    @Test
    void errexitStopsAfterFailureInsideABody() {
        k.run(Map.of(), Set.of("errexit"), new For("i", List.of(lit("1"), lit("2")), script(p("false"), p("echo", lit("x"))), pos()), p("echo", lit("after")));
        assertThat(k.lines).isEmpty();
    }

    @Test
    void nounsetFailsOnAnUnsetVariableWithAPosition() {
        var r = k.run(Map.of(), Set.of("nounset"), p("echo", lit("a")), p("echo", var("nope")), p("echo", lit("b")));
        assertThat(k.lines).containsExactly("a");
        assertThat(r.status()).isNotZero();
        assertThat(k.errs).singleElement().asString().matches("\\d+:\\d+: unbound variable [$]nope");
    }

    @Test
    void nounsetAlsoCoversAMissingField() {
        k.run(Map.of("o", Map.of("a", 1)), Set.of("nounset"), p("echo", var("o", "b")));
        assertThat(k.errs).hasSize(1);
        assertThat(k.ran).isEmpty();
    }

    @Test
    void unsetIsEmptyWithoutNounset() {
        k.run(p("rec", var("nope")));
        assertThat(k.records.get(0).fields().get("args")).isEqualTo(List.of(""));
    }

    @Test
    void aSetNullIsNotUnset() {
        var m = new HashMap<String, Object>();
        m.put("n", null);
        k.run(m, Set.of("nounset"), p("echo", var("n")));
        assertThat(k.errs).isEmpty();
    }
}
