package io.github.dimipaun.besh.engine.exec;

import io.github.dimipaun.besh.api.Executor;
import io.github.dimipaun.besh.api.Input;
import io.github.dimipaun.besh.api.Output;
import io.github.dimipaun.besh.api.Record;
import io.github.dimipaun.besh.spi.ContextPropagator;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/**
 * One virtual thread per stage, joined by {@link BoundedPipe}s so a slow consumer slows its producer. A
 * stage that finishes closes its input, so the producer's next {@code emit} returns false. Each stage's
 * Runnable goes through the {@link ContextPropagator} (D13). A stage that throws fails the run and cancels
 * the others (D14); a time limit, an outside cancel or an interrupt of the calling thread do the same and
 * interrupt every stage. A command that ignores both the interrupt and the flag is abandoned after a
 * grace period (its late output is dropped), so the caller waits at most that long; the abandoned
 * command's thread is not stopped and may keep running.
 * <p>
 * If two stages fail at the same time the run status is always 1, but only the first failure prints its
 * "command failed" text, so which text appears depends on timing.
 */
public final class VirtualThreadExecutor implements Executor {
    private static final long POLL_MS = 20;
    private static final long DEFAULT_GRACE_MS = 5_000;

    private final ContextPropagator propagator;
    private final int capacity;
    private final long graceMs;
    private final java.util.function.Function<Runnable, Thread> threadFactory;

    /** Creates an executor that carries no host thread state, with the default pipe capacity. */
    public VirtualThreadExecutor() {
        this(task -> task, BoundedPipe.DEFAULT_CAPACITY);
    }

    /**
     * Creates an executor.
     *
     * @param propagator carries host thread-bound state onto the thread of each stage
     * @param pipeCapacity the most records waiting between two stages
     */
    public VirtualThreadExecutor(ContextPropagator propagator, int pipeCapacity) {
        this(propagator, pipeCapacity, DEFAULT_GRACE_MS);
    }

    /** Package-private so tests can shorten the abandon grace. */
    VirtualThreadExecutor(ContextPropagator propagator, int pipeCapacity, long graceMs) {
        this(propagator, pipeCapacity, graceMs, Thread.ofVirtual().factory()::newThread); // the factory is thread-safe; one shared Builder is not
    }

    /** Package-private so tests can make a thread start fail. */
    VirtualThreadExecutor(ContextPropagator propagator, int pipeCapacity, long graceMs,
            java.util.function.Function<Runnable, Thread> threadFactory) {
        this.threadFactory = threadFactory;
        this.propagator = propagator;
        this.capacity = pipeCapacity;
        this.graceMs = graceMs;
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
        BoundedPipe[] pipes = new BoundedPipe[n - 1];
        PipeOutput[] outputs = new PipeOutput[n - 1];
        // together the pipes may queue half the budget; the other half is for what the stages keep and parse
        long byteCap = Math.max(1, stages.get(0).context().limits().maxVariableBytes() / (2L * Math.max(1, n - 1)));
        for (int i = 0; i < n - 1; i++) {
            pipes[i] = new BoundedPipe(capacity, stages.get(0).context(), byteCap); // charged to the first stage's context
            if (i > 0) {
                pipes[i - 1].downstream(pipes[i]);
            }
            outputs[i] = new PipeOutput(pipes[i], guarded, state);
        }
        int[] status = new int[n];
        boolean[] cut = new boolean[n];
        Thread[] threads = new Thread[n];
        CountDownLatch done = new CountDownLatch(n);
        for (int i = 0; i < n; i++) {
            int k = i;
            Input in = k == 0 ? Stages.StreamInput.EMPTY : new Stages.StreamInput(pipes[k - 1]::take);
            Output o = k == n - 1 ? guarded : outputs[k];
            boolean[] ran = new boolean[1];
            Runnable body = () -> {
                ran[0] = true;
                try {
                    status[k] = Stages.invoke(stages.get(k), in, o, state);
                    cut[k] = k < n - 1 ? outputs[k].cutShort : guarded.cutShort;
                } finally {
                    release(k, n, pipes, threads, state);
                }
            };
            Runnable wrapped = propagator.wrap(body);
            // The latch is counted here, outside the propagated Runnable, so a throwing propagator cannot hang the run.
            threads[k] = threadFactory.apply(() -> {
                try {
                    wrapped.run();
                } catch (Throwable t) {
                    if (!ran[0]) { // failed before the stage started; after it, the stage's own result stands
                        Stages.fail(t, guarded, state);
                        release(k, n, pipes, threads, state);
                    }
                } finally {
                    done.countDown();
                }
            });
        }
        int started = 0;
        try {
            for (; started < n; started++) {
                threads[started].start();
            }
        } catch (Throwable t) { // e.g. OutOfMemoryError: fail the run, stop the stages already running
            try {
                Stages.fail(t, guarded, state);
            } catch (Throwable ignored) { // a throwing host sink must not skip the abort and countdowns below; FAILED is already set
            }
            abort(pipes, threads, -1); // only makes the interrupt immediate; the stages also stop when the failed run closes its pipes
            for (int i = started; i < n; i++) {
                done.countDown(); // these never ran, so nothing else counts them
            }
        }
        boolean interrupted = false;
        boolean completed = false;
        try {
            while (!(completed = done.await(POLL_MS, TimeUnit.MILLISECONDS))) {
                if (state.cancelled()) {
                    abort(pipes, threads, -1);
                    break;
                }
            }
        } catch (InterruptedException e) {
            interrupted = true;
            state.cancel(RunState.Cause.EXTERNAL);
            abort(pipes, threads, -1);
        }
        // a run whose stages all ended keeps its computed status even if the deadline passes right after
        if (!completed && state.cancelled() || interrupted) {
            interrupted |= awaitGrace(done, graceMs);
        }
        guarded.close();
        int result = state.finish(out, status, cut, pipefail);
        if (interrupted) {
            Thread.currentThread().interrupt();
        }
        return result;
    }

    private static void release(int k, int n, BoundedPipe[] pipes, Thread[] threads, RunState state) {
        if (k > 0) {
            pipes[k - 1].closeConsumer();
        }
        if (k < n - 1) {
            pipes[k].closeProducer();
        }
        if (state.cause() == RunState.Cause.FAILED) {
            abort(pipes, threads, k);
        }
    }

    private static boolean awaitGrace(CountDownLatch done, long graceMs) {
        boolean interrupted = false;
        long end = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(graceMs);
        while (true) {
            try {
                done.await(Math.max(1, end - System.nanoTime()), TimeUnit.NANOSECONDS);
                return interrupted;
            } catch (InterruptedException e) {
                interrupted = true;
            }
        }
    }

    private static void abort(BoundedPipe[] pipes, Thread[] threads, int self) {
        for (BoundedPipe p : pipes) {
            p.abort();
        }
        for (int i = 0; i < threads.length; i++) {
            if (i != self) {
                threads[i].interrupt();
            }
        }
    }

    /** A stage's output into the next stage's pipe; remembers whether the consumer cut it short. */
    private static final class PipeOutput implements Output {
        private final BoundedPipe pipe;
        private final Output errors;
        private final RunState state;
        volatile boolean cutShort;

        PipeOutput(BoundedPipe pipe, Output errors, RunState state) {
            this.pipe = pipe;
            this.errors = errors;
            this.state = state;
        }

        @Override
        public boolean emit(Record r) {
            int put = pipe.put(r);
            if (put == BoundedPipe.OVER_BUDGET) { // fail the run, with the text once
                Stages.overBudget(errors, state);
                return false;
            }
            cutShort |= put != 0;
            return put == 0;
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
