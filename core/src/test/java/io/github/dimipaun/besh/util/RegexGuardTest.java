package io.github.dimipaun.besh.util;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

@Timeout(value = 20, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
class RegexGuardTest {
    private static final int MAX = 100_000_000;

    private static boolean find(String regex, String input) {
        return RegexGuard.find(SafeRegex.compile(regex, 0), input, Instant.now().plusSeconds(60), () -> false, MAX);
    }

    private static void assertBudget(Runnable r, RegexBudgetExceeded.Reason reason) {
        assertThatThrownBy(r::run)
                .isInstanceOfSatisfying(RegexBudgetExceeded.class, e -> assertThat(e.reason()).isEqualTo(reason));
    }

    @Test
    void normalFindWorks() {
        assertThat(find("b+c", "aabbc")).isTrue();
        assertThat(find("z", "aabbc")).isFalse();
    }

    @Test
    void flagsApply() {
        assertThat(RegexGuard.find(SafeRegex.compile("ABC", SafeRegex.CASE_INSENSITIVE), "xabc", Instant.MAX, () -> false, 10)).isTrue();
        assertThat(RegexGuard.find(SafeRegex.compile("^b", SafeRegex.MULTILINE), "a\nb", Instant.MAX, () -> false, 10)).isTrue();
        assertThat(RegexGuard.find(SafeRegex.compile("a.b", SafeRegex.DOTALL), "a\nb", Instant.MAX, () -> false, 10)).isTrue();
        assertThat(RegexGuard.find(SafeRegex.compile("a.b", 0), "a\nb", Instant.MAX, () -> false, 10)).isFalse();
        assertThatThrownBy(() -> SafeRegex.compile("a", 1 << 20)).isInstanceOf(IllegalArgumentException.class);
    }

    /** Patterns that blow up java.util.regex; RE2 is linear in the input. */
    @ParameterizedTest
    @ValueSource(strings = {"(a*)*b", "(?:a|aa)+$", "(a+)+$", "(x+x+)+y", "(?:|)(?:|)(?:|)(?:|)(?:|)(?:|)(?:|)(?:|)(?:|)(?:|)(?:|)(?:|)(?:|)(?:|)(?:|)(?:|)(?:|)(?:|)(?:|)(?:|)(?:|)(?:|)(?:|)(?:|)(?:|)(?:|)(?:|)(?:|)(?:|)(?:|)(?:|)(?:|)(?:|)(?:|)(?:|)(?:|)(?:|)(?:|)(?:|)(?:|)(?:|)b", "(?:a?){1000}a{1000}"})
    void bombsRunFastOnLargeInput(String regex) {
        var start = System.nanoTime();
        RegexGuard.find(SafeRegex.compile(regex, 0), "a".repeat(1_000_000), Instant.now().plusSeconds(60), () -> false, MAX);
        assertThat(Duration.ofNanos(System.nanoTime() - start)).isLessThan(Duration.ofSeconds(15));
    }

    @ParameterizedTest
    @ValueSource(strings = {"(a)\\1", "(?=a)", "(?!a)", "(?<=a)", "a{2000}", "(?:a{1000}){1000}", "(?:(?:^){1000}){1000}y", "(?:(?:){3162}){3162}(?!)", "a*+", "(", "[", "\\"})
    void unsupportedSyntaxRefusedWithoutEcho(String regex) {
        assertThatThrownBy(() -> SafeRegex.compile(regex, 0))
                .isInstanceOfSatisfying(RegexSyntaxException.class, e -> {
                    if (regex.length() > 1) assertThat(e.getMessage()).doesNotContain(regex);
                    assertThat(e.getMessage()).isNotBlank();
                    assertThat(e.getCause()).isNull();
                });
    }

    @Test
    void secretPatternNeverEchoed() {
        assertThatThrownBy(() -> SafeRegex.compile("sekrit-token(?=x)", 0))
                .isInstanceOfSatisfying(RegexSyntaxException.class, e -> {
                    assertThat(e.getMessage()).doesNotContain("sekrit").doesNotContain("token");
                    assertThat(e.toString()).doesNotContain("sekrit");
                });
    }

    @Test
    void emptyAlternationAccepted() {
        assertThat(find("(?:|)", "")).isTrue();
    }

    @Test
    void patternLengthCapped() {
        assertThat(SafeRegex.compile("a".repeat(SafeRegex.MAX_PATTERN_LENGTH), 0)).isNotNull();
        assertThatThrownBy(() -> SafeRegex.compile("a".repeat(SafeRegex.MAX_PATTERN_LENGTH + 1), 0))
                .isInstanceOf(RegexSyntaxException.class)
                .hasMessageContaining("too long");
    }

    @Test
    void deadlineFiresOnLargeInput() {
        var big = "a".repeat(50_000_000);
        var re = SafeRegex.compile("(?:a|b)*c", 0);
        var start = System.nanoTime();
        assertBudget(() -> RegexGuard.find(re, big, Instant.now().plusMillis(100), () -> false, MAX),
                RegexBudgetExceeded.Reason.DEADLINE);
        assertThat(Duration.ofNanos(System.nanoTime() - start)).isLessThan(Duration.ofSeconds(10));
    }

    @Test
    void cancellationFiresOnLargeInput() {
        var big = "a".repeat(50_000_000);
        var re = SafeRegex.compile("(?:a|b)*c", 0);
        var start = System.nanoTime();
        assertBudget(() -> RegexGuard.find(re, big, Instant.MAX, () -> System.nanoTime() - start > 100_000_000L, MAX),
                RegexBudgetExceeded.Reason.CANCELLED);
        assertThat(Duration.ofNanos(System.nanoTime() - start)).isLessThan(Duration.ofSeconds(10));
    }

    @Test
    void cancelledAndTooLong() {
        var p = SafeRegex.compile("a", 0);
        var later = Instant.now().plusSeconds(60);
        assertBudget(() -> RegexGuard.find(p, "aaa", later, () -> true, 10), RegexBudgetExceeded.Reason.CANCELLED);
        assertBudget(() -> RegexGuard.find(p, "aaaa", later, () -> false, 3), RegexBudgetExceeded.Reason.TOO_LONG);
    }

    @Test
    void emptyInputStillChecksDeadlineAndCancellation() {
        var p = SafeRegex.compile("a*", 0);
        assertBudget(() -> RegexGuard.find(p, "", Instant.EPOCH, () -> false, 10), RegexBudgetExceeded.Reason.DEADLINE);
        assertBudget(() -> RegexGuard.find(p, "", Instant.MAX, () -> true, 10), RegexBudgetExceeded.Reason.CANCELLED);
    }

    @Test
    void nullsRefused() {
        var p = SafeRegex.compile("a", 0);
        assertThatThrownBy(() -> RegexGuard.find(null, "a", Instant.MAX, () -> false, 10)).isInstanceOf(NullPointerException.class);
        assertThatThrownBy(() -> RegexGuard.find(p, null, Instant.MAX, () -> false, 10)).isInstanceOf(NullPointerException.class);
        assertThatThrownBy(() -> RegexGuard.find(p, "a", null, () -> false, 10)).isInstanceOf(NullPointerException.class);
        assertThatThrownBy(() -> RegexGuard.find(p, "a", Instant.MAX, null, 10)).isInstanceOf(NullPointerException.class);
        assertThatThrownBy(() -> SafeRegex.compile(null, 0)).isInstanceOf(NullPointerException.class);
    }

    @Test
    void oneCompiledRegexIsThreadSafe() throws Exception {
        var re = SafeRegex.compile("(\\d+)-(\\w+)$", 0);
        try (var pool = Executors.newFixedThreadPool(8)) {
            var futures = new ArrayList<Future<Boolean>>();
            for (int t = 0; t < 8; t++) {
                int id = t;
                futures.add(pool.submit(() -> {
                    for (int i = 0; i < 2000; i++) {
                        boolean hit = RegexGuard.find(re, "x" + i + "-ab" + id, Instant.MAX, () -> false, 100);
                        boolean miss = RegexGuard.find(re, "x" + i + "-", Instant.MAX, () -> false, 100);
                        if (!hit || miss) return false;
                    }
                    return true;
                }));
            }
            for (var f : futures) assertThat(f.get()).isTrue();
        }
    }

    private static Throwable onSmallStack(Runnable r) throws Exception {
        var thrown = new Throwable[1];
        var t = new Thread(null, () -> {
            try {
                r.run();
            } catch (Throwable e) {
                thrown[0] = e;
            }
        }, "small-stack", 256 * 1024);
        t.start();
        t.join();
        return thrown[0];
    }

    @Test
    void deeplyNestedPatternRefusedByDepthOnAnyStack() {
        // deterministic: refused by the depth limit before re2j runs, whatever the JDK or stack size
        var pattern = "(".repeat(2048) + ")".repeat(2048);
        assertThatThrownBy(() -> SafeRegex.compile(pattern, 0))
                .isInstanceOfSatisfying(RegexSyntaxException.class,
                        e -> assertThat(e.getMessage()).isEqualTo("pattern too deeply nested"));
    }

    @Test
    void nestingLimitIsExactAndIgnoresEscapesClassesAndSiblings() {
        int max = SafeRegex.MAX_NESTING_DEPTH;
        SafeRegex.compile("(".repeat(max) + ")".repeat(max), 0);
        assertThatThrownBy(() -> SafeRegex.compile("(".repeat(max + 1) + ")".repeat(max + 1), 0))
                .isInstanceOf(RegexSyntaxException.class).hasMessage("pattern too deeply nested");
        // escaped parens, parens in classes, \\Q..\\E and sibling groups do not nest
        SafeRegex.compile("\\(".repeat(300), 0);
        SafeRegex.compile("[(]".repeat(300), 0);
        SafeRegex.compile("\\Q" + "(".repeat(300) + "\\E", 0);
        SafeRegex.compile("()".repeat(300), 0);
        // RE2 reads [:name:] inside a class without closing it; the scan must not leave the class at the ':]'
        for (String head : new String[] {"[[:alpha:][]", "[[:alpha:][^]", "[[:^digit:][]"})
            assertThatThrownBy(() -> SafeRegex.compile(head + "(".repeat(300) + "a" + ")".repeat(300), 0))
                    .as(head).isInstanceOf(RegexSyntaxException.class).hasMessage("pattern too deeply nested");
    }

    @Test
    void classGrammarEscapesAndRangesDoNotHideNestingOnDefaultStack() {
        // RE2 reads each head as a class that closes later, so the '[:alpha:]' inside is a real POSIX class
        for (String head : new String[] {"[\\.-[:alpha:]", "[^-[:alpha:]:[]", "[^--[:alpha:]:", "[a-\\x{5B}-[:alpha:][]",
                "[\\pN-[:alpha:][]", "[\\PN-[:alpha:][]", "[\\d-[:alpha:][]", "[\\w-[:alpha:][]"})
            for (int n : new int[] {300, 2000})
                assertThatThrownBy(() -> SafeRegex.compile(head + "(".repeat(n) + "a" + ")".repeat(n), 0))
                        .as(head + " x" + n).isInstanceOf(RegexSyntaxException.class)
                        .hasMessage("pattern too deeply nested");
    }

    @Test
    void depthIsCheckedBeforeRe2jSeesThePattern() {
        // too deep AND invalid (unclosed): must be the depth message, so RE2/J is never reached
        assertThatThrownBy(() -> SafeRegex.compile("(".repeat(300) + "a", 0))
                .isInstanceOf(RegexSyntaxException.class).hasMessage("pattern too deeply nested");
    }

    @Test
    void scanNeverUnderCountsAgainstRe2j() {
        var rnd = new java.util.Random(20240611L);
        // single chars plus the class openers/closers a class-scanner bug needs to see next to each other
        var tokens = new ArrayList<String>();
        for (char ch : "()[]\\QE?:^a-<>Pi{},1!x".toCharArray()) tokens.add(String.valueOf(ch));
        tokens.addAll(java.util.List.of("[:", ":]", "[]", "[^", "-[", "[:alpha:]", "\\.", "\\p{L}", "\\x{5B}", "^-",
                "\\d", "--", "\\\\"));
        int refused = 0;
        for (int n = 0; n < 40000; n++) {
            var sb = new StringBuilder();
            for (int k = 1 + rnd.nextInt(8); k > 0; k--) sb.append(tokens.get(rnd.nextInt(tokens.size())));
            String p = sb + "(".repeat(300) + "a" + ")".repeat(300);
            int groups;
            try {
                groups = com.google.re2j.Pattern.compile(p).groupCount();
            } catch (RuntimeException | StackOverflowError e) {
                continue;
            }
            if (groups < 300) continue;
            refused++;
            assertThatThrownBy(() -> SafeRegex.compile(p, 0)).as(p).isInstanceOf(RegexSyntaxException.class);
        }
        assertThat(refused).isGreaterThan(100);
    }

    @Test
    void deeplyNestedPatternOnSmallStackIsCleanlyRefused() throws Exception {
        assertThat(onSmallStack(() -> SafeRegex.compile("(".repeat(2048) + ")".repeat(2048), 0)))
                .isInstanceOfSatisfying(RegexSyntaxException.class,
                        e -> assertThat(e.getMessage()).isEqualTo("pattern too deeply nested"));
    }

    @Test
    void deepPatternMatchStackOverflowIsTooComplex() throws Exception {
        var re = SafeRegex.compile("(?:a?){1000}".repeat(240) + "b", 0);
        assertThat(onSmallStack(() -> RegexGuard.find(re, "a".repeat(10), Instant.MAX, () -> false, 100)))
                .isInstanceOfSatisfying(RegexBudgetExceeded.class,
                        e -> assertThat(e.reason()).isEqualTo(RegexBudgetExceeded.Reason.TOO_COMPLEX));
    }
}
