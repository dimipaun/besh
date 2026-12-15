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
}
