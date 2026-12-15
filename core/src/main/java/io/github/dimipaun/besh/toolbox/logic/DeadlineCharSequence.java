package io.github.dimipaun.besh.toolbox.logic;

import io.github.dimipaun.besh.api.Context;

/** A CharSequence that fails once the context deadline passes or it is cancelled, so a runaway regex stops (F25). */
final class DeadlineCharSequence implements CharSequence {
    private final CharSequence inner;
    private final Context ctx;
    private int reads;

    DeadlineCharSequence(CharSequence inner, Context ctx) {
        this.inner = inner;
        this.ctx = ctx;
    }

    @Override
    public char charAt(int index) {
        // shortcut: clock checked every 1024 reads, so overshoot is bounded by that many reads; tighten if needed.
        if ((++reads & 1023) == 0 && (ctx.isCancelled() || java.time.Instant.now().isAfter(ctx.deadline()))) {
            throw new IllegalStateException("regex stopped: deadline passed or cancelled");
        }
        return inner.charAt(index);
    }

    @Override
    public int length() {
        return inner.length();
    }

    @Override
    public CharSequence subSequence(int start, int end) {
        return new DeadlineCharSequence(inner.subSequence(start, end), ctx);
    }

    @Override
    public String toString() {
        return inner.toString();
    }
}
