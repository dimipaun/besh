package io.github.dimipaun.besh.toolbox.convert;

import java.time.Instant;
import java.util.function.BooleanSupplier;

/** A CharSequence that aborts a regex match once the deadline passes or the run is cancelled (F25). */
public final class DeadlineCharSequence implements CharSequence {
    /** Thrown from inside a match when time is up. */
    public static final class Timeout extends RuntimeException {
        Timeout(String message) {
            super(message, null, false, false);
        }
    }

    private final CharSequence text;
    private final Instant deadline;
    private final BooleanSupplier cancelled;
    private int calls;

    /**
     * Wraps text.
     *
     * @param text the text to match
     * @param deadline when matching must stop
     * @param cancelled true once the run is cancelled
     */
    public DeadlineCharSequence(CharSequence text, Instant deadline, BooleanSupplier cancelled) {
        this.text = text;
        this.deadline = deadline;
        this.cancelled = cancelled;
    }

    @Override
    public char charAt(int index) {
        if ((calls++ & 0x3ff) == 0) check();
        return text.charAt(index);
    }

    @Override
    public int length() {
        return text.length();
    }

    @Override
    public CharSequence subSequence(int start, int end) {
        return new DeadlineCharSequence(text.subSequence(start, end), deadline, cancelled);
    }

    @Override
    public String toString() {
        return text.toString();
    }

    /** Fails now if the deadline has passed or the run is cancelled. */
    public void check() {
        if (cancelled.getAsBoolean()) throw new Timeout("cancelled during pattern match");
        if (Instant.now().isAfter(deadline)) throw new Timeout("deadline exceeded during pattern match");
    }
}
