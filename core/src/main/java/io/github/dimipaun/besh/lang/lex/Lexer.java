package io.github.dimipaun.besh.lang.lex;

import io.github.dimipaun.besh.lang.ParseException;
import io.github.dimipaun.besh.lang.Position;
import io.github.dimipaun.besh.lang.Token;
import io.github.dimipaun.besh.lang.Token.Type;
import io.github.dimipaun.besh.spi.Limits;
import io.github.dimipaun.besh.util.LineEndReader;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;

/**
 * Turns script source into tokens with positions. Literals and substitutions are single tokens holding their raw
 * source; the parser reads inside them. Adjacent pieces of one argument (for example {@code a"b"$c}) are separate
 * tokens whose positions touch. Shortcut: a {@code #} inside {@code $(...)} is not treated as a comment, so a
 * comment holding an unbalanced paren inside a substitution is a lex error. Nesting is tracked with an explicit
 * stack, so depth never overflows the Java stack whatever the limit; bracket kinds must match ({@code [1)} is a lex
 * error). Columns count UTF-16 chars, so a non-BMP character takes two. Backslash-newline (or CRLF) continues a line.
 */
public final class Lexer {
    private final int maxDepth;
    private final int maxLength;

    public Lexer(Limits limits) {
        this.maxDepth = limits.maxLiteralNestingDepth();
        this.maxLength = limits.maxScriptLength();
    }

    public List<Token> lex(String s) {
        if (s.length() > maxLength) {
            throw new ParseException(new Position(0, 1, 1), "script longer than " + maxLength + " characters");
        }
        return new Run(s).run();
    }

    private final class Run {
        private final String s;
        private final List<Token> out = new ArrayList<>();
        private int i;
        private int posOff;
        private int line = 1;
        private int lineStart;

        Run(String s) {
            this.s = s;
        }

        List<Token> run() {
            while (i < s.length()) {
                char c = s.charAt(i);
                int eol = c == '\\' && i + 1 < s.length() ? LineEndReader.lengthAt(s, i + 1) : 0;
                if (eol > 0) {
                    i += 1 + eol; // line continuation
                } else if (isControl(c)) {
                    throw new ParseException(pos(i), "unexpected control character U+" + String.format("%04X", (int) c));
                } else if (c == ' ' || c == '\t') {
                    i++;
                } else if (LineEndReader.lengthAt(s, i) > 0) {
                    out.add(new Token(Type.NEWLINE, "\n", pos(i)));
                    i += LineEndReader.lengthAt(s, i);
                } else if (c == '#' && (i == 0 || isBreak(s.charAt(i - 1)))) {
                    int e = i;
                    while (e < s.length() && LineEndReader.lengthAt(s, e) == 0) {
                        e++;
                    }
                    add(Type.COMMENT, i, e);
                } else {
                    token(c);
                }
            }
            out.add(new Token(Type.EOF, "", pos(s.length())));
            return out;
        }

        private void token(char c) {
            int st = i;
            switch (c) {
                case '|' -> add(s.startsWith("||", i) ? Type.OR_IF : Type.PIPE, i, i + (s.startsWith("||", i) ? 2 : 1));
                case ';' -> add(Type.SEMICOLON, i, i + 1);
                case '<' -> add(Type.REDIRECT_IN, i, i + 1);
                case '>' -> add(s.startsWith(">>", i) ? Type.REDIRECT_APPEND : Type.REDIRECT_OUT, i, i + (s.startsWith(">>", i) ? 2 : 1));
                case '&' -> {
                    if (!s.startsWith("&&", i)) {
                        throw new ParseException(pos(i), "background jobs ('&') are not supported in v1");
                    }
                    add(Type.AND_IF, i, i + 2);
                }
                case '\'' -> {
                    int e = s.indexOf('\'', i + 1);
                    if (e < 0) {
                        throw new ParseException(pos(i), "unterminated single quote");
                    }
                    add(Type.SINGLE_QUOTED, i, e + 1);
                }
                case '"' -> add(Type.DOUBLE_QUOTED, i, group(i));
                case '$' -> dollar();
                case '[' -> add(Type.LIST_LITERAL, i, group(i));
                case '}' -> add(Type.BLOCK_CLOSE, i, i + 1);
                case '{' -> {
                    int j = i + 1;
                    while (j < s.length() && (s.charAt(j) == ' ' || s.charAt(j) == '\t' || s.charAt(j) == '\n' || s.charAt(j) == '\r')) {
                        j++;
                    }
                    boolean record = j < s.length() && (s.charAt(j) == '"' || s.charAt(j) == '\'');
                    if (record) {
                        add(Type.RECORD_LITERAL, i, group(i));
                    } else {
                        add(Type.BLOCK_OPEN, i, i + 1);
                    }
                }
                case '@' -> {
                    int e = i + 1;
                    while (e < s.length() && !isBreak(s.charAt(e))) {
                        e++;
                    }
                    add(Type.PATH, i, e);
                }
                default -> {
                    if (s.startsWith("...", i)) {
                        add(Type.SPREAD, i, i + 3);
                    } else {
                        int e = i + 1;
                        while (e < s.length() && !isWordEnd(s.charAt(e))) {
                            e++;
                        }
                        add(Type.WORD, i, e);
                    }
                }
            }
            assert i > st;
        }

