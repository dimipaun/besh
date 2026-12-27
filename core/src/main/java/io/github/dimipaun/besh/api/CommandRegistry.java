package io.github.dimipaun.besh.api;

import java.util.Collection;
import java.util.List;
import java.util.Optional;

/**
 * The set of commands a host offers, and the only seam between the engine and the option parser.
 *
 * <p>To run one command the engine takes these steps: {@link #find}, {@link #rewrite}, authorize the arguments,
 * {@link #instantiate}. While planning it may also bind placeholder text for values not known yet, which
 * skips the argument check; see {@code instantiate}. It calls {@code rewrite}, {@code explain},
 * {@code confirmsWhen} and {@code instantiate} only with a <em>canonical</em> name, which is the
 * {@link CommandInfo#name()} that {@code find} returned, never with an alias, and only after the authorizer
 * allowed that name for the user. All methods may be called from several threads at once, and both while
 * planning a script and while running it.
 *
 * <p>The default methods suit a registry with no aliases, no argument rewriting, no renamed built-ins and no
 * command that implements {@code ConfirmWhen}. A registry that wraps another must forward every one of them:
 * a default left in place would silently drop the wrapped registry's rewriting and confirmations.
 */
public interface CommandRegistry {

    /**
     * Returns every registered command.
     *
     * @return every registered command
     */
    Collection<CommandInfo> commands();

    /**
     * Returns the named command, or empty if it is not registered. An alias is accepted too; the returned info
     * then carries the canonical name, so a caller authorizes, audits and binds by {@link CommandInfo#name()} and
     * not by the name it passed in.
     *
     * <p>The engine may ask about a name before the authorizer allowed it, so a caller must not let the user
     * tell a denied command from an unknown one.
     *
     * @param name the command name as typed, canonical or an alias
     * @return the command under its canonical name, or empty if neither a command nor an alias has this name
     */
    Optional<CommandInfo> find(String name);

    /**
     * Rewrites expanded arguments before they are authorized and bound, for example an old option name to the
     * new one. The registry does not apply this inside {@link #instantiate}: to run a command, the caller passes
     * the returned list, and no other, to the authorizer, the audit entry, {@link Context#rawArgs()} and
     * {@code instantiate}. A list that holds placeholder text while planning goes to {@code instantiate} only.
     *
     * <p>The caller may rely on this: the result is never null, a value the rewrite does not touch comes back as
     * the same object ({@link Block} included), and {@code args} is not modified. A rewrite that fails, or that
     * gives null, throws; the caller then authorizes and binds nothing, and shows only what {@link #explain}
     * returns for the error.
     *
     * <p>The registry may rely on this: the caller does not modify the returned list, which may be {@code args}
     * itself. It must expect several calls for one command, also with placeholder text in place of values that
     * are not known yet, so the result may depend only on the name and the arguments. It must neither turn an
     * argument without a leading {@code -} into an option nor drop a literal {@code --}: the run-time check for
     * options hidden in computed values looks at the arguments before the rewrite.
     *
     * @param name the canonical command name
     * @param args the typed argument values; an element may be null (JSON null), which {@code List.copyOf} refuses
     * @return the arguments to authorize and bind; the default returns {@code args}
     * @throws RuntimeException if the rewrite failed
     */
    default List<Object> rewrite(String name, List<Object> args) {
        return args;
    }

    /**
     * Returns the text that may be shown to the user for an error that {@link #rewrite} or {@link #instantiate}
     * threw for this command. The exception's own message may echo an argument value, so a caller never shows
     * or logs that message and uses this text instead, with its own position and command name in front.
     *
     * <p>Never throws and never returns null: when there is nothing safe to say, the text is the fixed
     * {@code invalid arguments}. An implementation says more only when the host chose to.
     *
     * @param name the canonical command name
     * @param error the exception as it was caught, not a copy or a wrapper
     * @return the text to show, without position or command name; the default is {@code invalid arguments}
     */
    default String explain(String name, RuntimeException error) {
        return "invalid arguments";
    }

    /**
     * Returns the current name of a built-in command, which differs from its original name when the host renamed
     * it. A caller that mentions a built-in, such as the hint to insert {@code t2r}, uses this name.
     *
     * <p>The result says nothing about whether the command is registered or the user may run it. A name that is
     * not a built-in's original name comes back unchanged.
     *
     * @param original the name the built-in has when the host renames nothing
     * @return its current canonical name; the default returns {@code original}
     */
    default String builtin(String original) {
        return original;
    }

    /**
     * Tells whether the command's class implements {@code ConfirmWhen}, so that its bound options decide whether
     * it needs confirmation. The answer is about the class only: it binds nothing, is the same on every call, and
     * does not say that a given call needs confirmation. A fixed {@link Confirm} prompt is not reported here but
     * in {@link CommandInfo#confirmPrompt()}.
     *
     * <p>When this is true, every command {@link #instantiate} returns for the name implements
     * {@code ConfirmWhen}, and the other way round.
     *
     * @param name the canonical command name
     * @return true if the class implements {@code ConfirmWhen}; false otherwise, for an unknown name, and by default
     */
    default boolean confirmsWhen(String name) {
        return false;
    }

    /**
     * Creates a new instance of a command with picocli options bound from the arguments. The arguments have
     * been through {@link #rewrite}. On an error the caller shows only what {@link #explain} returns.
     *
     * <p>Before a command runs, the authorizer has allowed the same list that is bound here. While planning, the
     * engine may also bind placeholder text for values not known yet, when the authorizer has allowed only the
     * command's name, and a stand-in for a {@link Block}. An instance bound while planning is never run. So expect
     * several calls for one command, and binding must have no side effects.
     *
     * @param name the canonical command name
     * @param args the typed argument values; strings pass as-is, anything else as compact JSON; an element
     *     may be null (JSON null), which {@code List.copyOf} refuses
     * @return a command ready to run
     * @throws IllegalArgumentException if the command is unknown or the arguments do not bind
     */
    ShellCommand instantiate(String name, List<Object> args);
}
