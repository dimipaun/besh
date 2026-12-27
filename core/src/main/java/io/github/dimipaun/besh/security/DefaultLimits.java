package io.github.dimipaun.besh.security;

import io.github.dimipaun.besh.spi.Limits;
import java.time.Duration;
import java.time.Instant;

/**
 * Conservative values for every bound of {@link Limits}. Start from {@link #defaults()} or override any value through
 * {@link #builder()}; every value must be positive, the execution time must be addable to
 * the current instant, and per-user values must not exceed their totals.
 *
 * @param maxBodyBytes the largest request body, in bytes
 * @param maxHeaderCount the most request headers
 * @param maxScriptLength the longest script, in characters
 * @param maxVarNestingDepth the deepest nesting of a {@code Var} header value
 * @param maxLiteralNestingDepth the deepest nesting of record and list literals and substitutions
 * @param maxPipelineDepth the most stages in one pipeline
 * @param maxLoopIterations the most loop iterations of one run, all loops and {@code each} elements together
 * @param maxExecutionTime the longest a script may execute; see {@link Limits#maxExecutionTime()}
 * @param maxOutputBytes the most output bytes one response may carry
 * @param maxRegexInputLength the longest input a regex may match against
 * @param maxCaptureBytes the most bytes captured by one {@code $(...)}
 * @param maxVariableBytes the most bytes one variable may hold
 * @param maxBufferedRows the most rows sort, uniq, group and tail may buffer
 * @param maxStagedObjectBytes the largest single staged object, in bytes
 * @param maxStagedObjectsPerUser the most staged objects per user
 * @param maxStagedBytesPerUser the most staged bytes per user
 * @param maxConcurrentRequestsPerUser the most concurrent requests per user
 * @param maxConcurrentRequests the most concurrent requests in total
 */
