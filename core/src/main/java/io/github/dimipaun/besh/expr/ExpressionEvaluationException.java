package io.github.dimipaun.besh.expr;

/**
 * Thrown by a compiled predicate when a row cannot be evaluated within its budget: deadline, cancellation, input
 * over the regex limit, a too-complex regex or a bad field-valued pattern. The message never contains the pattern or
 * the input. The executor maps it to a clean failure.
 */
public final class ExpressionEvaluationException extends RuntimeException {
    private static final long serialVersionUID = 1L;

    ExpressionEvaluationException(String message, Throwable cause) {
        super(message, cause);
    }
}
