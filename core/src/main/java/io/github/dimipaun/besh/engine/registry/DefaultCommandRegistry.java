package io.github.dimipaun.besh.engine.registry;

import io.github.dimipaun.besh.api.*;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.ServiceLoader;

/** A registry fed by explicit registrations and by {@link CommandProvider}s (D17). */
public final class DefaultCommandRegistry implements CommandRegistry {
    private final Map<String, CommandInfo> infos = new LinkedHashMap<>();
    private final Map<String, Class<? extends ShellCommand>> types = new LinkedHashMap<>();

    /** Creates an empty registry. */
    public DefaultCommandRegistry() {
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
     * @throws IllegalArgumentException if the class is not a command or its name is taken
     */
    public synchronized DefaultCommandRegistry register(Class<? extends ShellCommand> type) {
        CommandInfo info = PicocliAdapter.describe(type);
        if (types.putIfAbsent(info.name(), type) != null) {
            throw new IllegalArgumentException("command '" + info.name() + "' is already registered");
        }
        infos.put(info.name(), info);
        return this;
    }

    /**
     * Registers every command a provider supplies.
     *
     * @param provider the provider
     * @return this registry
     */
    public DefaultCommandRegistry register(CommandProvider provider) {
        provider.commands().forEach(this::register);
        return this;
    }

    @Override
    public synchronized Collection<CommandInfo> commands() {
        return List.copyOf(infos.values());
    }

    @Override
    public synchronized Optional<CommandInfo> find(String name) {
        return Optional.ofNullable(infos.get(name));
    }

    @Override
    public ShellCommand instantiate(String name, List<Object> args) {
        Class<? extends ShellCommand> type;
        synchronized (this) {
            type = types.get(name);
        }
        if (type == null) {
            throw new IllegalArgumentException("unknown command '" + name + "'");
        }
        return PicocliAdapter.bind(type, args);
    }
}
