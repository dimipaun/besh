package io.github.dimipaun.besh.api;

import java.util.Collection;
import java.util.List;
import java.util.Optional;

/** The set of commands a host offers. */
public interface CommandRegistry {

    /**
     * Returns every registered command.
     *
     * @return every registered command
     */
    Collection<CommandInfo> commands();

    /**
     * Returns the named command, or empty if it is not registered.
     *
     * @param name the command name
     * @return the named command, or empty if it is not registered
     */
    Optional<CommandInfo> find(String name);

    /**
     * Creates a new instance of a command with picocli options bound from the arguments.
     *
     * @param name the command name
     * @param args the typed argument values; strings pass as-is, anything else as compact JSON
     * @return a command ready to run
     * @throws IllegalArgumentException if the command is unknown or the arguments do not bind
     */
    ShellCommand instantiate(String name, List<Object> args);
}
