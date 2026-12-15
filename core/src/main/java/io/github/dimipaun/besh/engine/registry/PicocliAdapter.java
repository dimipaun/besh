package io.github.dimipaun.besh.engine.registry;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.github.dimipaun.besh.api.*;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import picocli.CommandLine;
import picocli.CommandLine.Model.OptionSpec;

/** Binds arguments to a fresh picocli command instance and describes a command class. */
final class PicocliAdapter {
    private static final ObjectMapper JSON = new ObjectMapper();

    private PicocliAdapter() {
    }

    static CommandInfo describe(Class<? extends ShellCommand> type) {
        CommandLine.Command cmd = type.getAnnotation(CommandLine.Command.class);
        if (cmd == null || cmd.name().isEmpty() || cmd.name().equals("<main class>")) {
            throw new IllegalArgumentException(type.getName() + " needs a picocli @Command with a name");
        }
        Accepts a = type.getAnnotation(Accepts.class);
        Emits e = type.getAnnotation(Emits.class);
        Confirm c = type.getAnnotation(Confirm.class);
        List<CommandInfo.OptionInfo> opts = new ArrayList<>();
        for (OptionSpec o : commandLine(newInstance(type)).getCommandSpec().options()) {
            opts.add(new CommandInfo.OptionInfo(List.of(o.names()), String.join(" ", o.description()), values(o)));
        }
        return new CommandInfo(cmd.name(), List.copyOf(opts), a == null ? InputKind.TEXT : a.value(),
                e == null ? OutputKind.TEXT : e.value(), Optional.ofNullable(c).map(Confirm::value));
    }

    static ShellCommand bind(Class<? extends ShellCommand> type, List<Object> args) {
        ShellCommand instance = newInstance(type);
        try {
            commandLine(instance).parseArgs(args.stream().map(PicocliAdapter::asString).toArray(String[]::new));
        } catch (CommandLine.UnmatchedArgumentException ex) {
            throw new IllegalArgumentException("unknown option or unexpected argument", ex);
        } catch (CommandLine.ParameterException ex) {
            // picocli's text echoes the offending value; name only the option or parameter
            String what = ex.getArgSpec() == null ? "" : " for " + ex.getArgSpec().paramLabel();
            throw new IllegalArgumentException("invalid or missing value" + what, ex);
        } catch (CommandLine.PicocliException ex) {
            throw new IllegalArgumentException("invalid arguments", ex);
        }
        return instance;
    }

    /** Script input must never reach the filesystem: no @argfiles (also in subcommands), no env or system-property switches. */
    private static CommandLine commandLine(ShellCommand instance) {
        CommandLine cl = new CommandLine(instance);
        cl.setExpandAtFiles(false); // recursive: applies to subcommands too
        return cl;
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
            throw new IllegalArgumentException("argument is not a JSON value: " + ex.getOriginalMessage(), ex);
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
