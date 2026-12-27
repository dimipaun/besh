package io.github.dimipaun.besh.engine.plan;

import io.github.dimipaun.besh.api.ConfirmWhen;
import io.github.dimipaun.besh.api.ShellService.Item;
import io.github.dimipaun.besh.lang.Position;
import io.github.dimipaun.besh.lang.ast.Node;
import java.util.List;
import java.util.Set;

/**
 * The planner's verdict. Callers (T20/T21): hold {@link Ok#confirmations()} back while anything is missing and
 * when the request is already {@code confirmed} (F38); turn a thrown exception into a 500 that does not echo
 * its message; a kind error ({@link Invalid}) points at the downstream stage until T7 records pipe positions;
 * duplicate {@code @Confirm} commands yield duplicate items.
 */
public sealed interface Plan {

    /**
     * The script may run. The two sets tell the run what planning could not settle; it matches them by the position
     * of the node in the same syntax tree. A command absent from {@code asked} was not announced, so its prompt is
     * refused; a word absent from {@code computed} is not checked.
     *
     * @param confirmations one item per {@code @Confirm} command and per {@link ConfirmWhen} command that asks or may
     *     ask, also when the authorizer refused its arguments at planning (D28), in source order; the caller issues
     *     them only once no file or variable is missing (F38)
     * @param asked the {@link Node.Command#position()} of every command that has an item in {@code confirmations}. A
     *     {@code ConfirmWhen} command elsewhere that returns a prompt at run time is refused
     * @param computed the {@link Node.Word#position()} of the argument words of {@code ConfirmWhen} commands that the
     *     run must check, whether or not the command has an item: every word {@link PlanArguments#computed} names.
     *     When planning could not expand the arguments ({@code known} is empty although {@code computed} names no
     *     word, or a {@code standIn} it asked for is empty), the command gets the generic item, and every other word
     *     with a part that is not literal is listed too, also when that part is inside double quotes, because the
     *     user was not shown its value. A word of literal text only is never listed. The run refuses a listed word
     *     as F65 says
     */
    record Ok(List<Item> confirmations, Set<Position> asked, Set<Position> computed) implements Plan {
        public Ok {
            confirmations = List.copyOf(confirmations);
            asked = Set.copyOf(asked);
            computed = Set.copyOf(computed);
        }

        /**
         * A plan made without looking at arguments: both sets are empty, even when there are items. A run given
         * these sets refuses every {@link ConfirmWhen} prompt; it cannot recognize a computed option, but one that
         * makes the command ask is refused with the prompt.
         *
         * @param confirmations as above
         */
        public Ok(List<Item> confirmations) {
            this(confirmations, Set.of(), Set.of());
        }
    }

    /**
     * Unknown or not allowed, indistinguishable by design (F50).
     *
     * @param commands every such command word the user typed, in first-seen order
     */
    record Denied(List<String> commands) implements Plan {
        public Denied { commands = List.copyOf(commands); }
    }

    /** A plan error among commands the user may run (the 400 case). Never names any other command. */
    record Invalid(String message, Position position) implements Plan {}
}
