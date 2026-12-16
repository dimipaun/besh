package io.github.dimipaun.besh.expr;

import static io.github.dimipaun.besh.expr.ExpressionTestSupport.engine;
import static io.github.dimipaun.besh.expr.ExpressionTestSupport.limits;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.dimipaun.besh.api.Record;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

class RegexLimitTest {
    @Test
    void inputOverLimitRefused() {
        var e = new SimpleExpressionEngine(limits(5), Instant.now().plusSeconds(60));
        var p = e.compile("s matches 'a+'", Map.of());
        assertThat(p.test(Record.of("s", "aaaaa"))).isTrue();
        assertThatThrownBy(() -> p.test(Record.of("s", "aaaaaa")))
                .isInstanceOf(ExpressionEvaluationException.class).hasMessageContaining("too long");
    }

    @Test
    @Timeout(value = 5, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    void classicCatastrophicPatternIsLinear() {
        var p = engine().compile("s matches '(a+)+c'", Map.of());
        assertThat(p.test(Record.of("s", "a".repeat(900) + "b"))).isFalse();
    }

    @Test
    @Timeout(value = 5, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    void expiredDeadlineStopsLargeInput() {
        var e = new SimpleExpressionEngine(limits(10_000_000), Instant.now().minusSeconds(1));
        var p = e.compile("s matches '(x+x+)+y'", Map.of());
        assertThatThrownBy(() -> p.test(Record.of("s", "x".repeat(5_000_000))))
                .isInstanceOf(ExpressionEvaluationException.class).hasMessageContaining("deadline");
    }

    @Test
    void cancelledStopsMatch() {
        var e = new SimpleExpressionEngine(limits(100), Instant.now().plusSeconds(60), () -> true);
        assertThatThrownBy(() -> e.compile("s matches 'a'", Map.of()).test(Record.of("s", "a")))
                .isInstanceOf(ExpressionEvaluationException.class).hasMessageContaining("cancelled");
    }

    @Test
    void backreferenceIsOutsideDialect() {
        assertThatThrownBy(() -> engine().compile("s matches '(a)\\1'", Map.of()))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("position");
    }

    @Test
    void variablePatternAndFieldPattern() {
        assertThat(engine().compile("s matches $p", Map.of("p", "b+")).test(Record.of("s", "abbc"))).isTrue();
        var p = engine().compile("s matches pat", Map.of());
        assertThat(p.test(Record.of("s", "abc", "pat", "b"))).isTrue();
        assertThatThrownBy(() -> p.test(Record.of("s", "abc", "pat", "(")))
                .isInstanceOf(ExpressionEvaluationException.class);
    }

    @Test
    void limitsAreBoundPerEngine() {
        var strict = new SimpleExpressionEngine(limits(2), Instant.now().plusSeconds(60));
        var loose = new SimpleExpressionEngine(limits(50), Instant.now().plusSeconds(60));
        var r = Record.of("s", "abcdef");
        assertThatThrownBy(() -> strict.compile("s matches 'a'", Map.of()).test(r))
                .isInstanceOf(ExpressionEvaluationException.class);
        assertThat(loose.compile("s matches 'a'", Map.of()).test(r)).isTrue();
    }
}
