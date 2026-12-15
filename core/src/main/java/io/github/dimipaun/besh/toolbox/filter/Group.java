package io.github.dimipaun.besh.toolbox.filter;

import io.github.dimipaun.besh.api.*;
import io.github.dimipaun.besh.api.Record;
import java.util.*;
import picocli.CommandLine.*;

/** Groups by a field and emits {field, count[, sum]} per group, in first-seen order. */
@Command(name = "group", description = "Count or sum by a field")
@Accepts(InputKind.RECORDS)
@Emits(OutputKind.RECORDS)
public final class Group implements ShellCommand {
    @Parameters(index = "0", paramLabel = "FIELD") String field;
    @Option(names = "--sum", paramLabel = "FIELD", description = "Also sum this numeric field") String sum;

    @Override
    public int run(Input in, Output out, Context ctx) {
        Map<Object, double[]> groups = new LinkedHashMap<>();
        for (Record r; (r = in.read()) != null;) {
            double[] g = groups.computeIfAbsent(r.fields().get(field), k -> new double[2]);
            g[0]++;
            if (sum != null && r.fields().get(sum) instanceof Number x) g[1] += x.doubleValue();
            if (Rows.overCap("group", groups.size(), ctx, out)) return 1;
        }
        for (var e : groups.entrySet()) {
            Record rec = sum == null ? Record.of(field, e.getKey(), "count", (long) e.getValue()[0])
                    : Record.of(field, e.getKey(), "count", (long) e.getValue()[0], "sum", e.getValue()[1]);
            if (!out.emit(rec)) break;
        }
        return 0;
    }
}
