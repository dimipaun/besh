package io.github.dimipaun.besh.expr;

import static io.github.dimipaun.besh.expr.ExpressionTestSupport.engine;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.Map;
import org.junit.jupiter.api.Test;

class ExpressionErrorTest {
    private void fails(String expr, String contains) {
        assertThatThrownBy(() -> engine().compile(expr, Map.of()))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining(contains);
    }

    @Test
    void missingOperand() {
        fails("age >", "position 5");
    }

    @Test
    void unbalancedParen() {
        fails("(age > 3", "position 8");
    }

    @Test
    void unterminatedString() {
        fails("a == 'x", "position 5");
    }

    @Test
    void trailingTokens() {
        fails("a == 1 b", "position 7");
    }

    @Test
    void unknownVariable() {
        fails("a == $nope", "position 5");
    }

    @Test
    void badRegex() {
        fails("a matches '('", "position 10");
    }

    @Test
    void badCharacter() {
        fails("a # 1", "position 2");
    }
}
