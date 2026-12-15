package io.github.dimipaun.besh.util;

import java.time.Instant;
import java.util.Objects;
import java.util.function.BooleanSupplier;
import java.util.regex.Pattern;

/**
 * One place for running a regex against untrusted input: max length, deadline and cancellation (through
 * {@link DeadlineCharSequence}), a pattern scan for counted-repetition bombs, and {@link StackOverflowError} converted
 * to {@link RegexBudgetExceeded}.
 *
 * <p>Bounded: work that reads through {@code charAt}, which is every input char {@code java.util.regex} reads,
 * including each backtracking step, checked every {@value DeadlineCharSequence#DEFAULT_CHECK_EVERY} reads; counted
 * repetitions whose counts multiply past a cap (see {@link #DEFAULT_MAX_REPEAT_PRODUCT}), because a zero-width body
 * such as {@code (?:^){2000000000}} loops without reading anything; and stack overflow, caught after the fact (the deep
 * recursion still runs until the stack is exhausted).
 *
 * <p>Not bounded: {@code Pattern.compile} (compile before calling), any other work that never calls {@code charAt},
 * and any single slow step between reads, which can overshoot the deadline. Nothing can interrupt a running match, and
 * executor timeouts or thread interruption do not stop {@code java.util.regex}.
 *
 * <p>The scan is structure-free: it reads {@code pattern.pattern()} as plain text, with no notion of escapes, classes,
 * groups, comments or flags (a second regex parser would disagree with {@code java.util.regex} in edge cases, and each
 * disagreement is a bypass). It multiplies every {@code {...}} count in the text, siblings and nesting alike, and
 * refuses when the product exceeds the cap. It is deliberately conservative: {@code \d{4}-\d{2}-\d{2}} (product 16) is
 * fine, but {@code [a-z]{1,64}x{1,64}y{1,64}z{1,64}} (product 16.7M) is refused. Braces in escapes, classes, comments
 * and {@code \Q..\E} count too, so {@code \{5000000\}} and {@code [{9999999}]} are refused. Use the overload with a
 * larger cap as the escape hatch; a cap of zero or less refuses every pattern. {@link Pattern#LITERAL} patterns are not
 * scanned.
 */
public final class RegexGuard {
    /**
     * Largest accepted product of all {@code {...}} counts in a pattern. A product of 1e9 is refused, 1e7 is accepted.
     */
    public static final long DEFAULT_MAX_REPEAT_PRODUCT = 10_000_000;

    // Load eagerly so a first load attempted on an exhausted stack cannot poison the classes.
    static {
        new RegexBudgetExceeded(RegexBudgetExceeded.Reason.TOO_COMPLEX);
    }

    private RegexGuard() {}

    /** Like {@link #find(Pattern, CharSequence, Instant, BooleanSupplier, int, long)} with the default cap. */
    public static boolean find(
            Pattern pattern, CharSequence input, Instant deadline, BooleanSupplier cancelled, int maxLen) {
        return find(pattern, input, deadline, cancelled, maxLen, DEFAULT_MAX_REPEAT_PRODUCT);
    }

    /**
     * Like {@code pattern.matcher(input).find()}, guarded. The input is copied once with {@code toString()}.
     * Cancellation and the deadline are checked once before matching, so they are reported even for empty input.
     *
     * @param maxRepeatProduct cap on the product of every {@code {...}} count in the pattern
     * @throws RegexBudgetExceeded on too-long input, deadline, cancellation, a repetition bomb or stack overflow
     * @throws NullPointerException if any reference argument is null
     */
    public static boolean find(
            Pattern pattern,
            CharSequence input,
            Instant deadline,
            BooleanSupplier cancelled,
            int maxLen,
            long maxRepeatProduct) {
        Objects.requireNonNull(pattern, "pattern");
        Objects.requireNonNull(input, "input");
        if ((pattern.flags() & Pattern.LITERAL) == 0 && repeatProduct(pattern, maxRepeatProduct) > maxRepeatProduct) {
            throw new RegexBudgetExceeded(RegexBudgetExceeded.Reason.TOO_COMPLEX);
        }
        var guarded = new DeadlineCharSequence(input, maxLen, deadline, cancelled);
        guarded.check();
        try {
            return pattern.matcher(guarded).find();
        } catch (StackOverflowError e) {
            throw new RegexBudgetExceeded(RegexBudgetExceeded.Reason.TOO_COMPLEX);
        }
    }

    /**
     * Product of every {@code {...}} count in the pattern text, saturating at {@link Long#MAX_VALUE}. Linear, with no
     * knowledge of escapes, classes, groups, comments or flags, so it cannot disagree with {@code java.util.regex}.
     * For each {@code {} the span up to the next {@code }} is read: if it holds only digits and commas, the count is
     * the largest comma-separated number ({@code {1,64}} is 64); if it holds anything else (whitespace, a comment),
     * all its digits are concatenated ({@code {2 000}} is 2000), which over-counts.
     */
    static long repeatProduct(Pattern pattern, long cap) {
        if (cap <= 0) return Long.MAX_VALUE;
        var p = pattern.pattern();
        long product = 1;
        for (int i = p.indexOf('{'); i >= 0; i = p.indexOf('{', i + 1)) {
            int end = p.indexOf('}', i);
            if (end < 0) end = p.length();
            long n = spanCount(p, i + 1, end);
            if (n > 1) product = product > Long.MAX_VALUE / n ? Long.MAX_VALUE : product * n;
            if (product > cap) return product;
            i = Math.max(i, end - 1);
        }
        return product;
    }

    private static long spanCount(String p, int from, int to) {
        boolean plain = true;
        long all = 0, part = 0, best = 0;
        for (int i = from; i < to; i++) {
            char c = p.charAt(i);
            if (c >= '0' && c <= '9') {
                all = all > SAT ? SAT * 10 : all * 10 + (c - '0');
                part = part > SAT ? SAT * 10 : part * 10 + (c - '0');
            } else if (c == ',') {
                best = Math.max(best, part);
                part = 0;
            } else {
                plain = false;
            }
        }
        return plain ? Math.max(best, part) : all;
    }

    private static final long SAT = Long.MAX_VALUE / 100;
}
