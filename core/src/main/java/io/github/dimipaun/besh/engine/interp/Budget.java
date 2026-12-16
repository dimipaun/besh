package io.github.dimipaun.besh.engine.interp;

import java.util.concurrent.atomic.AtomicLong;

/**
 * The one memory budget of a request ({@code maxVariableBytes}), shared by every run, block run, pipeline stage
 * and nested substitution. Whatever holds a value alive charges it BEFORE building or keeping it and releases it
 * when it is dropped, so nothing can take "the whole left" twice. A charge is atomic, so concurrent stages cannot
 * overshoot together; a release that would go below zero is a bug: it is clamped to zero and recorded in {@link #corrupted}, never thrown
 * (releases run in {@code finally} blocks), and the run ends with status 1.
 */
final class Budget {
    final long limit;
    private final AtomicLong used = new AtomicLong();
    private final AtomicLong peak = new AtomicLong();
    /** Set (never thrown) when a release went below zero; tests assert it stays false. */
    volatile boolean corrupted;
    /** Refusals that ended a consumer (a stage, a source, a pipe), counted so a capture cut by the budget can tell it was. */
    private final AtomicLong refusals = new AtomicLong();

    Budget(long limit) {
        this.limit = limit;
    }

    /**
     * Adds {@code n} (negative: gives back) if the total stays within the limit; false and no change otherwise.
     * Once {@link #corrupted} is set every positive charge fails, so the rest of the run fails closed.
     */
    boolean tryCharge(long n) {
        if (n > 0 && corrupted) {
            return false;
        }
        while (true) {
            long u = used.get(), v = u + n;
            if (v < 0) { // a bug: never thrown (this runs in finally blocks); clamp, flag, and the run ends with status 1
                corrupted = true;
                v = 0;
            }
            if (n > 0 && v > limit) {
                return false;
            }
            if (used.compareAndSet(u, v)) {
                if (n > 0) {
                    peak.accumulateAndGet(v, Math::max);
                }
                return true;
            }
        }
    }

    /** Records that a consumer gave up because {@link #tryCharge} said no (not the waits that a source retries). */
    void refused() {
        refusals.incrementAndGet();
    }

    long refusals() {
        return refusals.get();
    }

    void release(long n) {
        tryCharge(-n);
    }

    long used() {
        return used.get();
    }

    /** Test hook: the most the budget ever held at once. */
    long peak() {
        return peak.get();
    }
}
