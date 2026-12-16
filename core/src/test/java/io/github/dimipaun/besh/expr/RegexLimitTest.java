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

    private static SimpleExpressionEngine counting(Instant deadline, java.util.concurrent.atomic.AtomicInteger n) {
        var e = new SimpleExpressionEngine(limits(1000), deadline);
        e.regexCompiler = p -> {
            n.incrementAndGet();
            return io.github.dimipaun.besh.util.SafeRegex.compile(p, 0);
        };
        return e;
    }

    @Test
    void fieldPatternCompiledOnceAcrossRows() {
        var n = new java.util.concurrent.atomic.AtomicInteger();
        var p = counting(Instant.now().plusSeconds(60), n).compile("s matches pat", Map.of());
        for (int i = 0; i < 1000; i++) {
            assertThat(p.test(Record.of("s", "abc", "pat", "b"))).isTrue();
        }
        assertThat(n).hasValue(1);
    }

    @Test
    void alternatingFieldPatternsAreBothCached() {
        var n = new java.util.concurrent.atomic.AtomicInteger();
        var p = counting(Instant.now().plusSeconds(60), n).compile("s matches pat", Map.of());
        for (int i = 0; i < 100; i++) {
            assertThat(p.test(Record.of("s", "abc", "pat", "a"))).isTrue();
            assertThat(p.test(Record.of("s", "abc", "pat", "z"))).isFalse();
        }
        assertThat(n).hasValue(2);
    }

    @Test
    void pastDeadlineStopsBeforeCompiling() {
        var n = new java.util.concurrent.atomic.AtomicInteger();
        var p = counting(Instant.now().minusSeconds(1), n).compile("s matches pat", Map.of());
        assertThatThrownBy(() -> p.test(Record.of("s", "abc", "pat", "b")))
                .isInstanceOf(ExpressionEvaluationException.class).hasMessageContaining("deadline");
        assertThat(n).hasValue(0);
    }

    @Test
    void cancelledStopsBeforeCompiling() {
        var n = new java.util.concurrent.atomic.AtomicInteger();
        var e = new SimpleExpressionEngine(limits(1000), Instant.now().plusSeconds(60), () -> true);
        e.regexCompiler = x -> {
            n.incrementAndGet();
            return io.github.dimipaun.besh.util.SafeRegex.compile(x, 0);
        };
        assertThatThrownBy(() -> e.compile("s matches pat", Map.of()).test(Record.of("s", "abc", "pat", "b")))
                .isInstanceOf(ExpressionEvaluationException.class).hasMessageContaining("cancelled");
        assertThat(n).hasValue(0);
    }

    @Test
    @Timeout(value = 20, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    void sharedPredicateIsCorrectAcrossThreads() throws Exception {
        var p = engine().compile("s matches pat", Map.of());
        var pool = java.util.concurrent.Executors.newFixedThreadPool(8);
        try {
            var fs = new java.util.ArrayList<java.util.concurrent.Future<Boolean>>();
            for (int t = 0; t < 8; t++) {
                final int id = t;
                fs.add(pool.submit(() -> {
                    for (int i = 0; i < 2000; i++) {
                        String pat = "p" + ((id + i) % 40); // more than the cache size, forces eviction
                        if (p.test(Record.of("s", "xp7y", "pat", pat)) != pat.equals("p7")) {
                            return false;
                        }
                    }
                    return true;
                }));
            }
            for (var f : fs) {
                assertThat(f.get()).isTrue();
            }
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    void oversizedFieldPatternRefusedWithoutEcho() {
        String pat = "q".repeat(5000);
        var p = engine().compile("s matches pat", Map.of());
        assertThatThrownBy(() -> p.test(Record.of("s", "abc", "pat", pat)))
                .isInstanceOf(ExpressionEvaluationException.class)
                .hasMessageContaining("pattern too long")
                .satisfies(x -> assertThat(x.getMessage()).doesNotContain("qqqq"));
    }

    private static void assertReason(org.assertj.core.api.ThrowableAssert.ThrowingCallable c,
            ExpressionEvaluationException.Reason r) {
        assertThatThrownBy(c).isInstanceOfSatisfying(ExpressionEvaluationException.class,
                e -> assertThat(e.reason()).isEqualTo(r));
    }

    @Test
    void reasonDeadlineBeforeCompile() {
        var e = new SimpleExpressionEngine(limits(100), Instant.now().minusSeconds(1));
        assertReason(() -> e.compile("s matches pat", Map.of()).test(Record.of("s", "a", "pat", "a")),
                ExpressionEvaluationException.Reason.DEADLINE);
    }

    @Test
    void reasonDeadlineDuringMatch() {
        var e = new SimpleExpressionEngine(limits(100), Instant.now().minusSeconds(1));
        assertReason(() -> e.compile("s matches 'a'", Map.of()).test(Record.of("s", "a")),
                ExpressionEvaluationException.Reason.DEADLINE);
    }

    @Test
    void reasonCancelledBeforeCompile() {
        var e = new SimpleExpressionEngine(limits(100), Instant.now().plusSeconds(60), () -> true);
        assertReason(() -> e.compile("s matches pat", Map.of()).test(Record.of("s", "a", "pat", "a")),
                ExpressionEvaluationException.Reason.CANCELLED);
    }

    @Test
    void reasonCancelledDuringMatch() {
        var e = new SimpleExpressionEngine(limits(100), Instant.now().plusSeconds(60), () -> true);
        assertReason(() -> e.compile("s matches 'a'", Map.of()).test(Record.of("s", "a")),
                ExpressionEvaluationException.Reason.CANCELLED);
    }

    @Test
    void reasonTooLong() {
        var e = new SimpleExpressionEngine(limits(5), Instant.now().plusSeconds(60));
        assertReason(() -> e.compile("s matches 'a+'", Map.of()).test(Record.of("s", "aaaaaa")),
                ExpressionEvaluationException.Reason.TOO_LONG);
    }

    @Test
    void reasonTooComplex() {
        // Same pattern as RegexGuardTest: it overflows the matcher's stack on a small-stack thread.
        var p = engine().compile("s matches pat", Map.of());
        var rec = Record.of("s", "a".repeat(10), "pat", "(?:a?){1000}".repeat(240) + "b");
        var seen = new java.util.concurrent.atomic.AtomicReference<Throwable>();
        var t = new Thread(null, () -> {
            try {
                p.test(rec);
            } catch (Throwable x) {
                seen.set(x);
            }
        }, "small-stack", 64 * 1024);
        t.start();
        try {
            t.join();
        } catch (InterruptedException ie) {
            throw new AssertionError(ie);
        }
        assertThat(seen.get()).isInstanceOfSatisfying(ExpressionEvaluationException.class,
                e -> assertThat(e.reason()).isEqualTo(ExpressionEvaluationException.Reason.TOO_COMPLEX));
    }

    @Test
    void reasonBadFieldPattern() {
        var p = engine().compile("s matches pat", Map.of());
        assertReason(() -> p.test(Record.of("s", "abc", "pat", "(")),
                ExpressionEvaluationException.Reason.BAD_PATTERN);
        assertReason(() -> p.test(Record.of("s", "abc", "pat", "q".repeat(5000))),
                ExpressionEvaluationException.Reason.BAD_PATTERN);
    }
}
