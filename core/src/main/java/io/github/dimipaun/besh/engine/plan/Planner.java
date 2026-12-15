package io.github.dimipaun.besh.engine.plan;

import io.github.dimipaun.besh.api.CommandInfo;
import io.github.dimipaun.besh.api.CommandRegistry;
import io.github.dimipaun.besh.api.InputKind;
import io.github.dimipaun.besh.api.OutputKind;
import io.github.dimipaun.besh.api.ShellService.Item;
import io.github.dimipaun.besh.lang.ast.Node;
import io.github.dimipaun.besh.lang.ast.Node.*;
import io.github.dimipaun.besh.spi.Authorizer;
import io.github.dimipaun.besh.spi.Limits;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * Checks a parsed script before anything runs. Order is a security property (F50): first every command, at any
 * depth, is authorized; only a fully authorized script reaches the depth and kind checks, so a plan error
 * can never reveal a command the user may not run.
 */
public final class Planner {
    private final CommandRegistry registry;
    private final Authorizer authorizer;
    private final Limits limits;

    public Planner(CommandRegistry registry, Authorizer authorizer, Limits limits) {
        this.registry = registry;
        this.authorizer = authorizer;
        this.limits = limits;
    }

    public Plan plan(String user, Node.Script script) {
        List<Command> commands = new ArrayList<>();
        List<Pipeline> pipelines = new ArrayList<>();
        walk(script, commands, pipelines);

        Set<String> denied = new LinkedHashSet<>();
        for (Command c : commands) {
            if (!allowed(user, c.name())) denied.add(c.name());
        }
        if (!denied.isEmpty()) return new Plan.Denied(List.copyOf(denied));

        for (Pipeline p : pipelines) {
            Plan.Invalid bad = check(user, p);
            if (bad != null) return bad;
        }
        List<Item> confirms = new ArrayList<>();
        for (Command c : commands) {
            registry.find(c.name()).flatMap(CommandInfo::confirmPrompt)
                    .ifPresent(prompt -> confirms.add(new Item(Item.Kind.CONFIRM, c.name(), prompt)));
        }
        return new Plan.Ok(confirms);
    }

    private boolean allowed(String user, String name) {
        // unknown and denied are one outcome (F50); ask the authorizer either way
        boolean may = authorizer.mayRun(user, name);
        return may && registry.find(name).isPresent();
    }

    /** Only called once every command is allowed, so every name in a message is one the user may run. */
    private Plan.Invalid check(String user, Pipeline p) {
        if (p.elements().size() > limits.maxPipelineDepth()) {
            return new Plan.Invalid("pipeline has " + p.elements().size() + " stages; the limit is "
                    + limits.maxPipelineDepth(), p.position());
        }
        Node prev = null;
        for (Node el : p.elements()) {
            if (!(el instanceof Command) && prev != null) {
                return new Plan.Invalid("a data literal can only start a pipeline", el.position());
            }
            if (prev != null) {
                OutputKind out = emits(prev);
                InputKind in = info(el).accepts();
                String name = ((Command) el).name();
                if (in == InputKind.NONE) {
                    return new Plan.Invalid("'" + name + "' reads no input, so nothing can be piped into it",
                            el.position());
                }
                if (out == OutputKind.NONE) {
                    return new Plan.Invalid("'" + ((Command) prev).name() + "' produces no output to pipe",
                            el.position());
                }
                if (out == OutputKind.TEXT && in == InputKind.RECORDS) {
                    return new Plan.Invalid("'" + name + "' needs records but gets text" + hint(user, "t2r"),
                            el.position());
                }
            }
            prev = el;
        }
        return null;
    }

    private OutputKind emits(Node n) {
        return n instanceof Command ? info(n).emits() : OutputKind.RECORDS; // literals are records
    }

    private CommandInfo info(Node n) {
        return registry.find(((Command) n).name()).orElseThrow();
    }

    /** Suggests a converter only if the user may run it; a hint must not reveal a hidden command (F50). */
    private String hint(String user, String converter) {
        return registry.find(converter).isPresent() && authorizer.mayRun(user, converter)
                ? "; insert '" + converter + "'" : "";
    }

    private void walk(Node n, List<Command> commands, List<Pipeline> pipelines) {
        switch (n) {
            case null -> { }
            case Script s -> s.statements().forEach(x -> walk(x, commands, pipelines));
            case ListNode l -> { walk(l.left(), commands, pipelines); walk(l.right(), commands, pipelines); }
            case Pipeline p -> {
                pipelines.add(p);
                p.elements().forEach(x -> walk(x, commands, pipelines));
            }
            case Command c -> {
                commands.add(c);
                c.args().forEach(x -> walk(x, commands, pipelines));
                c.redirects().forEach(r -> walk(r.target(), commands, pipelines));
            }
            case Redirect r -> walk(r.target(), commands, pipelines);
            case Assignment a -> walk(a.value(), commands, pipelines);
            case If i -> { walk(i.condition(), commands, pipelines); walk(i.then(), commands, pipelines);
                walk(i.orElse(), commands, pipelines); }
            case For f -> { f.items().forEach(x -> walk(x, commands, pipelines)); walk(f.body(), commands, pipelines); }
            case While w -> { walk(w.condition(), commands, pipelines); walk(w.body(), commands, pipelines); }
            case Word w -> w.parts().forEach(x -> walk(x, commands, pipelines));
            case DoubleQuoted d -> d.parts().forEach(x -> walk(x, commands, pipelines));
            case CommandSubstitution s -> walk(s.body(), commands, pipelines);
            case Spread s -> walk(s.operand(), commands, pipelines);
            case Block b -> walk(b.body(), commands, pipelines);
            case RecordLiteral r -> r.entries().forEach(x -> walk(x, commands, pipelines));
            case Entry e -> { walk(e.key(), commands, pipelines); walk(e.value(), commands, pipelines); }
            case ListLiteral l -> l.items().forEach(x -> walk(x, commands, pipelines));
            case Literal l -> { }
            case SingleQuoted q -> { }
            case Variable v -> { }
            case BracedVariable v -> { }
            case PathRef r -> { }
        }
    }
}
