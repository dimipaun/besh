package io.github.dimipaun.besh.engine.registry;

import com.fasterxml.jackson.core.JsonGenerator;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonSerializer;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializerProvider;
import com.fasterxml.jackson.databind.module.SimpleModule;
import io.github.dimipaun.besh.record.RecordJson;
import java.io.IOException;
import io.github.dimipaun.besh.api.*;
import io.github.dimipaun.besh.spi.ParsePolicy;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import picocli.CommandLine;
import picocli.CommandLine.IParameterPreprocessor;
import picocli.CommandLine.Model.ArgSpec;
import picocli.CommandLine.Model.CommandSpec;
import picocli.CommandLine.Model.OptionSpec;
import picocli.CommandLine.Model.PositionalParamSpec;

/**
 * Binds arguments to a fresh picocli command instance and describes a command class. A {@code policy} is the host's,
 * or null for a built-in and for a host without one.
 */
final class PicocliAdapter {
    /** Records go through the project codec (also when nested in lists or maps); Jackson would emit them as beans. */
    private static final ObjectMapper JSON = new ObjectMapper().registerModule(new SimpleModule().addSerializer(
            io.github.dimipaun.besh.api.Record.class, new JsonSerializer<>() {
                @Override
                public void serialize(io.github.dimipaun.besh.api.Record r, JsonGenerator g, SerializerProvider p)
                        throws IOException {
                    g.writeRawValue(RecordJson.toJson(r));
                }
            }));

    /** The arguments did not bind; the cause is picocli's error, whose text may echo a value. */
    static final class BindException extends IllegalArgumentException {
        private static final long serialVersionUID = 1L;

        BindException(String message, CommandLine.ParameterException cause) {
            super(message, cause);
        }
    }

    private PicocliAdapter() {
    }

    static CommandInfo describe(Class<? extends ShellCommand> type, ParsePolicy policy) {
        CommandLine.Command cmd = type.getAnnotation(CommandLine.Command.class);
        if (cmd == null || cmd.name().isEmpty() || cmd.name().equals("<main class>")) {
            throw new IllegalArgumentException(type.getName() + " needs a picocli @Command with a name");
        }
        Accepts a = type.getAnnotation(Accepts.class);
        Emits e = type.getAnnotation(Emits.class);
        Confirm c = type.getAnnotation(Confirm.class);
        List<CommandInfo.OptionInfo> opts = new ArrayList<>();
        for (OptionSpec o : commandLine(newInstance(type), policy).setInterpolateVariables(false)
                .getCommandSpec().options()) {
            opts.add(new CommandInfo.OptionInfo(List.of(o.names()), String.join(" ", o.description()), List.copyOf(values(o))));
        }
        return new CommandInfo(cmd.name(), List.copyOf(opts), a == null ? InputKind.TEXT : a.value(),
                e == null ? OutputKind.TEXT : e.value(), Optional.ofNullable(c).map(Confirm::value));
    }

    /** Returns the spec of a new parser, for one {@link ParsePolicy#rewrite} call. */
    static CommandSpec spec(Class<? extends ShellCommand> type, ParsePolicy policy) {
        return commandLine(newInstance(type), policy).getCommandSpec();
    }

    static ShellCommand bind(Class<? extends ShellCommand> type, List<Object> args, ParsePolicy policy) {
        ShellCommand instance = newInstance(type);
        try {
            commandLine(instance, policy)
                    .parseArgs(args.stream().map(PicocliAdapter::asString).toArray(String[]::new));
        } catch (CommandLine.UnmatchedArgumentException ex) {
            throw new BindException("unknown option or unexpected argument", ex);
        } catch (CommandLine.ParameterException ex) {
            // picocli's text echoes the offending value; name only the option or parameter
            String what = ex.getArgSpec() == null ? "" : " for " + ex.getArgSpec().paramLabel();
            throw new BindException("invalid or missing value" + what, ex);
        } catch (CommandLine.PicocliException ex) {
            throw new IllegalArgumentException("invalid arguments", ex);
        }
        return instance;
    }

    /** The one place that makes a parser: the policy first, then the pins, which it cannot undo. */
    private static CommandLine commandLine(ShellCommand instance, ParsePolicy policy) {
        CommandLine cl = new CommandLine(instance);
        if (policy != null) {
            // a preprocessor changes arguments after the authorizer saw them, so only a declared one stays
            Map<CommandSpec, IParameterPreprocessor> declared = new HashMap<>();
            tree(cl.getCommandSpec()).forEach(spec -> declared.put(spec, spec.preprocessor()));
            try {
                policy.configure(cl);
            } catch (RuntimeException ex) {
                throw new IllegalArgumentException(
                        "the parse policy failed to configure command '" + cl.getCommandName() + "'", ex);
            }
            declared.forEach((spec, preprocessor) -> spec.preprocessor(preprocessor));
        }
        pin(cl.getCommandSpec());
        return cl;
    }

