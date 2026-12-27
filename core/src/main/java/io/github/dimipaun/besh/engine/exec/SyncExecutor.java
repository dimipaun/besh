package io.github.dimipaun.besh.engine.exec;

import io.github.dimipaun.besh.api.Context;
import io.github.dimipaun.besh.api.Executor;
import io.github.dimipaun.besh.api.Output;
import io.github.dimipaun.besh.api.Record;
import io.github.dimipaun.besh.record.RecordSize;
import java.util.ArrayList;
import java.util.List;

/**
 * Runs the stages one after another on the caller's thread. The last stage pushes straight into the output;
 * each earlier stage's records are collected (at most {@code Limits.maxBufferedRows}, else the run fails) and
 * fed to the next. Because a stage runs to its end before the next starts, an endless producer is stopped
 * only by the time limit or a cancel, never by {@code head}; use {@link VirtualThreadExecutor} for that.
 * A stage that never calls emit or checks {@code isCancelled} cannot be interrupted here.
 */
public final class SyncExecutor implements Executor {

    /** Creates the executor. */
    public SyncExecutor() {
    }

    @Override
    public int execute(List<Stage> stages, Output out, boolean pipefail) {
        int n = stages.size();
        if (n == 0) {
            return 0;
        }
        RunState state = new RunState(stages);
        if (state.failedToStart(out)) {
            return RunState.FAILED_STATUS;
        }
        Stages.Guarded guarded = new Stages.Guarded(out, state);
        int max = stages.get(0).context().limits().maxBufferedRows();
        int[] status = new int[n];
        Context charger = stages.get(0).context();
        Buffer prev = null;
        try {
            for (int i = 0; i < n && !state.cancelled(); i++) {
                Buffer in = prev;
                Buffer buffer = new Buffer(max, state, guarded, charger);
                prev = buffer;
                Output o = i == n - 1 ? guarded : buffer;
                status[i] = Stages.invoke(stages.get(i), new Stages.StreamInput(in == null ? () -> null : in::next), o, state);
                if (in != null) {
                    in.clear(); // the consumer is done with it: give back what it still holds
                }
            }
        } finally {
            if (prev != null) {
                prev.clear();
            }
        }
        guarded.close();
        boolean[] cut = new boolean[n];
        cut[n - 1] = guarded.cutShort;
        return state.finish(out, status, cut, pipefail);
    }

    /** An intermediate result: each record is charged while it is held and given back as the next stage reads it. */
    private static final class Buffer implements Output {
        private final List<Record> rows = new ArrayList<>();
        private final List<Long> costs = new ArrayList<>();
        private final int max;
        private final RunState state;
        private final Output errors;
        private final Context charger;
        private int next;
        private long held;

        Buffer(int max, RunState state, Output errors, Context charger) {
            this.max = max;
            this.state = state;
            this.errors = errors;
            this.charger = charger;
        }

        Record next() {
            if (next >= rows.size()) {
                return null;
            }
            charger.release(costs.get(next));
            held -= costs.get(next);
            Record r = rows.get(next);
            rows.set(next++, null); // released, so no longer held by the buffer either
            return r;
        }

        void clear() {
            charger.release(held);
            held = 0;
            rows.clear();
            costs.clear();
            next = 0;
        }

        @Override
        public boolean emit(Record r) {
            if (state.cancelled()) {
                return false;
            }
            if (rows.size() >= max) {
                errors.err("intermediate result exceeds the buffered row limit");
                state.cancel(RunState.Cause.FAILED);
                return false;
            }
            long cost = RecordSize.cost(r, charger.limits());
            if (!charger.charge(cost)) {
                charger.refused();
                Stages.overBudget(errors, state);
                return false;
            }
            held += cost;
            costs.add(cost);
            return rows.add(r);
        }

        @Override
        public boolean print(String line) {
            return emit(Record.text(line));
        }

        @Override
        public void err(String message) {
            errors.err(message);
        }
    }
}
