package io.github.dimipaun.besh.expr;

import io.github.dimipaun.besh.api.ExpressionEngine;
import io.github.dimipaun.besh.api.Record;
import io.github.dimipaun.besh.spi.Limits;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.regex.Pattern;
import java.util.regex.PatternSyntaxException;

/**
 * The built-in filter expression language: fields, {@code == != < <= > >=}, {@code and or not}, parentheses,
 * {@code contains}, {@code matches} (a regex "find") and string, number, boolean and null literals.
 * {@code $name} and {@code $name.field} are resolved from the variables when compiling, so values are data and
 * never expression text. One engine is made per Context with that Context's limits and deadline.
 * Positions in error messages are 0-based offsets into the expression.
 */
public final class SimpleExpressionEngine implements ExpressionEngine {
    private final Limits limits;
    private final Instant deadline;

    public SimpleExpressionEngine(Limits limits, Instant deadline) {
        this.limits = limits;
        this.deadline = deadline;
    }

    @Override
    public Predicate<Record> compile(String expression, Map<String, Object> variables) {
        Function<Record, Object> root = new Parser(expression, variables).parse();
        return r -> root.apply(r) == Boolean.TRUE;
    }

    private record Tok(String kind, String text, int pos) {}

    private final class Parser {
        private final String src;
        private final Map<String, Object> vars;
        private final List<Tok> toks = new ArrayList<>();
        private int i;

        Parser(String src, Map<String, Object> vars) {
            this.src = src;
            this.vars = vars;
        }

        IllegalArgumentException err(int pos, String msg) {
            return new IllegalArgumentException("Expression error at position " + pos + ": " + msg);
        }

        Function<Record, Object> parse() {
            lex();
            Function<Record, Object> f = or();
            if (peek() != null) {
                throw err(peek().pos(), "unexpected '" + peek().text() + "'");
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

        Function<Record, Object> or() {
            Function<Record, Object> l = and();
            while (at("or")) {
                i++;
                Function<Record, Object> a = l, b = and();
                l = r -> a.apply(r) == Boolean.TRUE || b.apply(r) == Boolean.TRUE;
            }
            return l;
        }

        Function<Record, Object> and() {
            Function<Record, Object> l = not();
            while (at("and")) {
                i++;
                Function<Record, Object> a = l, b = not();
                l = r -> a.apply(r) == Boolean.TRUE && b.apply(r) == Boolean.TRUE;
            }
            return l;
        }

        Function<Record, Object> not() {
            if (at("not")) {
                i++;
                Function<Record, Object> a = not();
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
                if (rt.kind().equals("str")) { // a literal pattern is validated at compile time
                    try {
                        Pattern.compile(rt.text());
                    } catch (PatternSyntaxException e) {
                        throw err(rt.pos(), "bad regex: " + e.getDescription());
                    }
                }
                return rec -> matches(l.apply(rec), r.apply(rec));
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
                        Function<Record, Object> f = or();
                        if (!at(")")) {
                            throw err(peek() == null ? src.length() : peek().pos(), "expected ')'");
                        }
                        i++;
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

    private Object matches(Object input, Object pattern) {
        if (!(input instanceof String s) || !(pattern instanceof String p)) {
            return false;
        }
        if (s.length() > limits.maxRegexInputLength()) {
            throw new IllegalArgumentException(
                    "regex input is " + s.length() + " characters, over the limit of " + limits.maxRegexInputLength());
        }
        try {
            return Pattern.compile(p).matcher(new DeadlineCharSequence(s, deadline)).find();
        } catch (PatternSyntaxException e) {
            throw new IllegalArgumentException("bad regex: " + e.getDescription());
        }
    }
}
