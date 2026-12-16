package io.github.dimipaun.besh.engine.interp;

import io.github.dimipaun.besh.api.Output;
import io.github.dimipaun.besh.api.Record;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Collects a substitution's output (F45). It is charged what the records cost in memory, not what they print as
 * ({@link Expander#size}: a fixed overhead per record and element), and is charged to the session {@link Budget}
 * before each record is kept, so a doomed capture is refused before it is built. It stops at {@code max} too.
 */
final class CaptureOutput implements Output {
    final List<Record> records = new ArrayList<>();
    boolean overflow;
    /** True if the budget (not the capture limit) refused. */
    boolean budgetOut;
    private final Output errTo;
    private final long max;
    private final Budget budget;
    private final int maxDepth;
    private final AtomicLong peak;
    private long bytes;

    CaptureOutput(Output errTo, long max, Budget budget, int maxDepth, AtomicLong peak) {
        this.errTo = errTo;
        this.max = max;
        this.budget = budget;
        this.maxDepth = maxDepth;
        this.peak = peak;
    }

    long bytes() {
        return bytes;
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
        if (!budget.tryCharge(cost)) {
            overflow = budgetOut = true;
            return false;
        }
        bytes += cost;
        records.add(r);
        peak.accumulateAndGet(bytes, Math::max);
        return true;
    }

    @Override
    public boolean print(String line) {
        return emit(Record.text(line));
    }

    @Override
    public void err(String message) {
        if (!message.endsWith("size limit exceeded (memory budget)")) { // the capture then fails with its own positioned line
            errTo.err(message);
        }
    }

    /** One text record is its line; anything else is the list of records (D9). */
    Object value() {
        return records.size() == 1 && records.get(0).isText() ? records.get(0).line() : List.copyOf(records);
    }
}
