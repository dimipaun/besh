package io.github.dimipaun.besh.toolbox.filter;

import io.github.dimipaun.besh.api.*;
import io.github.dimipaun.besh.api.Record;
import java.util.*;
import picocli.CommandLine.*;

/** Drops repeated records, compared by a field or by the whole record or line. */
@Command(name = "uniq", description = {"Drop repeated records or lines.",
        "Unlike Unix uniq it dedupes globally, not only adjacent ones, so it buffers every distinct key (bounded by maxBufferedRows).",
        "With FIELD on text input there is no such field, so all lines share the missing key."})
@Accepts(InputKind.ANY)
@Emits(OutputKind.ANY)
public final class Uniq implements ShellCommand {
    @Parameters(arity = "0..1", paramLabel = "FIELD") String field;

    @Override
    public int run(Input in, Output out, Context ctx) {
        Set<Object> seen = new HashSet<>();
        long held = 0; // the distinct keys stay in memory until the end
        try {
            for (Record r; (r = in.read()) != null;) {
                if (Rows.cancelled(ctx)) return Rows.CANCELLED;
                Object key = Rows.key(r, field);
                if (seen.contains(Rows.norm(key))) continue;
                long cost = Rows.keep(key, ctx);
                held += cost;
                seen.add(Rows.norm(key));
                if (Rows.overCap("uniq", seen.size(), ctx, out)) return 1;
                if (!out.emit(r)) break;
            }
            return 0;
        } finally {
            ctx.release(held);
        }
    }
}
