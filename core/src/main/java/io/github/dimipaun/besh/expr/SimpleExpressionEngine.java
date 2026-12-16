package io.github.dimipaun.besh.expr;

import io.github.dimipaun.besh.api.ExpressionEngine;
import io.github.dimipaun.besh.api.Record;
import io.github.dimipaun.besh.spi.Limits;
import io.github.dimipaun.besh.util.RegexBudgetExceeded;
import io.github.dimipaun.besh.util.RegexGuard;
import io.github.dimipaun.besh.util.RegexSyntaxException;
import io.github.dimipaun.besh.util.SafeRegex;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.function.BooleanSupplier;

/**
 * The built-in filter expression language: fields, {@code == != < <= > >=}, {@code and or not}, parentheses,
 * {@code contains}, {@code matches} (a regex "find") and string, number, boolean and null literals.
 * {@code $name} and {@code $name.field} are resolved from the variables when compiling, so values are data and
 * never expression text. One engine is made per Context with that Context's limits and deadline.
 *
 * <p>Semantics: {@code matches} is a regex <em>find</em> (not a full match) in the RE2 dialect (linear time; no
 * backreferences, lookaround or possessive quantifiers; repeat counts up to 1000). Comparing values of different
 * types ({@code 1 < "a"}, a number with {@code matches}) yields false without error. String literals have no
 * escape for their own quote: use the other quote character. A pattern that is a literal or a {@code $variable}
 * is compiled once, at expression compile time; a field-valued pattern is compiled per row.
 *
 * <p>Errors, for the executor (T8) to map to clean failures; none carries a pattern or input value:
 * <ul>
 *   <li>{@link IllegalArgumentException} from {@link #compile}: bad expression, or bad constant regex, with a
 *       1-based column; also nesting deeper than {@value #MAX_DEPTH} or an expression longer than
 *       {@code Limits.maxScriptLength()}.
 *   <li>{@link ExpressionEvaluationException} from {@code Predicate.test}: deadline, cancellation, input over
 *       {@code Limits.maxRegexInputLength()}, a too-complex regex, or a bad field-valued pattern;
 *       {@link ExpressionEvaluationException#reason()} says which.
 * </ul>
 * The deadline must be a real instant (not null); cancellation defaults to never.
 */
public final class SimpleExpressionEngine implements ExpressionEngine {
    private final Limits limits;
    private final Instant deadline;
    private final BooleanSupplier cancelled;

    /** Longest allowed nesting of parentheses and {@code not}. */
    static final int MAX_DEPTH = 64;

    /** Field-valued patterns remembered per compiled {@code matches}. */
    static final int MAX_FIELD_PATTERNS = 16;

    /** Seam for tests to count compiles. */
    Function<String, SafeRegex> regexCompiler = p -> SafeRegex.compile(p, 0);

    public SimpleExpressionEngine(Limits limits, Instant deadline) {
        this(limits, deadline, () -> false);
    }

    public SimpleExpressionEngine(Limits limits, Instant deadline, BooleanSupplier cancelled) {
        this.limits = java.util.Objects.requireNonNull(limits, "limits");
        this.deadline = java.util.Objects.requireNonNull(deadline, "deadline");
        this.cancelled = java.util.Objects.requireNonNull(cancelled, "cancelled");
    }

    @Override
    public Predicate<Record> compile(String expression, Map<String, Object> variables) {
        java.util.Objects.requireNonNull(expression, "expression");
        java.util.Objects.requireNonNull(variables, "variables");
        if (expression.length() > limits.maxScriptLength()) {
            throw new IllegalArgumentException("Expression error at position 1: expression too long");
        }
        Function<Record, Object> root = new Parser(expression, variables).parse();
        return r -> root.apply(r) == Boolean.TRUE;
    }

    private record Tok(String kind, String text, int pos) {}

    private final class Parser {
        private final String src;
        private final Map<String, Object> vars;
        private final List<Tok> toks = new ArrayList<>();
        private int i;
        private int depth;

        Parser(String src, Map<String, Object> vars) {
            this.src = src;
            this.vars = vars;
        }

        // Never echo a string literal's text: it may be data.
        String unexpectedMsg(Tok t) {
            return t.kind().equals("str") ? "unexpected string literal" : "unexpected '" + t.text() + "'";
        }

        IllegalArgumentException err(int pos, String msg) {
            return new IllegalArgumentException("Expression error at position " + (pos + 1) + ": " + msg);
        }

        Function<Record, Object> parse() {
            lex();
            Function<Record, Object> f = or();
            if (peek() != null) {
                throw err(peek().pos(), unexpectedMsg(peek()));
            }
            return f;
        }

