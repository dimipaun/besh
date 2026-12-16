package io.github.dimipaun.besh;

/** A test budget behind {@code Context.charge/release}: records peak, refusals and any release below zero. */
public final class Meter {
    public final long limit;
    private long used;
    private long peak;
    private int refused;
    private int finals;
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
    public synchronized int refusedCharges() { return refused; }
    public synchronized void refused() { finals++; }
    /** How many refusals the code under test declared final through Context.refused(). */
    public synchronized int finalRefusals() { return finals; }
    public synchronized boolean negative() { return negative; }
}
