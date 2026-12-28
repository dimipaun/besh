package io.github.dimipaun.besh.lang.parse;

import io.github.dimipaun.besh.lang.ParseException;
import io.github.dimipaun.besh.lang.ast.Node;
import io.github.dimipaun.besh.lang.ast.Node.*;
import io.github.dimipaun.besh.spi.Limits;
import java.lang.reflect.Proxy;
import java.util.List;
import java.util.stream.Collectors;

final class ParseSupport {
    private ParseSupport() {}

    static Limits limits(int literalDepth, int scriptLength) {
        return (Limits) Proxy.newProxyInstance(Limits.class.getClassLoader(), new Class<?>[] {Limits.class},
                (p, m, a) -> switch (m.getName()) {
                    case "maxLiteralNestingDepth" -> (Object) literalDepth;
                    case "maxScriptLength" -> (Object) scriptLength;
                    default -> null;
                });
    }

    static Script parse(String src) {
        return new ScriptParser(limits(32, 1 << 20)).parse(src);
    }

    /** The error for a script that must not parse. */
    static ParseException fail(String src) {
        try {
            parse(src);
        } catch (ParseException e) {
            return e;
        }
        throw new AssertionError("expected a ParseException for: " + src);
    }

    /** Compact shape of a script, so tests can compare whole trees. */
    static String sx(String src) {
        return sx(parse(src));
    }

    static String sx(Node n) {
        return switch (n) {
            case Script s -> "S(" + s.statements().stream().map(ParseSupport::sx).collect(Collectors.joining("; ")) + ")";
            case ListNode l -> l.op() + "(" + sx(l.left()) + ", " + sx(l.right()) + ")";
            case Pipeline p -> "P(" + p.elements().stream().map(ParseSupport::sx).collect(Collectors.joining(" | ")) + ")";
            case Command c -> "C(" + c.name() + c.args().stream().map(w -> " " + sx(w)).collect(Collectors.joining())
                    + c.redirects().stream().map(r -> " " + (r.kind() == RedirectKind.OUT ? ">" : "<")
                            + (r.local() ? "L:" : "O:") + sx(r.target())).collect(Collectors.joining()) + ")";
            case Redirect r -> sx(r.target());
            case Assignment a -> "A(" + a.name() + "=" + sx(a.value()) + ")";
            case If i -> "IF(" + sx(i.condition()) + ", " + sx(i.then()) + ", " + (i.orElse() == null ? "-" : sx(i.orElse())) + ")";
            case For f -> "FOR(" + f.variable() + " in" + f.items().stream().map(w -> " " + sx(w)).collect(Collectors.joining())
                    + "; " + sx(f.body()) + ")";
            case While w -> "WHILE(" + sx(w.condition()) + ", " + sx(w.body()) + ")";
            case Time t -> "TIME(" + sx(t.body()) + ")";
            case Word w -> w.parts().stream().map(ParseSupport::sx).collect(Collectors.joining());
            case Literal l -> l.text();
            case SingleQuoted q -> "'" + q.text() + "'";
            case DoubleQuoted d -> "\"" + d.parts().stream().map(ParseSupport::sx).collect(Collectors.joining()) + "\"";
            case Variable v -> "$" + v.name() + v.fields().stream().map(f -> "." + f).collect(Collectors.joining());
            case BracedVariable b -> "${" + b.expression() + "}";
            case CommandSubstitution c -> "$(" + sx(c.body()) + ")";
            case Spread s -> "..." + sx(s.operand());
            case PathRef p -> "@" + p.path();
            case RecordLiteral r -> "{" + r.entries().stream().map(ParseSupport::sx).collect(Collectors.joining(", ")) + "}";
            case Entry e -> sx(e.key()) + ": " + sx(e.value());
            case ListLiteral l -> "[" + l.items().stream().map(ParseSupport::sx).collect(Collectors.joining(", ")) + "]";
            case Block b -> "{" + sx(b.body()) + "}";
        };
    }

    static List<Node> statements(String src) {
        return parse(src).statements();
    }
}
