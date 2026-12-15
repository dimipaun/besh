package io.github.dimipaun.besh.util;

import java.time.Instant;
import java.util.Objects;
import java.util.function.BooleanSupplier;

/**
 * One place for running a regex against untrusted input: max length, deadline and cancellation (through
 * {@link DeadlineCharSequence}) around the RE2/J engine behind {@link SafeRegex}.
 *
 * <p>Bounded: RE2 guarantees matching time linear in the input length (no backtracking, no exponential blowup, no
 * backreferences or lookaround), and a compiled program is size-capped at compile. On top of that, the engine reads the
 * input through {@code charAt}, so the deadline and cancellation are checked every
 * {@value DeadlineCharSequence#DEFAULT_CHECK_EVERY} reads and {@code maxLen} caps the input. The deadline is the real
 * wall-clock bound (plus one check interval); {@code maxLen} alone is not: per-character cost grows with pattern size,
 * up to about 10 ms per char for a near-cap pattern.
 *
 * <p>Not bounded: {@link SafeRegex#compile} (linear in the pattern; callers must cap pattern length before compiling,
 * and compile enforces {@value SafeRegex#MAX_PATTERN_LENGTH} as a backstop), and any single slow step between reads.
 * A {@link StackOverflowError} is converted to {@link RegexBudgetExceeded}. Internal: not part of the versioned API.
 */
public final class RegexGuard {
    // Load eagerly so a first load attempted on an exhausted stack cannot poison the classes.
    static {
        new RegexBudgetExceeded(RegexBudgetExceeded.Reason.TOO_COMPLEX);
    }

    private RegexGuard() {}

    /**
     * Like {@code pattern.matcher(input).find()}, guarded. The input is copied once with {@code toString()}.
     * Cancellation and the deadline are checked once before matching, so they are reported even for empty input.
     *
     * @throws RegexBudgetExceeded on too-long input, deadline, cancellation or stack overflow
     * @throws NullPointerException if any reference argument is null
     */
    public static boolean find(
            SafeRegex regex, CharSequence input, Instant deadline, BooleanSupplier cancelled, int maxLen) {
        Objects.requireNonNull(regex, "regex");
        Objects.requireNonNull(input, "input");
        var guarded = new DeadlineCharSequence(input, maxLen, deadline, cancelled);
        guarded.check();
        try {
            return regex.pattern.matcher(guarded).find();
        } catch (StackOverflowError e) {
            throw new RegexBudgetExceeded(RegexBudgetExceeded.Reason.TOO_COMPLEX);
        }
    }
}
