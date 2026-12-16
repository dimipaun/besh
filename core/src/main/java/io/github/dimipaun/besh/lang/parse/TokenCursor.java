package io.github.dimipaun.besh.lang.parse;

import io.github.dimipaun.besh.lang.ParseException;
import io.github.dimipaun.besh.lang.Position;
import io.github.dimipaun.besh.lang.Token;
import io.github.dimipaun.besh.lang.Token.Type;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;

/** A cursor over one token stream (comments dropped) with the positions and checks the parser needs. */
abstract class TokenCursor {
    static final Set<Type> WORDY = EnumSet.of(Type.WORD, Type.SINGLE_QUOTED, Type.DOUBLE_QUOTED, Type.VARIABLE,
            Type.BRACED_VARIABLE, Type.COMMAND_SUBSTITUTION, Type.SPREAD, Type.PATH, Type.RECORD_LITERAL, Type.LIST_LITERAL);

    final Ctx ctx;
    final List<Token> toks;
    /** Script offset of the text the tokens came from; non-zero inside {@code $(...)}. */
    final int base;
    int p;

    TokenCursor(Ctx ctx, List<Token> raw, int base) {
        this.ctx = ctx;
        this.toks = raw.stream().filter(t -> t.type() != Type.COMMENT).toList();
        this.base = base;
    }

    Token peek() {
        return toks.get(p);
    }

    Token next() {
        Token t = toks.get(p);
        if (t.type() != Type.EOF) {
            p++;
        }
        return t;
    }

    int abs(Token t) {
        return base + t.position().offset();
    }

    Position at(Token t) {
        return ctx.at(abs(t));
    }

    ParseException err(Token t, String message) {
        return ctx.error(abs(t), message);
    }

    static String describe(Token t) {
        return switch (t.type()) {
            case EOF -> "end of script";
            case NEWLINE -> "end of line";
            default -> "'" + Ctx.clip(t.text()) + "'";
        };
    }

    static boolean adjacent(Token a, Token b) {
        return a.position().offset() + a.text().length() == b.position().offset();
    }

    /** True when the next token is the bare word {@code text}: nothing touches it, so it is a keyword. */
    boolean isWord(String text) {
        Token t = peek();
        if (t.type() != Type.WORD || !t.text().equals(text)) {
            return false;
        }
        Token n = toks.get(Math.min(p + 1, toks.size() - 1));
        return !(WORDY.contains(n.type()) && adjacent(t, n));
    }

    void skipNewlines() {
        while (peek().type() == Type.NEWLINE) {
            p++;
        }
    }

    void expectKeyword(String k) {
        if (!isWord(k)) {
            throw err(peek(), "expected '" + k + "', found " + describe(peek()));
        }
        next();
    }
}
