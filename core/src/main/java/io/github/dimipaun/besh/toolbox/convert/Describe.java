package io.github.dimipaun.besh.toolbox.convert;

import io.github.dimipaun.besh.api.*;
import io.github.dimipaun.besh.api.Record;
import io.github.dimipaun.besh.record.RecordSize;
import io.github.dimipaun.besh.util.SizeBudgetExceeded;
import java.util.*;
import picocli.CommandLine.Command;

/** Emits each distinct field set seen, with the types of its fields and how many records had it. */
@Command(name = "describe", description = "Show each distinct field set with its types")
@Accepts(InputKind.RECORDS)
@Emits(OutputKind.RECORDS)
public class Describe implements ShellCommand {
    @Override
    public int run(Input in, Output out, Context ctx) {
        Map<Set<String>, Map<String, TreeSet<String>>> types = new LinkedHashMap<>();
        Map<Set<String>, Integer> counts = new HashMap<>();
        long[] held = {0};
        try {
        for (Record r; (r = in.read()) != null;) {
            Set<String> key = Set.copyOf(r.fields().keySet()); // by name set: field order does not split groups
            var t = types.get(key);
            if (t == null) {
                if (types.size() >= ctx.limits().maxBufferedRows()) {
                    out.err("describe: more than " + ctx.limits().maxBufferedRows() + " distinct field sets");
                    return 1;
                }
                long cost = RecordSize.cost(key, ctx.limits()) * 2; // the key set and the names in its type map
                if (!ctx.charge(cost)) throw new SizeBudgetExceeded();
                held[0] += cost;
                types.put(key, t = new LinkedHashMap<>());
            }
            for (var e : r.fields().entrySet()) {
                TreeSet<String> ts = t.get(e.getKey());
                if (ts == null) { // the TreeSet itself, then each entry: ~64 bytes of node beyond the (shared) type name
                    keep(ctx, RecordSize.CONTAINER, held);
                    t.put(e.getKey(), ts = new TreeSet<>());
                }
                String type = type(e.getValue());
                if (!ts.contains(type)) {
                    keep(ctx, RecordSize.CONTAINER + RecordSize.ELEMENT, held);
                    ts.add(type);
                }
            }
            counts.merge(key, 1, Integer::sum);
        }
        for (var e : types.entrySet()) {
            Map<String, Object> fields = new LinkedHashMap<>();
            e.getValue().forEach((k, v) -> fields.put(k, String.join("|", v)));
            if (!out.emit(Record.of("fields", fields, "count", counts.get(e.getKey())))) break;
        }
        return 0;
        } finally {
            ctx.release(held[0]);
        }
    }

    private static void keep(Context ctx, long cost, long[] held) {
        if (!ctx.charge(cost)) throw new SizeBudgetExceeded();
        held[0] += cost;
    }

    private static String type(Object v) {
        return v == null ? "null" : v instanceof String ? "string" : v instanceof Number ? "number"
                : v instanceof Boolean ? "boolean" : v instanceof List ? "list" : "record";
    }
}
