package io.github.dimipaun.besh.spi;

import java.time.Duration;

/**
 * Bounds on untrusted input and on work done. Reaching a limit other than {@link #maxExecutionTime} gives an error,
 * apart from two fallbacks that docs/embedding.md names. The limits on the body, the headers, the output and concurrent
 * requests are applied by {@code besh-http}, those on staged objects by the {@link FileStager}.
 */
public interface Limits {

    /**
     * Returns the largest request body, in bytes.
     *
     * @return the largest request body, in bytes
     */
    long maxBodyBytes();

    /**
     * Returns the most request headers.
     *
     * @return the most request headers
     */
    int maxHeaderCount();

    /**
     * Returns the longest script, in characters.
     *
     * @return the longest script, in characters
     */
    int maxScriptLength();

    /**
     * Returns the deepest nesting of a {@code Var} header value.
     *
     * @return the deepest nesting of a {@code Var} header value
     */
    int maxVarNestingDepth();

    /**
     * Returns the deepest nesting of record and list literals and substitutions.
     *
     * @return the deepest nesting of record and list literals and substitutions
     */
    int maxLiteralNestingDepth();

    /**
     * Returns the most stages in one pipeline.
     *
     * @return the most stages in one pipeline
     */
    int maxPipelineDepth();

    /**
     * Returns the most loop iterations of one run, all loops and {@code each} elements together.
     *
     * @return the most loop iterations of one run
     */
    long maxLoopIterations();

    /**
     * Returns the longest a script may execute. Planning it gets the same time again, and one HTTP request plans
     * twice, so it may take up to three times as long.
     *
     * <p>The limit is checked between commands, and when a command emits or asks {@code isCancelled()}. A command
     * that does neither runs past it under the default {@code SyncExecutor}; {@code VirtualThreadExecutor} interrupts
     * it. The limit does not interrupt a converter, a setter or an {@link Authorizer} that hangs, while planning or
     * just before a command, except inside a block under {@code VirtualThreadExecutor}. Cancelling the request does:
     * interrupting the calling thread, or during the run {@code ResultSink.cancelled()}.
     *
     * @return the longest a script may execute
     */
    Duration maxExecutionTime();

    /**
     * Returns the most output bytes one response may carry.
     *
     * @return the most output bytes one response may carry
     */
    long maxOutputBytes();

    /**
     * Returns the longest input a regex may match against.
     *
     * @return the longest input a regex may match against
     */
    int maxRegexInputLength();

    /**
     * Returns the most bytes captured by one {@code $(...)}.
     *
     * @return the most bytes captured by one {@code $(...)}
     */
    long maxCaptureBytes();

    /**
     * Returns the most bytes one variable may hold.
     *
     * @return the most bytes one variable may hold
     */
    long maxVariableBytes();

    /**
     * Returns the most rows sort, uniq, group and tail may buffer.
     *
     * @return the most rows sort, uniq, group and tail may buffer
     */
    int maxBufferedRows();

    /**
     * Returns the largest single staged object, in bytes.
     *
     * @return the largest single staged object, in bytes
     */
    long maxStagedObjectBytes();

    /**
     * Returns the most staged objects per user.
     *
     * @return the most staged objects per user
     */
    int maxStagedObjectsPerUser();

    /**
     * Returns the most staged bytes per user.
     *
     * @return the most staged bytes per user
     */
    long maxStagedBytesPerUser();

    /**
     * Returns the most concurrent requests per user.
     *
     * @return the most concurrent requests per user
     */
    int maxConcurrentRequestsPerUser();

    /**
     * Returns the most concurrent requests in total.
     *
     * @return the most concurrent requests in total
     */
    int maxConcurrentRequests();
}
