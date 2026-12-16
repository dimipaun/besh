package io.github.dimipaun.besh;

/** A test budget behind {@code Context.charge/release}: records peak, refusals and any release below zero. */
public final class Meter {
    public final long limit;
    private long used;
    private long peak;
    private int refused;
    private boolean negative;

    public Meter(long limit) {
        this.limit = limit;
    }

    public static Meter unlimited() {
        return new Meter(Long.MAX_VALUE / 4);
    }

    public synchronized boolean charge(long n) {
        if (n < 0 || used + n > limit) {
            refused++;
            return false;
        }
        used += n;
        peak = Math.max(peak, used);
        return true;
    }

    public synchronized void release(long n) {
        used -= n;
        if (used < 0) {
            negative = true;
            used = 0;
        }
    }

    public synchronized long used() { return used; }
    public synchronized long peak() { return peak; }
    public synchronized int refused() { return refused; }
    public synchronized boolean negative() { return negative; }
}
