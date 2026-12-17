package io.github.dimipaun.besh.lang.parse;

import io.github.dimipaun.besh.util.LineEndReader;
import io.github.dimipaun.besh.lang.Token;
import io.github.dimipaun.besh.lang.ast.Node.*;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

/**
 * Word parts: what one non-operator token, or one piece of a double-quoted string, means. Offsets named {@code abs}
 * are the script offset of {@code s.charAt(0)}.
 */
final class Words {
    private static final Pattern SIMPLE = Pattern.compile("[A-Za-z_][A-Za-z0-9_]*(\\.[A-Za-z_][A-Za-z0-9_]*)*|\\?");
    private final Ctx ctx;
    private final Literals literals;

    Words(Ctx ctx) {
        this.ctx = ctx;
        this.literals = new Literals(ctx, this);
    }

    /** The part for a token other than a spread; {@code base} is the script offset of the token stream's text. */
    WordPart part(Token t, int base) {
        int abs = base + t.position().offset();
        String s = t.text();
        return switch (t.type()) {
            case WORD -> {
                noBacktick(s, abs);
                yield new Literal(s, ctx.at(abs));
            }
            case SINGLE_QUOTED -> new SingleQuoted(s.substring(1, s.length() - 1), ctx.at(abs));
            case DOUBLE_QUOTED -> {
                List<WordPart> parts = new ArrayList<>();
                dq(s, 1, abs, false, parts);
                yield new DoubleQuoted(parts, ctx.at(abs));
            }
            case VARIABLE -> variable(s, 1, abs);
            case BRACED_VARIABLE -> braced(s, abs);
            case COMMAND_SUBSTITUTION -> substitution(s, 0, abs);
            case PATH -> path(s, abs);
            case RECORD_LITERAL, LIST_LITERAL -> literals.parse(s, abs);
            default -> throw ctx.error(abs, "unexpected '" + Ctx.clip(s) + "'");
        };
    }

    private void noBacktick(String s, int abs) {
        int b = s.indexOf('`');
        if (b >= 0) {
            throw ctx.error(abs + b, "backticks are not supported in v1; use $(...)");
        }
    }

    /** End of a variable name starting at {@code i}, or -1 when no name starts there. */
    static int varEnd(String s, int i) {
        if (i >= s.length()) {
            return -1;
        }
        char n = s.charAt(i);
        if (n == '?') {
            return i + 1;
        }
        if (!(Character.isLetter(n) || n == '_')) {
            return -1;
        }
        int e = i + 1;
        while (true) {
            while (e < s.length() && (Character.isLetterOrDigit(s.charAt(e)) || s.charAt(e) == '_')) {
                e++;
            }
            if (e + 1 < s.length() && s.charAt(e) == '.' && (Character.isLetter(s.charAt(e + 1)) || s.charAt(e + 1) == '_')) {
                e++;
            } else {
                return e;
            }
        }
    }

    /** {@code $name.field}: {@code i} is the index just after the '$'. */
    Variable variable(String s, int i, int abs) {
        String[] seg = s.substring(i, varEnd(s, i)).split("\\.");
        return new Variable(seg[0], List.of(seg).subList(1, seg.length), ctx.at(abs + i - 1));
    }

    /** {@code ${name}} or {@code ${name.field}} only: a leaf the planner never looks into (F5, T7). */
    BracedVariable braced(String s, int abs) {
        String expr = s.substring(2, s.length() - 1);
        if (!SIMPLE.matcher(expr).matches()) {
            String why = expr.contains("[") ? "bash arrays are not supported in v1 (use a list and ...)"
                    : expr.contains("$") || expr.contains("`") || expr.contains("(")
                            ? "nested expansion is not allowed inside ${...}"
                            : "this ${...} form is not supported in v1; only ${name} and ${name.field}";
            throw ctx.error(abs, why);
        }
        return new BracedVariable(expr, ctx.at(abs));
    }

