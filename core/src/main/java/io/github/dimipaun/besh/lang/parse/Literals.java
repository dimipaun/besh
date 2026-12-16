package io.github.dimipaun.besh.lang.parse;

import io.github.dimipaun.besh.lang.ast.Node.*;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

/** Record and list literals. A malformed literal fails here, with the column of the offending character (F37). */
final class Literals {
    private static final Pattern NUMBER = Pattern.compile("-?(0|[1-9][0-9]*)(\\.[0-9]+)?([eE][+-]?[0-9]+)?");
    private final Ctx ctx;
    private final Words words;

    Literals(Ctx ctx, Words words) {
        this.ctx = ctx;
        this.words = words;
    }

    /** {@code s} is the whole literal token ({@code {...}} or {@code [...]}) found at script offset {@code abs}. */
    WordPart parse(String s, int abs) {
        Cursor c = new Cursor(s, abs);
        return s.charAt(0) == '{' ? c.record() : c.list();
    }

    private final class Cursor {
        private final String s;
        private final int abs;
        private int i;

        Cursor(String s, int abs) {
            this.s = s;
            this.abs = abs;
        }

        private char peek() {
            return i < s.length() ? s.charAt(i) : 0;
        }

        private void ws() {
            while (i < s.length() && " \t\r\n".indexOf(s.charAt(i)) >= 0) {
                i++;
            }
        }

        private io.github.dimipaun.besh.lang.Position pos(int at) {
            return ctx.at(abs + at);
        }

        private boolean endOfValue() {
            char c = peek();
            return i >= s.length() || c == ',' || c == '}' || c == ']';
        }

        WordPart record() {
            int st = i;
            ctx.enter(abs + st);
            try {
                i++;
                List<Entry> entries = new ArrayList<>();
                ws();
                if (peek() == '}') {
                    i++;
                    return new RecordLiteral(entries, pos(st));
                }
                while (true) {
                    ws();
                    int ks = i;
                    if (peek() != '"' && peek() != '\'') {
                        throw ctx.error(abs + i, "expected quoted key");
                    }
                    Word key = key();
                    ws();
                    if (peek() != ':') {
                        throw ctx.error(abs + i, "expected ':' after key");
                    }
                    i++;
                    ws();
                    if (endOfValue()) {
                        throw ctx.error(abs + i, "expected value after ':'");
                    }
                    entries.add(new Entry(key, value(false), pos(ks)));
                    ws();
                    if (peek() == ',') {
                        i++;
                    } else if (peek() == '}') {
                        i++;
                        return new RecordLiteral(entries, pos(st));
                    } else {
                        throw ctx.error(abs + i, "expected ',' or '}'");
                    }
                }
            } finally {
                ctx.exit();
            }
        }

        WordPart list() {
            int st = i;
            ctx.enter(abs + st);
            try {
                i++;
                List<Word> items = new ArrayList<>();
                ws();
                if (peek() == ']') {
                    i++;
                    return new ListLiteral(items, pos(st));
                }
                while (true) {
                    ws();
                    if (endOfValue()) {
                        throw ctx.error(abs + i, "expected value after '[' or ','");
                    }
                    items.add(value(true));
                    ws();
                    if (peek() == ',') {
                        i++;
                    } else if (peek() == ']') {
                        i++;
                        return new ListLiteral(items, pos(st));
                    } else {
                        throw ctx.error(abs + i, "expected ',' or ']'");
                    }
                }
            } finally {
                ctx.exit();
            }
        }

        private Word key() {
            int st = i;
            WordPart p = string();
            boolean plain = p instanceof SingleQuoted || ((DoubleQuoted) p).parts().stream().allMatch(x -> x instanceof Literal);
            if (!plain) {
                throw ctx.error(abs + st, "record keys cannot contain expansions");
            }
            return new Word(List.of(p), pos(st));
        }

        /** A quoted string at the cursor. */
        private WordPart string() {
            int st = i;
            if (peek() == '\'') {
                int e = s.indexOf('\'', i + 1);
                i = e + 1;
                return new SingleQuoted(s.substring(st + 1, e), pos(st));
            }
            List<WordPart> parts = new ArrayList<>();
            i = words.dq(s, i + 1, abs, true, parts) + 1;
            return new DoubleQuoted(parts, pos(st));
        }

        private Word value(boolean inList) {
            int st = i;
            char c = peek();
            WordPart p;
            if (c == '"' || c == '\'') {
                p = string();
            } else if (c == '{') {
                p = record();
            } else if (c == '[') {
                p = list();
            } else if (c == '$') {
                p = expansion();
            } else if (inList && s.startsWith("...", i)) {
                i += 3;
                if (peek() != '$') {
                    throw ctx.error(abs + i, "expected a variable or substitution after '...'");
                }
                p = new Spread(expansion(), pos(st));
            } else {
                int e = i;
                while (e < s.length() && " \t\r\n,]}:".indexOf(s.charAt(e)) < 0) {
                    e++;
                }
                String text = s.substring(i, e);
                if (!NUMBER.matcher(text).matches() && !text.equals("true") && !text.equals("false") && !text.equals("null")) {
                    throw ctx.error(abs + i, "unexpected '" + Ctx.clip(text.isEmpty() ? String.valueOf(c) : text)
                            + "' in literal; strings must be quoted");
                }
                p = new Literal(text, pos(st));
                i = e;
            }
            return new Word(List.of(p), pos(st));
        }

        private WordPart expansion() {
            int n = i + 1 < s.length() ? s.charAt(i + 1) : 0;
            WordPart p;
            if (n == '(' || n == '{') {
                int e = Ctx.groupEnd(s, i + 1);
                if (e < 0) {
                    throw ctx.error(abs + i, "unterminated expansion");
                }
                p = n == '(' ? words.substitution(s, i, abs) : words.braced(s.substring(i, e), abs + i);
                i = e;
            } else if (Words.varEnd(s, i + 1) > 0) {
                p = words.variable(s, i + 1, abs);
                i = Words.varEnd(s, i + 1);
            } else {
                throw ctx.error(abs + i, "unexpected '$' in literal");
            }
            return p;
        }
    }
}
