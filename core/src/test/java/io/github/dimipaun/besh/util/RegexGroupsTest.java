package io.github.dimipaun.besh.util;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

class RegexGroupsTest {
    private static final int MAX = 100_000_000;

    private static List<String> groups(String regex, String input) {
        return RegexGuard.groups(SafeRegex.compile(regex, 0), input, Instant.MAX, () -> false, MAX);
    }

    private static void assertBudget(Runnable r, RegexBudgetExceeded.Reason reason) {
        assertThatThrownBy(r::run)
                .isInstanceOfSatisfying(RegexBudgetExceeded.class, e -> assertThat(e.reason()).isEqualTo(reason));
    }

    @Test
    void groupsInOrderWithPartialMatch() {
        assertThat(groups("(\\d+)-(\\w+)", "xx 12-ab yy")).containsExactly("12", "ab");
    }

    @Test
    void nestedGroupsNumberedByOpeningParen() {
        assertThat(groups("((a)(b))c", "abc")).containsExactly("ab", "a", "b");
    }

    @Test
    void unmatchedOptionalGroupIsEmptyString() {
        assertThat(groups("a(x)?(b)", "ab")).containsExactly("", "b");
    }

    @Test
    void noGroupsGivesEmptyListAndNoMatchGivesNull() {
        assertThat(groups("a", "a")).isEmpty();
        assertThat(groups("(a)", "b")).isNull();
    }

    @Test
    void namedGroupsMapToIndexes() {
        var re = SafeRegex.compile("(?P<year>\\d{4})-(\\d\\d)-(?P<day>\\d\\d)", 0);
        var g = RegexGuard.groups(re, "on 2026-12-15", Instant.MAX, () -> false, MAX);
        assertThat(g).containsExactly("2026", "12", "15");
        assertThat(re.groupNames()).containsExactly("year", null, "day");
        assertThat(g.get(re.groupNames().indexOf("day"))).isEqualTo("15");
    }

    @Test
    void groupNamesAndCount() {
        assertThat(SafeRegex.compile("abc", 0).groupNames()).isEmpty();
        assertThat(SafeRegex.compile("abc", 0).groupCount()).isZero();
        assertThat(SafeRegex.compile("(a)(b)", 0).groupNames()).containsExactly(null, null);
        assertThat(SafeRegex.compile("(a)(?P<n>b)(?:c)(d)", 0).groupNames()).containsExactly(null, "n", null);
        assertThat(SafeRegex.compile("(a)(?P<n>b)(?:c)(d)", 0).groupCount()).isEqualTo(3);
    }

    @Test
    void returnedListsAreImmutable() {
        var re = SafeRegex.compile("(?P<a>a)(b)", 0);
        assertThatThrownBy(() -> re.groupNames().set(0, "x")).isInstanceOf(UnsupportedOperationException.class);
        assertThatThrownBy(() -> re.groupNames().add("x")).isInstanceOf(UnsupportedOperationException.class);
        var g = RegexGuard.groups(re, "ab", Instant.MAX, () -> false, MAX);
        assertThatThrownBy(() -> g.set(0, "x")).isInstanceOf(UnsupportedOperationException.class);
        assertThatThrownBy(() -> g.add("x")).isInstanceOf(UnsupportedOperationException.class);
    }

    @Test
    void emptyInputWithPastDeadlineReportsBudget() {
        var p = SafeRegex.compile("(a*)", 0);
        assertBudget(() -> RegexGuard.groups(p, "", Instant.EPOCH, () -> false, 10), RegexBudgetExceeded.Reason.DEADLINE);
        assertBudget(() -> RegexGuard.groups(p, "", Instant.MAX, () -> true, 10), RegexBudgetExceeded.Reason.CANCELLED);
    }

    @Test
    void cancelledAndTooLongAndNulls() {
        var p = SafeRegex.compile("(a)", 0);
        var later = Instant.now().plusSeconds(60);
        assertBudget(() -> RegexGuard.groups(p, "aaa", later, () -> true, 10), RegexBudgetExceeded.Reason.CANCELLED);
        assertBudget(() -> RegexGuard.groups(p, "aaaa", later, () -> false, 3), RegexBudgetExceeded.Reason.TOO_LONG);
        assertThatThrownBy(() -> RegexGuard.groups(null, "a", Instant.MAX, () -> false, 10)).isInstanceOf(NullPointerException.class);
        assertThatThrownBy(() -> RegexGuard.groups(p, null, Instant.MAX, () -> false, 10)).isInstanceOf(NullPointerException.class);
        assertThatThrownBy(() -> RegexGuard.groups(p, "a", null, () -> false, 10)).isInstanceOf(NullPointerException.class);
        assertThatThrownBy(() -> RegexGuard.groups(p, "a", Instant.MAX, null, 10)).isInstanceOf(NullPointerException.class);
    }

