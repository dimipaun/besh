package io.github.dimipaun.besh.record;

import io.github.dimipaun.besh.api.Record;
import io.github.dimipaun.besh.spi.Limits;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.function.ToLongFunction;

/**
 * The one logical size function of the memory budget: the interpreter charges captures and variables with it,
 * and commands and pipes charge the rows they keep or queue with the same walk ({@link #cost}).
 */
public final class RecordSize {
    /** Physical overhead charged per record, map or list (a text record is ~250 bytes in memory). */
    public static final int CONTAINER = 64;
    /** Floor charged per element or String. */
    public static final int ELEMENT = 16;
    /** Test-only: told of each node walked. Null (a plain read, no shared write) in production. */
    public static java.util.function.LongConsumer walkHook;

    private RecordSize() {
    }

    private static final class TooDeep extends RuntimeException {
        TooDeep() {
            super(null, null, false, false);
        }
    }

    /**
     * Logical size of a value, counting past {@code cap} no further; Long.MAX_VALUE if it nests deeper than
     * {@code maxDepth}. {@code special} may price a value of its own (return -1 for "not mine").
     *
     * @param v the value
     * @param cap where counting stops
     * @param maxDepth the deepest nesting allowed
     * @param special prices a value of its own, or returns -1
     * @return the size; only known to be more than {@code cap} once it passes that
     */
    public static long size(Object v, long cap, int maxDepth, ToLongFunction<Object> special) {
        long[] n = {0};
        try {
            walk(v, n, cap, 0, maxDepth, special);
        } catch (TooDeep e) {
            return Long.MAX_VALUE;
        }
        return n[0];
    }

    /**
     * The same without special prices.
     *
     * @param v the value
     * @param cap where counting stops
     * @param maxDepth the deepest nesting allowed
     * @return the size, as in the other method
     */
    public static long size(Object v, long cap, int maxDepth) {
        return size(v, cap, maxDepth, o -> -1);
    }

    /**
     * What keeping {@code v} as one element costs the budget ({@code maxVariableBytes}, the budget's limit).
     * Always more than the limit if it is bigger than that or nested too deeply, so a charge of it fails.
     *
     * @param v the element
     * @param limits the limits that apply
     * @return the cost
     */
    public static long cost(Object v, Limits limits) {
        long max = limits.maxVariableBytes();
        long s = size(v, max, Math.max(limits.maxVarNestingDepth(), limits.maxLiteralNestingDepth()));
        return s == Long.MAX_VALUE ? Long.MAX_VALUE / 2 : s + ELEMENT;
    }

    private static void walk(Object v, long[] n, long cap, int depth, int maxDepth, ToLongFunction<Object> special) {
        java.util.function.LongConsumer hook = walkHook;
        if (hook != null) {
            hook.accept(1);
        }
        if (n[0] > cap) {
            return;
        }
        long own = special.applyAsLong(v);
        if (own >= 0) {
            n[0] += own;
            return;
        }
        if ((v instanceof Map || v instanceof Iterable || v instanceof Record) && depth >= maxDepth) {
            throw new TooDeep();
        }
        if (v instanceof String s) {
            n[0] += ELEMENT + (s.length() > cap ? cap + 1 : s.getBytes(StandardCharsets.UTF_8).length);
        } else if (v instanceof Record r) {
            n[0] += CONTAINER;
            walk(r.isText() ? r.line() : r.fields(), n, cap, depth, maxDepth, special);
        } else if (v instanceof Map<?, ?> m) {
            n[0] += CONTAINER;
            for (Map.Entry<?, ?> e : m.entrySet()) {
                n[0] += 2 * ELEMENT;
                walk(e.getKey(), n, cap, depth + 1, maxDepth, special);
                walk(e.getValue(), n, cap, depth + 1, maxDepth, special);
                if (n[0] > cap) {
                    return;
                }
            }
        } else if (v instanceof Iterable<?> it) {
            n[0] += CONTAINER;
            for (Object o : it) {
                n[0] += ELEMENT;
                walk(o, n, cap, depth + 1, maxDepth, special);
                if (n[0] > cap) {
                    return;
                }
            }
        } else if (v instanceof BigInteger b) { // a 999-digit number is ~470 bytes, not 16
            n[0] += 32 + b.bitLength() / 8;
        } else if (v instanceof BigDecimal d) {
            n[0] += 64 + d.unscaledValue().bitLength() / 8;
        } else {
            n[0] += ELEMENT;
        }
    }
}
