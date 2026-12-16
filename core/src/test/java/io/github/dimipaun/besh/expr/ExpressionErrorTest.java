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
}
