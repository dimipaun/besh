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
 * grace period (its late output is dropped), so the caller is never held forever.
 */
public final class VirtualThreadExecutor implements Executor {
    private static final long POLL_MS = 20;
    private static final long GRACE_MS = 5_000;

    private final ContextPropagator propagator;
    private final int capacity;

    public VirtualThreadExecutor() {
        this(task -> task, BoundedPipe.DEFAULT_CAPACITY);
    }

    public VirtualThreadExecutor(ContextPropagator propagator, int pipeCapacity) {
        this.propagator = propagator;
        this.capacity = pipeCapacity;
    }

    @Override
    public int execute(List<Stage> stages, Output out, boolean pipefail) {
        int n = stages.size();
        if (n == 0) {
            return 0;
        }
        RunState state = new RunState(stages);
        Stages.Guarded guarded = new Stages.Guarded(out, state);
        BoundedPipe[] pipes = new BoundedPipe[n - 1];
        PipeOutput[] outputs = new PipeOutput[n - 1];
        for (int i = 0; i < n - 1; i++) {
            pipes[i] = new BoundedPipe(capacity);
            outputs[i] = new PipeOutput(pipes[i], guarded);
        }
        int[] status = new int[n];
        boolean[] cut = new boolean[n];
        Thread[] threads = new Thread[n];
        CountDownLatch done = new CountDownLatch(n);
        for (int i = 0; i < n; i++) {
            int k = i;
            Input in = k == 0 ? Stages.StreamInput.EMPTY : new Stages.StreamInput(pipes[k - 1]::take);
            Output o = k == n - 1 ? guarded : outputs[k];
            Runnable body = () -> {
                try {
                    status[k] = Stages.invoke(stages.get(k), in, o, state);
                    cut[k] = k < n - 1 && outputs[k].cutShort;
                } finally {
                    if (k > 0) {
                        pipes[k - 1].closeConsumer();
                    }
                    if (k < n - 1) {
                        pipes[k].closeProducer();
                    }
                    if (state.cause() == RunState.Cause.FAILED) {
                        abort(pipes, threads, k);
                    }
                    done.countDown();
                }
            };
            threads[k] = Thread.ofVirtual().unstarted(propagator.wrap(body));
        }
        for (Thread t : threads) {
            t.start();
        }
        boolean interrupted = false;
        try {
            while (!done.await(POLL_MS, TimeUnit.MILLISECONDS)) {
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
        if (state.cancelled() || interrupted) {
            interrupted |= awaitGrace(done);
        }
        guarded.close();
        int result = state.finish(out, status, cut, pipefail);
        if (interrupted) {
            Thread.currentThread().interrupt();
        }
        return result;
    }

    private static boolean awaitGrace(CountDownLatch done) {
        boolean interrupted = false;
        long end = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(GRACE_MS);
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
        volatile boolean cutShort;

        PipeOutput(BoundedPipe pipe, Output errors) {
            this.pipe = pipe;
            this.errors = errors;
        }

        @Override
        public boolean emit(Record r) {
            boolean ok = pipe.put(r);
            cutShort |= !ok;
            return ok;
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
