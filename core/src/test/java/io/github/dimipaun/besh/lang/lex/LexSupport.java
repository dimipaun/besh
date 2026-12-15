package io.github.dimipaun.besh.lang.lex;

import io.github.dimipaun.besh.lang.Token;
import io.github.dimipaun.besh.spi.Limits;
import java.lang.reflect.Proxy;
import java.util.List;

final class LexSupport {
    private LexSupport() {}

    static Limits limits(int literalDepth) {
        return (Limits) Proxy.newProxyInstance(Limits.class.getClassLoader(), new Class<?>[] {Limits.class},
                (p, m, a) -> m.getName().equals("maxLiteralNestingDepth") ? (Object) literalDepth : null);
    }

    static List<Token> lex(String src) {
        return new Lexer(limits(8)).lex(src);
    }

    /** Types and texts, without the trailing EOF, as "TYPE:text". */
    static List<String> show(String src) {
        return lex(src).stream().filter(t -> t.type() != Token.Type.EOF).map(t -> t.type() + ":" + t.text()).toList();
    }
}
