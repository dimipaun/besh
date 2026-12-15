package io.github.dimipaun.besh.expr;

import java.time.Instant;

/** A character sequence that throws once the deadline passes, so a runaway regex stops (F25). */
final class DeadlineCharSequence implements CharSequence {
    private final CharSequence inner;
    private final Instant deadline;
    private int reads;

    DeadlineCharSequence(CharSequence inner, Instant deadline) {
        this.inner = inner;
        this.deadline = deadline;
    }

    @Override
    public char charAt(int index) {
        // The clock is read every 1024 characters to keep the check cheap.
        if ((++reads & 1023) == 0 && Instant.now().isAfter(deadline)) {
            throw new IllegalStateException("deadline exceeded while matching a regex");
        }
        return inner.charAt(index);
    }

    @Override
    public int length() {
        return inner.length();
    }

    @Override
    public CharSequence subSequence(int start, int end) {
        return new DeadlineCharSequence(inner.subSequence(start, end), deadline);
    }

    @Override
    public String toString() {
        return inner.toString();
    }
}
