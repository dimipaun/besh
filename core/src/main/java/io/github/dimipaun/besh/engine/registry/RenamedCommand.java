package io.github.dimipaun.besh.engine.registry;

import io.github.dimipaun.besh.api.Context;
import io.github.dimipaun.besh.api.Input;
import io.github.dimipaun.besh.api.Output;
import io.github.dimipaun.besh.api.Record;
import io.github.dimipaun.besh.api.ShellCommand;

/** Runs a renamed built-in: the built-ins hard-code their own name in errors, so a leading one is replaced (F61). */
final class RenamedCommand implements ShellCommand {
    private final ShellCommand delegate;
    private final String oldPrefix;
    private final String newPrefix;

    RenamedCommand(ShellCommand delegate, String oldName, String newName) {
        this.delegate = delegate;
        this.oldPrefix = oldName + ": ";
        this.newPrefix = newName + ": ";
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
