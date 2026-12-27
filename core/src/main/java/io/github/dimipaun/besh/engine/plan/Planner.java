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
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Checks a parsed script before anything runs. Order is a security property (F50): first every command, at any
 * depth, is authorized; only a fully authorized script reaches the depth and kind checks, so a plan error
 * can never reveal a command the user may not run. The host {@link Authorizer} must not throw for unknown
 * names: a throw becomes a 500 where a denied name gets a 403. An alias is authorized by its canonical name;
 * only a denial echoes the name as typed, so a denied alias looks like an unknown command.
 */
public final class Planner {
    private static final String CONVERTER = "t2r";
    private final CommandRegistry registry;
    private final Authorizer authorizer;
    private final Limits limits;

    public Planner(CommandRegistry registry, Authorizer authorizer, Limits limits) {
        this.registry = registry;
        this.authorizer = authorizer;
        this.limits = limits;
    }

    /**
     * Plans {@code script} for {@code user}. Contracts for the callers (T20/T21):
     * <ul>
     *   <li>{@link Plan.Ok#confirmations()} is always filled. The caller must hold the items back while any file
     *       or variable is still missing, and must not issue them at all when the request is already
     *       {@code confirmed} (F38).</li>
     *   <li>This method throws only on a programming error. The caller must turn any exception into a 500 that
     *       does not echo the exception message.</li>
     *   <li>A kind error points at the downstream stage until T7 records pipe positions.</li>
     *   <li>A command that appears twice yields two confirmation items.</li>
     * </ul>
     * The registry is read once per name as typed; that one {@link CommandInfo} serves authorization, the kind
     * checks, the converter hint and the confirmation prompt.
     */
    public Plan plan(String user, Node.Script script) {
        List<Command> commands = new ArrayList<>();
        List<Pipeline> pipelines = new ArrayList<>();
        walk(script, commands, pipelines);

        Set<String> names = new LinkedHashSet<>();
        commands.forEach(c -> names.add(c.name()));
        String converter = registry.builtin(CONVERTER);
        names.add(converter);
        Map<String, CommandInfo> infos = new HashMap<>();
        for (String n : names) registry.find(n).ifPresent(i -> infos.put(n, i));

        Set<String> denied = new LinkedHashSet<>();
        for (Command c : commands) {
            // unknown and denied are one outcome (F50); ask the authorizer either way
            CommandInfo info = infos.get(c.name());
            boolean may = authorizer.mayRun(user, info == null ? c.name() : info.name());
            if (!may || info == null) denied.add(c.name());
        }
        if (!denied.isEmpty()) return new Plan.Denied(List.copyOf(denied));

        for (Pipeline p : pipelines) {
            Plan.Invalid bad = check(user, p, infos, converter);
            if (bad != null) return bad;
        }
        for (Command c : commands) {
            CommandInfo info = infos.get(c.name());
            if (info.accepts() != InputKind.NONE) continue;
            for (Redirect r : c.redirects()) {
                if (r.kind() == Node.RedirectKind.IN) {
                    return new Plan.Invalid("'" + info.name() + "' reads no input, so it cannot take an input redirect",
                            r.position());
                }
            }
        }
        List<Item> confirms = new ArrayList<>();
        for (Command c : commands) {
            CommandInfo info = infos.get(c.name());
            info.confirmPrompt()
                    .ifPresent(prompt -> confirms.add(new Item(Item.Kind.CONFIRM, info.name(), prompt)));
        }
        return new Plan.Ok(confirms);
    }

    /** Only called once every command is allowed, so every name in a message is one the user may run. */
    private Plan.Invalid check(String user, Pipeline p, Map<String, CommandInfo> infos, String converter) {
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
                OutputKind out = emits(prev, infos);
                CommandInfo info = infos.get(((Command) el).name());
                InputKind in = info.accepts();
                String name = info.name();
                if (in == InputKind.NONE) {
                    return new Plan.Invalid("'" + name + "' reads no input, so nothing can be piped into it",
                            el.position());
                }
                if (out == OutputKind.NONE) {
                    return new Plan.Invalid("'" + infos.get(((Command) prev).name()).name() + "' produces no output to pipe",
                            el.position());
                }
                if (out == OutputKind.TEXT && in == InputKind.RECORDS) {
                    return new Plan.Invalid("'" + name + "' needs records but gets text" + hint(user, infos, converter),
                            el.position());
                }
            }
            prev = el;
        }
        return null;
    }

    private OutputKind emits(Node n, Map<String, CommandInfo> infos) {
        return n instanceof Command c ? infos.get(c.name()).emits() : OutputKind.RECORDS; // literals are records
    }

    /** Suggests a converter only if the user may run it; a hint must not reveal a hidden command (F50). */
    private String hint(String user, Map<String, CommandInfo> infos, String converter) {
        return infos.containsKey(converter) && authorizer.mayRun(user, converter)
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
            case BracedVariable v -> { } // leaf: T7 rejects nested expansion inside ${...} (see Node.BracedVariable)
            case PathRef r -> { }
        }
    }
}
