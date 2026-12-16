package io.github.dimipaun.besh.toolbox.logic;

import io.github.dimipaun.besh.api.ShellCommand;
import java.util.List;

/** The logic built-ins: grep, where, test and each. The shell registers them explicitly. */
public final class LogicCommands {
    private LogicCommands() {
    }

    /**
     * Returns the logic command classes.
     *
     * @return the command classes
     */
    public static List<Class<? extends ShellCommand>> all() {
        return List.of(Grep.class, Where.class, TestCommand.class, Each.class);
    }
}
