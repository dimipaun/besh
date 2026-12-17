package io.github.dimipaun.besh.lang.parse;

import io.github.dimipaun.besh.lang.ParseException;
import io.github.dimipaun.besh.lang.Position;
import io.github.dimipaun.besh.lang.Token;
import io.github.dimipaun.besh.lang.lex.Lexer;
import io.github.dimipaun.besh.spi.Limits;
import io.github.dimipaun.besh.util.LineEndReader;
import java.util.ArrayDeque;
import java.util.Arrays;
import java.util.List;

/** State of one parse: positions in the whole script, the nesting budget, and re-lexing of embedded text. */
final class Ctx {
    /** Hard ceiling on nesting, whatever the Limits say: each level costs a few dozen stack frames. */
    static final int MAX_DEPTH = 64;
    /** Longest {@code &&}/{@code ||}/{@code elif} chain: it builds a left-deep tree that consumers recurse over. */
    static final int MAX_CHAIN = 64;

    private final Limits limits;
    private final String source;
    private final int[] lineStarts;
    private final int maxDepth;
    private int depth;
    final Words words = new Words(this);

    Ctx(Limits limits, String source) {
        this.limits = limits;
        this.source = source;
        this.maxDepth = Math.min(limits.maxLiteralNestingDepth(), MAX_DEPTH);
        int[] starts = new int[16];
        int n = 1;
        for (int i = 0; i < source.length(); i++) {
            if (LineEndReader.lengthAt(source, i) == 1) { // a CR of a CRLF counts at its LF
                if (n == starts.length) {
                    starts = Arrays.copyOf(starts, n * 2);
                }
                starts[n++] = i + 1;
            }
        }
        this.lineStarts = Arrays.copyOf(starts, n);
    }

    String source() {
        return source;
    }

    /** The 1-based position of an offset in the whole script. */
    Position at(int offset) {
        int k = Arrays.binarySearch(lineStarts, offset);
        int line = k >= 0 ? k : -k - 2;
        return new Position(offset, line + 1, offset - lineStarts[line] + 1);
    }

    ParseException error(int offset, String message) {
        return new ParseException(at(offset), message);
    }

    void enter(int offset) {
        if (++depth > maxDepth) {
            throw error(offset, "nesting deeper than " + maxDepth);
        }
    }

    void exit() {
        depth--;
    }

    /** Lexes text embedded at {@code base} in the script; lexer errors are moved to script positions. */
    List<Token> lex(String text, int base) {
        try {
            return new Lexer(limits).lex(text);
        } catch (ParseException e) {
            String m = e.getMessage();
            throw error(base + e.position().offset(), m.substring(0, m.lastIndexOf(" at ")));
        } catch (RuntimeException e) {
            // the parser promises ParseException only, whatever a lexer bug throws
            throw error(base, "internal parser error");
        }
    }

    /** Token text echoed in a message: at most 40 chars, so a huge token cannot make a huge message. */
    static String clip(String s) {
        return s.length() <= 40 ? s : s.substring(0, 40) + "…";
    }

    /** Index after the group opened at {@code open} ({@code ( {}), or -1 when it never closes. Iterative. */
    static int groupEnd(String s, int open) {
        ArrayDeque<Character> st = new ArrayDeque<>();
        st.push(s.charAt(open));
        int k = open + 1;
        while (!st.isEmpty() && k < s.length()) {
            char c = s.charAt(k);
            if (st.peek() == '"') {
                if (c == '\\') {
                    k += 2;
                } else if (c == '"') {
                    st.pop();
                    k++;
                } else if (c == '$' && k + 1 < s.length() && (s.charAt(k + 1) == '(' || s.charAt(k + 1) == '{')) {
                    st.push(s.charAt(k + 1));
                    k += 2;
                } else {
                    k++;
                }
            } else if (c == '\'') {
                int e = s.indexOf('\'', k + 1);
                k = e < 0 ? s.length() : e + 1;
            } else if (c == '"' || c == '(' || c == '{' || c == '[') {
                st.push(c);
                k++;
            } else {
                if (c == ')' || c == '}' || c == ']') {
                    st.pop();
                }
                k++;
            }
        }
        return st.isEmpty() ? k : -1;
    }
}
