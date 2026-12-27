package io.github.dimipaun.besh.engine.registry;

import io.github.dimipaun.besh.api.ConfirmWhen;
import io.github.dimipaun.besh.api.Context;
import io.github.dimipaun.besh.api.Input;
import io.github.dimipaun.besh.api.Output;
import io.github.dimipaun.besh.api.Record;
import io.github.dimipaun.besh.api.ShellCommand;
import java.util.Optional;

/** Runs a renamed built-in: the built-ins hard-code their own name in errors, so a leading one is replaced (F61). */
class RenamedCommand implements ShellCommand {
    private final ShellCommand delegate;
    private final String oldPrefix;
    private final String newPrefix;

    RenamedCommand(ShellCommand delegate, String oldName, String newName) {
        this.delegate = delegate;
        this.oldPrefix = oldName + ": ";
        this.newPrefix = newName + ": ";
    }

    /** Keeps {@link ConfirmWhen} visible: the registry promises it on every instance of such a class. */
    static RenamedCommand of(ShellCommand command, String oldName, String newName) {
        return command instanceof ConfirmWhen cw ? new Asking(command, cw, oldName, newName)
                : new RenamedCommand(command, oldName, newName);
    }

    private static final class Asking extends RenamedCommand implements ConfirmWhen {
        private final ConfirmWhen asked;

        Asking(ShellCommand command, ConfirmWhen asked, String oldName, String newName) {
            super(command, oldName, newName);
            this.asked = asked;
        }

        @Override
        public Optional<String> confirmPrompt() {
            return asked.confirmPrompt();
        }
    }

    @Override
    public int run(Input in, Output out, Context ctx) {
        return delegate.run(in, new Output() {
            @Override public boolean emit(Record record) {
                return out.emit(record);
            }

            @Override public boolean print(String line) {
                return out.print(line);
            }

            @Override public void err(String message) {
                out.err(message != null && message.startsWith(oldPrefix)
                        ? newPrefix + message.substring(oldPrefix.length()) : message);
            }
        }, ctx);
    }
}
