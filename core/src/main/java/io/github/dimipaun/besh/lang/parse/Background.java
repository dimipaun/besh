package io.github.dimipaun.besh.lang.parse;

import io.github.dimipaun.besh.lang.ParseException;
import io.github.dimipaun.besh.lang.Position;
import io.github.dimipaun.besh.lang.Token;
import io.github.dimipaun.besh.lang.Token.Type;
import io.github.dimipaun.besh.lang.lex.Lexer;
import io.github.dimipaun.besh.spi.Limits;
import java.util.List;
import java.util.Optional;

/** Finds the trailing {@code &} with which a client asks to run a script in the background. */
public final class Background {
    private Background() {
    }

    /** The script before a trailing {@code &}, where the {@code &} is, and whether that script is one statement. */
    public record Split(String script, Position ampersand, boolean single) { }

    /**
     * Empty when the script does not end in {@code &} (line breaks and comments after it do not count), does not lex,
     * or has nothing before the {@code &}. A script before the {@code &} that does not parse counts as one statement,
     * so that planning it reports the real error.
     */
    public static Optional<Split> of(String script, Limits limits) {
        List<Token> tokens;
        try {
            tokens = new Lexer(limits).lex(script).stream()
                    .filter(t -> t.type() != Type.NEWLINE && t.type() != Type.COMMENT && t.type() != Type.EOF).toList();
        } catch (ParseException e) {
            return Optional.empty();
        }
        int last = tokens.size() - 1;
        if (last < 1 || tokens.get(last).type() != Type.AMPERSAND) {
            return Optional.empty();
        }
        Token end = tokens.get(last - 1);
        String before = script.substring(0, end.position().offset() + end.text().length());
        return Optional.of(new Split(before, tokens.get(last).position(), isSingle(before, limits)));
    }

    private static boolean isSingle(String script, Limits limits) {
        try {
            return new ScriptParser(limits).parse(script).statements().size() == 1;
        } catch (ParseException e) {
            return true;
        }
    }
}
