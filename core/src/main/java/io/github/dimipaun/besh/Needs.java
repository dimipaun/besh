package io.github.dimipaun.besh;

import io.github.dimipaun.besh.lang.Position;
import io.github.dimipaun.besh.lang.ast.Node;
import io.github.dimipaun.besh.lang.ast.Node.*;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * What a parsed script reads from outside: {@code @path} inputs and variables. A variable counts as read unless the
 * script binds it somewhere (assignment or {@code for}); that is conservative, so a 428 is never a false alarm, and
 * the interpreter's own {@code nounset} check still catches the rest. Reads inside a block are skipped, since
 * {@code each} binds names there. It also collects the names the script binds and the commands inside blocks, from
 * which planning tells known arguments from computed ones: a missing one would let the run use another value than
 * the user was shown.
 */
final class Needs {
    /** The names a client can send ({@code Var}); an item for any other could never be answered. */
    private static final Pattern SENDABLE = Pattern.compile("[A-Za-z_][A-Za-z0-9_]*");

    final Set<String> paths = new LinkedHashSet<>();
    final Set<String> reads = new LinkedHashSet<>();
    /** The first {@code @path} in script order, input or output; null when there is none. */
    Position firstPath;
    /** The names bound by assignment or {@code for}, anywhere: in blocks, loops and substitutions too. */
    final Set<String> bound = new HashSet<>();
    /** The positions of the commands inside blocks, also those in a substitution inside a block. */
    final Set<Position> inBlocks = new HashSet<>();

    static Needs of(Script script) {
        Needs n = new Needs();
        n.walk(script, false);
        n.reads.removeAll(n.bound);
        n.reads.removeIf(name -> !SENDABLE.matcher(name).matches()); // `$?`, and a letter outside ASCII
        return n;
    }

    private void walk(Node n, boolean inBlock) {
        switch (n) {
            case null -> { }
            case Script s -> s.statements().forEach(x -> walk(x, inBlock));
            case ListNode l -> { walk(l.left(), inBlock); walk(l.right(), inBlock); }
            case Pipeline p -> p.elements().forEach(x -> walk(x, inBlock));
            case Command c -> {
                if (inBlock) inBlocks.add(c.position());
                c.args().forEach(x -> walk(x, inBlock));
                for (Redirect r : c.redirects()) {
                    if (r.kind() == RedirectKind.IN || !r.local()) walk(r.target(), inBlock);
                    else sawPath(r.target().parts().get(0).position()); // `> @path` needs no upload
                }
            }
            case Assignment a -> { bound.add(a.name()); walk(a.value(), inBlock); }
            case If i -> { walk(i.condition(), inBlock); walk(i.then(), inBlock); walk(i.orElse(), inBlock); }
            case For f -> { bound.add(f.variable()); f.items().forEach(x -> walk(x, inBlock)); walk(f.body(), inBlock); }
            case While w -> { walk(w.condition(), inBlock); walk(w.body(), inBlock); }
            case Time t -> walk(t.body(), inBlock);
            case Word w -> w.parts().forEach(x -> walk(x, inBlock));
            case DoubleQuoted d -> d.parts().forEach(x -> walk(x, inBlock));
            case CommandSubstitution s -> walk(s.body(), inBlock);
            case Spread s -> walk(s.operand(), inBlock);
            case Block b -> walk(b.body(), true);
            case RecordLiteral r -> r.entries().forEach(x -> walk(x, inBlock));
            case Entry e -> { walk(e.key(), inBlock); walk(e.value(), inBlock); }
            case ListLiteral l -> l.items().forEach(x -> walk(x, inBlock));
            case PathRef p -> { paths.add(p.path()); sawPath(p.position()); }
            case Variable v -> { if (!inBlock) reads.add(v.name()); }
            case BracedVariable b -> { if (!inBlock) reads.add(b.expression().split("\\.", 2)[0]); } // a name, maybe with fields
            case Redirect r -> walk(r.target(), inBlock);
            case Literal l -> { }
            case SingleQuoted q -> { }
        }
    }

    /** By offset: the walk visits a command's arguments before its redirects, wherever they stand. */
    private void sawPath(Position p) {
        if (firstPath == null || p.offset() < firstPath.offset()) firstPath = p;
    }
}
