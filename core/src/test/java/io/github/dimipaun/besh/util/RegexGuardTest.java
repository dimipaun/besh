package io.github.dimipaun.besh.util;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Duration;
import java.time.Instant;
import java.util.concurrent.atomic.AtomicReference;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

@Timeout(value = 5, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
class RegexGuardTest {
    private static boolean find(String regex, String input, Instant deadline) {
        return RegexGuard.find(Pattern.compile(regex), input, deadline, () -> false, 1_000_000);
    }

    private static boolean find(String regex, String input) {
        return find(regex, input, Instant.now().plusSeconds(60));
    }

    /** Runs on a 256 KiB stack so overflow does not depend on the JVM default. */
    private static void onSmallStack(Runnable r) throws InterruptedException {
        var failure = new AtomicReference<Throwable>();
        var t = new Thread(null, () -> {
            try {
                r.run();
            } catch (Throwable e) {
                failure.set(e);
            }
        }, "small-stack", 256 * 1024);
        t.start();
        t.join();
        if (failure.get() != null) throw new AssertionError(failure.get());
    }

    @Test
    void normalFindWorks() {
        assertThat(find("b+c", "aabbc")).isTrue();
        assertThat(find("z", "aabbc")).isFalse();
    }

    @Test
    void stackOverflowAlternationBecomesTooComplex() throws Exception {
        onSmallStack(() -> assertThatThrownBy(() -> find("(?:a|b)*c", "a".repeat(100_000)))
                .isInstanceOfSatisfying(RegexBudgetExceeded.class, e -> assertThat(e.tooComplex()).isTrue()));
    }

    @Test
    void stackOverflowGroupBecomesTooComplex() throws Exception {
        onSmallStack(() -> assertThatThrownBy(() -> find("(a|b)*", "a".repeat(100_000)))
                .isInstanceOfSatisfying(RegexBudgetExceeded.class, e -> assertThat(e.tooComplex()).isTrue()));
    }

    @Test
    void liveDeadlineTripsOnBacktracking() {
        var start = System.nanoTime();
        assertThatThrownBy(() -> find("(x+x+)+y", "x".repeat(5000), Instant.now().plusMillis(200)))
                .isInstanceOfSatisfying(RegexBudgetExceeded.class, e -> assertThat(e.deadlineExceeded()).isTrue());
        assertThat(Duration.ofNanos(System.nanoTime() - start)).isLessThan(Duration.ofSeconds(5));
    }

    @Test
    void cancelledAndTooLong() {
        var p = Pattern.compile("a");
        var later = Instant.now().plusSeconds(60);
        assertThatThrownBy(() -> RegexGuard.find(p, "aaa", later, () -> true, 10))
                .isInstanceOfSatisfying(RegexBudgetExceeded.class, e -> assertThat(e.cancelled()).isTrue());
        assertThatThrownBy(() -> RegexGuard.find(p, "aaaa", later, () -> false, 3))
                .isInstanceOfSatisfying(RegexBudgetExceeded.class, e -> assertThat(e.tooLong()).isTrue());
    }

    @Test
    void emptyInputStillChecksDeadlineAndCancellation() {
        var p = Pattern.compile("a*");
        assertThatThrownBy(() -> RegexGuard.find(p, "", Instant.EPOCH, () -> false, 10))
                .isInstanceOfSatisfying(RegexBudgetExceeded.class, e -> assertThat(e.deadlineExceeded()).isTrue());
        assertThatThrownBy(() -> RegexGuard.find(p, "", Instant.MAX, () -> true, 10))
                .isInstanceOfSatisfying(RegexBudgetExceeded.class, e -> assertThat(e.cancelled()).isTrue());
    }

    @Test
    void nullsRefused() {
        var p = Pattern.compile("a");
        assertThatThrownBy(() -> RegexGuard.find(null, "a", Instant.MAX, () -> false, 10))
                .isInstanceOf(NullPointerException.class);
        assertThatThrownBy(() -> RegexGuard.find(p, null, Instant.MAX, () -> false, 10))
                .isInstanceOf(NullPointerException.class);
        assertThatThrownBy(() -> RegexGuard.find(p, "a", null, () -> false, 10))
                .isInstanceOf(NullPointerException.class);
        assertThatThrownBy(() -> RegexGuard.find(p, "a", Instant.MAX, null, 10)).isInstanceOf(NullPointerException.class);
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "(?:^){2000000000}y",
                "(?:(?:){2000000000}){2000000000}a",
                "(?:(?:^){2000000000}+){2000000000}+y",
                "(?:^){2000000000,}y",
                "(?:a{1000}){1000}",
                "[a](?:\\x{41}(?:^){2000000000})y",
                "# [\n(?:^){2000000000}y"
            })
    void repetitionBombsRefusedFast(String regex) {
        int flags = regex.startsWith("#") ? Pattern.COMMENTS : 0;
        var p = Pattern.compile(regex, flags);
        assertThatThrownBy(() -> RegexGuard.find(p, "xxxx", Instant.now().plusSeconds(60), () -> false, 100))
                .isInstanceOfSatisfying(RegexBudgetExceeded.class, e -> assertThat(e.tooComplex()).isTrue());
    }

    @Test
    void sensibleCountedRepetitionsAccepted() {
        assertThat(find("a{1000}", "a".repeat(1000))).isTrue();
        assertThat(find("(?:ab){100}", "ab".repeat(100))).isTrue();
        assertThat(find("x{2,5}", "xxx")).isTrue();
        assertThat(find("\\{5000000\\}", "{5000000}")).isTrue();
        assertThat(find("[{9999999}]", "{")).isTrue();
        assertThat(find("\\Q{9999999}\\E", "{9999999}")).isTrue();
        assertThat(find("\\x{41}{2}", "AA")).isTrue();
    }

    @Test
    void literalFlagSkipsScan() {
        var p = Pattern.compile("a{2000000000}", Pattern.LITERAL);
        assertThat(RegexGuard.find(p, "a{2000000000}", Instant.MAX, () -> false, 100)).isTrue();
    }

    @Test
    void capIsAnOverloadParameter() {
        var p = Pattern.compile("a{1000}");
        assertThatThrownBy(() -> RegexGuard.find(p, "a", Instant.MAX, () -> false, 10, 999))
                .isInstanceOf(RegexBudgetExceeded.class);
        assertThat(RegexGuard.find(p, "a".repeat(1000), Instant.MAX, () -> false, 2000, 1000)).isTrue();
    }
}