    /**
     * Script input must never reach the filesystem or the server's console, and the authorizer must see the same
     * options that picocli binds. {@link ParsePolicy} documents the settings.
     */
    private static void pin(CommandSpec root) {
        Set<CommandSpec> tree = tree(root);
        List<List<String>> positions = positions(tree);
        List<Runnable> replacements = new ArrayList<>();
        for (CommandSpec spec : tree) {
            spec.parser().expandAtFiles(false).abbreviatedOptionsAllowed(false).abbreviatedSubcommandsAllowed(false)
                    .trimQuotes(false).endOfOptionsDelimiter("--").collectErrors(false);
            spec.optionsCaseInsensitive(false).subcommandsCaseInsensitive(false);
            for (ArgSpec arg : List.copyOf(spec.args())) {
                if (arg.interactive()) {
                    refuseIrreplaceable(spec, arg);
                    spec.remove(arg);
                    if (!arg.inherited()) { // adding one with scope INHERIT adds it to the subcommands too
                        replacements.add(() -> spec.add(ordinary(arg)));
                    }
                }
            }
        }
        replacements.forEach(Runnable::run); // only now: a name still present in a subcommand would clash
        // picocli numbers parameters without an index in the order it got them, and an added copy comes last:
        // better no build than a value bound to the wrong parameter
        if (!positions(tree).equals(positions)) {
            throw new IllegalArgumentException("command '" + root.qualifiedName()
                    + "' has an interactive parameter: give every positional parameter an index");
        }
    }

    private static List<List<String>> positions(Set<CommandSpec> tree) {
        return tree.stream().map(spec -> spec.positionalParameters().stream()
                .map(p -> p.paramLabel() + p.index()).sorted().toList()).toList();
    }

    /** Copies an interactive option or positional as one that takes its value from the command line. */
    private static ArgSpec ordinary(ArgSpec arg) {
        // root(null): the copy is its own root; with the old one, a default would overwrite a value from a subcommand
        if (arg instanceof OptionSpec option) {
            return OptionSpec.builder(option).interactive(false).root(null).arity("1").build();
        }
        PositionalParamSpec.Builder copy =
                PositionalParamSpec.builder((PositionalParamSpec) arg).interactive(false).root(null);
        return (arg.arity().max() == 0 ? copy.arity("1").required(true) : copy).build();
    }

    private static void refuseIrreplaceable(CommandSpec spec, ArgSpec arg) {
        String what = "interactive " + (arg instanceof OptionSpec o ? "option " + o.longestName()
                : "parameter " + arg.paramLabel()) + " of command '" + spec.qualifiedName() + "' cannot be ";
        if (arg.group() != null) {
            throw new IllegalArgumentException(what + "in an @ArgGroup");
        }
        // for a repeated subcommand picocli makes a new parser from the annotations, which would prompt again
        for (CommandSpec p = spec.parent(); p != null && !arg.inherited(); p = p.parent()) {
            if (p.subcommandsRepeatable()) {
                throw new IllegalArgumentException(what + "in a repeatable subcommand");
            }
        }
    }

    /** Returns the command and all its subcommands, each once: an alias lists one again. */
    private static Set<CommandSpec> tree(CommandSpec root) {
        Set<CommandSpec> all = new LinkedHashSet<>();
        collect(root, all);
        return all;
    }

    private static void collect(CommandSpec spec, Set<CommandSpec> all) {
        if (all.add(spec)) {
            spec.subcommands().values().forEach(sub -> collect(sub.getCommandSpec(), all));
        }
    }

    private static List<String> values(OptionSpec o) {
        List<String> out = new ArrayList<>();
        if (o.completionCandidates() != null) {
            o.completionCandidates().forEach(out::add);
        } else if (o.type().isEnum()) {
            for (Object k : o.type().getEnumConstants()) {
                out.add(k.toString());
            }
        }
        return out;
    }

    /**
     * Renders one argument. Errors carry a fixed message; callers must never surface or log {@code getCause()}
     * unredacted, since Jackson's text can name classes.
     */
    private static String asString(Object v) {
        if (v instanceof String s) {
            return s;
        }
        if (v instanceof Block) {
            return "{block}";
        }
        try {
            return JSON.writeValueAsString(v);
        } catch (JsonProcessingException ex) {
            throw new IllegalArgumentException("argument is not a JSON value", ex);
        }
    }

    private static ShellCommand newInstance(Class<? extends ShellCommand> type) {
        try {
            var ctor = type.getDeclaredConstructor();
            ctor.setAccessible(true);
            return ctor.newInstance();
        } catch (ReflectiveOperationException ex) {
            throw new IllegalArgumentException("cannot instantiate " + type.getName(), ex);
        }
    }
}