        // kinds: str, num, id, var, op, eof is represented by null from peek()
        void lex() {
            int n = src.length();
            for (int p = 0; p < n; ) {
                char c = src.charAt(p);
                if (Character.isWhitespace(c)) {
                    p++;
                } else if (c == '"' || c == '\'') {
                    int end = src.indexOf(c, p + 1);
                    if (end < 0) {
                        throw err(p, "unterminated string");
                    }
                    toks.add(new Tok("str", src.substring(p + 1, end), p));
                    p = end + 1;
                } else if (Character.isDigit(c) || (c == '-' && p + 1 < n && Character.isDigit(src.charAt(p + 1)))) {
                    int q = p + 1;
                    while (q < n && (Character.isDigit(src.charAt(q)) || src.charAt(q) == '.')) {
                        q++;
                    }
                    toks.add(new Tok("num", src.substring(p, q), p));
                    p = q;
                } else if (Character.isLetter(c) || c == '_' || c == '$') {
                    int q = p + 1;
                    while (q < n && (Character.isLetterOrDigit(src.charAt(q)) || "_.".indexOf(src.charAt(q)) >= 0)) {
                        q++;
                    }
                    String w = src.substring(p, q);
                    toks.add(new Tok(c == '$' ? "var" : "id", w, p));
                    p = q;
                } else if (src.startsWith("==", p) || src.startsWith("!=", p) || src.startsWith("<=", p)
                        || src.startsWith(">=", p)) {
                    toks.add(new Tok("op", src.substring(p, p + 2), p));
                    p += 2;
                } else if ("<>()".indexOf(c) >= 0) {
                    toks.add(new Tok("op", String.valueOf(c), p));
                    p++;
                } else {
                    throw err(p, "unexpected character '" + c + "'");
                }
            }
        }

        Tok peek() {
            return i < toks.size() ? toks.get(i) : null;
        }

        boolean at(String text) {
            Tok t = peek();
            return t != null && !t.kind().equals("str") && t.text().equals(text);
        }

        // Chains are flattened into lists so evaluation depth does not grow with `a or b or ...`.
        Function<Record, Object> or() {
            List<Function<Record, Object>> parts = new ArrayList<>();
            parts.add(and());
            while (at("or")) {
                i++;
                parts.add(and());
            }
            if (parts.size() == 1) {
                return parts.get(0);
            }
            return r -> {
                for (var f : parts) {
                    if (f.apply(r) == Boolean.TRUE) {
                        return true;
                    }
                }
                return false;
            };
        }

        Function<Record, Object> and() {
            List<Function<Record, Object>> parts = new ArrayList<>();
            parts.add(not());
            while (at("and")) {
                i++;
                parts.add(not());
            }
            if (parts.size() == 1) {
                return parts.get(0);
            }
            return r -> {
                for (var f : parts) {
                    if (f.apply(r) != Boolean.TRUE) {
                        return false;
                    }
                }
                return true;
            };
        }

        void enter(Tok t) {
            if (++depth > MAX_DEPTH) {
                throw err(t.pos(), "expression nested too deeply");
            }
        }

        Function<Record, Object> not() {
            if (at("not")) {
                enter(peek());
                i++;
                Function<Record, Object> a = not();
                depth--;
                return r -> a.apply(r) != Boolean.TRUE;
            }
            return comparison();
        }

        Function<Record, Object> comparison() {
            Function<Record, Object> l = operand();
            Tok t = peek();
            if (t == null || t.kind().equals("str")
                    || !List.of("==", "!=", "<", "<=", ">", ">=", "contains", "matches").contains(t.text())) {
                return l;
            }
            i++;
            String op = t.text();
            Tok rt = peek();
            Function<Record, Object> r = operand();
            if (op.equals("matches")) {
                if (rt.kind().equals("str") || rt.kind().equals("var")) { // constant pattern: compile once
                    Object pv = r.apply(null);
                    if (pv instanceof String ps) {
                        SafeRegex re;
                        try {
                            re = SafeRegex.compile(ps, 0);
                        } catch (RegexSyntaxException e) {
                            throw err(rt.pos(), "bad regex: " + e.getMessage());
                        }
                        return rec -> matches(l.apply(rec), re);
                    }
                }
                var memo = java.util.Collections.synchronizedMap(new java.util.LinkedHashMap<String, SafeRegex>(16, 0.75f, true) {
                    @Override
                    protected boolean removeEldestEntry(Map.Entry<String, SafeRegex> e) {
                        return size() > MAX_FIELD_PATTERNS;
                    }
                });
                return rec -> matches(l.apply(rec), r.apply(rec), memo);
            }
            return rec -> compare(op, l.apply(rec), r.apply(rec));
        }

