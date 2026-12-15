package io.github.dimipaun.besh.toolbox.filter;

import io.github.dimipaun.besh.api.ShellCommand;
import java.util.List;

/** The record filters, registered explicitly by the shell builder. */
public final class FilterCommands {
    private FilterCommands() {
    }

    /**
     * Returns the filter command classes.
     *
     * @return select, get, sort, uniq, head, tail, count and group
     */
    public static List<Class<? extends ShellCommand>> all() {
        return List.of(Select.class, Get.class, Sort.class, Uniq.class, Head.class, Tail.class, Count.class, Group.class);
    }
}
