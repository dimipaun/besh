package io.github.dimipaun.besh.util;

import java.time.Instant;
import java.util.Objects;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;

/**
 * A CharSequence that aborts a regex match once a deadline passes or the run is cancelled.
 *
 * <p>Every {@code checkEvery} calls to {@link #charAt(int)} (default {@value #DEFAULT_CHECK_EVERY}, counting the first
 * read) it consults the cancellation supplier, then the clock, and throws {@link RegexBudgetExceeded}. The constructor
 * also refuses input longer than {@code maxLength} with {@link RegexBudgetExceeded.Reason#TOO_LONG}. The text is
 * copied with {@code toString()} once (after the length check, so an oversized input is never copied), so later changes to a mutable input are not seen.
 *
 * <p>The deadline is the real wall-clock bound. Per-character cost grows with pattern size (up to about 10 ms per
 * char for a near-cap pattern), so the overshoot past the deadline is about {@code checkEvery} times that cost.
 *
 * <p>Limits, honestly: this bounds only work that goes through {@code charAt}. The RE2/J engine behind
 * {@link SafeRegex} reads every input char that way. Work that never reads is not bounded here: pattern compilation,
 * {@link #length()} and {@link #subSequence(int, int)}. Nothing here can interrupt a running match; thread interruption
 * and executor timeouts do not stop the engine, the check on read is the only brake.
 * Not thread-safe: the shared counter is a plain int.
 */
public final class DeadlineCharSequence implements CharSequence {
    /**
     * Default number of reads between checks. Small because a near-cap RE2 pattern can cost ~10 ms per input char,
     * so a larger cadence could leave over a second between clock checks; 16 costs about 9% on {@code (a*)*b}.
     */
    public static final int DEFAULT_CHECK_EVERY = 16;

    /** State shared with every subSequence, so slicing cannot reset the cadence. */
    private static final class Budget {
        final Instant deadline;
        final Supplier<Instant> clock;
        final BooleanSupplier cancelled;
        final int checkEvery;
        int reads;

        Budget(Instant deadline, Supplier<Instant> clock, BooleanSupplier cancelled, int checkEvery) {
            this.deadline = deadline;
            this.clock = clock;
            this.cancelled = cancelled;
            this.checkEvery = checkEvery;
        }
    }

    private final CharSequence text;
    private final Budget budget;

    /**
     * Uses the system clock and {@value #DEFAULT_CHECK_EVERY} reads between checks.
     *
     * @param text the text to match
     * @param maxLength longest accepted input
     * @param deadline when matching must stop
     * @param cancelled true once the run is cancelled
     */
    public DeadlineCharSequence(CharSequence text, int maxLength, Instant deadline, BooleanSupplier cancelled) {
        this(text, maxLength, deadline, Instant::now, cancelled, DEFAULT_CHECK_EVERY);
    }

    /**
     * Wraps text.
     *
     * @param text the text to match
     * @param maxLength longest accepted input
     * @param deadline when matching must stop
     * @param clock source of "now", injectable for tests
     * @param cancelled true once the run is cancelled
     * @param checkEvery reads between checks, at least 1
     * @throws RegexBudgetExceeded with reason TOO_LONG if text is longer than maxLength
     * @throws IllegalArgumentException if checkEvery is below 1
     * @throws NullPointerException if any reference argument is null
     */
    public DeadlineCharSequence(
            CharSequence text,
            int maxLength,
            Instant deadline,
            Supplier<Instant> clock,
            BooleanSupplier cancelled,
            int checkEvery) {
        Objects.requireNonNull(text, "text");
        Objects.requireNonNull(deadline, "deadline");
        Objects.requireNonNull(clock, "clock");
        Objects.requireNonNull(cancelled, "cancelled");
        if (checkEvery < 1) throw new IllegalArgumentException("checkEvery must be at least 1");
        if (text.length() > maxLength) throw new RegexBudgetExceeded(RegexBudgetExceeded.Reason.TOO_LONG);
        this.text = text.toString(); // snapshot: a mutable input must not change under the matcher
        this.budget = new Budget(deadline, clock, cancelled, checkEvery);
    }

    private DeadlineCharSequence(CharSequence text, Budget budget) {
        this.text = text;
        this.budget = budget;
    }

    @Override
    public char charAt(int index) {
        if (budget.reads++ % budget.checkEvery == 0) check();
        return text.charAt(index);
    }

    @Override
    public int length() {
        return text.length();
    }

    /** Returns a wrapped slice that shares this sequence's read counter and limits. */
    @Override
    public CharSequence subSequence(int start, int end) {
        return new DeadlineCharSequence(text.subSequence(start, end), budget);
    }

    @Override
    public String toString() {
        return text.toString();
    }

    /** Fails now if the run is cancelled or the deadline has passed. */
    public void check() {
        if (budget.cancelled.getAsBoolean()) throw new RegexBudgetExceeded(RegexBudgetExceeded.Reason.CANCELLED);
        if (budget.clock.get().isAfter(budget.deadline)) throw new RegexBudgetExceeded(RegexBudgetExceeded.Reason.DEADLINE);
    }
}
