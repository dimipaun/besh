package io.github.dimipaun.besh.util;

import java.time.Instant;
import java.util.function.BooleanSupplier;
import java.util.regex.Pattern;

/**
 * One place for running a regex against untrusted input: max length, deadline and cancellation (through
 * {@link DeadlineCharSequence}) and {@link StackOverflowError} converted to {@link RegexBudgetExceeded}.
 *
 * <p>Bounded: work that goes through {@code charAt}, which is every input char {@code java.util.regex} reads, including
 * each backtracking step, checked every {@value DeadlineCharSequence#DEFAULT_CHECK_EVERY} reads. Not bounded: {@code
 * Pattern.compile} (compile before calling), and any work between reads, so one very slow step can overshoot the
 * deadline. Stack overflow is caught after the fact: the deep recursion still runs until the stack is exhausted. The
 * executor's own timeout stays the backstop.
 */
public final class RegexGuard {
    private RegexGuard() {}

    /**
     * Like {@code pattern.matcher(input).find()}, guarded.
     *
     * @throws IllegalArgumentException if input is longer than maxLen
     * @throws RegexBudgetExceeded on deadline, cancellation or stack overflow
     */
    public static boolean find(
            Pattern pattern, CharSequence input, Instant deadline, BooleanSupplier cancelled, int maxLen) {
        var guarded = new DeadlineCharSequence(input, maxLen, deadline, cancelled);
        try {
            return pattern.matcher(guarded).find();
        } catch (StackOverflowError e) {
            throw new RegexBudgetExceeded(RegexBudgetExceeded.Reason.TOO_COMPLEX);
        }
    }
}
