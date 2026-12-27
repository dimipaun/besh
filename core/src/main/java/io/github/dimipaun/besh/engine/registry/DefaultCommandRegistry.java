package io.github.dimipaun.besh.engine.registry;

import io.github.dimipaun.besh.api.*;
import io.github.dimipaun.besh.spi.ParsePolicy;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.ServiceLoader;
import picocli.CommandLine.Command;
import picocli.CommandLine.ParameterException;

/** A registry fed by explicit registrations and by {@link CommandProvider}s (D17). */
public final class DefaultCommandRegistry implements CommandRegistry {
    /** The one built-in that cannot be renamed: the parser allows a block only after this literal name (F86). */
    private static final String BLOCK_COMMAND = "each";

    /** How host commands are parsed; null for the strict parser. */
    private final ParsePolicy policy;
    /** The commands by canonical name. */
    private Map<String, Entry> entries = new LinkedHashMap<>();
    /** The canonical name for every name and alias. */
    private Map<String, String> names = new HashMap<>();

    /** One command; {@code builtin} is a built-in's original name, null for a host command. */
    private record Entry(CommandInfo info, Class<? extends ShellCommand> type, String builtin) {
        /** Says who owns {@code name}, for a clash message. */
        String owner(String name) {
            if (builtin != null) {
                return "the built-in '" + info.name() + "'"
                        + (builtin.equals(info.name()) ? "" : " (renamed from '" + builtin + "')");
            }
            return (name.equals(info.name()) ? "" : "alias '" + name + "' of ")
                    + "command '" + info.name() + "' (" + type.getName() + ")";
        }
    }

    /** Creates an empty registry. */
    public DefaultCommandRegistry() {
        this(null);
    }

    /**
     * Creates an empty registry that parses the arguments of host commands with a policy. For {@code ShellBuilder},
     * which lives in another package; hosts call {@code ShellBuilder.parsePolicy}.
     *
     * @param policy the policy, or null for the strict parser
     */
    public DefaultCommandRegistry(ParsePolicy policy) {
        this.policy = policy;
    }

    /**
     * Creates a registry holding every provider ServiceLoader finds.
     *
     * @return the registry
     */
    public static DefaultCommandRegistry withServiceLoader() {
        DefaultCommandRegistry r = new DefaultCommandRegistry();
        ServiceLoader.load(CommandProvider.class).forEach(r::register);
        return r;
    }

    /**
     * Registers one command class.
     *
     * @param type a {@link ShellCommand} with a named picocli {@code @Command}
     * @return this registry
     * @throws IllegalArgumentException if the class is not a command, or its name or an alias is taken
     */
    public synchronized DefaultCommandRegistry register(Class<? extends ShellCommand> type) {
        return registerAll(List.of(type));
    }

    /**
     * Registers the built-ins under their final names. Every rename is checked before anything is registered.
     * For {@code ShellBuilder}, which lives in another package; hosts call {@code ShellBuilder.renameBuiltin}.
     *
     * @param types the built-in command classes
     * @param renames pairs of a built-in's original name and its new name
     * @return this registry
     * @throws IllegalArgumentException if a rename names no built-in, repeats one, gives a blank or taken name, or
     *         renames {@code each}, whose block syntax is tied to its name
     */
    public synchronized DefaultCommandRegistry registerBuiltins(Collection<Class<? extends ShellCommand>> types,
            Collection<Map.Entry<String, String>> renames) {
        Map<String, Entry> builtins = new LinkedHashMap<>();
        for (Class<? extends ShellCommand> type : types) {
            CommandInfo info = PicocliAdapter.describe(type, null);
            builtins.put(info.name(), new Entry(info, type, info.name()));
        }
        for (Map.Entry<String, String> r : renames) {
            String from = r.getKey();
            String to = r.getValue();
            String refused = "cannot rename built-in '" + from + "' to '" + to + "': ";
            Entry e = builtins.get(from);
            if (e == null) {
                throw new IllegalArgumentException(refused + "'" + from + "' is not a built-in");
            }
            if (from.equals(BLOCK_COMMAND)) {
                throw new IllegalArgumentException(refused + "its { ... } block syntax is tied to the name");
            }
            if (!e.info().name().equals(from)) {
                throw new IllegalArgumentException(refused + "it is already renamed to '" + e.info().name() + "'");
            }
            if (to.isBlank()) {
                throw new IllegalArgumentException(refused + "the new name is blank");
            }
            CommandInfo i = e.info();
            builtins.put(from, new Entry(new CommandInfo(to, i.options(), i.accepts(), i.emits(), i.confirmPrompt()),
                    e.type(), from));
        }
        return add(builtins.values());
    }

    private DefaultCommandRegistry registerAll(Collection<Class<? extends ShellCommand>> batch) {
        return add(batch.stream().map(type -> new Entry(PicocliAdapter.describe(type, policy), type, null)).toList());
    }

