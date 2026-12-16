package io.github.dimipaun.besh.lang.parse;

import io.github.dimipaun.besh.lang.ParseException;
import io.github.dimipaun.besh.lang.Parser;
import io.github.dimipaun.besh.lang.Position;
import io.github.dimipaun.besh.lang.ast.Node;
import io.github.dimipaun.besh.spi.Limits;

/**
 * Recursive-descent parser for the v1 grammar. Nesting of substitutions, literals, blocks and control flow is
 * bounded by {@code min(Limits.maxLiteralNestingDepth(), 64)} and a chain of {@code &&}/{@code ||}/{@code elif} by 64,
 * so neither this parser nor a consumer walking the tree can overflow the stack; a {@link StackOverflowError} is
 * still converted to a {@link ParseException} as a last resort. Script length is bounded by the lexer.
 */
public final class ScriptParser implements Parser {
    private final Limits limits;

    public ScriptParser(Limits limits) {
        this.limits = limits;
    }

    @Override
    public Node.Script parse(String source) {
        Ctx ctx = new Ctx(limits, source);
        try {
            return new Statements(ctx, ctx.lex(source, 0), 0).script();
        } catch (ParseException e) {
            throw e;
        } catch (RuntimeException e) {
            throw new ParseException(new Position(0, 1, 1), "cannot parse literal");
        } catch (StackOverflowError e) {
            throw new ParseException(new Position(0, 1, 1), "script nests too deeply");
        }
    }
}
