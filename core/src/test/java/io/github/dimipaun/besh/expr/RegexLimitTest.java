package io.github.dimipaun.besh.expr;

import static io.github.dimipaun.besh.expr.ExpressionTestSupport.limits;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.dimipaun.besh.api.Record;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import org.junit.jupiter.api.Test;

class RegexLimitTest {
    @Test
    void inputOverLimitRefused() {
        var e = new SimpleExpressionEngine(limits(5), Instant.now().plusSeconds(60));
        var p = e.compile("s matches 'a+'", Map.of());
        assertThat(p.test(Record.of("s", "aaaaa"))).isTrue();
        assertThatThrownBy(() -> p.test(Record.of("s", "aaaaaa")))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("regex input");
    }

    @Test
    void catastrophicPatternStopsAtDeadline() {
        var e = new SimpleExpressionEngine(limits(1000), Instant.now().plus(Duration.ofMillis(200)));
        var p = e.compile("s matches '(a+)+\\1c'", Map.of());
        long t = System.nanoTime();
        assertThatThrownBy(() -> p.test(Record.of("s", "a".repeat(40) + "b")))
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("deadline");
        assertThat(Duration.ofNanos(System.nanoTime() - t)).isLessThan(Duration.ofSeconds(5));
    }

    @Test
    void limitsAreBoundPerEngine() {
        var strict = new SimpleExpressionEngine(limits(2), Instant.now().plusSeconds(60));
        var loose = new SimpleExpressionEngine(limits(50), Instant.now().plusSeconds(60));
        var r = Record.of("s", "abcdef");
        assertThatThrownBy(() -> strict.compile("s matches 'a'", Map.of()).test(r))
                .isInstanceOf(IllegalArgumentException.class);
        assertThat(loose.compile("s matches 'a'", Map.of()).test(r)).isTrue();
    }
}
