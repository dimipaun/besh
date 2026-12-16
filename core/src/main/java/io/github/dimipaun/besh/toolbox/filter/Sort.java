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
        List<Rows.Kept> rows = new ArrayList<>();
        long held = 0; // what the budget still gives this command; rows are given back as they are emitted
        try {
            for (Record r; (r = in.read()) != null;) {
                if (Rows.cancelled(ctx)) return Rows.CANCELLED;
                long cost = Rows.keep(r, ctx);
                held += cost;
                rows.add(new Rows.Kept(r, cost));
                if (Rows.overCap("sort", rows.size(), ctx, out)) return 1;
            }
            Comparator<Rows.Kept> c = Comparator.comparing(k -> Rows.key(k.row(), field), Rows.ORDER);
            rows.sort(reverse ? c.reversed() : c);
            for (int i = 0; i < rows.size(); i++) {
                if (Rows.cancelled(ctx)) return Rows.CANCELLED;
                Rows.Kept k = rows.get(i);
                rows.set(i, null); // the budget gets the row back, so the list must not keep it alive either
                ctx.release(k.cost());
                held -= k.cost();
                if (!out.emit(k.row())) break;
            }
            return 0;
        } finally {
            ctx.release(held);
        }
    }
}
