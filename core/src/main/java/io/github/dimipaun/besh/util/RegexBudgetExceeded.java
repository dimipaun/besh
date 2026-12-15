package io.github.dimipaun.besh.util;

/**
 * Thrown from inside a regex match by {@link DeadlineCharSequence} or {@link RegexGuard} when the deadline passed, the
 * run was cancelled, the input was too long, or the regex overflowed the stack. The message never contains the input or the pattern.
 */
public final class RegexBudgetExceeded extends RuntimeException {
    private static final long serialVersionUID = 1L;

    /** Why the match was stopped. */
    public enum Reason {
        DEADLINE("deadline exceeded during pattern match"),
        CANCELLED("cancelled during pattern match"),
        TOO_COMPLEX("regex too complex for this input (stack overflow)"),
        TOO_LONG("input too long for pattern match");

        private final String message;

        Reason(String message) {
            this.message = message;
        }
    }

    private final Reason reason;

    RegexBudgetExceeded(Reason reason) {
        super(reason.message, null, false, false);
        this.reason = reason;
    }

    /** Why the match was stopped. */
    public Reason reason() {
        return reason;
    }

    /** True if the run was cancelled. */
    public boolean cancelled() {
        return reason == Reason.CANCELLED;
    }

    /** True if the deadline passed. */
    public boolean deadlineExceeded() {
        return reason == Reason.DEADLINE;
    }

    /** True if the input was longer than the allowed maximum. */
    public boolean tooLong() {
        return reason == Reason.TOO_LONG;
    }

    /** True if the pattern was refused as too complex: the regex engine overflowed the stack. */
    public boolean tooComplex() {
        return reason == Reason.TOO_COMPLEX;
    }
}
