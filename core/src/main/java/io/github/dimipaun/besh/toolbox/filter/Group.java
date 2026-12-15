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
        Map<Object, Acc> groups = new LinkedHashMap<>();
        for (Record r; (r = in.read()) != null;) {
            if (Rows.cancelled(ctx)) return Rows.CANCELLED;
            Object k = r.fields().get(field);
            Acc g = groups.computeIfAbsent(Rows.norm(k), x -> new Acc(k));
            g.count++;
            if (sum != null && r.fields().get(sum) instanceof Number x) g.sum += x.doubleValue();
            if (Rows.overCap("group", groups.size(), ctx, out)) return 1;
        }
        for (Acc g : groups.values()) {
            if (Rows.cancelled(ctx)) return Rows.CANCELLED;
            Record rec = sum == null ? Record.of(field, g.key, "count", g.count)
                    : Record.of(field, g.key, "count", g.count, "sum", g.sum);
            if (!out.emit(rec)) break;
        }
        return 0;
    }

    private static final class Acc {
        final Object key;
        long count;
        double sum;

        Acc(Object key) {
            this.key = key;
        }
    }
}
