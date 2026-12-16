package io.github.dimipaun.besh.engine.exec;

import io.github.dimipaun.besh.api.Context;
import io.github.dimipaun.besh.api.Executor.Stage;
import io.github.dimipaun.besh.api.Output;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Cancellation state shared by the stages of one run. The first cause wins and the executor, not the stage
 * statuses, decides what the run reports: the {@link Context} API only says "cancelled" (a boolean), and
 * commands answer 124 for both a time limit and a cancel, so a returned 124 is never interpreted here.
 */
final class RunState {
    /** Why the run was cancelled. */
    enum Cause { NONE, TIMEOUT, EXTERNAL, FAILED }

    static final int TIME_LIMIT_STATUS = 124;
    static final int FAILED_STATUS = 1;

    private final AtomicReference<Cause> cause = new AtomicReference<>(Cause.NONE);
    private final List<Stage> stages;
    private final Thread caller = Thread.currentThread();
    private final Instant deadline;

    RunState(List<Stage> stages) {
        this.stages = stages;
        Instant dl;
        try {
            Context first = stages.get(0).context();
            Instant d = Instant.now().plus(first.limits().maxExecutionTime());
            Instant own = first.deadline();
            dl = own != null && own.isBefore(d) ? own : d;
        } catch (RuntimeException e) { // e.g. a custom Limits whose maxExecutionTime overflows Instant
            cause.set(Cause.FAILED);
            dl = Instant.MAX;
        }
        this.deadline = dl;
    }

    /** True if the run could not even start (bad limits); the failure text has then been reported. */
    boolean failedToStart(Output out) {
        if (cause.get() == Cause.FAILED) {
            out.err("command failed: internal error");
            return true;
        }
        return false;
    }

    Cause cause() {
        return cause.get();
    }

    /** True if this call set the cause (it was the first); false if another cause already won. */
    boolean cancel(Cause c) {
        return cause.compareAndSet(Cause.NONE, c);
    }

    /** True once cancelled for any reason; also notices a passed deadline, a cancelled caller context or an interrupted caller. */
    boolean cancelled() {
        if (cause.get() != Cause.NONE) {
            return true;
        }
        if (Instant.now().isAfter(deadline)) {
            cancel(Cause.TIMEOUT);
        } else if ((Thread.currentThread() == caller && caller.isInterrupted())
                || stages.stream().anyMatch(s -> s.context().isCancelled())) {
            cancel(Cause.EXTERNAL);
        }
        return cause.get() != Cause.NONE;
    }

    Duration untilDeadline() {
        return Duration.between(Instant.now(), deadline);
    }

    /** The stage's context with {@code isCancelled()} answering for the whole run. */
    Context wrap(Context original) {
        return (Context) Proxy.newProxyInstance(Context.class.getClassLoader(), new Class<?>[] {Context.class},
                (proxy, m, args) -> {
                    if (m.getName().equals("isCancelled") && m.getParameterCount() == 0) {
                        return cancelled();
                    }
                    try {
                        return m.invoke(original, args);
                    } catch (InvocationTargetException e) {
                        throw e.getCause();
                    }
                });
    }

    /**
     * Computes the run status (and reports the cause on the error channel). A cancelled run is 124 for a
     * time limit or an outside cancel and 1 for a failed stage; otherwise it is the last stage's status, or
     * with pipefail the first non-zero one. A stage cut short because downstream finished does not count.
     */
    int finish(Output out, int[] status, boolean[] cutShort, boolean pipefail) {
        switch (cause.get()) {
            case TIMEOUT -> {
                out.err("execution time limit exceeded");
                return TIME_LIMIT_STATUS;
            }
            case EXTERNAL -> {
                out.err("cancelled");
                return TIME_LIMIT_STATUS;
            }
            case FAILED -> {
                return FAILED_STATUS;
            }
            default -> {
                if (pipefail) {
                    for (int i = 0; i < status.length; i++) {
                        if (status[i] != 0 && !cutShort[i]) {
                            return status[i];
                        }
                    }
                    return 0;
                }
                int last = status.length - 1;
                return cutShort[last] ? 0 : status[last];
            }
        }
    }
}
