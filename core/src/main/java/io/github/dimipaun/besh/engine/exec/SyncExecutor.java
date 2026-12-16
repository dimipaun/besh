package io.github.dimipaun.besh.engine.exec;

import io.github.dimipaun.besh.api.Executor;
import io.github.dimipaun.besh.api.Output;
import io.github.dimipaun.besh.api.Record;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;

/**
 * Runs the stages one after another on the caller's thread. The last stage pushes straight into the output;
 * each earlier stage's records are collected (at most {@code Limits.maxBufferedRows}, else the run fails) and
 * fed to the next. Because a stage runs to its end before the next starts, an endless producer is stopped
 * only by the time limit or a cancel, never by {@code head}; use {@link VirtualThreadExecutor} for that.
 * A stage that never calls emit or checks {@code isCancelled} cannot be interrupted here.
 */
public final class SyncExecutor implements Executor {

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
        List<Record> prev = List.of();
        for (int i = 0; i < n && !state.cancelled(); i++) {
            Iterator<Record> it = prev.iterator();
            List<Record> buffer = new ArrayList<>();
            Output o = i == n - 1 ? guarded : new Buffer(buffer, max, state, guarded);
            status[i] = Stages.invoke(stages.get(i), new Stages.StreamInput(() -> it.hasNext() ? it.next() : null), o, state);
            prev = buffer;
        }
        guarded.close();
        boolean[] cut = new boolean[n];
        cut[n - 1] = guarded.cutShort;
        return state.finish(out, status, cut, pipefail);
    }

    private record Buffer(List<Record> into, int max, RunState state, Output errors) implements Output {
        @Override
        public boolean emit(Record r) {
            if (state.cancelled()) {
                return false;
            }
            if (into.size() >= max) {
                errors.err("intermediate result exceeds the buffered row limit");
                state.cancel(RunState.Cause.FAILED);
                return false;
            }
            return into.add(r);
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
