package io.github.dimipaun.besh.expr;

import static io.github.dimipaun.besh.expr.ExpressionTestSupport.eval;
import static org.assertj.core.api.Assertions.assertThat;

import io.github.dimipaun.besh.api.Record;
import java.util.Map;
import org.junit.jupiter.api.Test;

class ExpressionVariableTest {
    @Test
    void resolvesVarFieldWithoutSplicing() {
        Map<String, Object> vars = Map.of("owner", Map.of("role", "admin"));
        assertThat(eval("role == $owner.role", vars, Record.of("role", "admin"))).isTrue();
        assertThat(eval("role == $owner.role", vars, Record.of("role", "user"))).isFalse();
    }

    @Test
    void valueWithQuotesAndKeywordsStaysData() {
        Map<String, Object> vars = Map.of("v", "x' or 'a' == 'a");
        assertThat(eval("name == $v", vars, Record.of("name", "bob"))).isFalse();
        assertThat(eval("name == $v", vars, Record.of("name", "x' or 'a' == 'a"))).isTrue();
    }

    @Test
    void scalarVariable() {
        assertThat(eval("age > $min", Map.of("min", 30), Record.of("age", 31))).isTrue();
    }
}
