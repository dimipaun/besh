package io.github.dimipaun.besh.api;

import java.util.List;
import java.util.Optional;

/**
 * Describes one registered command, for the planner and for completion.
 *
 * @param name the command name
 * @param options the command's options
 * @param accepts the declared input kind
 * @param emits the declared output kind
 * @param confirmPrompt the {@link Confirm} prompt, if the command needs one
 */
public record CommandInfo(String name, List<OptionInfo> options, InputKind accepts, OutputKind emits,
        Optional<String> confirmPrompt) {

    /**
     * Describes one option.
     *
     * @param names the option names, for example {@code --role}
     * @param description the help text, possibly empty
     * @param values the declared candidate values, possibly empty
     */
    public record OptionInfo(List<String> names, String description, List<String> values) {
    }
}
