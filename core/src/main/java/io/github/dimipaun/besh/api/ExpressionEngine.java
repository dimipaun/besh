package io.github.dimipaun.besh.api;

import java.util.Map;
import java.util.function.Predicate;

/**
 * Evaluates filter expressions such as {@code role == $owner.role}. {@code $name} and
 * {@code $name.field} are read from the variables. Values are never spliced into the expression text.
 * An implementation keeps {@code matches} bounded (F25): it limits the regex input length from
 * {@link Context#limits()} and checks {@link Context#deadline()} while matching, so a runaway pattern
 * stops when the deadline passes. The engine from {@link Context#expressions()} is bound to that context,
 * so those limits and that deadline are its own; {@link #compile} takes none.
 */
public interface ExpressionEngine {

    /**
     * Compiles an expression into a predicate over records.
     *
     * @param expression the expression text
     * @param variables the variables visible to it
     * @return the predicate
     * @throws IllegalArgumentException if the expression is malformed; the message names the position
     */
    Predicate<Record> compile(String expression, Map<String, Object> variables);
}
