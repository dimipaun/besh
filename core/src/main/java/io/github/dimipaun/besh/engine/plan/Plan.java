package io.github.dimipaun.besh.engine.plan;

import io.github.dimipaun.besh.api.ShellService.Item;
import io.github.dimipaun.besh.lang.Position;
import java.util.List;

/**
 * The planner's verdict. Callers (T20/T21): hold {@link Ok#confirmations()} back while anything is missing and
 * when the request is already {@code confirmed} (F38); turn a thrown exception into a 500 that does not echo
 * its message; a kind error ({@link Invalid}) points at the downstream stage until T7 records pipe positions;
 * duplicate {@code @Confirm} commands yield duplicate items.
 */
public sealed interface Plan {

    /**
     * The script may run.
     *
     * @param confirmations one item per {@code @Confirm} command, in source order; the caller issues them only
     *     once no file or variable is missing (F38)
     */
    record Ok(List<Item> confirmations) implements Plan {
        public Ok { confirmations = List.copyOf(confirmations); }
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
