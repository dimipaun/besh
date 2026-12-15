package io.github.dimipaun.besh.api;

import java.util.List;

/**
 * Runs the stages of one pipeline and connects them. Cancellation (time limit, interrupt, a sink that
 * wants no more) reaches the other stages by the executor wrapping each stage's {@link Context}, so
 * {@link Context#isCancelled()} turns true in every stage.
 */
public interface Executor {

    /**
     * One stage: a bound command and its own context (so {@link Context#rawArgs()} is this stage's).
     *
     * @param command the bound command
     * @param context the context for this stage
     */
    record Stage(ShellCommand command, Context context) {
    }

    /**
     * Runs a pipeline to completion.
     *
     * @param stages the stages, first to last
     * @param out where the last stage's output goes
     * @param pipefail when true the status is the first non-zero status, otherwise the last stage's
     * @return the pipeline status; 124 when the execution time limit cancelled it
     */
    int execute(List<Stage> stages, Output out, boolean pipefail);
}
