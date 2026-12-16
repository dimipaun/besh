package io.github.dimipaun.besh.expr;

/**
 * Thrown by a compiled predicate when a row cannot be evaluated within its budget: deadline, cancellation, input
 * over the regex limit, a too-complex regex or a bad field-valued pattern. The message never contains the pattern or
 * the input. Callers branch on {@link #reason()}, never on the message or cause. The executor maps it to a clean
 * failure.
 */
public final class ExpressionEvaluationException extends RuntimeException {
    private static final long serialVersionUID = 1L;

    /** Why the row could not be evaluated. */
    public enum Reason { DEADLINE, CANCELLED, TOO_LONG, TOO_COMPLEX, BAD_PATTERN }

    private final Reason reason;

    ExpressionEvaluationException(Reason reason, String message, Throwable cause) {
        super(message, cause);
        this.reason = reason;
    }

    /** Builds a failure with the given reason and message, without a cause (for engines other than the built-in one). */
    public static ExpressionEvaluationException of(Reason reason, String message) {
        return new ExpressionEvaluationException(reason, message, null);
    }

    /** Why the row could not be evaluated. */
    public Reason reason() {
        return reason;
    }
}
