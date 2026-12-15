package io.github.dimipaun.besh.toolbox.filter;

import io.github.dimipaun.besh.api.*;
import io.github.dimipaun.besh.api.Record;
import java.util.*;
import picocli.CommandLine.*;

/** Sorts buffered records by a field, or text by line. */
@Command(name = "sort", description = "Sort records by a field, or lines of text")
@Accepts(InputKind.ANY)
@Emits(OutputKind.ANY)
public final class Sort implements ShellCommand {
    @Parameters(arity = "0..1", paramLabel = "FIELD") String field;
    @Option(names = {"-r", "--reverse"}) boolean reverse;

    @Override
    public int run(Input in, Output out, Context ctx) {
        List<Record> rows = new ArrayList<>();
        for (Record r; (r = in.read()) != null;) {
            if (Rows.cancelled(ctx)) return Rows.CANCELLED;
            rows.add(r);
            if (Rows.overCap("sort", rows.size(), ctx, out)) return 1;
        }
        Comparator<Record> c = Comparator.comparing(r -> Rows.key(r, field), Rows.ORDER);
        rows.sort(reverse ? c.reversed() : c);
        for (Record r : rows) {
            if (Rows.cancelled(ctx)) return Rows.CANCELLED;
            if (!out.emit(r)) break;
        }
        return 0;
    }
}
