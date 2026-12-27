package io.github.dimipaun.besh.security;

import io.github.dimipaun.besh.spi.Authorizer;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Predicate;

/**
 * Allows commands by exact name, for every user, optionally narrowed by a predicate over the resolved
 * arguments. Anything not listed is denied. The predicate is consulted before the command runs, and also while the
 * script is planned, for arguments known then; a predicate that throws, or null arguments, deny.
 */
public final class AllowListAuthorizer implements Authorizer {
    private static final Predicate<List<Object>> ANY = args -> true;

    private final Map<String, Predicate<List<Object>>> allowed;

    private AllowListAuthorizer(Map<String, Predicate<List<Object>>> allowed) {
        this.allowed = Map.copyOf(allowed);
    }

    /**
     * Creates an authorizer allowing the named commands with any arguments.
     *
     * @param commands the command names to allow
     * @return the authorizer
     */
    public static AllowListAuthorizer of(String... commands) {
        Map<String, Predicate<List<Object>>> m = new HashMap<>();
        for (String c : commands) {
            m.put(c, ANY);
        }
        return new AllowListAuthorizer(m);
    }

    /**
     * Returns a copy that also allows a command with any arguments.
     *
     * @param command the command name
     * @return the new authorizer
     */
    public AllowListAuthorizer allowing(String command) {
        return allowing(command, ANY);
    }

    /**
     * Returns a copy that also allows a command when the predicate accepts its resolved arguments.
     *
     * @param command the command name
     * @param argsPredicate accepts or refuses one invocation's resolved arguments
     * @return the new authorizer
     */
    public AllowListAuthorizer allowing(String command, Predicate<List<Object>> argsPredicate) {
        Map<String, Predicate<List<Object>>> m = new HashMap<>(allowed);
        m.put(command, argsPredicate);
        return new AllowListAuthorizer(m);
    }

    @Override
    public boolean mayRun(String user, String command) {
        return command != null && allowed.containsKey(command);
    }

    @Override
    public boolean mayRun(String user, String command, List<Object> args) {
        if (command == null || args == null) {
            return false;
        }
        Predicate<List<Object>> p = allowed.get(command);
        if (p == null) {
            return false;
        }
        try {
            return p.test(args);
        } catch (RuntimeException e) {
            return false; // fail closed
        }
    }
}