    /** Works on copies, so a clash registers none of the batch. */
    private DefaultCommandRegistry add(Collection<Entry> batch) {
        Map<String, Entry> newEntries = new LinkedHashMap<>(entries);
        Map<String, String> newNames = new HashMap<>(names);
        for (Entry e : batch) {
            String canonical = e.info().name();
            claim(canonical, e, newNames, newEntries);
            newEntries.put(canonical, e);
            for (String alias : e.type().getAnnotation(Command.class).aliases()) {
                claim(alias, e, newNames, newEntries);
            }
        }
        entries = newEntries;
        names = newNames;
        return this;
    }

    private static void claim(String name, Entry e, Map<String, String> names, Map<String, Entry> entries) {
        String taken = names.putIfAbsent(name, e.info().name());
        if (taken == null) {
            return;
        }
        Entry other = entries.get(taken);
        if (other == e) { // an alias that repeats the command's own name or another of its aliases is harmless
            return;
        }
        Entry builtin = e.builtin() != null ? e : other;
        boolean renamable = builtin.builtin() != null && !builtin.builtin().equals(BLOCK_COMMAND);
        throw new IllegalArgumentException("command '" + name + "' is already registered: " + e.owner(name)
                + " clashes with " + other.owner(name)
                + (renamable ? "; give the built-in another name with ShellBuilder.renameBuiltin" : ""));
    }

    /**
     * Registers every command a provider supplies.
     *
     * @param provider the provider
     * @return this registry
     */
    public synchronized DefaultCommandRegistry register(CommandProvider provider) {
        return registerAll(provider.commands());
    }

    @Override
    public synchronized Collection<CommandInfo> commands() {
        return entries.values().stream().map(Entry::info).toList();
    }

    /**
     * Returns the command with this name or alias, or empty if there is none.
     *
     * @param name a command name or an alias
     * @return the command's info, which carries its canonical name
     */
    @Override
    public synchronized Optional<CommandInfo> find(String name) {
        return Optional.ofNullable(names.get(name)).map(canonical -> entries.get(canonical).info());
    }

    /**
     * Returns the current name of a built-in, which differs from the original one after a rename.
     *
     * @param original the built-in's original name
     * @return its current name, or {@code original} if this registry has no such built-in
     */
    @Override
    public synchronized String builtin(String original) {
        return entries.values().stream().filter(e -> original.equals(e.builtin())).map(e -> e.info().name())
                .findFirst().orElse(original);
    }

    private synchronized Entry entry(String name) {
        return entries.get(name);
    }

    /** The policy for this command, or null: built-ins ignore it, so scripts using them behave the same everywhere. */
    private ParsePolicy policyFor(Entry e) {
        return e == null || e.builtin() != null ? null : policy;
    }

    /** {@inheritDoc} Only a host command with a {@link ParsePolicy} is rewritten. */
    @Override
    public List<Object> rewrite(String name, List<Object> args) {
        Entry e = entry(name);
        ParsePolicy p = policyFor(e);
        if (p == null) {
            return args;
        }
        List<Object> rewritten = p.rewrite(PicocliAdapter.spec(e.type(), p), Collections.unmodifiableList(args));
        if (rewritten == null) {
            throw new IllegalArgumentException("the parse policy gave no arguments");
        }
        // a copy: a list the host still holds could change between the authorizer and the binder
        return Collections.unmodifiableList(new ArrayList<>(rewritten));
    }

    /** {@inheritDoc} Only the {@link ParsePolicy} of a host command can say more, and only about a parse error. */
    @Override
    public String explain(String name, RuntimeException error) {
        ParsePolicy p = policyFor(entry(name));
        if (p != null && error instanceof PicocliAdapter.BindException
                && error.getCause() instanceof ParameterException parseError) {
            try {
                String text = p.describe(parseError);
                if (text != null) {
                    return text;
                }
            } catch (VirtualMachineError fatal) {
                throw fatal;
            } catch (Throwable hostError) { // an Error from a host check gives the fixed text too
                // fall through
            }
        }
        return CommandRegistry.super.explain(name, error);
    }

    @Override
    public boolean confirmsWhen(String name) {
        Entry e = entry(name);
        return e != null && ConfirmWhen.class.isAssignableFrom(e.type());
    }

    /** {@inheritDoc} Takes the canonical name only: the caller authorizes the name it passes here. */
    @Override
    public ShellCommand instantiate(String name, List<Object> args) {
        Entry e = entry(name);
        if (e == null) {
            throw new IllegalArgumentException("unknown command '" + name + "'");
        }
        ShellCommand command = PicocliAdapter.bind(e.type(), args, policyFor(e));
        return e.builtin() == null || e.builtin().equals(name) ? command
                : RenamedCommand.of(command, e.builtin(), name);
    }
}
