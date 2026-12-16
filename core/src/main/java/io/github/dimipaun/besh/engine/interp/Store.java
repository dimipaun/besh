package io.github.dimipaun.besh.engine.interp;

import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * The variables of one run and their running logical size. The size of an entry is 1 + the name's length + the
 * value's logical size (see {@link Expander#size}); {@code maxVariableBytes} bounds the sum, so it is one budget
 * for the whole store. A copy (for {@code $(...)}, a block, a stage) starts with the same total, so a child run
 * can only add what the parent had left.
 */
final class Store {
    final Map<String, Object> vars = new LinkedHashMap<>();
    private final Map<String, Long> sizes = new HashMap<>();
    long used;

    Store copy() {
        Store c = new Store();
        c.vars.putAll(vars);
        c.sizes.putAll(sizes);
        c.used = used;
        return c;
    }

    /** True if {@code name = value} (of logical {@code size}) fits in {@code max}; nothing changes. */
    boolean fits(String name, long size, long max) {
        return used - sizes.getOrDefault(name, 0L) + entry(name, size) <= max;
    }

    void put(String name, Object value, long size) {
        used += entry(name, size) - sizes.getOrDefault(name, 0L);
        sizes.put(name, entry(name, size));
        vars.put(name, value);
    }

    static long entry(String name, long size) {
        return 1 + name.length() + size;
    }
}
