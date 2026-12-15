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
 * copied with {@code toString()} once, so later changes to a mutable input are not seen.
 *
 * <p>Limits, honestly: this bounds only work that goes through {@code charAt}. {@code java.util.regex} reads every
 * input char that way, including each backtracking step, so a catastrophic pattern trips the guard. Work that never
 * reads is not bounded at all: {@code Pattern.compile}, {@link #length()}, {@link #subSequence(int, int)}, and
 * matcher loops that consume no input (see {@link RegexGuard} for the pattern scan that covers those). Nothing here
 * can interrupt a running match; thread interruption and executor timeouts do not stop {@code java.util.regex}.
 * Not thread-safe: the shared counter is a plain int.
 */
public final class DeadlineCharSequence implements CharSequence {
    /** Default number of reads between checks. */
    public static final int DEFAULT_CHECK_EVERY = 256;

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

    /** Uses the system clock and {@value #DEFAULT_CHECK_EVERY} reads between checks. */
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
        var copy = text.toString(); // snapshot: a mutable input must not change under the matcher
        if (copy.length() > maxLength) throw new RegexBudgetExceeded(RegexBudgetExceeded.Reason.TOO_LONG);
        this.text = copy;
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
