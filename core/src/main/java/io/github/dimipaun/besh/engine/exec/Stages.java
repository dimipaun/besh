package io.github.dimipaun.besh.engine.exec;

import io.github.dimipaun.besh.api.Executor.Stage;
import io.github.dimipaun.besh.api.Input;
import io.github.dimipaun.besh.api.Output;
import io.github.dimipaun.besh.api.Record;
import io.github.dimipaun.besh.expr.ExpressionEvaluationException;
import io.github.dimipaun.besh.record.RecordJson;
import io.github.dimipaun.besh.util.RegexBudgetExceeded;
import io.github.dimipaun.besh.util.SizeBudgetExceeded;
import java.util.function.Supplier;

/** Pieces both executors share: the stage call with its failure mapping, the input view and the final output guard. */
final class Stages {
    static final String OVER_BUDGET = "command failed: size limit exceeded (memory budget)";

    private Stages() {
    }

    /**
     * Runs one stage. Any Throwable (including StackOverflowError and OutOfMemoryError) fails the stage and
     * cancels the run; the error text is fixed and never echoes the exception.
     */
    static int invoke(Stage stage, Input in, Output out, RunState state) {
        try {
            return stage.command().run(in, new QuietAfterFailure(out, state), state.wrap(stage.context()));
        } catch (Throwable t) {
            if (t instanceof SizeBudgetExceeded) {
                stage.context().refused(); // a command gave up on a refused charge: final
            }
            return fail(t, out, state);
        }
    }

    /**
     * Marks the run failed; only the first failure or cancellation prints its fixed text (the cause is set by one
     * atomic compare-and-set, so two stages failing together print one line). Which stage fails first, and so whether a
     * budget refusal or a real failure is the one reported, is timing dependent: a refusal racing a crash near the
     * limit can legitimately give different output between runs (e.g. status 0 with no fallback, or a size error and
     * the fallback).
     */
    static int fail(Throwable t, Output out, RunState state) {
        boolean first = !state.cancelled() && state.cancel(RunState.Cause.FAILED);
        if (first) {
            out.err(t instanceof ExpressionEvaluationException || t instanceof RegexBudgetExceeded
                    ? "command failed: expression or pattern limit exceeded"
                    : t instanceof SizeBudgetExceeded ? OVER_BUDGET
                    : t instanceof StackOverflowError || t instanceof OutOfMemoryError
                            ? "command failed: out of resources" : "command failed: internal error");
        }
        return RunState.FAILED_STATUS;
    }

    /** The budget refused a buffered or queued record: the run fails (status 1) with a fixed text, printed once. */
    static void overBudget(Output out, RunState state) {
        if (!state.cancelled() && state.cancel(RunState.Cause.FAILED)) {
            out.err(OVER_BUDGET);
        }
    }

    /** A stage cancelled BECAUSE the run failed must not print its own "cancelled" notice: the failure already said why. */
    private record QuietAfterFailure(Output target, RunState state) implements Output {
        @Override public boolean emit(Record r) { return target.emit(r); }
        @Override public boolean print(String line) { return target.print(line); }
        @Override public void err(String message) {
            if (!(message.endsWith("cancelled") && state.cause() == RunState.Cause.FAILED)) {
                target.err(message);
            }
        }
    }

    /** The two views of a stage's input over one record supplier; null from the supplier is the end. */
    static final class StreamInput implements Input {
        static final Input EMPTY = new StreamInput(() -> null);
        private final Supplier<Record> next;

        StreamInput(Supplier<Record> next) {
            this.next = next;
        }

        @Override
        public Record read() {
            return next.get();
        }

        @Override
        public String readLine() {
            Record r = next.get();
            if (r == null) {
                return null;
            }
            return r.isText() ? r.line() : RecordJson.toJson(r);
        }
    }

    /** The run's final output: one thread at a time (errors stay in order with records), closed after the run. */
    static final class Guarded implements Output {
        private final Output target;
        private final RunState state;
        // volatile, not under the monitor: an abandoned stage stuck in target.emit holds the monitor
        private volatile boolean closed;
        /** True once the target said it is done (emit returned false): downstream finished, not an error. */
        volatile boolean cutShort;

        Guarded(Output target, RunState state) {
            this.target = target;
            this.state = state;
        }

        @Override
        public synchronized boolean emit(Record record) {
            return !closed && !state.cancelled() && accepted(target.emit(record));
        }

        @Override
        public synchronized boolean print(String line) {
            return !closed && !state.cancelled() && accepted(target.print(line));
        }

        @Override
        public synchronized void err(String message) {
            if (!closed) {
                target.err(message);
            }
        }

        private boolean accepted(boolean ok) {
            cutShort |= !ok;
            return ok;
        }

        void close() {
            closed = true;
        }
    }
}