public record DefaultLimits(long maxBodyBytes, int maxHeaderCount, int maxScriptLength, int maxVarNestingDepth,
        int maxLiteralNestingDepth, int maxPipelineDepth, long maxLoopIterations, Duration maxExecutionTime,
        long maxOutputBytes, int maxRegexInputLength, long maxCaptureBytes, long maxVariableBytes,
        int maxBufferedRows, long maxStagedObjectBytes, int maxStagedObjectsPerUser, long maxStagedBytesPerUser,
        int maxConcurrentRequestsPerUser, int maxConcurrentRequests) implements Limits {

    private static final long KIB = 1024;
    private static final long MIB = 1024 * KIB;

    /**
     * Validates that every limit is positive and cross-checks them: per-user concurrency must not exceed the
     * total, and the largest staged object must not exceed the per-user staged bytes. Callers comparing
     * deadlines must be overflow-safe and must not cast the {@code long} limits to {@code int}.
     */
    public DefaultLimits {
        positive("maxBodyBytes", maxBodyBytes);
        positive("maxHeaderCount", maxHeaderCount);
        positive("maxScriptLength", maxScriptLength);
        positive("maxVarNestingDepth", maxVarNestingDepth);
        positive("maxLiteralNestingDepth", maxLiteralNestingDepth);
        positive("maxPipelineDepth", maxPipelineDepth);
        positive("maxLoopIterations", maxLoopIterations);
        if (maxExecutionTime == null || maxExecutionTime.isZero() || maxExecutionTime.isNegative()) {
            throw new IllegalArgumentException("maxExecutionTime must be positive");
        }
        try { // deadline arithmetic (Instant.now().plus, toNanos) must not overflow later
            Instant.now().plus(maxExecutionTime);
            maxExecutionTime.toNanos();
        } catch (ArithmeticException | java.time.DateTimeException ex) {
            throw new IllegalArgumentException("maxExecutionTime is too large: " + maxExecutionTime, ex);
        }
        positive("maxOutputBytes", maxOutputBytes);
        positive("maxRegexInputLength", maxRegexInputLength);
        positive("maxCaptureBytes", maxCaptureBytes);
        positive("maxVariableBytes", maxVariableBytes);
        positive("maxBufferedRows", maxBufferedRows);
        positive("maxStagedObjectBytes", maxStagedObjectBytes);
        positive("maxStagedObjectsPerUser", maxStagedObjectsPerUser);
        positive("maxStagedBytesPerUser", maxStagedBytesPerUser);
        positive("maxConcurrentRequestsPerUser", maxConcurrentRequestsPerUser);
        positive("maxConcurrentRequests", maxConcurrentRequests);
        if (maxConcurrentRequestsPerUser > maxConcurrentRequests) {
            throw new IllegalArgumentException("maxConcurrentRequestsPerUser must not exceed maxConcurrentRequests");
        }
        if (maxStagedObjectBytes > maxStagedBytesPerUser) {
            throw new IllegalArgumentException("maxStagedObjectBytes must not exceed maxStagedBytesPerUser");
        }
    }

    private static void positive(String name, long value) {
        if (value <= 0) {
            throw new IllegalArgumentException(name + " must be positive, was " + value);
        }
    }

    /**
     * Returns the conservative defaults.
     *
     * @return the defaults
     */
    public static DefaultLimits defaults() {
        return builder().build();
    }

    /**
     * Returns a builder preloaded with the defaults.
     *
     * @return the builder
     */
    public static Builder builder() {
        return new Builder();
    }

    /** Builds a {@link DefaultLimits}, starting from the conservative defaults. */
    public static final class Builder {
        private long maxBodyBytes = MIB;
        private int maxHeaderCount = 64;
        private int maxScriptLength = 64 * 1024;
        private int maxVarNestingDepth = 16;
        private int maxLiteralNestingDepth = 32;
        private int maxPipelineDepth = 32;
        private long maxLoopIterations = 10_000;
        private Duration maxExecutionTime = Duration.ofSeconds(30);
        private long maxOutputBytes = 10 * MIB;
        private int maxRegexInputLength = 10_000;
        private long maxCaptureBytes = MIB;
        private long maxVariableBytes = MIB;
        private int maxBufferedRows = 10_000;
        private long maxStagedObjectBytes = 10 * MIB;
        private int maxStagedObjectsPerUser = 20;
        private long maxStagedBytesPerUser = 50 * MIB;
        private int maxConcurrentRequestsPerUser = 4;
        private int maxConcurrentRequests = 64;

        private Builder() {
        }

        /**
         * Sets the largest request body, in bytes.
         *
         * @param v the value
         * @return this
         */
        public Builder maxBodyBytes(long v) {
            maxBodyBytes = v;
            return this;
        }

        /**
         * Sets the most request headers.
         *
         * @param v the value
         * @return this
         */
        public Builder maxHeaderCount(int v) {
            maxHeaderCount = v;
            return this;
        }

        /**
         * Sets the longest script, in characters.
         *
         * @param v the value
         * @return this
         */
        public Builder maxScriptLength(int v) {
            maxScriptLength = v;
            return this;
        }

        /**
         * Sets the deepest {@code Var} value nesting.
         *
         * @param v the value
         * @return this
         */
        public Builder maxVarNestingDepth(int v) {
            maxVarNestingDepth = v;
            return this;
        }

        /**
         * Sets the deepest literal and substitution nesting.
         *
         * @param v the value
         * @return this
         */
        public Builder maxLiteralNestingDepth(int v) {
            maxLiteralNestingDepth = v;
            return this;
        }

        /**
         * Sets the most stages in one pipeline.
         *
         * @param v the value
         * @return this
         */
        public Builder maxPipelineDepth(int v) {
            maxPipelineDepth = v;
            return this;
        }

        /**
         * Sets the most loop iterations of one run, all loops and {@code each} elements together.
         *
         * @param v the value
         * @return this
         */
        public Builder maxLoopIterations(long v) {
            maxLoopIterations = v;
            return this;
        }

        /**
         * Sets the longest a script may execute; see {@link Limits#maxExecutionTime()}.
         *
         * @param v the value
         * @return this
         */
        public Builder maxExecutionTime(Duration v) {
            maxExecutionTime = v;
            return this;
        }

        /**
         * Sets the most output bytes per response.
         *
         * @param v the value
         * @return this
         */
        public Builder maxOutputBytes(long v) {
            maxOutputBytes = v;
            return this;
        }

        /**
         * Sets the longest regex input.
         *
         * @param v the value
         * @return this
         */
        public Builder maxRegexInputLength(int v) {
            maxRegexInputLength = v;
            return this;
        }

        /**
         * Sets the most bytes one {@code $(...)} may capture.
         *
         * @param v the value
         * @return this
         */
        public Builder maxCaptureBytes(long v) {
            maxCaptureBytes = v;
            return this;
        }

        /**
         * Sets the most bytes one variable may hold.
         *
         * @param v the value
         * @return this
         */
        public Builder maxVariableBytes(long v) {
            maxVariableBytes = v;
            return this;
        }

        /**
         * Sets the most rows the buffering filters may hold.
         *
         * @param v the value
         * @return this
         */
        public Builder maxBufferedRows(int v) {
            maxBufferedRows = v;
            return this;
        }

        /**
         * Sets the largest single staged object, in bytes.
         *
         * @param v the value
         * @return this
         */
        public Builder maxStagedObjectBytes(long v) {
            maxStagedObjectBytes = v;
            return this;
        }

        /**
         * Sets the most staged objects per user.
         *
         * @param v the value
         * @return this
         */
        public Builder maxStagedObjectsPerUser(int v) {
            maxStagedObjectsPerUser = v;
            return this;
        }

        /**
         * Sets the most staged bytes per user.
         *
         * @param v the value
         * @return this
         */
        public Builder maxStagedBytesPerUser(long v) {
            maxStagedBytesPerUser = v;
            return this;
        }

        /**
         * Sets the most concurrent requests per user.
         *
         * @param v the value
         * @return this
         */
        public Builder maxConcurrentRequestsPerUser(int v) {
            maxConcurrentRequestsPerUser = v;
            return this;
        }

        /**
         * Sets the most concurrent requests in total.
         *
         * @param v the value
         * @return this
         */
        public Builder maxConcurrentRequests(int v) {
            maxConcurrentRequests = v;
            return this;
        }

        /**
         * Builds the limits.
         *
         * <p>Applies the same cross-checks as the constructor (per-user values must not exceed their totals).
         * Callers comparing deadlines must be overflow-safe and must not cast {@code long} limits to {@code int}.
         *
         * @return the limits
         * @throws IllegalArgumentException if any value is not positive or a cross-check fails
         */
        public DefaultLimits build() {
            return new DefaultLimits(maxBodyBytes, maxHeaderCount, maxScriptLength, maxVarNestingDepth,
                    maxLiteralNestingDepth, maxPipelineDepth, maxLoopIterations, maxExecutionTime, maxOutputBytes,
                    maxRegexInputLength, maxCaptureBytes, maxVariableBytes, maxBufferedRows, maxStagedObjectBytes,
                    maxStagedObjectsPerUser, maxStagedBytesPerUser, maxConcurrentRequestsPerUser,
                    maxConcurrentRequests);
        }
    }
}
