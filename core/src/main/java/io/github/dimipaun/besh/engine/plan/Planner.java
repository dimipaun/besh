package io.github.dimipaun.besh.engine.plan;

import io.github.dimipaun.besh.api.CommandInfo;
import io.github.dimipaun.besh.api.CommandRegistry;
import io.github.dimipaun.besh.api.ConfirmWhen;
import io.github.dimipaun.besh.api.InputKind;
import io.github.dimipaun.besh.api.OutputKind;
import io.github.dimipaun.besh.api.ShellCommand;
import io.github.dimipaun.besh.api.ShellService.Item;
import io.github.dimipaun.besh.lang.Position;
import io.github.dimipaun.besh.lang.ast.Node;
import io.github.dimipaun.besh.lang.ast.Node.*;
import io.github.dimipaun.besh.spi.Authorizer;
import io.github.dimipaun.besh.spi.Limits;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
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
    private static final String COMPUTED = "<computed>";
    /**
     * What stands in for a computed part, one after the other. {@code 0} binds to an integer option (D27). It and
     * {@code true} also show whether an option may take the value, so that the command asks something else.
     */
    private static final List<String> STAND_INS = List.of(COMPUTED, "0", "true");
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
     *
     * <p>This looks at no arguments: a {@link ConfirmWhen} command gets no item, so the run refuses its prompt.
     */
    public Plan plan(String user, Node.Script script) {
        List<Command> commands = new ArrayList<>();
        Map<String, CommandInfo> infos = new HashMap<>();
        Plan refused = refuse(user, script, commands, infos);
        if (refused != null) return refused;
        List<Item> confirms = new ArrayList<>();
        for (Command c : commands) {
            CommandInfo info = infos.get(c.name());
            info.confirmPrompt()
                    .ifPresent(prompt -> confirms.add(new Item(Item.Kind.CONFIRM, info.name(), prompt)));
        }
        return new Plan.Ok(confirms);
    }

    /**
     * Plans as {@link #plan(String, Node.Script)} does, then binds the arguments known before the run. An argument
     * error is {@link Plan.Invalid} at its command, for every command, and comes only after the whole script was
     * authorized and checked (F50). A {@link ConfirmWhen} command gets an item when its bound options ask, or may
     * ask once the computed arguments are known, and also when the authorizer refuses its arguments, which binds
     * nothing and is no error: the authorizer may allow them when the confirmed request is planned afresh (D28).
     *
     * @param user the authenticated user
     * @param script the parsed script
     * @param args what is known of the arguments of this script's commands
     * @return the verdict; {@link Plan.Ok} carries the positions the run needs for its own check
     */
    public Plan plan(String user, Node.Script script, PlanArguments args) {
        List<Command> commands = new ArrayList<>();
        Map<String, CommandInfo> infos = new HashMap<>();
        Plan refused = refuse(user, script, commands, infos);
        if (refused != null) return refused;

        List<Item> confirms = new ArrayList<>();
        Set<Position> asked = new HashSet<>();
        Set<Position> computed = new HashSet<>();
        long promptBytes = 0;
        for (Command c : commands) {
            if (args.expired()) return new Plan.Invalid("planning exceeds the time limit", c.position());
            CommandInfo info = infos.get(c.name());
            String name = info.name();
            boolean confirmsWhen = registry.confirmsWhen(name);
            // stands in for a prompt that is unknown, misleading or too long
            String fallback = info.confirmPrompt()
                    .orElse(name + ": arguments are computed while running; it may need confirmation");
            String pastLimit = fallback;
            Optional<String> prompt = Optional.empty();
            Optional<List<Object>> known = args.known(c);
            if (known.isPresent()) {
                try {
                    List<Object> list = Objects.requireNonNull(registry.rewrite(name, known.get()));
                    if (mayRun(user, name, list)) {
                        ShellCommand bound = registry.instantiate(name, list);
                        if (confirmsWhen) prompt = ask(bound, fallback);
                    } else if (confirmsWhen) { // the authorizer may allow it when the confirmed request arrives (D28)
                        pastLimit = info.confirmPrompt().orElse(name + ": it may need confirmation");
                        prompt = Optional.of(pastLimit);
                    }
                } catch (RuntimeException e) {
                    return new Plan.Invalid(name + ": " + explain(name, e), c.position());
                }
            } else if (confirmsWhen) {
                List<Word> words = args.computed(c);
                words.forEach(w -> computed.add(w.position()));
                boolean expands = !words.isEmpty(); // no computed word: a known part failed to expand, and would again
                Map<String, Optional<String>> questions = new HashMap<>(); // by stand-in, of those that bind
                for (String text : STAND_INS) {
                    Optional<List<Object>> list = expands ? args.standIn(c, text) : Optional.empty();
                    expands = list.isPresent();
                    list.flatMap(l -> bind(name, l)).ifPresent(bound -> questions.put(text, ask(bound, fallback)));
                }
                // that only `true` binds says nothing about other values (an enum)
                boolean binds = questions.containsKey(COMPUTED) || questions.containsKey("0");
                if (!expands || !binds || questions.values().stream().anyMatch(Optional::isPresent)) {
                    Optional<String> own = questions.getOrDefault(COMPUTED, Optional.empty());
                    // a spread may give none or several values, and so move the words after it
                    boolean sure = expands && own.isPresent() && words.stream().noneMatch(Planner::spreads)
                            && questions.entrySet().stream().allMatch(
                                    q -> q.getValue().equals(own.map(p -> p.replace(COMPUTED, q.getKey()))));
                    prompt = sure ? own : Optional.of(fallback);
                }
                if (!expands) {
                    c.args().stream().filter(w -> !literal(w)).forEach(w -> computed.add(w.position()));
                }
            }
            if (prompt.isPresent()) { // F70: once past the limit it stays past it
                if (promptBytes <= limits.maxOutputBytes()) {
                    promptBytes += prompt.get().getBytes(StandardCharsets.UTF_8).length;
                }
                if (promptBytes > limits.maxOutputBytes()) prompt = Optional.of(pastLimit);
            }
            prompt.or(info::confirmPrompt).ifPresent(text -> {
                confirms.add(new Item(Item.Kind.CONFIRM, name, text));
                asked.add(c.position());
            });
        }
        return new Plan.Ok(confirms, asked, computed);
    }

    /** The argument check on its own copy of the list, so an authorizer that edits it changes nothing; a throw denies. */
    private boolean mayRun(String user, String name, List<Object> args) {
        try {
            return authorizer.mayRun(user, name, new ArrayList<>(args));
        } catch (RuntimeException e) {
            return false;
        }
    }

    /** The text for an argument error; never the exception's own message, which may echo a value. */
    private String explain(String name, RuntimeException error) {
        try {
            String text = registry.explain(name, error);
            if (text != null) return text;
        } catch (RuntimeException e) {
            // the fixed text below
        }
        return "invalid arguments";
    }

    /** Binds a list that holds placeholders; empty when it does not bind, which is never an error of the script. */
    private Optional<ShellCommand> bind(String name, List<Object> args) {
        try {
            return Optional.ofNullable(registry.instantiate(name, Objects.requireNonNull(registry.rewrite(name, args))));
        } catch (VirtualMachineError e) {
            throw e;
        } catch (Throwable e) { // an Error too: a host converter may assert on the placeholder, and the real value may bind
            return Optional.empty();
        }
    }

    /** The command's question, empty when it needs none, or {@code fallback} when it fails to say (F73) or the text is blank. */
    private static Optional<String> ask(ShellCommand bound, String fallback) {
        try {
            return ((ConfirmWhen) bound).confirmPrompt().map(p -> p.isBlank() ? fallback : p);
        } catch (VirtualMachineError e) {
            throw e;
        } catch (Throwable e) { // an Error from host code (AssertionError...) must not count as "no confirmation" either
            return Optional.of(fallback);
        }
    }

    private static boolean spreads(Word w) {
        return w.parts().stream().anyMatch(Spread.class::isInstance);
    }

    private static boolean literal(Word w) {
        return w.parts().stream().allMatch(Planner::literal);
    }

    /** Whether the user reads the part's value in the script itself. No default branch, as in {@link #walk}. */
    private static boolean literal(WordPart p) {
        return switch (p) {
            case Literal l -> true;
            case SingleQuoted q -> true;
            case DoubleQuoted d -> d.parts().stream().allMatch(Planner::literal);
            case RecordLiteral r -> r.entries().stream().allMatch(e -> literal(e.key()) && literal(e.value()));
            case ListLiteral l -> l.items().stream().allMatch(Planner::literal);
            case Variable v -> false;
            case BracedVariable v -> false;
            case CommandSubstitution s -> false;
            case Spread s -> false;
            case PathRef r -> false;
            case Block b -> false;
        };
    }

    /**
     * The checks that need no arguments. Returns null when all pass, with every command of the script in
     * {@code commands} and what the registry says of each name in {@code infos}.
     */
    private Plan refuse(String user, Node.Script script, List<Command> commands, Map<String, CommandInfo> infos) {
        List<Pipeline> pipelines = new ArrayList<>();
        walk(script, commands, pipelines);

        Set<String> names = new LinkedHashSet<>();
        commands.forEach(c -> names.add(c.name()));
        String converter = registry.builtin(CONVERTER);
        names.add(converter);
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
        return null;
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
            case Time t -> walk(t.body(), commands, pipelines);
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
