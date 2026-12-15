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

    /** Numbers compare numerically, everything else by its text; missing values sort first. */
    static final Comparator<Object> ORDER = (a, b) -> {
        if (a == null || b == null) return a == b ? 0 : a == null ? -1 : 1;
        if (a instanceof Number x && b instanceof Number y) return Double.compare(x.doubleValue(), y.doubleValue());
        return String.valueOf(a).compareTo(String.valueOf(b));
    };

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
