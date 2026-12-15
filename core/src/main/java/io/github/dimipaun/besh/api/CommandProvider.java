package io.github.dimipaun.besh.api;

import java.util.Collection;

/**
 * Supplies command classes to a registry. Hosts register providers explicitly or through
 * {@link java.util.ServiceLoader}.
 */
public interface CommandProvider {

    /**
     * Returns the command classes; each must implement {@link ShellCommand} and carry a picocli {@code @Command}.
     *
     * @return the command classes; each must implement {@link ShellCommand} and carry a picocli {@code @Command}
     */
    Collection<Class<? extends ShellCommand>> commands();
}
