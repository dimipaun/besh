package io.github.dimipaun.besh.engine.interp;

import io.github.dimipaun.besh.api.Output;
import io.github.dimipaun.besh.api.Record;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Collects a substitution's output (F45). It is charged what the records cost in memory, not what they print as
 * ({@link Expander#size}: a fixed overhead per record and element), and stops at {@code max}, which the caller
 * sets to what the run's store has left, so a doomed capture is refused before it is built.
 */
final class CaptureOutput implements Output {
    final List<Record> records = new ArrayList<>();
    boolean overflow;
    private final Output errTo;
    private final long max;
    private final long base;
    private final int maxDepth;
    private final AtomicLong peak;
    private long bytes;

    /** {@code base}: what the run already holds (store, pending arguments, enclosing captures), for the peak hook only. */
    CaptureOutput(Output errTo, long max, long base, int maxDepth, AtomicLong peak) {
        this.errTo = errTo;
        this.max = max;
        this.base = base;
        this.maxDepth = maxDepth;
        this.peak = peak;
    }

    long bytes() {
        return bytes;
    }

    long left() {
        return max - bytes;
    }

    @Override
    public boolean emit(Record r) {
        if (overflow) {
            return false;
        }
        long cost = Expander.size(r, max - bytes, maxDepth) + Expander.ELEMENT; // as a list element
        if (cost < 0 || cost > max - bytes) { // negative: nested too deeply
            overflow = true;
            return false;
        }
        bytes += cost;
        records.add(r);
        peak.accumulateAndGet(base + bytes, Math::max);
        return true;
    }

    @Override
    public boolean print(String line) {
        return emit(Record.text(line));
    }

    @Override
    public void err(String message) {
        errTo.err(message);
    }

    /** One text record is its line; anything else is the list of records (D9). */
    Object value() {
        return records.size() == 1 && records.get(0).isText() ? records.get(0).line() : List.copyOf(records);
    }
}