    @Test
    void tooComplexOnSmallStackAndNoEcho() throws Exception {
        var re = SafeRegex.compile("(?:a?){1000}".repeat(240) + "b", 0);
        var thrown = new Throwable[1];
        var t = new Thread(null, () -> {
            try {
                RegexGuard.groups(re, "a".repeat(10), Instant.MAX, () -> false, 100);
            } catch (Throwable e) {
                thrown[0] = e;
            }
        }, "small-stack", 256 * 1024);
        t.start();
        t.join();
        assertThat(thrown[0]).isInstanceOfSatisfying(RegexBudgetExceeded.class,
                e -> assertThat(e.reason()).isEqualTo(RegexBudgetExceeded.Reason.TOO_COMPLEX));
        var p = SafeRegex.compile("(sekrit)", 0);
        assertThatThrownBy(() -> RegexGuard.groups(p, "sekrit-input".repeat(10), Instant.MAX, () -> false, 5))
                .satisfies(e -> assertThat(e.toString()).doesNotContain("sekrit"));
    }

    @Test
    void oneCompiledRegexIsThreadSafe() throws Exception {
        var re = SafeRegex.compile("(\\d+)-(?P<w>\\w+)$", 0);
        try (var pool = Executors.newFixedThreadPool(8)) {
            var futures = new ArrayList<Future<Boolean>>();
            for (int t = 0; t < 8; t++) {
                int id = t;
                futures.add(pool.submit(() -> {
                    for (int i = 0; i < 2000; i++) {
                        var hit = RegexGuard.groups(re, "x" + i + "-ab" + id, Instant.MAX, () -> false, 100);
                        var miss = RegexGuard.groups(re, "x" + i + "-", Instant.MAX, () -> false, 100);
                        if (miss != null || !hit.equals(Arrays.asList("" + i, "ab" + id)) || !re.groupNames().equals(Arrays.asList(null, "w")))
                            return false;
                    }
                    return true;
                }));
            }
            for (var f : futures) assertThat(f.get()).isTrue();
        }
    }

    @Test
    @Timeout(value = 10, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    void deadlineFiresOnLargeInput() {
        var big = "a".repeat(50_000_000);
        var re = SafeRegex.compile("(?:a|b)*(c)", 0);
        var start = System.nanoTime();
        assertBudget(() -> RegexGuard.groups(re, big, Instant.now().plusMillis(100), () -> false, MAX),
                RegexBudgetExceeded.Reason.DEADLINE);
        assertThat(Duration.ofNanos(System.nanoTime() - start)).isLessThan(Duration.ofSeconds(10));
    }

    @Test
    void overflowDuringExtractionIsConverted() {
        assertBudget(() -> RegexGuard.convertOverflow(() -> {
            throw new StackOverflowError();
        }), RegexBudgetExceeded.Reason.TOO_COMPLEX);
        assertThat(RegexGuard.convertOverflow(() -> "ok")).isEqualTo("ok");
    }

    @Test
    void nestedGroupsBombRefusedAsTooLong() {
        var re = SafeRegex.compile("(".repeat(250) + ".*" + ")".repeat(250), 0);
        var line = "x".repeat(200_000);
        assertBudget(() -> RegexGuard.groups(re, line, Instant.MAX, () -> false, 200_000),
                RegexBudgetExceeded.Reason.TOO_LONG);
    }

    @Test
    void severalGroupsUnderBoundWork() {
        var g = RegexGuard.groups(SafeRegex.compile("(a+)(b+)(c+)", 0), "aabbbc", Instant.MAX, () -> false, 100);
        assertThat(g).containsExactly("aa", "bbb", "c");
    }

    @Test
    void totalGroupLengthBoundaryIsInclusive() {
        var re = SafeRegex.compile("(a+)(b+)", 0);
        assertThat(RegexGuard.groups(re, "aabbb", Instant.MAX, () -> false, 5)).containsExactly("aa", "bbb");
        // nested: input "aa" has groups of 2 + 1 + 1 = 4 chars total
        var nested = SafeRegex.compile("((a)(a))", 0);
        assertThat(RegexGuard.groups(nested, "aa", Instant.MAX, () -> false, 4)).containsExactly("aa", "a", "a");
        assertBudget(() -> RegexGuard.groups(nested, "aa", Instant.MAX, () -> false, 3),
                RegexBudgetExceeded.Reason.TOO_LONG);
    }
}
