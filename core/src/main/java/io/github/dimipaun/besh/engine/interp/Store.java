package io.github.dimipaun.besh.engine.interp;

import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * The variables of one run and their running logical size. The size of an entry is 16 + the name's length + the
 * value's logical size (see {@link Expander#size}); {@code maxVariableBytes} bounds the sum, so it is one budget
 * for the whole store. A copy (for {@code $(...)}, a block, a stage) starts with the same total, so a child run
 * can only add what the parent had left.
 */
final class Store {
    final Map<String, Object> vars = new LinkedHashMap<>();
    private final Map<String, Long> sizes = new HashMap<>();
    private final Map<Object, Long> measured = new IdentityHashMap<>(); // containers by identity: values are immutable
    long used;

    /** The logical size of a container held in this store, or null. */
    Long measured(Object v) {
        return v instanceof String ? null : measured.get(v);
    }

    Store copy() {
        Store c = new Store();
        c.vars.putAll(vars);
        c.sizes.putAll(sizes);
        c.measured.putAll(measured);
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
        Object old = vars.put(name, value);
        if (old != null) {
            measured.remove(old);
        }
        if (value != null && !(value instanceof String) && !(value instanceof Number || value instanceof Boolean)) {
            measured.put(value, size);
        }
    }

    static long entry(String name, long size) {
        return Expander.ELEMENT + name.length() + size;
    }
}
