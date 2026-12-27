package io.github.dimipaun.besh.api;

import java.util.Optional;

/**
 * Implemented by a command class whose need for the user's confirmation depends on its options: a read passes
 * silently, the destructive form of the same command asks. {@link Confirm} on the class always asks; a class with
 * both shows the text of {@link #confirmPrompt()} when there is one, and the text of the annotation otherwise.
 *
 * <p>What besh guarantees:
 * <ul>
 *   <li>The script is planned before any of it runs. When all arguments are known then, the method is asked with
 *       them, unless the authorizer refuses them: then nothing is bound and besh shows the annotation's text or a
 *       fixed one, because the authorizer may allow them by the time the confirmed request arrives. When some are
 *       computed while running ({@code $(...)}, a variable the script binds, a spread), it is asked with the
 *       placeholder {@code <computed>} in their place, or with {@code 0} where that text does not bind; besh then
 *       shows the returned text or a generic one, or nothing when the method returns empty. With a spread among
 *       them it never shows the returned text, because a spread of no or several values moves the arguments after
 *       it.</li>
 *   <li>It is asked again on the instance that is about to run. A prompt that planning did not announce for that
 *       place in the script refuses the command: {@code run} is not called.</li>
 *   <li>An argument computed while running cannot smuggle in an option: when it expands to text that starts with
 *       {@code -}, the command is refused. Allowed are {@code --name=$x}, where the literal text before the first
 *       expansion holds a {@code =}, and everything after a literal {@code --}. Such an argument is refused as well
 *       when its value is no JSON value, for example a {@code Date}, an enum or a {@code UUID} that host code put
 *       in a record.</li>
 * </ul>
 *
 * <p>What besh does not guard, so the host must:
 * <ul>
 *   <li><b>Option names without a leading {@code -}.</b> A computed value equal to such a name binds the option and
 *       is not refused. Declare every option of the command with a leading {@code -}. The same holds for the
 *       names of picocli subcommands: a computed value can select one.</li>
 *   <li>A host rewrite of the arguments that turns a word without a leading {@code -} into an option, or that drops
 *       a literal {@code --}: the check reads the words as they were before the rewrite.</li>
 *   <li>The wording. A place in the script that was announced runs even if the question there is now a different one,
 *       or if the user saw only the generic text.</li>
 * </ul>
 */
public interface ConfirmWhen {

    /**
     * Returns the question to show the user, or empty when these options need no confirmation. The host decides what
     * counts as already confirmed: a dry run, or a {@code --confirm} option of its own, returns empty.
     *
     * <p>Called after the options are bound and before {@code run}, possibly several times, on instances that never
     * run, and possibly before the authorizer has seen the real arguments. So the answer must depend only on the
     * bound options, with no input, output or side effect. A placeholder may be bound where a real
     * value is expected; do not look it up.
     *
     * <p>A throw, a null or a blank text counts as "may need confirmation": planning shows the generic text, and a
     * command that was not announced is refused.
     *
     * @return the question, or empty for no confirmation; never null
     */
    Optional<String> confirmPrompt();
}