        private void dollar() {
            char n = i + 1 < s.length() ? s.charAt(i + 1) : 0;
            if (n == '(') {
                add(Type.COMMAND_SUBSTITUTION, i, group(i + 1));
            } else if (n == '{') {
                add(Type.BRACED_VARIABLE, i, group(i + 1));
            } else if (n == '?') {
                add(Type.VARIABLE, i, i + 2);
            } else if (Character.isLetter(n) || n == '_') {
                int e = i + 1;
                while (true) {
                    while (e < s.length() && (Character.isLetterOrDigit(s.charAt(e)) || s.charAt(e) == '_')) {
                        e++;
                    }
                    boolean field = e + 1 < s.length() && s.charAt(e) == '.'
                            && (Character.isLetter(s.charAt(e + 1)) || s.charAt(e + 1) == '_');
                    if (!field) {
                        break;
                    }
                    e++;
                }
                add(Type.VARIABLE, i, e);
            } else {
                add(Type.WORD, i, i + 1);
            }
        }

        /**
         * Index after the group opened at {@code from} (one of {@code ( { [ "}). Iterative, with a stack of open
         * positions, so nesting depth never costs Java stack. Bracket kinds must match: {@code [1)} is a lex error.
         */
        private int group(int from) {
            ArrayDeque<Integer> open = new ArrayDeque<>();
            int brackets = 0;
            open.push(from);
            if (s.charAt(from) != '"' && ++brackets > maxDepth) {
                throw new ParseException(pos(at(from)), "literal nesting deeper than " + maxDepth);
            }
            int k = from + 1;
            while (!open.isEmpty()) {
                if (k >= s.length()) {
                    int o = open.peek();
                    char oc = s.charAt(o);
                    throw new ParseException(pos(oc == '"' ? o : at(o)), oc == '"' ? "unterminated double quote"
                            : "unterminated " + (oc == '(' ? "command substitution"
                            : oc == '[' ? "list literal" : o > 0 && s.charAt(o - 1) == '$' ? "expansion" : "literal or expansion"));
                }
                char c = s.charAt(k);
                boolean inQuote = s.charAt(open.peek()) == '"';
                if (inQuote && c == '\\') {
                    k += 2;
                } else if (inQuote && c == '"') {
                    open.pop();
                    k++;
                } else if (!inQuote && c == '\'') {
                    int e = s.indexOf('\'', k + 1);
                    if (e < 0) {
                        throw new ParseException(pos(k), "unterminated single quote");
                    }
                    k = e + 1;
                } else if (!inQuote && c == '"') {
                    open.push(k++);
                } else if (c == '(' || c == '{' || c == '[' ? !inQuote : inQuote && c == '$' && k + 1 < s.length()
                        && (s.charAt(k + 1) == '(' || s.charAt(k + 1) == '{')) {
                    if (c == '$') {
                        k++;
                    }
                    if (++brackets > maxDepth) {
                        throw new ParseException(pos(at(k)), "literal nesting deeper than " + maxDepth);
                    }
                    open.push(k++);
                } else if (!inQuote && (c == ')' || c == '}' || c == ']')) {
                    char want = switch (s.charAt(open.pop())) {
                        case '(' -> ')';
                        case '{' -> '}';
                        default -> ']';
                    };
                    if (c != want) {
                        throw new ParseException(pos(k), "mismatched '" + c + "', expected '" + want + "'");
                    }
                    brackets--;
                    k++;
                } else {
                    k++;
                }
            }
            return k;
        }

        /** Errors for a {@code $(} or {@code ${} point at the '$'. */
        private int at(int opener) {
            return s.charAt(opener) != '[' && opener > 0 && s.charAt(opener - 1) == '$' ? opener - 1 : opener;
        }

        private void add(Type t, int from, int to) {
            out.add(new Token(t, s.substring(from, to), pos(from)));
            i = to;
        }

        /** Amortised O(1) for the in-order calls tokens make; an earlier offset (errors only) rescans. */
        private Position pos(int off) {
            if (off < posOff) {
                posOff = 0;
                line = 1;
                lineStart = 0;
            }
            for (; posOff < off; posOff++) {
                if (LineEndReader.lengthAt(s, posOff) == 1) { // a CR of a CRLF counts at its LF
                    line++;
                    lineStart = posOff + 1;
                }
            }
            return new Position(off, line, off - lineStart + 1);
        }
    }

    private static boolean isBreak(char c) {
        return c == ' ' || c == '\t' || c == '\r' || c == '\n' || isControl(c) || c == '|' || c == ';' || c == '&' || c == '<' || c == '>';
    }

    /** Control characters other than tab, CR and LF are never valid outside quotes. */
    private static boolean isControl(char c) {
        return (c < 0x20 && c != '\t' && c != '\r' && c != '\n') || c == 0x7f;
    }

    private static boolean isWordEnd(char c) {
        return isBreak(c) || c == '\'' || c == '"' || c == '$';
    }
}
