package io.github.dimipaun.besh.expr;

import static io.github.dimipaun.besh.expr.ExpressionTestSupport.eval;
import static org.assertj.core.api.Assertions.assertThat;

import io.github.dimipaun.besh.api.Record;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class ExpressionTest {
    private final Record r = Record.of("status", "active", "age", 31, "name", "alice", "ok", true,
            "none", null, "tags", List.of("a", "b"), "addr", Map.of("city", "Oslo"));

    @Test
    void specExample() {
        assertThat(eval("status == \"active\" and age > 30", r)).isTrue();
        assertThat(eval("status == \"active\" and age > 31", r)).isFalse();
    }

    @Test
    void comparisons() {
        assertThat(eval("age == 31", r)).isTrue();
        assertThat(eval("age == 31.0", r)).isTrue();
        assertThat(eval("age != 30", r)).isTrue();
        assertThat(eval("age < 32 and age <= 31 and age >= 31 and age > 30", r)).isTrue();
        assertThat(eval("name < 'bob'", r)).isTrue();
    }

    @Test
    void logicAndParens() {
        assertThat(eval("not (age < 30 or status == 'x')", r)).isTrue();
        assertThat(eval("age < 30 or status == 'active' and ok", r)).isTrue();
        assertThat(eval("(age < 30 or status == 'x') and ok", r)).isFalse();
        assertThat(eval("not not ok", r)).isTrue();
    }

    @Test
    void literalsAndNullAndMissing() {
        assertThat(eval("ok == true", r)).isTrue();
        assertThat(eval("none == null", r)).isTrue();
        assertThat(eval("missing == null", r)).isTrue();
        assertThat(eval("missing > 3", r)).isFalse();
    }

    @Test
    void stringOperatorsAndNestedFields() {
        assertThat(eval("name contains 'lic'", r)).isTrue();
        assertThat(eval("tags contains 'b'", r)).isTrue();
        assertThat(eval("name matches '^al.*e$'", r)).isTrue();
        assertThat(eval("addr.city == 'Oslo'", r)).isTrue();
    }

    @Test
    void notChains() {
        var r = Record.of("a", true);
        assertThat(eval("not a", r)).isFalse();
        assertThat(eval("not not a", r)).isTrue();
        assertThat(eval("not not not a", r)).isFalse();
    }

    @Test
    void longOrChainEvaluates() {
        var expr = "x == 1 or ".repeat(50_000) + "x == 2";
        assertThat(eval(expr, Record.of("x", 2))).isTrue();
        assertThat(eval(expr, Record.of("x", 3))).isFalse();
    }

    @Test
    void deepPathThroughNonMapIsNull() {
        assertThat(eval("a.b.c == null", Record.of("a", "str"))).isTrue();
    }

    @Test
    void containsOnNonStringIsFalse() {
        assertThat(eval("n contains 1", Record.of("n", 12))).isFalse();
    }

    @Test
    void booleanVsStringEquality() {
        assertThat(eval("a == 'true'", Record.of("a", true))).isFalse();
        assertThat(eval("a == true", Record.of("a", "true"))).isFalse();
    }

    @Test
    void mixedTypeComparisonsAreFalse() {
        assertThat(eval("a < 5", Record.of("a", "3"))).isFalse();
        assertThat(eval("a matches 'x'", Record.of("a", 5))).isFalse();
    }

    @Test
    void matchesIsAFindNotFullMatch() {
        assertThat(eval("a matches 'bc'", Record.of("a", "abcd"))).isTrue();
    }

    @Test
    void stringLiteralHasNoQuoteEscape() {
        assertThat(eval("a == \"it's\"", Record.of("a", "it's"))).isTrue();
    }
}
