package io.github.dimipaun.besh.toolbox.convert;

import io.github.dimipaun.besh.api.ShellCommand;
import java.util.List;

/** The source and converter built-ins, registered explicitly by the shell builder. */
public final class ConvertCommands {
    /** The status of a cancelled or timed-out run, as the filter commands report it. */
    static final int CANCELLED = 124;

    private ConvertCommands() {
    }

    /**
     * Returns the command classes.
     *
     * @return echo, cat, t2r, r2t, split and describe
     */
    public static List<Class<? extends ShellCommand>> all() {
        return List.of(Echo.class, Cat.class, T2r.class, R2t.class, Split.class, Describe.class);
    }
}
