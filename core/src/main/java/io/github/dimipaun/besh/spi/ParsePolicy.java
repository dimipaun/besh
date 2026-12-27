package io.github.dimipaun.besh.spi;

import java.util.List;
import picocli.CommandLine;
import picocli.CommandLine.Model.CommandSpec;

/**
 * Lets a host adjust how the arguments of its own commands are parsed, for example to keep option spellings its
 * users rely on. Built-ins ignore it. Set with {@code ShellBuilder.parsePolicy}.
 *
 * <p>All methods may be called from several threads at once.
 *
 * <p>These parser settings are safety rules, so besh sets them again after {@link #configure}, on subcommands too,
 * and for built-ins as well. They keep picocli from reading a file, or from taking a loosely spelled or quoted
 * argument for an option:
 * <ul>
 * <li>off: {@code @file} expansion, abbreviated and case-insensitive names of options and subcommands,
 *     {@code trimQuotes}, and {@code collectErrors}, which would run a command whose arguments did not parse;</li>
 * <li>the end-of-options delimiter is {@code --};</li>
 * <li>a command's {@code preprocessor} is the one it declares, because a preprocessor can change arguments after the
 *     authorizer saw them: use {@link #rewrite};</li>
 * <li>interactive options and positional parameters are ordinary ones that need a value on the command line, so the
 *     server's standard input is never read. {@code build()} fails where picocli cannot do this: in an
 *     {@code @ArgGroup}, in a repeatable subcommand, in one mixin added twice, next to two positional parameters
 *     that picocli calls equal (same index and label), and where the place of one without an {@code index} is
 *     unclear: next to one in an {@code @ArgGroup}, next to one with an index range such as {@code 0..1}, or when a
 *     mixin has positional parameters and only some of the command's have an {@code index}. Otherwise parameters
 *     without an {@code index}, those of mixins too, take their values in declaration order.</li>
 * </ul>
 * Other settings are not reset although they change what an argument means, so an authorizer that looks at arguments
 * must allow for the ones you set. With repeated options allowed, it must check every occurrence, {@code --name=x}
 * included, because the last one before a literal {@code --} wins; with enum <em>values</em> in any case, it must
 * compare ignoring case. The same goes for another {@code separator}, a default value provider, {@code limitSplit},
 * {@code stopAtPositional}, {@code allowOptionsAsOptionParameters}, {@code toggleBooleanFlags} with a repeated flag,
 * and {@code unmatchedArgumentsAllowed}. Whatever you set, a value attached to an option whose value is optional
 * ({@code --name=x}) is refused when picocli would read it as an option of its own. Code that a command class
 * declares itself, such as a preprocessor, a parameter consumer or a converter, is the host's own responsibility.
 */
public interface ParsePolicy {

    /**
     * Adjusts picocli's parser, for example to accept enum values in any case or a repeated option. It runs in
     * {@code build()} and again for every parser besh makes, so for every bind and every rewrite, possibly on
     * several threads. A throw fails {@code build()}; later it gives the user the fixed {@code invalid arguments}.
     *
     * @param commandLine a new parser for one host command, not shared with any other call
     */
    default void configure(CommandLine commandLine) {
    }

    /**
     * Rewrites the expanded arguments before they are authorized and bound, for example an old option name to the
     * new one. The authorizer, the audit entry, {@code Context.rawArgs()} and the parser all get the result.
     *
     * <p>It may run several times for one command, also on placeholder text for values that are not known yet, so
     * the result must depend only on the inputs. It must neither turn an argument without a leading {@code -} into
     * an option nor drop a literal {@code --}: the check for options hidden in computed values looks at the
     * arguments before the rewrite. A throw or a null result gives the user the fixed {@code invalid arguments}.
     *
     * @param spec the command's options, from a parser made for this call and set up by {@link #configure}
     * @param args the typed values, unmodifiable; an element may be null (JSON null), which {@code List.copyOf}
     *     refuses. Pass a value on as the same object unless you mean to change it
     * @return the arguments to use; the default returns {@code args}
     */
    default List<Object> rewrite(CommandSpec spec, List<Object> args) {
        return args;
    }

    /**
     * Returns the text to show for a parse error. The default shows nothing of picocli's own message, because that
     * may echo an argument value.
     *
     * @param error the parse error
     * @return the text, without position or command name; null, or a throw, gives the fixed {@code invalid arguments}
     */
    default String describe(CommandLine.ParameterException error) {
        return null;
    }
}
