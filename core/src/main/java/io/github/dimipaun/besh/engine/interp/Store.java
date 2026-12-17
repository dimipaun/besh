package io.github.dimipaun.besh.engine.interp;

import java.util.Collections;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * The variables of one run and their running logical size. The size of an entry is 16 + the name's length + the
 * value's logical size (see {@link Expander#size}); {@code used} is the sum over the visible variables and
 * {@code maxVariableBytes} bounds it, so a copy (for {@code $(...)}, a block) can only add what its parent had
 * left. Separately, what this store itself holds alive is charged to the session {@link Budget}: its own entries
 * (an inherited entry is charged by the store that owns it), plus the one shared snapshot its stages see. The
 * caller charges the cost of a {@link #copy()} ({@link #copyCost()}) and releases it; {@link #close()} releases
 * the rest.
 */
class Store { // not final: tests inject a throwing copy()
    final Map<String, Object> vars = new LinkedHashMap<>();
    private final Budget budget;
    private final Map<String, Long> sizes = new HashMap<>();
    private final Map<String, Long> own = new HashMap<>(); // entries this store charged itself
    private final Map<Object, Long> measured = new IdentityHashMap<>(); // containers by identity: values are immutable
    private Map<String, Object> snap;
    private long snapCharge;
    long used;
    private long charged;

    Store(Budget budget) {
        this.budget = budget;
    }

    /** The logical size of a container held in this store, or null. */
    Long measured(Object v) {
        return v instanceof String ? null : measured.get(v);
    }

    /** What {@link #copy()} and {@link #snapshot()} allocate: a map node per variable. */
    long copyCost() {
        return (long) vars.size() * Expander.CONTAINER;
    }

    /** A copy sharing the values; the caller has charged {@link #copyCost()} and releases it. */
    Store copy() {
        Store c = new Store(budget);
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

    /**
     * Stores the value, charging the budget for this store's own entry less {@code credit} (what the caller
     * already holds charged for this very value); false, and nothing changes, if the budget refuses.
     */
    boolean put(String name, Object value, long size, long credit) {
        long e = entry(name, size);
        long delta = e - own.getOrDefault(name, 0L);
        if (!budget.tryCharge(delta - credit)) {
            return false;
        }
        charged += delta;
        own.put(name, e);
        used += e - sizes.getOrDefault(name, 0L);
        sizes.put(name, e);
        Object old = vars.put(name, value);
        if (old != null) {
            measured.remove(old);
        }
        if (value != null && !(value instanceof String) && !(value instanceof Number || value instanceof Boolean)) {
            measured.put(value, size);
        }
        dropSnapshot();
        return true;
    }

    /** One immutable copy of the variables per version, shared by every stage; null if the budget refuses it. */
    Map<String, Object> snapshot() {
        if (snap == null) {
            long cost = copyCost();
            if (!budget.tryCharge(cost)) {
                return null;
            }
            snapCharge = cost;
            snap = Collections.unmodifiableMap(new LinkedHashMap<>(vars));
        }
        return snap;
    }

    private void dropSnapshot() {
        if (snap != null) {
            budget.release(snapCharge);
            snap = null;
            snapCharge = 0;
        }
    }

    /** Gives back everything this store charged; the variables stay readable. */
    void close() {
        dropSnapshot();
        budget.release(charged);
        charged = 0;
        own.clear();
    }

    /** Containers the identity cache keeps alive, for the retention test. */
    int retained() {
        return measured.size();
    }

    /** What this store holds charged (own entries and snapshot), for the self-check. */
    long charged() {
        return charged + snapCharge;
    }

    /** Sum of the visible variables' entry sizes, recomputed from scratch (the property {@code used} must equal). */
    long recomputed(int maxDepth) {
        long n = 0;
        for (Map.Entry<String, Object> e : vars.entrySet()) {
            n += entry(e.getKey(), Expander.size(e.getValue(), Long.MAX_VALUE / 4, maxDepth));
        }
        return n;
    }

    static long entry(String name, long size) {
        return Expander.ELEMENT + name.length() + size;
    }
}
