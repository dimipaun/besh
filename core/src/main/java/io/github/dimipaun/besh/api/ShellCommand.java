package io.github.dimipaun.besh.api;

/**
 * A command: a picocli-annotated class that implements one method. Options are bound by picocli
 * before {@link #run}. Declare what it reads and writes with {@link Accepts} and {@link Emits}.
 */
public interface ShellCommand {

    /**
     * Runs the command.
     *
     * @param in the incoming stream; empty for a command at the head of a pipeline
     * @param out where to send records, text and errors
     * @param ctx the authenticated user, variables and cancellation
     * @return the exit status; 0 is success
     */
    int run(Input in, Output out, Context ctx);
}
