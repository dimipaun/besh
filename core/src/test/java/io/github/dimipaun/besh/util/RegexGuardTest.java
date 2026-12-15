package io.github.dimipaun.besh.util;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Duration;
import java.time.Instant;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

class RegexGuardTest {
    private static boolean find(String regex, String input, Instant deadline) {
        return RegexGuard.find(Pattern.compile(regex), input, deadline, () -> false, 1_000_000);
    }

    @Test
    void normalFindWorks() {
        var later = Instant.now().plusSeconds(60);
        assertThat(find("b+c", "aabbc", later)).isTrue();
        assertThat(find("z", "aabbc", later)).isFalse();
    }

    @Test
    void stackOverflowBecomesTooComplex() {
        var later = Instant.now().plusSeconds(60);
        assertThatThrownBy(() -> find("(?:a|b)*c", "a".repeat(10_000), later))
                .isInstanceOfSatisfying(RegexBudgetExceeded.class, e -> assertThat(e.tooComplex()).isTrue());
        assertThatThrownBy(() -> find("(a|b)*", "a".repeat(100_000), later))
                .isInstanceOfSatisfying(RegexBudgetExceeded.class, e -> assertThat(e.tooComplex()).isTrue());
    }

    @Test
    @Timeout(value = 10, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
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
                .isInstanceOf(IllegalArgumentException.class);
    }
}
