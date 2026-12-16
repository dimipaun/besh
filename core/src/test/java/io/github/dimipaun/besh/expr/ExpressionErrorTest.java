package io.github.dimipaun.besh.expr;

import static io.github.dimipaun.besh.expr.ExpressionTestSupport.engine;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.dimipaun.besh.api.Record;
import java.util.Map;
import org.junit.jupiter.api.Test;

class ExpressionErrorTest {
    private void fails(String expr, String contains) {
        assertThatThrownBy(() -> engine().compile(expr, Map.of()))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining(contains);
    }

    @Test
    void missingOperand() {
        fails("age >", "position 6");
    }

    @Test
    void unbalancedParen() {
        fails("(age > 3", "position 9");
    }

    @Test
    void unterminatedString() {
        fails("a == 'x", "position 6");
    }

    @Test
    void trailingTokens() {
        fails("a == 1 b", "position 8");
    }

    @Test
    void unknownVariable() {
        fails("a == $nope", "position 6");
    }

    @Test
    void badRegex() {
        fails("a matches '('", "position 11");
    }

    @Test
    void badCharacter() {
        fails("a # 1", "position 3");
    }

    @Test
    void nestedErrorPosition() {
        fails("a == 1 and (b == 2 or c >)", "position 26");
    }

    @Test
    void notChainErrorPosition() {
        fails("not not", "position 8");
    }

    @Test
    void deepParensRejectedWithPosition() {
        fails("(".repeat(20_000) + "a" + ")".repeat(20_000), "position 65");
    }

    @Test
    void deepNotRejected() {
        fails("not ".repeat(20_000) + "a", "nested too deeply");
    }

    @Test
    void overLongExpressionRejected() {
        fails("a or ".repeat(300_000) + "b", "too long");
    }

    @Test
    void badRegexMessageHasNoPatternEcho() {
        assertThatThrownBy(() -> engine().compile("a matches 'sEcReT('", Map.of()))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("position 11")
                .message().doesNotContain("sEcReT");
    }

    @Test
    void strayStringLiteralIsNotEchoed() {
        assertThatThrownBy(() -> engine().compile("a == 1 'secret'", Map.of()))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("position 8").hasMessageContaining("unexpected string literal")
                .satisfies(x -> assertThat(x.getMessage()).doesNotContain("secret"));
    }

    @Test
    void nullArgumentsRefusedUpFront() {
        assertThatThrownBy(() -> engine().compile(null, Map.of())).isInstanceOf(NullPointerException.class)
                .hasMessageContaining("expression");
        assertThatThrownBy(() -> engine().compile("a == 1", null)).isInstanceOf(NullPointerException.class)
                .hasMessageContaining("variables");
    }

    @Test
    void andOrShortCircuitAfterFlattening() {
        var hits = new java.util.concurrent.atomic.AtomicInteger();
        var boom = new java.util.HashMap<String, Object>() {
            @Override
            public Object get(Object k) {
                hits.incrementAndGet();
                return k;
            }
        };
        var r = Record.of("f", 1, "t", true, "m", boom);
        assertThat(engine().compile("f == 2 and m.x == 'x' and m.y == 'y'", Map.of()).test(r)).isFalse();
        assertThat(engine().compile("t == true or m.x == 'x' or m.y == 'y'", Map.of()).test(r)).isTrue();
        assertThat(hits).hasValue(0);
        assertThat(engine().compile("t == true and m.x == 'x' and m.y == 'z'", Map.of()).test(r)).isFalse();
        assertThat(hits).hasValue(2);
        assertThat(engine().compile("f == 2 or m.x == 'x' or m.y == 'z'", Map.of()).test(r)).isTrue();
        assertThat(hits).hasValue(3);
    }
}
