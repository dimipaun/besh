package io.github.dimipaun.besh.api;

import java.util.List;

/** Runs the stages of one pipeline and connects them. */
public interface Executor {

    /**
     * Runs a pipeline to completion.
     *
     * @param stages the bound commands, first to last
     * @param ctx the context shared by all stages
     * @param out where the last stage's output goes
     * @param pipefail when true the status is the first non-zero status, otherwise the last stage's
     * @return the pipeline status; 124 when the execution time limit cancelled it
     */
    int execute(List<ShellCommand> stages, Context ctx, Output out, boolean pipefail);
}
