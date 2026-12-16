package io.github.dimipaun.besh.toolbox.convert;

import io.github.dimipaun.besh.api.*;
import io.github.dimipaun.besh.api.Record;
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
        for (Record r; (r = in.read()) != null;) {
            Set<String> key = Set.copyOf(r.fields().keySet()); // by name set: field order does not split groups
            var t = types.get(key);
            if (t == null) {
                if (types.size() >= ctx.limits().maxBufferedRows()) {
                    out.err("describe: more than " + ctx.limits().maxBufferedRows() + " distinct field sets");
                    return 1;
                }
                types.put(key, t = new LinkedHashMap<>());
            }
            for (var e : r.fields().entrySet()) t.computeIfAbsent(e.getKey(), k -> new TreeSet<>()).add(type(e.getValue()));
            counts.merge(key, 1, Integer::sum);
        }
        for (var e : types.entrySet()) {
            Map<String, Object> fields = new LinkedHashMap<>();
            e.getValue().forEach((k, v) -> fields.put(k, String.join("|", v)));
            if (!out.emit(Record.of("fields", fields, "count", counts.get(e.getKey())))) break;
        }
        return 0;
    }

    private static String type(Object v) {
        return v == null ? "null" : v instanceof String ? "string" : v instanceof Number ? "number"
                : v instanceof Boolean ? "boolean" : v instanceof List ? "list" : "record";
    }
}
