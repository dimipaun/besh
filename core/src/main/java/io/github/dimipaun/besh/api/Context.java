package io.github.dimipaun.besh.api;

import io.github.dimipaun.besh.spi.Limits;
import java.time.Instant;
import java.util.List;
import java.util.Map;

/** What a running command may know about its caller and its surroundings. */
public interface Context {

    /**
     * Returns the authenticated user, as set by the Authenticator. Never taken from variables.
     *
     * @return the authenticated user, as set by the Authenticator. Never taken from variables
     */
    String user();

    /**
     * Returns the script variables (JSON values). They are data and never grant authority.
     *
     * @return the script variables (JSON values). They are data and never grant authority
     */
    Map<String, Object> variables();

    /**
     * Returns true once the pipeline has been cancelled; long-running commands should check it and stop.
     *
     * @return true once the pipeline has been cancelled; long-running commands should check it and stop
     */
    boolean isCancelled();

    /**
     * Returns the engine that evaluates filter expressions with {@code $name} variables. Its
     * {@code matches} is bounded by {@link #deadline()} and {@link #limits()} (F25).
     *
     * @return the engine that evaluates filter expressions with {@code $name} variables
     */
    ExpressionEngine expressions();

    /**
     * Returns the calling user's staged objects, the only files built-in commands may reach.
     * Convention (T9 implements it; commands never see the original path): the interpreter replaces an
     * {@code @path} argument with the name of a staged object holding that upload. Names are validated, so
     * {@code ./users.csv} is never itself a name. {@code > @path} writes to an interpreter-chosen valid name,
     * later delivered as a download through a {@code file} event ({@link ResultSink#file}).
     *
     * @return the calling user's staged objects, the only files built-in commands may reach
     */
    StagedObjects staged();

    /**
     * Returns the typed argument values of this stage's command: strings, numbers, booleans, records, lists
     * and {@link Block} handles. picocli binds strings; this gives the original values. A {@link Block}
     * binds to picocli as the fixed placeholder string {@code {block}} (T11); take its typed value from here.
     *
     * @return the typed values
     */
    List<Object> rawArgs();

    /**
     * Returns the configured limits, so built-ins can enforce buffered-row and regex-input bounds.
     *
     * @return the limits
     */
    Limits limits();

    /**
     * Returns the execution deadline; the run is cancelled after it.
     *
     * @return the deadline
     */
    Instant deadline();

    /**
     * Runs a block (an {@code each { ... }} body) once.
     *
     * @param block the block handle taken from {@link #rawArgs()}
     * @param bindings variables visible inside the block, for example the current record as {@code $it}
     * @param output where the block's output goes
     * @return the block's exit status
     */
    int runBlock(Block block, Map<String, Object> bindings, Output output);

    /**
     * Reserves {@code bytes} of the request's memory budget before the caller keeps rows beyond the current
     * one (sort, tail, group and the like) or queues them. A caller that gets false must stop and fail with its
     * fixed size-limit error; every successful charge is given back with {@link #release}. The default
     * always allows, so contexts that have no budget need not implement it.
     *
     * @param bytes the logical size to reserve
     * @return false when the budget would be exceeded (nothing was reserved)
     */
    default boolean charge(long bytes) {
        return true;
    }

    /**
     * Gives back what {@link #charge} reserved. Never throws; the engine ignores more than was charged.
     *
     * @param bytes the amount to give back
     */
    default void release(long bytes) {
    }

    /**
     * Records that a refusal of {@link #charge} is FINAL: the caller gives up instead of waiting for budget to free
     * up. The engine uses it to tell that a pipeline or capture was cut by the budget. Never throws; the default
     * does nothing.
     */
    default void refused() {
    }
}
