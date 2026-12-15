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
                "(?:a{1000}){100000}",
                "[a](?:\\x{41}(?:^){2000000000})y",
                "(?x)(?:(?:^){2 000000000}){2 000000000}y",
                "(?x)(?:(?:^){2#c\n000000000}){2#c\n000000000}y",
                "(?x)(?:(?:^){2#c\r000000000}){2#c\r000000000}y",
                "\\(?x#(?:(?:$){2000000000}){2000000000}(?!)",
                "(?x:a)#(?:(?:$){2000000000}){2000000000}(?!)",
                "(?-x)#(?:(?:$){2000000000}){2000000000}(?!)",
                "\\c[{0}(?:(?:$){2000000000}){2000000000}(?!)",
                "(?:(?:(?:$){1000}\\c({0}){1000}\\c({0}){1000}(?!)",
                "(?:(?:(?:(?:$){1000}[](]{0}){1000}[](]{0}){1000}[](]{0}){1000}(?!)",
                "(?:(?:(?:(?:$){1000}[^](]{0}){1000}[^](]{0}){1000}[^](]{0}){1000}(?!)"
            })
    void repetitionBombsRefusedFast(String regex) {
        assertRefusedFast(Pattern.compile(regex));
        assertRefusedFast(Pattern.compile(regex.replace("(?x)", ""), Pattern.COMMENTS));
    }

    @Test
    void commentsFlagBombsRefusedFast() {
        assertRefusedFast(Pattern.compile("(?:(?:^){2 000000000}){2 000000000}y", Pattern.COMMENTS));
        assertRefusedFast(Pattern.compile("(?:(?:^){2#c\n000000000}){2#c\n000000000}y", Pattern.COMMENTS));
        assertRefusedFast(Pattern.compile("# [\n(?:^){2000000000}y", Pattern.COMMENTS));
    }

    @Test
    void siblingBombsRefusedFast() {
        assertRefusedFast(Pattern.compile("(?:(?:^){99999}){1}".repeat(3400)));
        assertRefusedFast(Pattern.compile("a{99999}".repeat(10000)));
    }

    private static void assertRefusedFast(Pattern p) {
        var start = System.nanoTime();
        assertThatThrownBy(() -> RegexGuard.find(p, "xxxx", Instant.now().plusSeconds(60), () -> false, 100))
                .isInstanceOfSatisfying(RegexBudgetExceeded.class, e -> assertThat(e.tooComplex()).isTrue());
        assertThat(Duration.ofNanos(System.nanoTime() - start)).isLessThan(Duration.ofMillis(100));
    }

    @Test
    void sensibleCountedRepetitionsAccepted() {
        assertThat(find("a{1000}", "a".repeat(1000))).isTrue();
        assertThat(find("(?:ab){100}", "ab".repeat(100))).isTrue();
        assertThat(find("x{2,5}", "xxx")).isTrue();
        assertThat(find("\\d{4}-\\d{2}-\\d{2}", "2024-01-02")).isTrue();
        assertThat(find("[a-z]{1,64}", "abc")).isTrue();
        assertThat(find("[\\w.+-]{1,64}@[\\w-]{1,63}(?:\\.[\\w-]{1,63}){1,4}", "me@example.com")).isTrue();
        assertThat(find("\\x{41}{2}", "AA")).isTrue();
    }

    @Test
    void bracesInEscapesAndClassesAreOverCounted() {
        assertRefusedFast(Pattern.compile("\\{5000000\\}{5}"));
        assertRefusedFast(Pattern.compile("[{9999999}]{99999999}"));
        assertRefusedFast(Pattern.compile("\\Q{9999999}\\E{99999999}"));
        assertThatThrownBy(() -> find("\\{5000000000\\}", "{5000000000}")).isInstanceOf(RegexBudgetExceeded.class);
        assertThatThrownBy(() -> find("[{99999999999}]", "{")).isInstanceOf(RegexBudgetExceeded.class);
    }

    @Test
    void capEdges() {
        var p = Pattern.compile("a");
        assertThatThrownBy(() -> RegexGuard.find(p, "a", Instant.MAX, () -> false, 10, 0))
                .isInstanceOf(RegexBudgetExceeded.class);
        assertThat(RegexGuard.find(Pattern.compile("a{2000000000}{2000000000}{2000000000}"), "", Instant.MAX, () -> false, 10, Long.MAX_VALUE))
                .isFalse();
    }

    /** Largest read-free pattern the default cap accepts, on 100 KB of input; printed for the PR comment. */
    @Test
    void readFreeWorkAtCapIsBounded() {
        var p = Pattern.compile("(?:(?:^){3162}){3162}y");
        var start = System.nanoTime();
        assertThat(RegexGuard.find(p, "x".repeat(100_000), Instant.now().plusSeconds(60), () -> false, 200_000))
                .isFalse();
        var ms = Duration.ofNanos(System.nanoTime() - start).toMillis();
        System.out.println("READFREE_MS=" + ms);
        assertThat(ms).isLessThan(1000);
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
