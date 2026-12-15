package io.github.dimipaun.besh.toolbox.filter;

import io.github.dimipaun.besh.api.Context;
import io.github.dimipaun.besh.api.Output;
import io.github.dimipaun.besh.api.Record;
import java.util.Comparator;
import java.util.Map;

/** Shared helpers: the polymorphic key (field on records, line on text) and the buffered-row cap (F45). */
final class Rows {
    private Rows() {
    }

    /** The named field, or for no field the text line, or for a structured record its field map. */
    static Object key(Record r, String field) {
        if (field != null) return r.fields().get(field);
        return r.isText() ? r.line() : r.fields();
    }

    /** Total order: null (or missing) < numbers (numerically) < everything else (by its text). */
    static final Comparator<Object> ORDER = (a, b) -> {
        int ra = rank(a), rb = rank(b);
        if (ra != rb) return Integer.compare(ra, rb);
        if (ra == 1) return Double.compare(((Number) a).doubleValue(), ((Number) b).doubleValue());
        return ra == 0 ? 0 : String.valueOf(a).compareTo(String.valueOf(b));
    };

    private static int rank(Object o) {
        return o == null ? 0 : o instanceof Number ? 1 : 2;
    }

    private static final Object MISSING = new Object();

    /** A hash key where Integer 1 and Long 1 agree and missing/null cannot collide with any real value. */
    static Object norm(Object v) {
        if (v == null) return MISSING;
        if (v instanceof Integer || v instanceof Short || v instanceof Byte) return ((Number) v).longValue();
        return v;
    }

    /** True once the pipeline is cancelled; the caller stops with {@link #CANCELLED}. */
    static boolean cancelled(Context ctx) {
        return ctx.isCancelled();
    }

    /** The status for a cancelled run, as for the execution time limit. */
    static final int CANCELLED = 124;

    /** Parses-time check shared by head and tail: reports and returns true when n is negative. */
    static boolean negative(String cmd, int n, Output out) {
        if (n >= 0) return false;
        out.err(cmd + ": -n must not be negative");
        return true;
    }

    /** Reports the cap error and returns the failing status when {@code size} exceeds the limit. */
    static boolean overCap(String cmd, int size, Context ctx, Output out) {
        int max = ctx.limits().maxBufferedRows();
        if (size <= max) return false;
        out.err(cmd + ": more than " + max + " rows to buffer (limit maxBufferedRows)");
        return true;
    }

    static Object get(Map<String, Object> fields, String dotted) {
        Object cur = fields;
        for (String part : dotted.split("\\.")) {
            if (!(cur instanceof Map<?, ?> m) || !m.containsKey(part)) return null;
            cur = m.get(part);
        }
        return cur;
    }
}