        Function<Record, Object> operand() {
            Tok t = peek();
            if (t == null) {
                throw err(src.length(), "expected a value");
            }
            i++;
            switch (t.kind()) {
                case "str":
                    return r -> t.text();
                case "num":
                    try {
                        Number v = t.text().contains(".") ? (Number) Double.valueOf(t.text()) : (Number) Long.valueOf(t.text());
                        return r -> v;
                    } catch (NumberFormatException e) {
                        throw err(t.pos(), "bad number '" + t.text() + "'");
                    }
                case "var":
                    Object v = resolve(t);
                    return r -> v;
                case "id":
                    switch (t.text()) {
                        case "true": return r -> Boolean.TRUE;
                        case "false": return r -> Boolean.FALSE;
                        case "null": return r -> null;
                        default:
                            if (List.of("and", "or", "not", "contains", "matches").contains(t.text())) {
                                throw err(t.pos(), "unexpected '" + t.text() + "'");
                            }
                            String[] path = t.text().split("\\.", -1);
                            return r -> walk(r.fields(), path, 0);
                    }
                default: // op
                    if (t.text().equals("(")) {
                        enter(t);
                        Function<Record, Object> f = or();
                        if (!at(")")) {
                            throw err(peek() == null ? src.length() : peek().pos(), "expected ')'");
                        }
                        i++;
                        depth--;
                        return f;
                    }
                    throw err(t.pos(), "unexpected '" + t.text() + "'");
            }
        }

        Object resolve(Tok t) {
            String[] path = t.text().substring(1).split("\\.", -1);
            if (!vars.containsKey(path[0])) {
                throw err(t.pos(), "unknown variable '$" + path[0] + "'");
            }
            return walk(vars.get(path[0]), path, 1);
        }
    }

    private static Object walk(Object cur, String[] path, int from) {
        for (int k = from; k < path.length; k++) {
            if (!(cur instanceof Map<?, ?> m)) {
                return null;
            }
            cur = m.get(path[k]);
        }
        return cur;
    }

    private static Object compare(String op, Object a, Object b) {
        if (op.equals("contains")) {
            if (a instanceof String s && b instanceof String t) {
                return s.contains(t);
            }
            return a instanceof Collection<?> c && c.contains(b);
        }
        if (op.equals("==") || op.equals("!=")) {
            boolean eq = a instanceof Number x && b instanceof Number y ? x.doubleValue() == y.doubleValue()
                    : java.util.Objects.equals(a, b);
            return op.equals("==") == eq;
        }
        int c;
        if (a instanceof Number x && b instanceof Number y) {
            c = Double.compare(x.doubleValue(), y.doubleValue());
        } else if (a instanceof String x && b instanceof String y) {
            c = x.compareTo(y);
        } else {
            return false;
        }
        return switch (op) {
            case "<" -> c < 0;
            case "<=" -> c <= 0;
            case ">" -> c > 0;
            default -> c >= 0;
        };
    }

    private Object matches(Object input, Object pattern, Map<String, SafeRegex> memo) {
        if (!(input instanceof String) || !(pattern instanceof String p)) {
            return false;
        }
        try {
            SafeRegex re = memo.get(p); // synchronized map: the predicate is shared across threads
            if (re == null) {
                if (cancelled.getAsBoolean()) {
                    throw new ExpressionEvaluationException(ExpressionEvaluationException.Reason.CANCELLED, "cancelled", null);
                }
                if (!Instant.now().isBefore(deadline)) {
                    throw new ExpressionEvaluationException(ExpressionEvaluationException.Reason.DEADLINE, "deadline exceeded", null);
                }
                re = regexCompiler.apply(p);
                memo.put(p, re);
            }
            return matches(input, re);
        } catch (RegexSyntaxException e) {
            throw new ExpressionEvaluationException(ExpressionEvaluationException.Reason.BAD_PATTERN, "bad regex: " + e.getMessage(), e);
        }
    }

    private Object matches(Object input, SafeRegex re) {
        if (!(input instanceof String s)) {
            return false;
        }
        try {
            return RegexGuard.find(re, s, deadline, cancelled, limits.maxRegexInputLength());
        } catch (RegexBudgetExceeded e) {
            throw new ExpressionEvaluationException(switch (e.reason()) {
                case DEADLINE -> ExpressionEvaluationException.Reason.DEADLINE;
                case CANCELLED -> ExpressionEvaluationException.Reason.CANCELLED;
                case TOO_LONG -> ExpressionEvaluationException.Reason.TOO_LONG;
                case TOO_COMPLEX -> ExpressionEvaluationException.Reason.TOO_COMPLEX;
            }, e.getMessage(), e);
        }
    }
}
