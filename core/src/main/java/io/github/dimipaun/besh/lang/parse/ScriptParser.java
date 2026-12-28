package io.github.dimipaun.besh.lang.parse;

import io.github.dimipaun.besh.lang.ParseException;
import io.github.dimipaun.besh.lang.Parser;
import io.github.dimipaun.besh.lang.Position;
import io.github.dimipaun.besh.lang.ast.Node;
import io.github.dimipaun.besh.spi.Limits;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * Recursive-descent parser for the v1 grammar. What it guarantees about stack depth, precisely:
 * <ul>
 *   <li>Nesting of substitutions, literals, blocks and control flow is bounded by
 *       {@code min(Limits.maxLiteralNestingDepth(), 64)}, so this parser itself cannot overflow the stack.</li>
 *   <li>A chain of {@code &&}/{@code ||}/{@code elif} is bounded by 64 links. Chains do not count toward the
 *       nesting budget, so that budget alone does not bound the tree.</li>
 *   <li>The returned tree is never higher than {@link #MAX_TREE_HEIGHT} nodes, measured over every node on the
 *       longest root-to-leaf path (a left-deep {@code &&} chain or an {@code elif} chain counts one per link).
 *       Anything taller is a {@link ParseException} "script nests too deeply", so a consumer that recurses over
 *       the tree (the planner, the interpreter) needs at most that many frames per walk.</li>
 *   <li>Any other failure inside the parser, including a {@link StackOverflowError}, becomes a
 *       {@link ParseException} as well. Script length is bounded by the lexer.</li>
 * </ul>
 */
public final class ScriptParser implements Parser {
    /**
     * Highest tree a script may have. Measured worst stack (KB) for a script of height 507 (so a little above
     * this ceiling), nested as {@code echo a"b$(...)c"d}: -Xint planner 389, interpreter 357; cold JIT planner 341,
     * interpreter 500; warmed JIT planner 71, interpreter 294. A 512 KB stack therefore overflows the cold
     * interpreter at about 507. Extrapolated linearly from those figures, the costliest case (cold interpreter) needs
     * about 250 KB at 256, a margin of about 2x; only the 256-high worst shape itself is exercised on a 512 KB stack.
     * Normal scripts are far below it (a 64-deep substitution nest can exceed it and is then refused). See ParserHeightTest.
     */
    public static final int MAX_TREE_HEIGHT = 256;

    private final Limits limits;

    public ScriptParser(Limits limits) {
        this.limits = limits;
    }

    @Override
    public Node.Script parse(String source) {
        Ctx ctx = new Ctx(limits, source);
        try {
            Node.Script script = new Statements(ctx, ctx.lex(source, 0), 0).script();
            if (height(script) > MAX_TREE_HEIGHT) {
                throw new ParseException(new Position(0, 1, 1), "script nests too deeply");
            }
            return script;
        } catch (ParseException e) {
            throw e;
        } catch (RuntimeException e) {
            throw new ParseException(new Position(0, 1, 1), "internal parser error");
        } catch (StackOverflowError e) {
            throw new ParseException(new Position(0, 1, 1), "script nests too deeply");
        }
    }

    /** Number of nodes on the longest root-to-leaf path; iterative, so a deep tree cannot overflow here. */
    static int height(Node root) {
        int max = 0;
        ArrayDeque<Object[]> todo = new ArrayDeque<>();
        todo.push(new Object[] {root, 1});
        while (!todo.isEmpty()) {
            Object[] e = todo.pop();
            Node n = (Node) e[0];
            int h = (Integer) e[1];
            max = Math.max(max, h);
            for (Node c : children(n)) {
                if (c != null) {
                    todo.push(new Object[] {c, h + 1});
                }
            }
        }
        return max;
    }

    private static List<? extends Node> children(Node n) {
        return switch (n) {
            case Node.Script s -> s.statements();
            case Node.ListNode l -> List.of(l.left(), l.right());
            case Node.Pipeline p -> p.elements();
            case Node.Command c -> {
                List<Node> all = new ArrayList<>(c.args());
                all.addAll(c.redirects());
                yield all;
            }
            case Node.Redirect r -> List.of(r.target());
            case Node.Assignment a -> List.of(a.value());
            case Node.If i -> Arrays.asList(i.condition(), i.then(), i.orElse());
            case Node.For f -> {
                List<Node> all = new ArrayList<>(f.items());
                all.add(f.body());
                yield all;
            }
            case Node.While w -> List.of(w.condition(), w.body());
            case Node.Time t -> List.of(t.body());
            case Node.Word w -> w.parts();
            case Node.DoubleQuoted d -> d.parts();
            case Node.CommandSubstitution c -> List.of(c.body());
            case Node.Spread s -> List.of(s.operand());
            case Node.RecordLiteral r -> r.entries();
            case Node.Entry e -> List.of(e.key(), e.value());
            case Node.ListLiteral l -> l.items();
            case Node.Block b -> List.of(b.body());
            case Node.Literal x -> List.of();
            case Node.SingleQuoted x -> List.of();
            case Node.Variable x -> List.of();
            case Node.BracedVariable x -> List.of();
            case Node.PathRef x -> List.of();
        };
    }
}
