package io.github.dimipaun.besh.lang.lex;

import io.github.dimipaun.besh.lang.ParseException;
import io.github.dimipaun.besh.lang.Position;
import io.github.dimipaun.besh.lang.Token;
import io.github.dimipaun.besh.lang.Token.Type;
import io.github.dimipaun.besh.spi.Limits;
import java.util.ArrayList;
import java.util.List;

/**
 * Turns script source into tokens with positions. Literals and substitutions are single tokens holding their raw
 * source; the parser reads inside them. Adjacent pieces of one argument (for example {@code a"b"$c}) are separate
 * tokens whose positions touch. Shortcut: a {@code #} inside {@code $(...)} is not treated as a comment, so a
 * comment holding an unbalanced paren inside a substitution is a lex error.
 */
public final class Lexer {
    private final int maxDepth;

    public Lexer(Limits limits) {
        this.maxDepth = limits.maxLiteralNestingDepth();
    }

    public List<Token> lex(String s) {
        return new Run(s).run();
    }

    private final class Run {
        private final String s;
        private final List<Token> out = new ArrayList<>();
        private int i;

        Run(String s) {
            this.s = s;
        }

        List<Token> run() {
            while (i < s.length()) {
                char c = s.charAt(i);
                if (c == '\\' && s.startsWith("\n", i + 1)) {
                    i += 2; // line continuation
                } else if (c == ' ' || c == '\t' || c == '\r') {
                    i++;
                } else if (c == '\n') {
                    add(Type.NEWLINE, i, i + 1);
                } else if (c == '#' && (i == 0 || isBreak(s.charAt(i - 1)))) {
                    int e = i;
                    while (e < s.length() && s.charAt(e) != '\n') {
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
                case '"' -> add(Type.DOUBLE_QUOTED, i, skipDouble(i, 0));
                case '$' -> dollar();
                case '[' -> add(Type.LIST_LITERAL, i, scan(i, 1));
                case '}' -> add(Type.BLOCK_CLOSE, i, i + 1);
                case '{' -> {
                    int j = i + 1;
                    while (j < s.length() && (s.charAt(j) == ' ' || s.charAt(j) == '\t' || s.charAt(j) == '\n' || s.charAt(j) == '\r')) {
                        j++;
                    }
                    boolean record = j < s.length() && (s.charAt(j) == '"' || s.charAt(j) == '\'');
                    if (record) {
                        add(Type.RECORD_LITERAL, i, scan(i, 1));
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
                add(Type.COMMAND_SUBSTITUTION, i, scan(i + 1, 1));
            } else if (n == '{') {
                add(Type.BRACED_VARIABLE, i, scan(i + 1, 1));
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

        /** Index after the bracket matching the opener at {@code from}; {@code depth} is the nesting of that opener. */
        private int scan(int from, int depth) {
            int at = from > 0 && s.charAt(from - 1) == '$' ? from - 1 : from; // errors point at the '$'
            if (depth > maxDepth) {
                throw new ParseException(pos(at), "literal nesting deeper than " + maxDepth);
            }
            int k = from + 1;
            while (k < s.length()) {
                char c = s.charAt(k);
                if (c == '\'') {
                    int e = s.indexOf('\'', k + 1);
                    if (e < 0) {
                        throw new ParseException(pos(k), "unterminated single quote");
                    }
                    k = e + 1;
                } else if (c == '"') {
                    k = skipDouble(k, depth);
                } else if (c == '(' || c == '{' || c == '[') {
                    k = scan(k, depth + 1);
                } else if (c == ')' || c == '}' || c == ']') {
                    return k + 1;
                } else {
                    k++;
                }
            }
            throw new ParseException(pos(at), "unterminated " + (s.charAt(from) == '(' ? "command substitution"
                    : s.charAt(from) == '[' ? "list literal" : s.charAt(from) == '{' ? "literal or expansion" : "expansion"));
        }

        /** Index after the double-quoted string opening at {@code from}; its {@code $(...)} counts toward nesting. */
        private int skipDouble(int from, int depth) {
            int k = from + 1;
            while (k < s.length()) {
                char c = s.charAt(k);
                if (c == '\\') {
                    k += 2;
                } else if (c == '"') {
                    return k + 1;
                } else if (c == '$' && k + 1 < s.length() && (s.charAt(k + 1) == '(' || s.charAt(k + 1) == '{')) {
                    k = scan(k + 1, depth + 1);
                } else {
                    k++;
                }
            }
            throw new ParseException(pos(from), "unterminated double quote");
        }

        private void add(Type t, int from, int to) {
            out.add(new Token(t, s.substring(from, to), pos(from)));
            i = to;
        }

        private Position pos(int off) {
            int line = 1;
            int col = 1;
            for (int k = 0; k < off; k++) {
                if (s.charAt(k) == '\n') {
                    line++;
                    col = 1;
                } else {
                    col++;
                }
            }
            return new Position(off, line, col);
        }
    }

    private static boolean isBreak(char c) {
        return c == ' ' || c == '\t' || c == '\r' || c == '\n' || c == '|' || c == ';' || c == '&' || c == '<' || c == '>';
    }

    private static boolean isWordEnd(char c) {
        return isBreak(c) || c == '\'' || c == '"' || c == '$';
    }
}
