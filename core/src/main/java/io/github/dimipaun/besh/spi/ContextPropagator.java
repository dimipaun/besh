package io.github.dimipaun.besh.spi;

/** Carries host thread-bound state (logging context, security context) onto stage threads. */
public interface ContextPropagator {

    /**
     * Wraps a stage's work so it runs with the caller's state. Called on the request thread.
     *
     * @param task the stage's work
     * @return a runnable that sets up the state, runs the task and cleans up
     */
    Runnable wrap(Runnable task);
}
