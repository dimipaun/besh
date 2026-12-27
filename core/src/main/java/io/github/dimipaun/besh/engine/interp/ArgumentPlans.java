package io.github.dimipaun.besh.engine.interp;

import io.github.dimipaun.besh.engine.plan.PlanArguments;
import io.github.dimipaun.besh.lang.Position;
import io.github.dimipaun.besh.lang.ast.Node;
import io.github.dimipaun.besh.lang.ast.Node.*;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * Tells the arguments planning already knows from those only the run can compute, and expands the known ones with the
 * run's own {@link Expander} over a scratch session (F69). Known: literals, quoted text, record and list literals of
 * those, blocks, and request variables the script never binds. Everything else is computed.
 *
 * <p>Security: the run-time guard checks only the words called computed here (F65), so a doubtful word must be
 * computed. A computed part is never expanded: nothing runs and no staged object is created. A block argument expands
 * to a handle of the scratch session, which no run accepts (F67).
 *
 * <p>Not safe for use by several threads at once.
 */
public final class ArgumentPlans implements PlanArguments {
    private final Interpreter.Request request;
    private final Set<String> bound;
    private final Set<Position> inBlocks;
    private final Session session;
    private final Run run;
    /** Whether the request's variables fit the budget; if not, the run fails before its first command. */
    private final boolean fits;

    private ArgumentPlans(Interpreter interpreter, Interpreter.Request request, Set<String> bound, Set<Position> inBlocks) {
        this.request = request;
        this.bound = Set.copyOf(bound);
        this.inBlocks = Set.copyOf(inBlocks);
        this.session = new Session(interpreter, request);
        Store store = new Store(session.budget);
        this.fits = load(store);
        store.close(); // the variables stay readable, uncharged: the run may free any of them by reassigning it
        this.run = new Run(session, store, null, 0, 0); // only a command substitution writes output, and none is expanded
    }

    /**
     * Creates the view of one request's arguments. The deadline and the cancel flag are the request's.
     *
     * @param interpreter the interpreter that will run the script
     * @param request the inputs the script will run with
     * @param bound the names the script binds anywhere, by assignment or {@code for}
     * @param inBlocks the positions of the commands inside blocks, where every variable counts as computed
     * @return the arguments of that request
     */
    public static ArgumentPlans of(Interpreter interpreter, Interpreter.Request request, Set<String> bound, Set<Position> inBlocks) {
        return new ArgumentPlans(interpreter, request, bound, inBlocks);
    }

    /**
     * The arguments the run will pass, when they are all known.
     *
     * @param c the command
     * @return the expanded arguments; empty when any is computed, its expansion fails, or the request's variables do
     *     not fit the budget
     */
    @Override
    public Optional<List<Object>> known(Node.Command c) {
        return computed(c).isEmpty() ? expand(c.args()) : Optional.empty();
    }

    /**
     * The arguments with each computed part replaced and the literal text around it kept, so {@code --company=$x}
     * gives {@code --company=<computed>} (F64). A spread gives one value.
     *
     * @param c the command
     * @param text what stands in for a computed part
     * @return the expanded arguments; empty when a known part fails to expand or the request's variables do not fit
     *     the budget
     */
    @Override
    public Optional<List<Object>> standIn(Node.Command c, String text) {
        boolean inBlock = inBlocks.contains(c.position());
        return expand(c.args().stream().map(w -> replace(w, inBlock, text)).toList());
    }

    /**
     * The argument words that hold a computed part, in order.
     *
     * @param c the command
     * @return the words, as they are in {@code c}
     */
    @Override
    public List<Node.Word> computed(Node.Command c) {
        boolean inBlock = inBlocks.contains(c.position());
        return c.args().stream().filter(w -> computed(w, inBlock)).toList();
    }

    /**
     * Whether planning must stop (F70).
     *
     * @return true past the request's deadline or once it is cancelled
     */
    @Override
    public boolean expired() {
        return session.cancelled();
    }

    /** Stores the request's variables under the same bounds as {@link Interpreter#run}; false if they do not fit. */
    private boolean load(Store store) {
        long max = session.cfg.limits.maxVariableBytes();
        int depth = Math.max(session.cfg.limits.maxVarNestingDepth(), session.cfg.limits.maxLiteralNestingDepth());
        for (Map.Entry<String, Object> e : request.variables().entrySet()) {
            long size = Expander.size(e.getValue(), max, depth);
            if (size > max || !store.fits(e.getKey(), size, max) || !store.put(e.getKey(), e.getValue(), size, 0)) {
                return false;
            }
        }
        return true;
    }

    private Optional<List<Object>> expand(List<Word> words) {
        if (!fits) {
            return Optional.empty();
        }
        try {
            return Optional.of(run.ex.words(words));
        } catch (ScriptError e) { // the run reports it, at its position
            return Optional.empty();
        } finally {
            run.ex.releaseTo(0);
        }
    }

    private boolean computed(Word w, boolean inBlock) {
        return w.parts().stream().anyMatch(p -> computed(p, inBlock));
    }

    /** No default branch: a new kind of word part must be classified here before this compiles. */
    private boolean computed(WordPart p, boolean inBlock) {
        return switch (p) {
            case Literal l -> false;
            case SingleQuoted q -> false;
            case Node.Block b -> false;
            case DoubleQuoted d -> d.parts().stream().anyMatch(x -> computed(x, inBlock));
            case RecordLiteral r -> r.entries().stream().anyMatch(e -> computed(e.key(), inBlock) || computed(e.value(), inBlock));
            case ListLiteral l -> l.items().stream().anyMatch(w -> computed(w, inBlock));
            case Variable v -> computed(v.name(), inBlock);
            case BracedVariable b -> computed(b.expression().strip().split("\\.", 2)[0], inBlock); // the root name, as Expander reads it
            case CommandSubstitution c -> true;
            case PathRef r -> true;
            case Spread s -> true;
        };
    }

    private boolean computed(String name, boolean inBlock) {
        return inBlock || name.equals("?") || bound.contains(name)
                || session.flag("nounset") && !request.variables().containsKey(name); // a 428 asks for it first (F68)
    }

    private Word replace(Word w, boolean inBlock, String text) {
        return new Word(w.parts().stream().map(p -> replace(p, inBlock, text)).toList(), w.position());
    }

    private WordPart replace(WordPart p, boolean inBlock, String text) {
        if (!computed(p, inBlock)) {
            return p;
        }
        return switch (p) {
            case DoubleQuoted d -> new DoubleQuoted(d.parts().stream().map(x -> replace(x, inBlock, text)).toList(), d.position());
            case RecordLiteral r -> new RecordLiteral(r.entries().stream().map(e -> new Entry(
                    replace(e.key(), inBlock, text), replace(e.value(), inBlock, text), e.position())).toList(), r.position());
            case ListLiteral l -> new ListLiteral(l.items().stream().map(w -> replace(w, inBlock, text)).toList(), l.position());
            default -> new SingleQuoted(text, p.position()); // quoted: a bare 0 in a list literal would become a number
        };
    }
}
