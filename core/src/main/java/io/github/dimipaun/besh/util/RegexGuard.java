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
 * repetitions whose minimums multiply past a cap (see {@link #DEFAULT_MAX_REPEAT_PRODUCT}), because a zero-width body
 * such as {@code (?:^){2000000000}} loops without reading anything; and stack overflow, caught after the fact (the deep
 * recursion still runs until the stack is exhausted).
 *
 * <p>Not bounded: {@code Pattern.compile} (compile before calling), any other work that never calls {@code charAt},
 * and any single slow step between reads, which can overshoot the deadline. Nothing can interrupt a running match, and
 * executor timeouts or thread interruption do not stop {@code java.util.regex}.
 *
 * <p>The scan reads {@code pattern.pattern()}. It skips escaped braces, character classes and {@code \Q..\E}, treats a
 * {@code {} that is not a valid quantifier as a literal, and reads {@code #} comments when the {@link
 * Pattern#COMMENTS} flag (or an inline {@code (?x)}) is on. {@link Pattern#LITERAL} patterns are not scanned. The scan
 * is deliberately conservative: it may refuse an absurd pattern, it must not accept a pathological one.
 */
public final class RegexGuard {
    /**
     * Largest accepted product of counted-repetition minimums ({@code {n}}, {@code {n,}}, {@code {n,m}}), multiplied
     * through nested groups. A product of 1e6 is refused, 1000 is accepted.
     */
    public static final long DEFAULT_MAX_REPEAT_PRODUCT = 100_000;

    // Load eagerly so a first load attempted on an exhausted stack cannot poison the classes.
    static {
        new RegexBudgetExceeded(RegexBudgetExceeded.Reason.TOO_COMPLEX);
    }

    private static final Pattern INLINE_X = Pattern.compile("\\(\\?[a-wyzA-Z-]*x");
    private static final Pattern QUANTIFIER = Pattern.compile("\\{(\\d+)(?:,\\d*)?}");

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
     * @param maxRepeatProduct cap on the product of counted-repetition minimums in the pattern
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
     * Largest product of counted-repetition minimums along any nesting path, or a value above cap as soon as one is
     * seen. Siblings take the max, not the sum or product: only nesting multiplies.
     */
    static long repeatProduct(Pattern pattern, long cap) {
        var p = pattern.pattern();
        boolean comments = (pattern.flags() & Pattern.COMMENTS) != 0 || INLINE_X.matcher(p).find();
        var saved = new java.util.ArrayDeque<Long>();
        long level = 1; // max value among items at the current nesting level
        long last = 1; // value of the most recent atom (a closed group carries its inner max)
        int n = p.length();
        for (int i = 0; i < n; i++) {
            char c = p.charAt(i);
            switch (c) {
                case '\\' -> {
                    last = 1;
                    if (i + 1 >= n) break;
                    char e = p.charAt(++i);
                    if (e == 'Q') {
                        int end = p.indexOf("\\E", i + 1);
                        i = end < 0 ? n : end + 1;
                    } else if ("pPxNk".indexOf(e) >= 0 && i + 1 < n && p.charAt(i + 1) == '{') {
                        int end = p.indexOf('}', i + 1);
                        i = end < 0 ? n : end; // \p{..}, \x{..}: braces are not a quantifier
                    }
                }
                case '[' -> {
                    last = 1;
                    int depth = 1;
                    for (i++; i < n && depth > 0; i++) {
                        char d = p.charAt(i);
                        if (d == '\\' && i + 1 < n) {
                            if (p.charAt(i + 1) == 'Q') {
                                int end = p.indexOf("\\E", i + 2);
                                i = end < 0 ? n : end + 1;
                            } else {
                                i++;
                            }
                        } else if (d == '[') {
                            depth++;
                        } else if (d == ']') {
                            depth--;
                        }
                    }
                    i--;
                }
                case '(' -> {
                    saved.push(level);
                    level = 1;
                    last = 1;
                }
                case ')' -> {
                    last = level;
                    level = Math.max(saved.isEmpty() ? 1 : saved.pop(), last);
                }
                case '{' -> {
                    var m = QUANTIFIER.matcher(p).region(i, n);
                    if (m.lookingAt()) {
                        String digits = m.group(1);
                        long min = digits.length() > 12 ? Long.MAX_VALUE / 4 : Long.parseLong(digits);
                        long v = last > cap / Math.max(min, 1) ? cap + 1 : last * Math.max(min, 1);
                        if (v > cap) return v;
                        last = v;
                        level = Math.max(level, v);
                        i = m.end() - 1;
                    } else {
                        last = 1;
                    }
                }
                case '#' -> {
                    last = 1;
                    if (comments) {
                        int end = p.indexOf('\n', i);
                        i = end < 0 ? n : end;
                    }
                }
                default -> last = 1;
            }
        }
        return level;
    }
}