    /** {@code $(...)} at {@code s[i]}: the body is lexed and parsed as a script, one nesting level deeper. */
    CommandSubstitution substitution(String s, int i, int abs) {
        int end = Ctx.groupEnd(s, i + 1);
        if (end < 0) {
            throw ctx.error(abs + i, "unterminated command substitution");
        }
        ctx.enter(abs + i);
        try {
            int bodyAbs = abs + i + 2;
            Script body = new Statements(ctx, ctx.lex(s.substring(i + 2, end - 1), bodyAbs), bodyAbs).script();
            return new CommandSubstitution(body, ctx.at(abs + i));
        } finally {
            ctx.exit();
        }
    }

    private PathRef path(String s, int abs) {
        String p = s.substring(1);
        if (p.isEmpty()) {
            throw ctx.error(abs, "expected a path after '@'");
        }
        if (p.chars().anyMatch(c -> "$`'\"".indexOf(c) >= 0)) {
            throw ctx.error(abs, "the path after '@' must be literal; expansions and quotes are not allowed");
        }
        return new PathRef(p, ctx.at(abs));
    }

    /**
     * Parses the inside of a double-quoted string that starts at {@code s[i]} (just after the opening quote) and
     * returns the index of the closing quote. {@code json} selects JSON escapes (record literals); otherwise only
     * {@code \" \\ \$} and backtick are escapes, as in sh.
     */
    int dq(String s, int i, int abs, boolean json, List<WordPart> out) {
        StringBuilder sb = new StringBuilder();
        int start = abs + i - 1;
        int chunk = -1;
        while (true) {
            if (i >= s.length()) {
                throw ctx.error(start, "unterminated double quote");
            }
            char c = s.charAt(i);
            int before = i;
            if (c == '"') {
                flush(sb, chunk, out);
                return i;
            } else if (c == '`') {
                throw ctx.error(abs + i, "backticks are not supported in v1; use $(...)");
            } else if (c == '$' && i + 1 < s.length() && (s.charAt(i + 1) == '(' || s.charAt(i + 1) == '{')) {
                flush(sb, chunk, out);
                sb.setLength(0);
                int e = Ctx.groupEnd(s, i + 1);
                if (e < 0) {
                    throw ctx.error(abs + i, "unterminated expansion");
                }
                out.add(s.charAt(i + 1) == '(' ? substitution(s, i, abs) : braced(s.substring(i, e), abs + i));
                i = e;
                chunk = -1;
                continue;
            } else if (c == '$' && varEnd(s, i + 1) > 0) {
                flush(sb, chunk, out);
                out.add(variable(s, i + 1, abs));
                i = varEnd(s, i + 1);
                chunk = -1;
                continue;
            } else if (c == '\\') {
                i = escape(s, i, abs, json, sb);
            } else {
                sb.append(c);
                i++;
            }
            if (chunk < 0) {
                chunk = abs + before;
            }
        }
    }

    private void flush(StringBuilder sb, int chunk, List<WordPart> out) {
        if (sb.length() > 0) {
            out.add(new Literal(sb.toString(), ctx.at(chunk)));
            sb.setLength(0);
        }
    }

    /** Handles the backslash at {@code s[i]}; returns the next index. */
    private int escape(String s, int i, int abs, boolean json, StringBuilder sb) {
        if (i + 1 >= s.length()) {
            throw ctx.error(abs + i, "unterminated double quote");
        }
        char n = s.charAt(i + 1);
        if (!json) {
            int eol = LineEndReader.lengthAt(s, i + 1);
            if (eol > 0) { // LF, CRLF and a lone CR all continue the line
                return i + 1 + eol;
            }
            if (n == '"' || n == '\\' || n == '$' || n == '`') {
                sb.append(n);
                return i + 2;
            }
            sb.append('\\');
            return i + 1;
        }
        int k = "\"\\/$".indexOf(n);
        if (k >= 0) {
            sb.append(n);
            return i + 2;
        }
        int e = "bfnrt".indexOf(n);
        if (e >= 0) {
            sb.append("\b\f\n\r\t".charAt(e));
            return i + 2;
        }
        if (n == 'u' && i + 6 <= s.length() && s.substring(i + 2, i + 6).matches("[0-9a-fA-F]{4}")) {
            sb.append((char) Integer.parseInt(s.substring(i + 2, i + 6), 16));
            return i + 6;
        }
        throw ctx.error(abs + i, "invalid escape '\\" + n + "' in string");
    }
}
