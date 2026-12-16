package io.github.dimipaun.besh.engine.interp;

import java.util.concurrent.atomic.AtomicLong;

/**
 * The one memory budget of a request ({@code maxVariableBytes}), shared by every run, block run, pipeline stage
 * and nested substitution. Whatever holds a value alive charges it BEFORE building or keeping it and releases it
 * when it is dropped, so nothing can take "the whole left" twice. A charge is atomic, so concurrent stages cannot
 * overshoot together; a release that would go below zero is a bug and fails loudly.
 */
final class Budget {
    final long limit;
    private final AtomicLong used = new AtomicLong();
    private final AtomicLong peak = new AtomicLong();

    Budget(long limit) {
        this.limit = limit;
    }

    /** Adds {@code n} (negative: gives back) if the total stays within the limit; false and no change otherwise. */
    boolean tryCharge(long n) {
        while (true) {
            long u = used.get(), v = u + n;
            if (v < 0) {
                throw new IllegalStateException("budget released more than it was charged");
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
